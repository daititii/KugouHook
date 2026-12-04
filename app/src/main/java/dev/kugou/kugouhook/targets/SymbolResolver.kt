package dev.kugou.kugouhook.targets

import dev.kugou.kugouhook.BuildConfig
import dev.kugou.kugouhook.runtime.ClassResolver
import dev.kugou.kugouhook.runtime.Flags
import dev.kugou.kugouhook.runtime.ModuleLog
import io.github.libxposed.api.XposedModule
import java.io.File

/**
 * 混合符号解析协调器。
 *
 * 启动路径**只读缓存，绝不在主线程扫描**：DexKit 全量扫描实测 2 秒起步，
 * 一旦放进 `onPackageReady`（主线程、开屏尚未绘制），扫描期间开屏完全推不动；
 * 若此时进程被系统判后台冻结（`do_freezer_trap`），扫描会跟着冻结，
 * 表现为"首启卡在开屏，必须手动重启"（实测复现：日志停在 `dexkit loaded` 之后，
 * 进程解冻后安装摘要才落盘，中间停顿以分钟计）。
 *
 * 因此拆成两段，对应 `ForbidAd4TieBa` 的 `loadCachedIfUsable` / `manualRescanAsync`：
 * - [loadCached]：按 `hostVersionCode + apkSize + apkMtime(含 splits) + moduleVersionCode`
 *   校验指纹并读 `cache/kugouhook.symbols.json`，命中且 [ResolvedSymbols.validateCache] 通过即还原，
 *   **全程不加载 `libdexkit.so`**；未命中返回 `null`，调用方先装不依赖符号的 hook。
 * - [scanAndCache]：在后台线程跑一次 [DexKitScanner] 并原子写回缓存，供下一轮启动直接命中。
 */
internal object SymbolResolver {

    private const val CACHE_FILE = "kugouhook.symbols.json"

    /** 启动路径专用：只读缓存。命中返回符号集，未命中返回 `null`（调用方自行决定何时后台扫描）。 */
    fun loadCached(
        hostApkPaths: List<String>,
        hostDataDir: String?,
        hostVersionCode: Long,
        resolver: ClassResolver,
        log: ModuleLog
    ): ResolvedSymbols? {
        val existingApks = existingApks(hostApkPaths)
        val fingerprint = buildFingerprint(existingApks, hostVersionCode)
        val cacheFile = cacheFile(hostDataDir) ?: return null
        if (!cacheFile.isFile) return null

        val cached = runCatching { cacheFile.readText(Charsets.UTF_8) }
            .getOrNull()
            ?.let { ResolvedSymbols.fromJson(it) }
            ?: return null
        if (cached.schemaVersion != ResolvedSymbols.SCHEMA_VERSION ||
            cached.fingerprint != fingerprint ||
            cached.scanError != null
        ) {
            return null
        }
        if (!cached.validateCache(resolver)) {
            log.warn("symbol cache validation failed, rescan required")
            return null
        }
        return cached.copy(source = ResolvedSymbols.SOURCE_CACHE)
    }

    /**
     * 后台线程专用：跑一次完整扫描并写回缓存。
     *
     * 返回的符号集**不能**用来补装本轮的 hook —— 那时页面早已建好，
     * 正确做法是让调用方写完缓存后重启进程，下一轮走 [loadCached]。
     */
    fun scanAndCache(
        module: XposedModule,
        hostApkPaths: List<String>,
        hostDataDir: String?,
        hostVersionCode: Long,
        flags: Flags,
        log: ModuleLog
    ): ResolvedSymbols {
        val existingApks = existingApks(hostApkPaths)
        val fingerprint = buildFingerprint(existingApks, hostVersionCode)
        if (!flags.enabled(Flags.DEXKIT_SCAN)) {
            log.info("symbol scan skipped (dexkit.scan=0)")
            return ResolvedSymbols.empty(fingerprint, ResolvedSymbols.SOURCE_DISABLED)
        }

        val primaryApk = existingApks.firstOrNull()
        if (primaryApk == null) {
            log.warn("symbol scan skipped: host apk unavailable")
            return ResolvedSymbols.empty(fingerprint, ResolvedSymbols.SOURCE_ERROR, "hostApkUnavailable")
        }

        val scanned = DexKitScanner.scan(primaryApk, module, hostDataDir, fingerprint, log)
        if (scanned.scanError == null) {
            cacheFile(hostDataDir)?.let { writeAtomically(it, scanned.toJson(), log) }
        }
        return scanned
    }

    private fun existingApks(hostApkPaths: List<String>): List<String> =
        hostApkPaths.distinct().filter { it.isNotBlank() && File(it).isFile }

    private fun cacheFile(hostDataDir: String?): File? =
        hostDataDir?.let { File(it, "cache/$CACHE_FILE") }

    private fun buildFingerprint(existingApks: List<String>, hostVersionCode: Long): String {
        val apkStamps = if (existingApks.isEmpty()) {
            "-1:-1"
        } else {
            existingApks.joinToString("+") { path ->
                val apk = File(path)
                "${apk.length()}:${apk.lastModified()}"
            }
        }
        return "$hostVersionCode:$apkStamps:m${BuildConfig.VERSION_CODE}"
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
