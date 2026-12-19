package dev.kugou.kugouhook.seamless

import android.os.Build
import android.os.Process
import dev.kugou.kugouhook.runtime.ModuleLog
import dev.kugou.kugouhook.runtime.ModuleMeta
import io.github.libxposed.api.XposedModule
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/**
 * 加载 `libkugou_seamless.so` 与 `libloopfinder.so` 并桥接 JNI 原生引擎。
 *
 * 复用与 `DexKitLoader` 一致的四级加载回退链：
 * 1. `System.loadLibrary`
 * 2. `moduleApplicationInfo.nativeLibraryDir`
 * 3. `moduleApk!/lib/<abi>/<so>`
 * 4. 解压到 `<hostDataDir>/cache/kugouhook-native/` 后加载
 */
internal object SeamlessNativeBridge {

    private const val SEAMLESS_LIB_NAME = "kugou_seamless"
    private const val SEAMLESS_SO_NAME = "libkugou_seamless.so"
    private const val LOOPFINDER_SO_NAME = "libloopfinder.so"
    private const val EXTRACT_DIR_NAME = "kugouhook-native"

    const val MODE_PASSTHROUGH = 0
    const val MODE_RECORDING = 1
    const val MODE_ARMED_CAPTURE = 2
    const val MODE_LOOPING = 3

    data class NativeStats(
        val mode: Int,
        val sampleRate: Int,
        val recFrames: Long,
        val recStartPtsUs: Long,
        val recResets: Long,
        val ringBytes: Long,
        val loopWraps: Long,
        val lastPtsUs: Long,
        val totalCallbacks: Long,
        val captureActive: Boolean = false,
        val missedA: Boolean = false,
        val loopCompleted: Boolean = false
    )

    @Volatile
    private var loaded = false

    @Volatile
    private var loadError: String? = null

    @Volatile
    private var loopfinderPath: String? = null

    fun ensureLoaded(module: XposedModule, hostDataDir: String?, log: ModuleLog): String? {
        if (!Process.is64Bit()) {
            return "32-bit process unsupported for seamless loop"
        }
        if (loaded) return null
        loadError?.let { return it }
        synchronized(this) {
            if (loaded) return null
            loadError?.let { return it }

            val err = loadSo(module, hostDataDir, SEAMLESS_LIB_NAME, SEAMLESS_SO_NAME, log)
            if (err != null) {
                loadError = err
                return err
            }
            loopfinderPath = resolveSoPath(module, hostDataDir, LOOPFINDER_SO_NAME, log)
            if (loopfinderPath == null) {
                log.warn("seamless: libloopfinder.so path unresolved (analysis unavailable)")
            } else {
                log.info("seamless: libloopfinder.so resolved at $loopfinderPath")
            }
            loaded = true
            return null
        }
    }

    fun getLoopfinderPath(): String? = loopfinderPath

    fun getStats(): NativeStats {
        if (!loaded) {
            return NativeStats(MODE_PASSTHROUGH, 44100, 0, 0, 0, 0, 0, 0, 0)
        }
        val arr = nativeGetStats()
        return NativeStats(
            mode = arr.getOrElse(0) { 0L }.toInt(),
            sampleRate = arr.getOrElse(1) { 44100L }.toInt(),
            recFrames = arr.getOrElse(2) { 0L },
            recStartPtsUs = arr.getOrElse(3) { 0L },
            recResets = arr.getOrElse(4) { 0L },
            ringBytes = arr.getOrElse(5) { 0L },
            loopWraps = arr.getOrElse(6) { 0L },
            lastPtsUs = arr.getOrElse(7) { 0L },
            totalCallbacks = arr.getOrElse(8) { 0L },
            captureActive = arr.getOrElse(9) { 0L } != 0L,
            missedA = arr.getOrElse(10) { 0L } != 0L,
            loopCompleted = arr.getOrElse(11) { 0L } != 0L
        )
    }

    private fun loadSo(
        module: XposedModule,
        hostDataDir: String?,
        libName: String,
        soName: String,
        log: ModuleLog
    ): String? {
        val errors = ArrayList<String>(4)

        runCatching {
            System.loadLibrary(libName)
            log.info("seamless: $soName loaded via System.loadLibrary")
            return null
        }.onFailure { errors += "loadLibrary=${brief(it)}" }

        val nativeDir = runCatching { module.moduleApplicationInfo.nativeLibraryDir }.getOrNull()
        if (!nativeDir.isNullOrBlank()) {
            val f = File(nativeDir, soName)
            if (f.isFile) {
                val res = runCatching {
                    System.load(f.absolutePath)
                    log.info("seamless: $soName loaded from nativeDir=$nativeDir")
                }
                if (res.isSuccess) return null
                errors += "nativeDir=${brief(res.exceptionOrNull())}"
            } else {
                errors += "nativeDir=missing"
            }
        }

        val apkPath = ModuleMeta.ownApkPath(module)
        if (!apkPath.isNullOrBlank()) {
            for (abi in processAbis()) {
                val spec = "$apkPath!/lib/$abi/$soName"
                val res = runCatching {
                    System.load(spec)
                    log.info("seamless: $soName loaded directly from apk lib/$abi/$soName")
                }
                if (res.isSuccess) return null
                errors += "apkDirect($abi)=${brief(res.exceptionOrNull())}"
            }
        }

        val extracted = extractSo(module, hostDataDir, soName)
        if (extracted != null) {
            val res = runCatching {
                System.load(extracted.absolutePath)
                log.info("seamless: $soName loaded from extracted ${extracted.name}")
            }
            if (res.isSuccess) return null
            errors += "extractLoad=${brief(res.exceptionOrNull())}"
        } else {
            errors += "extract=failed"
        }

        return errors.joinToString("; ")
    }

