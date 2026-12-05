package dev.kugou.kugouhook.features

import dev.kugou.kugouhook.runtime.Feature
import dev.kugou.kugouhook.runtime.FeatureContext
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 清除首页（推荐 tab）下拉刷新完成时弹出的「推荐内容免费听」提示条，并立即收起刷新头。
 *
 * 链路追踪（Frida + rust_ASC，`20.6.4` / `20.8.8` / `20.9.2` 三版结构一致）：
 * - 文案来自 `TingRecMainFragment#GU()`（20.6.4 `#XS()`），非 VIP / 未命中个性化路径时返回 `"推荐内容免费听"`。
 * - 下拉松手后：`KGUIPullToRefreshBase#onRefreshComplete()` 回调 `TingRecMainFragment` 的静态私有
 *   `onDelayCompleting`（`JR` / `VU` / `QV`），调用 `KG11RefreshingLoadingView#showMessageTip(String, boolean, long)`
 *   （或 `TingRecPullToLoadView#c(String, boolean)`）弹出提示条并返回 `1000L` 停留时长。
 * - 切到推荐页时的自动提示路径：`TingRecPullToRefreshRecyclerView#R(String)`（20.6.4 `#f(String)`）以 `onlyTips` 弹出。
 *
 * 精准按文案 `"推荐内容免费听"` 拦截展示并把同线程 `onDelayCompleting` 返回值改为 `0L`，
 * 让刷新头立刻回弹，同时保留 `"网络不佳，首页更新失败"` 等真实状态提示。
 */
class HomeRefreshTipFeature : Feature {

    override val id = "home-refresh-tip"

    private val seenTip = AtomicBoolean()
    private val suppressedOnThread = ThreadLocal.withInitial { false }

    override fun install(ctx: FeatureContext) {
        val ptrViewClass = ctx.resolver.findClass(PTR_VIEW_CLASS)
        val loadingViewClass = ctx.resolver.findClass(LOADING_VIEW_CLASS)
        val pullToLoadClass = ctx.resolver.findClass(PULL_TO_LOAD_CLASS)
        val recFragmentClass = ctx.resolver.findClass(TING_REC_MAIN_FRAGMENT)

        installOnlyTipsSuppress(ctx, ptrViewClass)
        installPullToLoadTipSuppress(ctx, pullToLoadClass)
        installMessageTipSuppress(ctx, loadingViewClass)
        installDelayCompletingZero(ctx, recFragmentClass, ptrViewClass)
    }

    private fun installOnlyTipsSuppress(ctx: FeatureContext, ptrViewClass: Class<*>?) {
        val hookId = "ad.home.refreshTip.onlyTips"
        if (ptrViewClass == null) {
            ctx.hooks.reportLoss(hookId, "$PTR_VIEW_CLASS not found")
            return
        }
        val method = ctx.resolver.findUniqueMethod(ptrViewClass) { m ->
            !Modifier.isStatic(m.modifiers) &&
                m.returnType == Void.TYPE &&
                m.parameterCount == 1 &&
                m.parameterTypes[0] == String::class.java
        }
        if (method == null) {
            ctx.hooks.reportLoss(hookId, "$PTR_VIEW_CLASS showOnlyTips(String) not matched")
            return
        }
        ctx.hooks.install(hookId, method, requireVoid = true) { chain ->
            val msg = chain.args.getOrNull(0) as? String
            if (msg == FREE_LISTEN_TIP) {
                logOnce(ctx, "${ptrViewClass.simpleName}#${method.name}")
                return@install null
            }
            chain.proceed()
        }
    }

