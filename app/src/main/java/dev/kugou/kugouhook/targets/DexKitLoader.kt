package dev.kugou.kugouhook.targets

import android.os.Build
import android.os.Process
import dev.kugou.kugouhook.runtime.ModuleLog
import dev.kugou.kugouhook.runtime.ModuleMeta
import io.github.libxposed.api.XposedModule
import org.luckypray.dexkit.DexKitBridge
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/**
 * 负责在 `onPackageReady`（此时尚无 Application Context）可靠加载 `libdexkit.so`
 * 并按 `try-with-resources` 模式打开/关闭 [DexKitBridge]。
 *
 * 参考 `ForbidAd4TieBa` 的 `DexKitBridgeProvider` 四级加载回退链：
 * 1. `System.loadLibrary("dexkit")`
 * 2. `module.moduleApplicationInfo.nativeLibraryDir/libdexkit.so`
 * 3. `System.load("<moduleApk>!/lib/<abi>/libdexkit.so")`（配合 `useLegacyPackaging=false` 免解压直载）
 * 4. 解压到 `<hostDataDir>/cache/kugouhook-native/` 后 `System.load`
 */
internal object DexKitLoader {

    private const val DEXKIT_LIB_NAME = "dexkit"
    private const val DEXKIT_SO_NAME = "libdexkit.so"
    private const val EXTRACT_DIR_NAME = "kugouhook-native"

    @Volatile
    private var nativeLoaded = false

    @Volatile
    private var loadError: String? = null

    fun <T> withBridge(
        hostApkPath: String,
        module: XposedModule,
        hostDataDir: String?,
        log: ModuleLog,
        block: (DexKitBridge) -> T
    ): Result<T> {
        ensureLoaded(module, hostDataDir, log)?.let { err ->
            return Result.failure(IllegalStateException(err))
        }
        return runCatching {
            DexKitBridge.create(hostApkPath).use(block)
        }
    }

    private fun ensureLoaded(module: XposedModule, hostDataDir: String?, log: ModuleLog): String? {
        if (nativeLoaded) return null
        loadError?.let { return it }
        synchronized(this) {
            if (nativeLoaded) return null
            loadError?.let { return it }

            val error = tryLoadAll(module, hostDataDir, log)
            if (error == null) {
                nativeLoaded = true
                return null
            }
            loadError = error
            return error
        }
    }

    private fun tryLoadAll(module: XposedModule, hostDataDir: String?, log: ModuleLog): String? {
        val errors = ArrayList<String>(4)

        runCatching {
            System.loadLibrary(DEXKIT_LIB_NAME)
            log.info("dexkit loaded via System.loadLibrary")
            return null
        }.onFailure { errors += "loadLibrary=${briefError(it)}" }

        tryLoadFromNativeDir(module, log)?.let { errors += it } ?: return null
        tryLoadFromApkDirect(module, log)?.let { errors += it } ?: return null
        tryLoadByExtracting(module, hostDataDir, log)?.let { errors += it } ?: return null

        return errors.joinToString("; ")
    }

    private fun tryLoadFromNativeDir(module: XposedModule, log: ModuleLog): String? {
        val dir = runCatching { module.moduleApplicationInfo.nativeLibraryDir }.getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?: return "nativeDir=unavailable"
        val file = File(dir, DEXKIT_SO_NAME)
        if (!file.isFile) return "nativeDir=missing(${file.absolutePath})"
        return runCatching {
            System.load(file.absolutePath)
            log.info("dexkit loaded from nativeDir=${file.parent}")
        }.fold(
            onSuccess = { null },
            onFailure = { "nativeDirLoad=${briefError(it)}" }
        )
    }

    private fun tryLoadFromApkDirect(module: XposedModule, log: ModuleLog): String? {
        val apkPath = ModuleMeta.ownApkPath(module) ?: return "apkDirect=noApkPath"
        val abis = processAbis()
        var lastErr = "noMatchingAbi"
        for (abi in abis) {
            val spec = "$apkPath!/lib/$abi/$DEXKIT_SO_NAME"
            val loaded = runCatching {
                System.load(spec)
                log.info("dexkit loaded directly from apk entry lib/$abi/$DEXKIT_SO_NAME")
            }
            if (loaded.isSuccess) return null
            lastErr = briefError(loaded.exceptionOrNull())
        }
        return "apkDirect=$lastErr"
    }

    private fun tryLoadByExtracting(module: XposedModule, hostDataDir: String?, log: ModuleLog): String? {
        val apkPath = ModuleMeta.ownApkPath(module) ?: return "extract=noApkPath"
        if (hostDataDir.isNullOrBlank()) return "extract=noHostDataDir"
        val apkFile = File(apkPath)
        if (!apkFile.isFile) return "extract=apkMissing"

        val entryNames = processAbis().map { "lib/$it/$DEXKIT_SO_NAME" }
        if (entryNames.isEmpty()) return "extract=emptyAbis"

        return runCatching {
            ZipFile(apkFile).use { zip ->
                val match = entryNames.firstNotNullOfOrNull { name ->
                    zip.getEntry(name)?.takeIf { !it.isDirectory }
                } ?: error("no entry for ${entryNames.joinToString(",")}")

                val extracted = extractEntry(hostDataDir, apkFile, zip, match)
                System.load(extracted.absolutePath)
                log.info("dexkit loaded from extracted ${extracted.name}")
            }
        }.fold(
            onSuccess = { null },
            onFailure = { "extract=${briefError(it)}" }
        )
    }

    private fun extractEntry(
        hostDataDir: String,
        apkFile: File,
        zip: ZipFile,
        entry: ZipEntry
    ): File {
        val abi = entry.name.substringAfter("lib/").substringBefore("/")
        val dir = File(hostDataDir, "cache/$EXTRACT_DIR_NAME")
        if (!dir.isDirectory && !dir.mkdirs()) {
            error("mkdir failed: ${dir.absolutePath}")
        }
        val stamp = "${apkFile.length()}-${apkFile.lastModified()}"
        val target = File(dir, "libdexkit-$abi-$stamp.so")
        if (target.isFile && (entry.size < 0L || target.length() == entry.size)) {
            return target
        }

        val tmp = File(dir, "${target.name}.tmp")
        zip.getInputStream(entry).use { input ->
            tmp.outputStream().use { output -> input.copyTo(output) }
        }
        if (entry.size >= 0L && tmp.length() != entry.size) {
            tmp.delete()
            error("size mismatch")
        }
        if (target.exists() && !target.delete()) {
            tmp.delete()
            error("delete old failed")
        }
        if (!tmp.renameTo(target)) {
            tmp.delete()
            error("rename failed")
        }
        target.setReadable(true, false)
        target.setExecutable(true, false)
        return target
    }

    private fun processAbis(): Array<out String> {
        val abis = if (Process.is64Bit()) Build.SUPPORTED_64_BIT_ABIS else Build.SUPPORTED_32_BIT_ABIS
        return abis?.takeIf { it.isNotEmpty() } ?: Build.SUPPORTED_ABIS.orEmpty()
    }

    private fun briefError(t: Throwable?): String =
        if (t == null) "unknown" else "${t.javaClass.simpleName}:${t.message.orEmpty()}"
}