    /**
     * 为 C++ `dlopen` 准备一个真实磁盘路径（`libloopfinder.so` 需要 `dlopen`）。
     * 优先用 `nativeLibraryDir`，否则解压到 `<hostDataDir>/cache/kugouhook-native/`。
     */
    private fun resolveSoPath(
        module: XposedModule,
        hostDataDir: String?,
        soName: String,
        log: ModuleLog
    ): String? {
        val nativeDir = runCatching { module.moduleApplicationInfo.nativeLibraryDir }.getOrNull()
        if (!nativeDir.isNullOrBlank()) {
            val f = File(nativeDir, soName)
            if (f.isFile) return f.absolutePath
        }
        val extracted = extractSo(module, hostDataDir, soName)
        if (extracted != null && extracted.isFile) return extracted.absolutePath
        log.warn("seamless: failed to resolve $soName")
        return null
    }

    private fun extractSo(module: XposedModule, hostDataDir: String?, soName: String): File? {
        val apkPath = ModuleMeta.ownApkPath(module) ?: return null
        if (hostDataDir.isNullOrBlank()) return null
        val apkFile = File(apkPath)
        if (!apkFile.isFile) return null
        val entryNames = processAbis().map { "lib/$it/$soName" }
        return runCatching {
            ZipFile(apkFile).use { zip ->
                val match = entryNames.firstNotNullOfOrNull { name ->
                    zip.getEntry(name)?.takeIf { !it.isDirectory }
                } ?: return@use null
                extractEntry(hostDataDir, apkFile, zip, match, soName)
            }
        }.getOrNull()
    }

    private fun extractEntry(
        hostDataDir: String,
        apkFile: File,
        zip: ZipFile,
        entry: ZipEntry,
        soName: String
    ): File {
        val abi = entry.name.substringAfter("lib/").substringBefore("/")
        val dir = File(hostDataDir, "cache/$EXTRACT_DIR_NAME")
        if (!dir.isDirectory && !dir.mkdirs()) error("mkdir failed")
        val stamp = "${apkFile.length()}-${apkFile.lastModified()}"
        val base = soName.removeSuffix(".so")
        val target = File(dir, "$base-$abi-$stamp.so")
        if (target.isFile && (entry.size < 0L || target.length() == entry.size)) {
            return target
        }
        val tmp = File(dir, "${target.name}.tmp")
        zip.getInputStream(entry).use { input ->
            tmp.outputStream().use { output -> input.copyTo(output) }
        }
        if (target.exists()) target.delete()
        if (!tmp.renameTo(target)) {
            tmp.delete()
            error("rename failed")
        }
        target.setReadable(true, true)
        target.setExecutable(true, true)
        runCatching {
            val prefix = "$base-$abi-"
            dir.listFiles { f ->
                f.isFile && f.name.startsWith(prefix) && f.name.endsWith(".so") && f.name != target.name
            }?.forEach { it.delete() }
        }
        return target
    }

    private fun processAbis(): Array<out String> {
        val abis = if (Process.is64Bit()) Build.SUPPORTED_64_BIT_ABIS else Build.SUPPORTED_32_BIT_ABIS
        return abis?.takeIf { it.isNotEmpty() } ?: Build.SUPPORTED_ABIS.orEmpty()
    }

    private fun brief(t: Throwable?): String =
        if (t == null) "unknown" else "${t.javaClass.simpleName}:${t.message.orEmpty()}"

    @JvmStatic
    external fun nativeInstallHook(): Int

    @JvmStatic
    external fun nativeUninstallHook(): Int

    @JvmStatic
    external fun nativeSetPassthrough()

    @JvmStatic
    external fun nativeStartRecording(filePath: String): Boolean

    @JvmStatic
    external fun nativeStopRecording(): LongArray

    @JvmStatic
    external fun nativeSetMaxLoopWraps(maxWraps: Int)

    @JvmStatic
    external fun nativeRearmKeepingRing()

    @JvmStatic
    external fun nativeArmCapture(ptsAUs: Long, ptsBUs: Long, loopFrames: Long, sampleRate: Int)

    @JvmStatic
    external fun nativeLoadRingFromFile(
        filePath: String,
        startFrame: Long,
        endFrame: Long,
        ptsAUs: Long,
        ptsBUs: Long,
        sampleRate: Int,
        bytesPerSample: Int,
        immediateLoop: Boolean
    ): Boolean

    @JvmStatic
    external fun nativeGetLoopDisplayPosMs(): Long

    @JvmStatic
    external fun nativeGetStats(): LongArray

    @JvmStatic
    external fun nativeAnalyzeFile(
        loopfinderSoPath: String,
        pcmFilePath: String,
        sampleRate: Int,
        bytesPerSample: Int,
        topN: Int
    ): String
}
