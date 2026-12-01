package dev.kugou.kugouhook.targets

import dev.kugou.kugouhook.BuildConfig
import dev.kugou.kugouhook.runtime.Flags
import dev.kugou.kugouhook.runtime.ModuleLog
import io.github.libxposed.api.XposedModule
import java.io.File

/**
 * 混合符号解析协调器：
 * - 先按 `hostVersionCode + apkSize + apkMtime + moduleVersionCode` 计算指纹并读 `cache/kugouhook.symbols.json`；
 * - 命中缓存时直接还原，**全程不加载 `libdexkit.so`**；
 * - 仅在宿主或模块首次升级（或 `dexkit.rescan=1`）时运行一次 [DexKitScanner] 并原子写回缓存。
 */
internal object SymbolResolver {

    private const val CACHE_FILE = "kugouhook.symbols.json"

    fun resolve(
        module: XposedModule,
        hostApkPath: String?,
        hostDataDir: String?,
        hostVersionCode: Long,
        flags: Flags,
        log: ModuleLog
    ): ResolvedSymbols {
        val fingerprint = buildFingerprint(hostApkPath, hostVersionCode)
        val cacheFile = hostDataDir?.let { File(it, "cache/$CACHE_FILE") }
        val forceRescan = flags.enabled(Flags.DEXKIT_RESCAN)

        if (!forceRescan && cacheFile != null && cacheFile.isFile) {
            val cached = runCatching { cacheFile.readText(Charsets.UTF_8) }
                .getOrNull()
                ?.let { ResolvedSymbols.fromJson(it) }
            if (cached != null &&
                cached.schemaVersion == ResolvedSymbols.SCHEMA_VERSION &&
                cached.fingerprint == fingerprint &&
                cached.scanError == null
            ) {
                return cached.copy(source = ResolvedSymbols.SOURCE_CACHE)
            }
        }

        if (!flags.enabled(Flags.DEXKIT_SCAN)) {
            log.info("symbol scan skipped (dexkit.scan=0)")
            return ResolvedSymbols.empty(fingerprint, ResolvedSymbols.SOURCE_DISABLED)
        }

        if (hostApkPath.isNullOrBlank() || !File(hostApkPath).isFile) {
            log.warn("symbol scan skipped: host apk unavailable")
            return ResolvedSymbols.empty(fingerprint, ResolvedSymbols.SOURCE_ERROR, "hostApkUnavailable")
        }

        val scanned = DexKitScanner.scan(hostApkPath, module, hostDataDir, fingerprint, log)
        if (scanned.scanError == null && cacheFile != null) {
            writeAtomically(cacheFile, scanned.toJson(), log)
        }
        return scanned
    }

    private fun buildFingerprint(hostApkPath: String?, hostVersionCode: Long): String {
        val apk = hostApkPath?.let { File(it) }?.takeIf { it.isFile }
        val size = apk?.length() ?: -1L
        val mtime = apk?.lastModified() ?: -1L
        return "$hostVersionCode:$size:$mtime:m${BuildConfig.VERSION_CODE}"
    }

    private fun writeAtomically(target: File, content: String, log: ModuleLog) {
        runCatching {
            target.parentFile?.mkdirs()
            val tmp = File(target.parentFile, "${target.name}.tmp")
            tmp.writeText(content, Charsets.UTF_8)
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.delete()
                target.writeText(content, Charsets.UTF_8)
            }
        }.onFailure {
            log.warn("symbol cache write failed: ${it.javaClass.simpleName}: ${it.message}")
        }
    }
}