    private fun installPullToLoadTipSuppress(ctx: FeatureContext, pullToLoadClass: Class<*>?) {
        val hookId = "ad.home.refreshTip.loadView"
        // 20.6.4 的 TingRecPullToLoadView 尚未拆分出 c(String, boolean)，仅在存在该方法时挂钩
        val target = pullToLoadClass ?: return
        val method = ctx.resolver.findUniqueMethod(target) { m ->
            !Modifier.isStatic(m.modifiers) &&
                m.returnType == Void.TYPE &&
                m.parameterCount == 2 &&
                m.parameterTypes[0] == String::class.java &&
                m.parameterTypes[1] == Boolean::class.javaPrimitiveType
        }
        if (method == null) {
            ctx.log.info("skip optional hook $hookId: $PULL_TO_LOAD_CLASS#c(String,boolean) absent on this host")
            return
        }
        ctx.hooks.install(hookId, method, requireVoid = true) { chain ->
            val msg = chain.args.getOrNull(0) as? String
            if (msg == FREE_LISTEN_TIP) {
                suppressedOnThread.set(true)
                logOnce(ctx, "${target.simpleName}#${method.name}")
                return@install null
            }
            chain.proceed()
        }
    }

    private fun installMessageTipSuppress(ctx: FeatureContext, loadingViewClass: Class<*>?) {
        val hookId = "ad.home.refreshTip.messageTip"
        if (loadingViewClass == null) {
            ctx.hooks.reportLoss(hookId, "$LOADING_VIEW_CLASS not found")
            return
        }
        val method = ctx.resolver.findMethodExactTypes(
            LOADING_VIEW_CLASS,
            "showMessageTip",
            listOf("java.lang.String", "boolean", "long")
        )
        if (method == null) {
            ctx.hooks.reportLoss(hookId, "$LOADING_VIEW_CLASS#showMessageTip(String,boolean,long) not found")
            return
        }
        ctx.hooks.install(hookId, method, requireVoid = true) { chain ->
            val msg = chain.args.getOrNull(0) as? String
            if (msg == FREE_LISTEN_TIP) {
                suppressedOnThread.set(true)
                logOnce(ctx, "${loadingViewClass.simpleName}#showMessageTip")
                return@install null
            }
            chain.proceed()
        }
    }

    private fun installDelayCompletingZero(
        ctx: FeatureContext,
        recFragmentClass: Class<*>?,
        ptrViewClass: Class<*>?
    ) {
        val hookId = "ad.home.refreshTip.delayComplete"
        if (recFragmentClass == null || ptrViewClass == null) {
            ctx.hooks.reportLoss(hookId, "TingRecMainFragment or TingRecPullToRefreshRecyclerView not found")
            return
        }
        val method = ctx.resolver.findUniqueMethod(recFragmentClass) { m ->
            Modifier.isStatic(m.modifiers) &&
                !Modifier.isPublic(m.modifiers) &&
                m.returnType == Long::class.javaPrimitiveType &&
                m.parameterCount == 2 &&
                m.parameterTypes[0] == ptrViewClass &&
                m.parameterTypes[1] == recFragmentClass
        }
        if (method == null) {
            ctx.hooks.reportLoss(hookId, "$TING_REC_MAIN_FRAGMENT private delayCompleting not matched")
            return
        }
        ctx.hooks.install(hookId, method) { chain ->
            suppressedOnThread.set(false)
            try {
                val delay = chain.proceed()
                if (suppressedOnThread.get() == true) 0L else delay
            } finally {
                suppressedOnThread.set(false)
            }
        }
    }

    private fun logOnce(ctx: FeatureContext, where: String) {
        if (seenTip.compareAndSet(false, true)) {
            ctx.log.info("suppressed home pull-to-refresh promo tip ($where -> '$FREE_LISTEN_TIP')")
        }
    }

    private companion object {
        const val TING_REC_MAIN_FRAGMENT = "com.kugou.android.app.newtingtab.TingRecMainFragment"
        const val PTR_VIEW_CLASS = "com.kugou.android.app.newtingtab.widget.TingRecPullToRefreshRecyclerView"
        const val PULL_TO_LOAD_CLASS = "com.kugou.android.app.newtingtab.widget.TingRecPullToLoadView"
        const val LOADING_VIEW_CLASS = "com.kugou.ktv.android.common.widget.KG11RefreshingLoadingView"
        const val FREE_LISTEN_TIP = "推荐内容免费听"
    }
}
