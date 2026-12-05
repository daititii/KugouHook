package dev.kugou.kugouhook.runtime

import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedInterface.Chain
import io.github.libxposed.api.XposedInterface.HookHandle
import io.github.libxposed.api.XposedInterface.Hooker
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Executable
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap

/**
 * 统一的 hook 安装入口：线程安全、站点所有权防重复、失活保护、热重载资源清理与命中审计。
 *
 * 借鉴 `ForbidAd4TieBa` 的 `RuntimeHooks`/`OwnedHookSet` 所有权设计：
 * - 每个 `(id, member)` 站点只允许存在一个活跃句柄，避免重复安装；
 * - 每个回调闭包捕获独立的 [Activation] 标记，`unhookAll()` 先置 `active = false` 再调框架 `unhook()`，
 *   即使框架退钩失败也不会继续触发旧逻辑；
 * - 支持通过 [onTeardown] 注册后台线程或缓存等需要随热重载释放的资源。
 */
class HookManager(
    private val module: XposedModule,
    private val log: ModuleLog,
    private val auditHits: Boolean = false,
    /**
     * 运行期 hook 黑名单（`hooks.off=a,b`）：命中则不安装，计入 [suppressed]。
     *
     * 存在的意义是**在真机上逐条二分**：出问题时不必改代码重打包，
     * 只要往 flags 里加一个 id 就能验证"这条 hook 是不是元凶"。
     * 正常使用时该集合为空，行为与没有这个机制时完全一致。
     */
    private val disabledIds: Set<String> = emptySet(),

    /**
     * 本轮是否处于「符号缓存未就绪」状态（首启）。
     *
     * 为 true 时，解析不到的依赖符号 hook 记进 [deferred] 而不是 [skipped]：
     * 首启必然全体解析失败，把它们算成 lost 会让 `install summary` 失去诊断价值，
     * 也会让真机上"宿主是否破了"的判断变成噪声。
     */
    private val symbolsPending: Boolean = false,

    /**
     * 这个宿主版本上**预期能装上 hook** 的 feature id（见 [HostBaseline]）。
     *
     * 只影响**日志严重级别**，不影响任何安装行为：某个 feature 不在集合里时，
     * 它解析不到目标就打成 INFO（"这个版本没这功能"），而不是 WARN（"宿主升级破了一半"）。
     * 为 null 表示毫无先验，此时一律按 WARN 报，宁可吵也不要静音真回归。
     */
    private val expectedFeatures: Set<String>? = null
) {

    private data class HookSite(val id: String, val member: Executable)
    private class Activation {
        @Volatile
        var active = true
    }

    private class Registration(
        val site: HookSite,
        val activation: Activation,
        val handle: HookHandle
    )

    private val lock = Any()
    private val registrations = LinkedHashMap<HookSite, Registration>()
    private val installedIds = mutableListOf<String>()

    /** 目标解析不到而跳过的 id —— 宿主升级后是否"破了"就看这个列表。 */
    private val skipped = mutableListOf<String>()

    /** 被 `hooks.off` 主动关掉的 id，和 [skipped] 分开记账，避免掩盖真正的退化。 */
    private val suppressed = mutableListOf<String>()

    /** 首启无符号缓存而暂缓安装的 id（扫描已排进后台，扫完重启即生效，见 [symbolsPending]）。 */
    private val deferred = mutableListOf<String>()

    /** 基线判定当前宿主本无此功能的 id，与真正的 [skipped] 分开记账，避免混淆 `lost`。 */
    private val absent = mutableListOf<String>()

    private val teardowns = mutableListOf<Pair<String, () -> Unit>>()
    private val hitCounts = ConcurrentHashMap<String, Int>()

    /** 当前正在安装的 feature id，只影响日志归类。 */
    @Volatile
    private var currentFeature: String? = null

    /**
     * 标记"接下来这些 hook 属于哪个 feature"。
     *
     * 由 [FeatureRegistry] 在调用 [Feature.install] 前后成对使用；
     * 用来把"解析不到目标"归到一个功能上，从而少打一条 WARN 或者多打一条回归告警。
     */
    fun beginFeature(id: String) {
        currentFeature = id
    }

    fun endFeature() {
        currentFeature = null
    }

    fun installedCount(): Int = synchronized(lock) { installedIds.size }

    fun hasSuppressed(): Boolean = synchronized(lock) { suppressed.isNotEmpty() }

    /** 注册一个在热重载/卸载时执行的资源清理回调（如停止守护线程）。 */
    fun onTeardown(name: String, action: () -> Unit) {
        synchronized(lock) {
            teardowns += name to action
        }
    }

    /**
     * 安装结果一行摘要。宿主升级后靠它定位退化点，不必重跑静态审计。
     */
    fun summary(): String = synchronized(lock) {
        buildString {
            append("hooks installed=${installedIds.size} skipped=${skipped.size}")
            if (skipped.isNotEmpty()) append(" lost=[${skipped.joinToString(", ")}]")
            if (absent.isNotEmpty()) append(" absent=${absent.size}")
            if (suppressed.isNotEmpty()) append(" off=[${suppressed.joinToString(", ")}]")
            if (deferred.isNotEmpty()) append(" deferred=${deferred.size} (symbol scan pending)")
        }
    }

    fun reportLoss(id: String, reason: String): HookHandle? = noteSkip(id, reason)

    /**
     * `hooks.off` 命中判定。命中时记账并返回 true，调用方直接不安装。
     *
     * 记账与真正的 `skipped` 分开：`hooks.off` 是**我主动关的**，不是宿主升级导致的退化，
     * 混在一起会让 `install summary` 失去"宿主是否破了"的诊断价值。
     */
    private fun isDisabled(id: String): Boolean {
        if (DISABLE_ALL in disabledIds) {
            synchronized(lock) { if ("*" !in suppressed) suppressed += "*" }
            return true
        }
        if (id !in disabledIds) return false
        synchronized(lock) {
            if (id !in suppressed) suppressed += id
        }
        log.warn("hook disabled by flags: $id")
        return true
    }

    private fun noteSkip(id: String, reason: String): HookHandle? {
        if (symbolsPending) {
            // 首启没有符号缓存时，依赖符号的规则整批都解析不到。
            // 这不是宿主升级导致的退化，单独记账，别让它淹没真正的 lost。
            synchronized(lock) {
                if (id !in deferred) deferred += id
            }
            log.info("defer hook $id: symbol scan pending")
            return null
        }
        // 基线说"这个宿主版本本来就没有这个功能"时降级成 INFO：
        // 那不是退化，只是宿主没这个入口，没必要让用户以为模块坏了。
        val feature = currentFeature
        if (feature != null && expectedFeatures != null && feature !in expectedFeatures) {
            synchronized(lock) {
                absent += id
            }
            log.info("skip hook $id: $reason (feature $feature absent on this host)")
        } else {
            synchronized(lock) {
                skipped += id
            }
            log.warn("skip hook $id: $reason")
        }
        return null
    }

    /**
     * 通用安装。目标为 null 时记 WARN 并返回 null，不影响调用方后续安装。
     *
     * @param requireVoid 目标必须是 void。no-op 型 hook 靠"不 proceed"实现拦截、
     *   函数体返回 null；若目标非 void，这个 null 会被框架当成返回值塞回宿主，
     *   表现为 NPE / ClassCastException。
     */
    fun install(
        id: String,
        method: Executable?,
        deoptimize: Boolean = false,
        requireVoid: Boolean = false,
        body: (Chain) -> Any?
    ): HookHandle? {
        if (isDisabled(id)) return null
        if (method == null) return noteSkip(id, "method not found")
        if (requireVoid && method is Method && method.returnType != java.lang.Void.TYPE) {
            return reportLoss(id, "not a void method: ${method.returnType.name}")
        }
        return installInternal(id, method, deoptimize, body)
    }

    /**
     * 过滤型 hook：默认走原方法，只有 [shouldBlock] 命中才短路返回 false。
     * 适用于 `add()` / `isAd()` 这类布尔闸门。
     */
    fun installBooleanFilter(
        id: String,
        method: Method?,
        deoptimize: Boolean = false,
        shouldBlock: (args: List<Any?>) -> Boolean
    ): HookHandle? {
        if (isDisabled(id)) return null
        if (method == null) return noteSkip(id, "method not found")
        if (method.returnType != java.lang.Boolean.TYPE) {
            return noteSkip(id, "not a boolean primitive method")
        }
        return installInternal(id, method, deoptimize) { chain ->
            if (shouldBlock(chain.args)) false else chain.proceed()
        }
    }

    private fun auditHit(id: String) {
        if (!auditHits) return
        val n = hitCounts.merge(id, 1, Int::plus) ?: 1
        if (n <= AUDIT_MAX_LOGS || n % AUDIT_EVERY == 0) {
            log.info("hook hit[$n]: $id")
        }
    }

    private fun installInternal(
        id: String,
        method: Executable,
        deoptimize: Boolean,
        body: (Chain) -> Any?
    ): HookHandle? {
        val site = HookSite(id, method)
        synchronized(lock) {
            registrations[site]?.takeIf { it.activation.active }?.let { return it.handle }
        }

        return try {
            if (deoptimize && method is Method) {
                runCatching { module.deoptimize(method) }
                    .onFailure { log.warn("deoptimize failed for $id: ${it.javaClass.simpleName}") }
            }
            val activation = Activation()
            val handle = module.hook(method)
                .setId(id)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept(Hooker { chain ->
                    if (!activation.active) return@Hooker chain.proceed()
                    auditHit(id)
                    body(chain)
                })

            var duplicate = false
            val winner = synchronized(lock) {
                val existing = registrations[site]
                if (existing != null && existing.activation.active) {
                    duplicate = true
                    existing.handle
                } else {
                    registrations[site] = Registration(site, activation, handle)
                    installedIds += id
                    handle
                }
            }
            if (duplicate) {
                activation.active = false
                runCatching { handle.unhook() }
                return winner
            }
            log.info("hook installed: $id -> ${method.declaringClass.name}#${method.name}")
            winner
        } catch (t: Throwable) {
            synchronized(lock) {
                skipped += id
            }
            log.error("hook install failed: $id (${method.declaringClass.name}#${method.name})", t)
            null
        }
    }

    /** 热重载时由 `onHotReloading()` 调用，先执行资源清理，再失活并退掉所有 hook。 */
    fun unhookAll() {
        val pendingTeardowns: List<Pair<String, () -> Unit>>
        val pendingRegs: List<Map.Entry<HookSite, Registration>>
        synchronized(lock) {
            pendingTeardowns = teardowns.toList().asReversed()
            teardowns.clear()
            pendingRegs = registrations.entries.toList().asReversed()
        }

        for ((name, action) in pendingTeardowns) {
            runCatching { action() }
                .onFailure { log.warn("teardown failed for $name: ${it.javaClass.simpleName}: ${it.message}") }
        }

        val releasedSites = ArrayList<HookSite>(pendingRegs.size)
        for ((site, reg) in pendingRegs) {
            reg.activation.active = false
            val ok = runCatching { reg.handle.unhook() }
                .onFailure {
                    log.warn("unhook failed for ${site.id}: ${it.javaClass.simpleName}: ${it.message}")
                }
                .isSuccess
            if (ok) {
                releasedSites += site
            }
        }

        synchronized(lock) {
            releasedSites.forEach { registrations.remove(it) }
            installedIds.clear()
            skipped.clear()
            absent.clear()
            suppressed.clear()
            deferred.clear()
        }
        currentFeature = null
        hitCounts.clear()
    }

    companion object {
        /** `hooks.off=*`：一次关掉全部 hook，等效于"模块没装"，用于做对照实验。 */
        private const val DISABLE_ALL = "*"

        private const val AUDIT_MAX_LOGS = 3
        private const val AUDIT_EVERY = 200
    }
}
