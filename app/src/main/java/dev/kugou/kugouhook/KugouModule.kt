package dev.kugou.kugouhook

import dev.kugou.kugouhook.runtime.ApkVersion
import dev.kugou.kugouhook.runtime.ClassResolver
import dev.kugou.kugouhook.runtime.FeatureContext
import dev.kugou.kugouhook.runtime.FeatureRegistry
import dev.kugou.kugouhook.runtime.Flags
import dev.kugou.kugouhook.runtime.HookManager
import dev.kugou.kugouhook.runtime.ModuleLog
import dev.kugou.kugouhook.runtime.ModuleMeta
import dev.kugou.kugouhook.targets.KugouTargets
import dev.kugou.kugouhook.targets.SymbolResolver
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.HotReloadedParam
import io.github.libxposed.api.XposedModuleInterface.HotReloadingParam
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam
import io.github.libxposed.api.XposedModuleInterface.PackageLoadedParam
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam
import java.io.File

/**
 * libxposed API 102 薄入口。
 *
 * 仅负责进程门禁、运行环境初始化与生命周期委托；
 * 所有功能装配由 [FeatureRegistry] 统一编排，目标符号集中在 [KugouTargets]。
 */
class KugouModule : XposedModule() {

    private val log by lazy { ModuleLog(this) }

    @Volatile
    private var processName: String = UNKNOWN_PROCESS

    @Volatile
    private var hookManager: HookManager? = null

    companion object {
        private const val UNKNOWN_PROCESS = "<unknown>"
        const val TARGET_PACKAGE = KugouTargets.TARGET_PACKAGE
        private const val AUDITED_VERSION_CODE = KugouTargets.AUDITED_VERSION_CODE

        private const val AUDIT_FLAG = "kugouhook.audit"
        private const val LOG_FILE = "kugouhook.log"
    }

    override fun onModuleLoaded(param: ModuleLoadedParam) {
        processName = param.processName
        log.info(
            "module loaded: process=$processName api=$apiVersion " +
                "framework=$frameworkName v$frameworkVersion"
        )
    }

    override fun onPackageLoaded(param: PackageLoadedParam) {
        if (param.packageName != TARGET_PACKAGE) return
        if (!param.isFirstPackage) return
        log.debug("package loaded: ${param.packageName} (process=$processName)")
    }

    override fun onPackageReady(param: PackageReadyParam) {
        val pkg = param.packageName
        if (pkg != TARGET_PACKAGE) return
        if (!param.isFirstPackage) return
        if (processName != pkg) {
            log.info("skip non-main process: $processName")
            return
        }

        // 状态文件要在任何可能失败的判断之前打开，否则"装失败"这件事本身进不了文件。
        log.statusFile = runCatching {
            File(param.applicationInfo.dataDir, "cache/$LOG_FILE")
        }.getOrNull()
        log.info("=== KugouHook start (pid=${android.os.Process.myPid()}) ===")
        log.info("module: ${ModuleMeta.describe(this)}")

        val versionCode = readVersionCode(param)
        val isAudited = versionCode == AUDITED_VERSION_CODE
        when {
            isAudited -> log.info("host versionCode=$versionCode matches the audited build")
            versionCode == KugouTargets.V20889.VERSION_CODE ->
                log.info("host versionCode=$versionCode matches supported profile (20.8.8)")
            else -> log.warn(
                "host versionCode=$versionCode != audited $AUDITED_VERSION_CODE; " +
                    "installing best-effort (per-hook degradation applies)"
            )
        }

        val resolver = ClassResolver(param.classLoader, log)
        val audit = runCatching {
            File(param.applicationInfo.dataDir, "cache/$AUDIT_FLAG").exists()
        }.getOrDefault(false)
        if (audit) log.info("hit audit enabled")

        val flags = Flags(param.applicationInfo.dataDir)
        log.debugToFile = flags.enabled(Flags.LOG_DEBUG)
        log.info("flags: ${flags.describe()}")

        val symbols = SymbolResolver.resolve(
            module = this,
            hostApkPath = param.applicationInfo.sourceDir,
            hostDataDir = param.applicationInfo.dataDir,
            hostVersionCode = versionCode,
            flags = flags,
            log = log
        )
        log.info("symbols: ${symbols.summary()}")

        val hm = HookManager(this, log, auditHits = audit, disabledIds = flags.list(Flags.HOOKS_OFF))
        hookManager = hm

        val context = FeatureContext(
            resolver = resolver,
            hooks = hm,
            log = log,
            flags = flags,
            hostVersionCode = versionCode,
            isAuditedVersion = isAudited,
            symbols = symbols
        )
        FeatureRegistry.installAll(context)
        log.info("install summary: ${hm.summary()}")
    }

    override fun onHotReloading(param: HotReloadingParam): Boolean {
        log.info("hot reloading: tearing down hooks")
        hookManager?.unhookAll()
        hookManager = null
        log.close()
        return true
    }

    override fun onHotReloaded(param: HotReloadedParam) {
        log.info("hot reloaded")
    }

    private fun readVersionCode(param: PackageReadyParam): Long =
        ApkVersion.readVersionCode(param.applicationInfo.sourceDir) ?: -1L
}
