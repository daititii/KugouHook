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
    private val auditHits: Boolean = false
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

    /** 其中属于可预期缺失的（例如某个类只存在于特定页面/版本），不计入 lost。 */
    private val knownMissing = mutableListOf<String>()

    private val teardowns = mutableListOf<Pair<String, () -> Unit>>()
    private val hitCounts = ConcurrentHashMap<String, Int>()

    val installedHandles: List<HookHandle>
        get() = synchronized(lock) { registrations.values.map { it.handle } }

    fun installedIdList(): List<String> = synchronized(lock) { installedIds.toList() }

    fun hitCountOf(id: String): Int = hitCounts[id] ?: 0

    fun auditEnabled(): Boolean = auditHits

    /** 真正的丢失：跳过了，且不属于可预期缺失。 */
    val unexpectedSkips: List<String>
        get() = synchronized(lock) { skipped.filterNot { it in knownMissing } }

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
        val lost = skipped.filterNot { it in knownMissing }
        val expected = skipped.filter { it in knownMissing }
        buildString {
            append("hooks installed=${installedIds.size} skipped=${skipped.size}")
            if (lost.isNotEmpty()) append(" lost=[${lost.joinToString(", ")}]")
            if (expected.isNotEmpty()) append(" known-missing=[${expected.joinToString(", ")}]")
        }
    }

    fun reportLoss(id: String, reason: String): HookHandle? = noteSkip(id, reason)

    private fun noteSkip(id: String, reason: String, knownMissing: Boolean = false): HookHandle? {
        synchronized(lock) {
            skipped += id
            if (knownMissing) {
                this.knownMissing += id
            }
        }
        if (knownMissing) {
            log.info("hook $id n/a on this host: $reason")
        } else {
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
        if (method == null) return noteSkip(id, "method not found")
        if (method.returnType != java.lang.Boolean.TYPE) {
            return noteSkip(id, "not a boolean primitive method")
        }
        return installInternal(id, method, deoptimize) { chain ->
            if (shouldBlock(chain.args)) false else chain.proceed()
        }
    }

    /** 恒定返回 boolean 的替换。 */
    fun replaceBoolean(
        id: String,
        method: Method?,
        value: Boolean,
        deoptimize: Boolean = false,
        knownMissingOnMiss: Boolean = false
    ): HookHandle? {
        if (method == null) return noteSkip(id, "method not found", knownMissingOnMiss)
        if (method.returnType != java.lang.Boolean.TYPE) {
            return noteSkip(id, "not a boolean primitive method (${method.returnType.simpleName})")
        }
        return installInternal(id, method, deoptimize) { value }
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
            knownMissing.clear()
        }
        hitCounts.clear()
    }

    companion object {
        private const val AUDIT_MAX_LOGS = 3
        private const val AUDIT_EVERY = 200
    }
}
