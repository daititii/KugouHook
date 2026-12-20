package dev.kugou.kugouhook.features

import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import dev.kugou.kugouhook.runtime.Feature
import dev.kugou.kugouhook.runtime.FeatureContext
import dev.kugou.kugouhook.targets.KugouTargets
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 「我的」页及听书页的会员推广与金币入口清理（单轨跨版本语义定位）：
 * - 「我的」页 VIP 角标与中心卡片（`vip.ui.mineBadge` / `NavigationVipCenterLayout` / `GoldCenterLayout`）
 * - 听书页 VIP 角标（`vip.ui.audiobookBadge`，按 `AutoFitTagSubLBookRelLayout` + 日志串定位）
 * - 下拉刷新头金币引导动画与静图（`vip.ui.mineRefreshArtwork.*`）
 * - 「我的」页顶栏装扮运营图（`vip.ui.dressBanner`）
 */
class MinePromoFeature(
    private val guard: ViewVisibilityGuard
) : Feature {

    override val id = "mine-promo"

    private val seenMineBadge = AtomicBoolean()
    private val seenBookBadge = AtomicBoolean()
    private val seenMineVipCard = AtomicBoolean()
    private val seenMineBenefitCardContainer = AtomicBoolean()
    private val seenMineCoinCard = AtomicBoolean()
    private val seenCoinPull = AtomicBoolean()
    private val seenDressBanner = AtomicBoolean()

    override fun install(ctx: FeatureContext) {
        installMineCoinPull(ctx)
        installDressBanner(ctx)
        guard.ensureInstalled(ctx)
        installMineHeader(ctx)
        installAudiobookBadge(ctx)
    }

    /**
     * 「我的」页头部：VIP 角标 + 会员中心卡 + 金币中心卡。
     *
     * 绑定入口与 VIP 角标字段由 DexKit 语义定位，会员/金币中心卡按未混淆自定义视图类名查找，
     * 并在命中后动态向 [ViewVisibilityGuard] 登记整型 `view.id`，不写死 `0x7f0a...` ID 或混淆名。
     */
    private fun installMineHeader(ctx: FeatureContext) {
        val hookId = "vip.ui.mineBadge"
        val method = ctx.symbols.mineHeaderBindMethod?.resolve(ctx.resolver)
        val badgeField = ctx.symbols.mineBadgeField?.resolve(ctx.resolver)
        if (method == null) {
            ctx.hooks.reportLoss(hookId, "mine header badge bind not resolved (${ctx.symbols.summary()})")
            return
        }
        val containerField = method.declaringClass.declaredFields.filter { f ->
            !Modifier.isStatic(f.modifiers) && f.type == View::class.java
        }.singleOrNull()?.apply { isAccessible = true }

        ctx.hooks.install(hookId, method, requireVoid = true) { chain ->
            val root = chain.args.getOrNull(0) as? View
            val result = chain.proceed()
            val self = chain.thisObject
            if (self != null) {
                val badge = badgeField?.let { runCatching { it.get(self) as? ImageView }.getOrNull() }
                if (badge != null) {
                    guard.registerBadgeId(badge.id)
                    guard.hideBadge(badge, seenMineBadge, "mine VIP badge", ctx.log)
                }
                val container = containerField?.let { runCatching { it.get(self) as? ViewGroup }.getOrNull() }
                if (container != null && container.childCount == 1) {
                    guard.registerBadgeId(container.id)
                    guard.hideBadge(container, seenMineBadge, "mine VIP badge container", ctx.log)
                }
            }
            if (root != null) {
                hideViewsByClassName(root, MINE_VIP_CARD_CLASS) { card ->
                    guard.registerBadgeId(card.id)
                    guard.hideBadge(card, seenMineVipCard, "mine VIP center card", ctx.log)
                }
                hideViewsByClassName(root, MINE_BENEFIT_VIP_CARD_CLASS) { card ->
                    guard.registerBadgeId(card.id)
                    guard.hideBadge(card, seenMineVipCard, "mine VIP center card", ctx.log)
                    // 22.0.0 将金币中心、分割线、会员中心与免费听/时光礼统一包进独立的 MineCardBackgroundLayout，
                    // 只隐藏子卡会留下空圆角白卡和分割线；顺着父链向上最多 3 层收起该卡片容器（不影响顶部资料卡）。
                    val container = findAncestorByClassName(card, MINE_CARD_BACKGROUND_CLASS, maxDepth = 3)
                    if (container != null) {
                        guard.registerBadgeId(container.id)
                        guard.hideBadge(container, seenMineBenefitCardContainer, "mine benefit card container", ctx.log)
                    }
                }
                hideViewsByClassName(root, MINE_GOLD_CARD_CLASS_V2) { card ->
                    guard.registerBadgeId(card.id)
                    guard.hideBadge(card, seenMineCoinCard, "mine coin center card", ctx.log)
                }
                hideViewsByClassName(root, MINE_BENEFIT_GOLD_CARD_CLASS) { card ->
                    guard.registerBadgeId(card.id)
                    guard.hideBadge(card, seenMineCoinCard, "mine coin center card", ctx.log)
                }
            }
            result
        }
    }

    /** 听书页角标（由 `"onVipStateDone-same return:"` 定位绑定入口，按 `AutoFitTagSubLBookRelLayout` 取容器）。 */
    private fun installAudiobookBadge(ctx: FeatureContext) {
        val hookId = "vip.ui.audiobookBadge"
        val method = ctx.symbols.audiobookBindMethod?.resolve(ctx.resolver)
        val layoutCls = ctx.resolver.findClass(AUDIOBOOK_VIP_CONTAINER_CLASS)
        val slot = if (method != null && layoutCls != null) {
            ctx.resolver.findUniqueFieldByType(method.declaringClass, layoutCls)
        } else null
        if (method == null || slot == null) {
            ctx.hooks.reportLoss(hookId, "audiobook badge bind/slot not resolved (${ctx.symbols.summary()})")
            return
        }
        ctx.hooks.install(hookId, method, requireVoid = true) { chain ->
            val result = chain.proceed()
            val container = runCatching { slot.get(chain.thisObject) as? ViewGroup }.getOrNull()
            if (container != null) {
                guard.registerBadgeId(container.id)
                guard.hideBadge(container, seenBookBadge, "audiobook VIP badge", ctx.log)
            }
            result
        }
    }

    /** 「我的」页顶栏装扮图标的运营素材（`vip.ui.dressBanner`）。 */
    private fun installDressBanner(ctx: FeatureContext) {
        val hookId = "vip.ui.dressBanner"
        val getter = ctx.symbols.dressOpImageGetter?.resolve(ctx.resolver)
        if (getter == null) {
            ctx.hooks.reportLoss(hookId, "dress op_image_url getter not resolved (${ctx.symbols.summary()})")
            return
        }
        ctx.hooks.install(hookId, getter) {
            if (seenDressBanner.compareAndSet(false, true)) {
                ctx.log.info("suppressed mine dress banner artwork (${getter.declaringClass.simpleName}#${getter.name} -> empty)")
            }
            ""
        }
    }

    private fun installMineCoinPull(ctx: FeatureContext) {
        val hookId = "vip.ui.mineRefreshArtwork"
        val header = ctx.resolver.findClass(KugouTargets.MinePromo.PAG_REFRESH_HEADER)
        if (header == null) {
            ctx.hooks.reportLoss(hookId, "PAGRefreshHeaderView not found")
            return
        }
        var installed = 0
        for (name in KugouTargets.MinePromo.MINE_REFRESH_ARTWORK_GETTERS) {
            val getter = header.declaredMethods.firstOrNull {
                it.name == name && it.parameterCount == 0 && it.returnType == String::class.java
            }
            if (getter == null) continue
            getter.isAccessible = true
            ctx.hooks.install("$hookId.$name", getter) {
                if (seenCoinPull.compareAndSet(false, true)) {
                    ctx.log.info("disabled mine pull-down coin artwork ($name -> empty)")
                }
                ""
            }
            installed++
        }
        if (installed == 0) ctx.hooks.reportLoss(hookId, "no artwork getter found")
    }

    private fun hideViewsByClassName(root: View, className: String, onMatch: (View) -> Unit) {
        val queue = ArrayDeque<View>()
        queue.addLast(root)
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            if (current.javaClass.name == className) {
                onMatch(current)
            }
            if (current is ViewGroup) {
                for (i in 0 until current.childCount) {
                    queue.addLast(current.getChildAt(i))
                }
            }
        }
    }

    private fun findAncestorByClassName(view: View, className: String, maxDepth: Int): View? {
        var current = view.parent as? View
        var depth = 0
        while (current != null && depth < maxDepth) {
            if (current.javaClass.name == className) return current
            current = current.parent as? View
            depth++
        }
        return null
    }

    private companion object {
        const val AUDIOBOOK_VIP_CONTAINER_CLASS =
            "com.kugou.android.app.mine.audiobook.vipicon.viewholder.AutoFitTagSubLBookRelLayout"
        const val MINE_VIP_CARD_CLASS = "com.kugou.android.app.vipnavigation.NavigationVipCenterLayout"
        const val MINE_BENEFIT_VIP_CARD_CLASS = "com.kugou.android.app.mine.widget.MineBenefitVipCenterLayout"
        const val MINE_CARD_BACKGROUND_CLASS = "com.kugou.android.app.mine.widget.MineCardBackgroundLayout"
        const val MINE_GOLD_CARD_CLASS_V2 = "com.kugou.android.app.tabting.x.mine.UserInfoGoldCenterLayoutV2"
        const val MINE_BENEFIT_GOLD_CARD_CLASS = "com.kugou.android.app.mine.widget.MineBenefitGoldCenterLayout"
    }
}
