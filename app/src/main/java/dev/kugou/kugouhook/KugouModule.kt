package dev.kugou.kugouhook

import dev.kugou.kugouhook.runtime.ApkVersion
import dev.kugou.kugouhook.runtime.ClassResolver
import dev.kugou.kugouhook.runtime.FeatureContext
import dev.kugou.kugouhook.runtime.FeatureRegistry
import dev.kugou.kugouhook.runtime.Flags
import dev.kugou.kugouhook.runtime.HookManager
import dev.kugou.kugouhook.runtime.HostBaseline
import dev.kugou.kugouhook.runtime.ModuleLog
import dev.kugou.kugouhook.runtime.ModuleMeta
import dev.kugou.kugouhook.seamless.SeamlessIpc
import dev.kugou.kugouhook.seamless.SeamlessSupportController
import dev.kugou.kugouhook.targets.KugouTargets
import dev.kugou.kugouhook.targets.ResolvedSymbols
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

        private const val AUDIT_FLAG = "kugouhook.audit"
        private const val LOG_FILE = "kugouhook.log"
        private const val SYMBOL_CACHE_FILE = "kugouhook.symbols.json"
        private const val SCAN_MARKER_FILE = "kugouhook.scan"
        private const val SCAN_COOLDOWN_MS = 60_000L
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
        if (processName == SeamlessIpc.SUPPORT_PROCESS) {
            initSupportProcess(param)
            return
        }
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
        log.info("host versionCode=$versionCode (no version gating: targets resolve per launch)")

        // 版本基线：本版本上"上次装上了哪些 feature"。只用于把日志里的丢失和
        // "这个版本本来就没这功能"分开，不做任何安装门禁。
        val baseline = HostBaseline(
            file = runCatching {
                File(param.applicationInfo.dataDir, "cache/${HostBaseline.FILE_NAME}")
            }.getOrNull(),
            log = log
        )
        log.info("host ${baseline.describe(versionCode)}")

        val resolver = ClassResolver(param.classLoader, log)
        val audit = runCatching {
            File(param.applicationInfo.dataDir, "cache/$AUDIT_FLAG").exists()
        }.getOrDefault(false)
        if (audit) log.info("hit audit enabled")

        val flags = Flags(param.applicationInfo.dataDir)
        log.debugToFile = flags.enabled(Flags.LOG_DEBUG)
        log.info("flags: ${flags.describe()}")

        val hostApkPaths = buildList {
            param.applicationInfo.sourceDir?.takeIf { it.isNotBlank() }?.let(::add)
            param.applicationInfo.splitSourceDirs?.filter { it.isNotBlank() }?.let(::addAll)
        }.distinct()
        val scanEnabled = flags.enabled(Flags.DEXKIT_SCAN)
        // 启动路径只读缓存：扫描放主线程会把开屏钉住（进程被冻结时更会无限期停住）。
        // `dexkit.rescan=1` 时跳过旧缓存，但若缓存刚在冷却窗内重建完（自动重启回来），直接复用以避免卡在 deferred。
        val bypassCacheForRescan = flags.enabled(Flags.DEXKIT_RESCAN) &&
            scanEnabled &&
            !isFreshSymbolCache(param.applicationInfo.dataDir)
        val cachedSymbols = when {
            bypassCacheForRescan -> {
                log.info("symbol cache bypassed (dexkit.rescan=1)")
                null
            }
            else -> {
                if (flags.enabled(Flags.DEXKIT_RESCAN) && scanEnabled) {
                    log.info("symbol cache freshly rebuilt, honoring cache despite dexkit.rescan=1")
                }
                SymbolResolver.loadCached(
                    hostApkPaths = hostApkPaths,
                    hostDataDir = param.applicationInfo.dataDir,
                    hostVersionCode = versionCode,
                    resolver = resolver,
                    log = log
                )
            }
        }
        val symbols = when {
            cachedSymbols != null -> cachedSymbols
            !scanEnabled -> {
                log.info("symbol scan skipped (dexkit.scan=0)")
                ResolvedSymbols.empty(source = ResolvedSymbols.SOURCE_DISABLED)
            }
            else -> ResolvedSymbols.empty(source = ResolvedSymbols.SOURCE_PENDING)
        }
        log.info("symbols: ${symbols.summary()}")

        val hm = HookManager(
            module = this,
            log = log,
            auditHits = audit,
            disabledIds = flags.list(Flags.HOOKS_OFF),
            symbolsPending = cachedSymbols == null && scanEnabled,
            expectedFeatures = baseline.expectedFor(versionCode)
        )
        hookManager = hm

        val context = FeatureContext(
            resolver = resolver,
            hooks = hm,
            log = log,
            flags = flags,
            hostVersionCode = versionCode,
            symbols = symbols
        )
        FeatureRegistry.installAll(context, baseline)
        log.info("install summary: ${hm.summary()}")

        if (cachedSymbols == null && scanEnabled) {
            scheduleSymbolScan(
                module = this,
                hostApkPaths = hostApkPaths,
                hostDataDir = param.applicationInfo.dataDir,
                hostVersionCode = versionCode,
                resolver = resolver,
                flags = flags,
                log = log
            )
        }
    }

    /**
     * 缓存未命中时的后台扫描：跑完写缓存，然后**自动重启宿主**让下一轮走缓存。
     *
     * 为什么必须重启而不是就地补装：DexKit 扫描起点是 `onPackageReady`，
     * 而扫描耗时以秒计（实测 `scanMs=2062`），此时页面已建好；
     * 就地补装等于在 UI 已经渲染完的时刻改宿主类，既拦不住已画的控件，
     * 也会让 `ViewVisibilityGuard` 之类的共享状态错过首次绑定。
     * 参考 `ForbidAd4TieBa` 的「扫描 → 提示重启」流程，这里省掉对话框直接重启一次：
     * 用户看到的是一次较慢的冷启动，而不是卡在开屏或"模块静默失效"。
     */
    private fun scheduleSymbolScan(
        module: XposedModule,
        hostApkPaths: List<String>,
        hostDataDir: String?,
        hostVersionCode: Long,
        resolver: ClassResolver,
        flags: Flags,
        log: ModuleLog
    ) {
        if (scanAttemptedRecently(hostDataDir, log)) return
        val thread = Thread({
            val scanned = runCatching {
                SymbolResolver.scanAndCache(
                    module = module,
                    hostApkPaths = hostApkPaths,
                    hostDataDir = hostDataDir,
                    hostVersionCode = hostVersionCode,
                    flags = flags,
                    log = log
                )
            }.getOrElse { t ->
                log.error("symbol scan failed", t)
                null
            }
            if (scanned == null || scanned.scanError != null) {
                log.warn("symbol scan incomplete, retry next launch: ${scanned?.summary()}")
                return@Thread
            }
            // 重启前必须回读缓存，确认下一轮真的能命中。
            // 少了这一步，一旦写盘失败就会变成"每次启动都扫一遍再重启"的循环。
            val verified = SymbolResolver.loadCached(
                hostApkPaths = hostApkPaths,
                hostDataDir = hostDataDir,
                hostVersionCode = hostVersionCode,
                resolver = resolver,
                log = log
            )
            if (verified == null) {
                log.warn("symbol scan finished but cache not reusable, skipping restart to avoid a loop")
                return@Thread
            }
            log.info("symbol scan finished: ${scanned.summary()}; restarting host once")
            restartSelf()
        }, "kugouhook-symbol-scan")
        thread.isDaemon = true
        thread.priority = Thread.MIN_PRIORITY
        thread.start()
    }

    /**
     * 防止扫描风暴：60 秒内只尝试一次。
     *
     * 正常路径下第一次扫完就会写缓存并重启，下次直接命中，走不到这里；
     * 这个闸门只兜"扫描失败且宿主被反复拉起"的情况。
     */
    private fun scanAttemptedRecently(hostDataDir: String?, log: ModuleLog): Boolean {
        if (hostDataDir.isNullOrBlank()) return false
        val marker = File(hostDataDir, "cache/$SCAN_MARKER_FILE")
        val now = System.currentTimeMillis()
        val last = runCatching { marker.readText().trim().toLong() }.getOrDefault(0L)
        if (now - last < SCAN_COOLDOWN_MS) {
            log.info("symbol scan skipped: last attempt ${(now - last) / 1000}s ago")
            return true
        }
        runCatching {
            marker.parentFile?.mkdirs()
            marker.writeText(now.toString())
        }
        return false
    }

    private fun isFreshSymbolCache(hostDataDir: String?): Boolean {
        if (hostDataDir.isNullOrBlank()) return false
        val file = File(hostDataDir, "cache/$SYMBOL_CACHE_FILE")
        if (!file.isFile) return false
        val age = System.currentTimeMillis() - file.lastModified()
        return age in 0L until SCAN_COOLDOWN_MS
    }

    private fun restartSelf() {
        // 先拉起自身再结束进程：单靠 killProcess 之后宿主要等用户手动点开，
        // 与参考实现（先 startActivity 再 kill）保持一致。
        runCatching {
            val activityThread = Class.forName("android.app.ActivityThread")
            val app = activityThread.getMethod("currentApplication").invoke(null) as? android.app.Application
            val launch = app?.packageManager?.getLaunchIntentForPackage(app.packageName)
            if (app != null && launch != null) {
                launch.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK)
                app.startActivity(launch)
            }
        }.onFailure { log.warn("relaunch intent failed: ${it.javaClass.simpleName}") }
        log.close()
        runCatching { android.os.Process.killProcess(android.os.Process.myPid()) }
            .onFailure { log.warn("self restart failed: ${it.javaClass.simpleName}") }
        runCatching { kotlin.system.exitProcess(0) }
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

    private fun initSupportProcess(param: PackageReadyParam) {
        val dataDir = param.applicationInfo.dataDir
        log.statusFile = runCatching {
            File(dataDir, "cache/kugouhook-support.log")
        }.getOrNull()
        val flags = Flags(dataDir)
        log.debugToFile = flags.enabled(Flags.LOG_DEBUG)
        log.info("=== KugouHook :support start (pid=${android.os.Process.myPid()}) ===")
        log.info("module: ${ModuleMeta.describe(this)}")
        log.info("flags: ${flags.describe()}")
        val resolver = ClassResolver(param.classLoader, log)
        val hm = HookManager(
            module = this,
            log = log,
            auditHits = false,
            disabledIds = flags.list(Flags.HOOKS_OFF)
        )
        hookManager = hm
        if (!dataDir.isNullOrBlank()) {
            SeamlessSupportController(
                module = this,
                hostDataDir = dataDir,
                resolver = resolver,
                hooks = hm,
                log = log
            ).install()
        }
        log.info(":support install summary: ${hm.summary()}")
    }

    private fun readVersionCode(param: PackageReadyParam): Long =
        ApkVersion.readVersionCode(param.applicationInfo.sourceDir) ?: -1L
}
