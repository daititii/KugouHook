package dev.kugou.kugouhook.features

import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import dev.kugou.kugouhook.runtime.Feature
import dev.kugou.kugouhook.runtime.FeatureContext
import dev.kugou.kugouhook.targets.KugouTargets
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 推荐页/首页的会员推广与广告入口清理（单轨跨版本语义定位）：
 * - 快捷入口 VIP 角标（`vip.ui.homeBadge`）
 * - 推荐页定时促销卡片预备（`vip.ui.homePromoCard`）
 * - 推荐页顶部运营推广槽位（`vip.ui.carrierOperation`）
 * - 顶栏第 2 个图标位的网赚 icon 广告（`vip.ui.homeMstcIcon`）
 */
class HomePromoFeature(
    private val guard: ViewVisibilityGuard
) : Feature {

    override val id = "home-promo"

    private val seenBadge = AtomicBoolean()
    private val seenPromo = AtomicBoolean()
    private val seenCarrierOperation = AtomicBoolean()
    private val seenCarrierOperationText = AtomicBoolean()
    private val seenHomeMstcIcon = AtomicBoolean()

    override fun install(ctx: FeatureContext) {
        installHomeMstcIcon(ctx)
        guard.ensureInstalled(ctx)
        installHomeBadge(ctx)
        installHomePromoCard(ctx)
        installHomeOperation(ctx)
    }

    /**
     * 推荐页 VIP 角标（`vip.ui.homeBadge`）。
     *
     * 绑定方法与角标 getter 均由 DexKit 语义定位（`NameplateContainer updateView` / `refreshContacts`）；
     * 该槽位是「铭牌槽」，会员态会显示真实铭牌，仅对拿到的专用 VIP 角标 View 动态登记并隐藏。
     */
    private fun installHomeBadge(ctx: FeatureContext) {
        val hookId = "vip.ui.homeBadge"
        val method = ctx.symbols.homeBadgeBindMethod?.resolve(ctx.resolver)
        val getter = ctx.symbols.homeBadgeGetterMethod?.resolve(ctx.resolver)
        if (method == null || getter == null) {
            ctx.hooks.reportLoss(hookId, "home badge bind/getter not resolved (${ctx.symbols.summary()})")
            return
        }
        ctx.hooks.install(hookId, method) { chain ->
            val result = chain.proceed()
            val badge = runCatching { getter.invoke(chain.thisObject) as? ImageView }.getOrNull()
            if (badge != null) {
                guard.registerBadgeId(badge.id)
                guard.hideBadge(badge, seenBadge, "home VIP badge", ctx.log)
            }
            result
        }
    }

    /**
     * 快捷入口下方运营推广槽位（`vip.ui.carrierOperation`）。
     *
     * 渲染方法由 `renderOperationAd` 定位，槽位 `LinearLayout` 字段由 DexKit 从其写入字段提取，
     * 不依赖版本变动的资源 ID 或混淆字段名。
     */
    private fun installHomeOperation(ctx: FeatureContext) {
        val hookId = "vip.ui.carrierOperation"
        val bindMethod = ctx.symbols.homeOperationRenderMethod?.resolve(ctx.resolver)
        val slotField = ctx.symbols.homeOperationSlotField?.resolve(ctx.resolver)
            ?.takeIf { ViewGroup::class.java.isAssignableFrom(it.type) }
        if (bindMethod == null || slotField == null) {
            ctx.hooks.reportLoss(hookId, "home operation render/slot not resolved (${ctx.symbols.summary()})")
            return
        }
        ctx.hooks.install(hookId, bindMethod, requireVoid = true) { chain ->
            val result = chain.proceed()
            val view = runCatching { slotField.get(chain.thisObject) as? ViewGroup }.getOrNull()
            handleOperationSlot(view, ctx)
            result
        }
    }

    /** 「广告 VIP 自动起播卡」预备（`vip.ui.homePromoCard`），由 `prepareShow cardview` 定位。 */
    private fun installHomePromoCard(ctx: FeatureContext) {
        val hookId = "vip.ui.homePromoCard"
        val method = ctx.symbols.homePromoCardPrepareMethod?.resolve(ctx.resolver)
        if (method == null) {
            ctx.hooks.reportLoss(hookId, "home VIP promo card prepare not resolved (${ctx.symbols.summary()})")
            return
        }
        ctx.hooks.install(hookId, method, requireVoid = true) {
            if (seenPromo.compareAndSet(false, true)) ctx.log.info("suppressed home VIP promo card preparation")
            null
        }
    }

    private fun handleOperationSlot(view: ViewGroup?, ctx: FeatureContext) {
        if (view == null) return
        val tag = view.tag
        val text = tag?.takeIf {
            it.javaClass.simpleName == KugouTargets.HomePromo.OPERATION_BEAN_SIMPLE_NAME
        }?.let {
            runCatching {
                it.javaClass.getMethod(KugouTargets.HomePromo.OPERATION_ICON_TEXT_GETTER)
                    .invoke(it) as? String
            }.getOrNull()
        }.orEmpty()
        if (isOperationPromo(view, text)) {
            guard.markOperationSlot(view)
            if (seenCarrierOperationText.compareAndSet(false, true)) {
                ctx.log.info("suppressed home operation promo text=[$text]")
            }
            guard.hideOnce(view, seenCarrierOperation, "home operation promo", ctx.log)
        } else {
            // ViewHolder 会被复用。槽位改下发正常内容时必须撤销守护，否则会一直挡住。
            guard.unmarkOperationSlot(view)
        }
    }

    /** 推荐页顶栏第 2 个图标位的「网赚 icon」广告（`home_mstc_icon`）。 */
    private fun installHomeMstcIcon(ctx: FeatureContext) {
        val hookId = "vip.ui.homeMstcIcon"
        val method = ctx.symbols.homeMstcRequestMethod?.resolve(ctx.resolver)
        if (method == null) {
            ctx.hooks.reportLoss(hookId, "HomeMstcIconHelper request(int) not resolved (${ctx.symbols.summary()})")
            return
        }
        ctx.hooks.install(hookId, method, requireVoid = true) { _ ->
            if (seenHomeMstcIcon.compareAndSet(false, true)) {
                ctx.log.info("suppressed home MSTC icon ad (HomeMstcIconHelper#${method.name} -> return)")
            }
            null
        }
    }

    private fun isOperationPromo(view: View, text: String): Boolean {
        if (text.isBlank()) return false
        return view.tag?.javaClass?.simpleName == KugouTargets.HomePromo.OPERATION_BEAN_SIMPLE_NAME
    }
}
