package dev.kugou.kugouhook.features

import android.view.View
import dev.kugou.kugouhook.runtime.Feature
import dev.kugou.kugouhook.runtime.FeatureContext
import dev.kugou.kugouhook.runtime.HostProfile
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 「我的」页的免费听卡片：`免费听 / 剩余 N 分钟 / 分段进度 / 查看详情`。
 *
 * 通过 `AllDayBannerProgressView` 字段与 `"免费听"` 锚点由 DexKit 语义定位，
 * 在卡片初始化与展示绑定后将对应根 View 置 `GONE`，不依赖混淆类名 `tile.h` 与资源 ID。
 */
class MineFreeListenCardFeature : Feature {

    override val id = "mine-free-listen-card"

    private val cardRoots = Collections.synchronizedMap(WeakHashMap<Any, View>())

    @Volatile
    private var progressField: Field? = null

    private val logged = AtomicBoolean()

    override fun install(ctx: FeatureContext) {
        val hookId = "vip.ui.mineFreeListenCard"
        val bind = ctx.symbols.mineFreeListenBindMethod?.resolve(ctx.resolver)
        val init = ctx.symbols.mineFreeListenInitMethod?.resolve(ctx.resolver)
        if (bind == null) {
            if (ctx.profile == HostProfile.V20649) {
                ctx.log.info("mine all-day free-listen card not present on ${ctx.hostVersionCode}")
            } else {
                ctx.hooks.reportLoss(hookId, "mineFreeListenBindMethod not resolved (${ctx.symbols.summary()})")
            }
            return
        }

        if (init != null) {
            ctx.hooks.install("$hookId.init", init, requireVoid = true) { chain ->
                val result = chain.proceed()
                val owner = chain.thisObject
                val card = chain.args.getOrNull(0) as? View
                if (owner != null && card != null) {
                    cardRoots[owner] = card
                    hideCard(card, ctx, bind)
                }
                result
            }
        }

        ctx.hooks.install(hookId, bind, requireVoid = true) { chain ->
            val result = chain.proceed()
            val owner = chain.thisObject
            val card = owner?.let { cardRoots[it] ?: fallbackCardFromProgress(it, ctx) }
            if (card != null) {
                hideCard(card, ctx, bind)
            }
            result
        }
    }

    private fun hideCard(card: View, ctx: FeatureContext, bind: Method) {
        if (card.visibility == View.GONE) return
        card.visibility = View.GONE
        if (logged.compareAndSet(false, true)) {
            ctx.log.info(
                "hid mine free-listen card (${bind.declaringClass.name}#${bind.name} -> GONE)"
            )
        }
    }

    private fun fallbackCardFromProgress(owner: Any, ctx: FeatureContext): View? {
        val field = progressField ?: run {
            val progressCls = ctx.resolver.findClass(ALL_DAY_PROGRESS_VIEW) ?: return null
            ctx.resolver.findUniqueFieldByType(owner.javaClass, progressCls)?.also { progressField = it }
        } ?: return null
        val progress = runCatching { field.get(owner) as? View }.getOrNull() ?: return null
        return progress.parent as? View
    }

    private companion object {
        const val ALL_DAY_PROGRESS_VIEW = "com.kugou.android.app.mine.widget.AllDayBannerProgressView"
    }
}
