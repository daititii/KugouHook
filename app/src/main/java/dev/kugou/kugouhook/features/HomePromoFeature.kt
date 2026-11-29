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
 * 推荐页/首页的会员推广与广告入口清理（仅对已审计版本生效）：
 * - 快捷入口 VIP 角标（`vip.ui.homeBadge`）
 * - 推荐页定时促销卡片预备（`vip.ui.homePromoCard`）
 * - 推荐页运营商积分兑换气泡（`vip.ui.carrierBubble`）
 * - 推荐页顶部运营推广槽位（`vip.ui.carrierOperation`）
 * - 顶栏第 2 个图标位的网赚 icon 广告（`vip.ui.homeMstcIcon`）
 */
class HomePromoFeature(
    private val guard: ViewVisibilityGuard
) : Feature {

    override val id = "home-promo"
    override val requiresAuditedVersion = true

    private val seenBadge = AtomicBoolean()
    private val seenPromo = AtomicBoolean()
    private val seenCarrierBubble = AtomicBoolean()
    private val seenCarrierOperation = AtomicBoolean()
    private val seenCarrierOperationText = AtomicBoolean()
    private val seenHomeMstcIcon = AtomicBoolean()

    override fun install(ctx: FeatureContext) {
        guard.ensureInstalled(ctx)
        installHomeBadge(ctx)
        installHomePromoCard(ctx)
        installCarrierHooks(ctx)
        installHomeMstcIcon(ctx)
    }

    private fun installHomeBadge(ctx: FeatureContext) {
        val hookId = "vip.ui.homeBadge"
        val holder = ctx.resolver.findClass(KugouTargets.HomePromo.HOME_QUICK_HOLDER)
        val bean = ctx.resolver.findClass(KugouTargets.HomePromo.TING_REC_QUICK_BEAN)
        val method = if (holder != null && bean != null) {
            ctx.resolver.findExactVoid(holder, KugouTargets.HomePromo.HOME_BADGE_BIND_METHOD, bean)
        } else null
        val itemView = holder?.let { runCatching { it.getField("itemView") }.getOrNull() }
        if (itemView == null || !View::class.java.isAssignableFrom(itemView.type)) {
            ctx.hooks.reportLoss(hookId, "ViewHolder.itemView not found")
            return
        }

        ctx.hooks.install(hookId, method?.takeUnless { Modifier.isStatic(it.modifiers) }, requireVoid = true) { chain ->
            val result = chain.proceed()
            val root = itemView.get(chain.thisObject) as? View
            val badge = root?.findViewById<View>(KugouTargets.HomePromo.HOME_VIP_BADGE_ID) as? ImageView
            guard.hideBadge(badge, seenBadge, "home VIP badge", ctx.log)
            result
        }
    }

    private fun installHomePromoCard(ctx: FeatureContext) {
        val method = ctx.resolver.findClass(KugouTargets.HomePromo.HOME_PROMO_PREPARE_CLASS)?.let {
            ctx.resolver.findExactVoid(it, KugouTargets.HomePromo.HOME_PROMO_PREPARE_METHOD)
        }
        ctx.hooks.install("vip.ui.homePromoCard", method, requireVoid = true) {
            if (seenPromo.compareAndSet(false, true)) ctx.log.info("suppressed home VIP promo card preparation")
            null
        }
    }

    private fun installCarrierHooks(ctx: FeatureContext) {
        val holder = ctx.resolver.findClass(KugouTargets.HomePromo.HOME_QUICK_HOLDER)
        val data = holder?.let { ctx.resolver.findDeclaredField(it, KugouTargets.HomePromo.CARRIER_DATA_FIELD) }
        val copy = data?.type?.let { ctx.resolver.findDeclaredField(it, KugouTargets.HomePromo.CARRIER_REC_TEXT_FIELD) }
            ?.takeIf { it.type == String::class.java }
        val bubble = holder?.let { ctx.resolver.findExactVoid(it, KugouTargets.HomePromo.CARRIER_BUBBLE_METHOD) }
        if (data == null || copy == null) {
            ctx.hooks.reportLoss("vip.ui.carrierBubble", "quick-item text model not found")
        } else {
            ctx.hooks.install("vip.ui.carrierBubble", bubble, requireVoid = true) { chain ->
                if (isCarrierPromo(data.get(chain.thisObject)?.let { copy.get(it) as? String }.orEmpty())) {
                    if (seenCarrierBubble.compareAndSet(false, true)) {
                        ctx.log.info("suppressed carrier exchange bubble")
                    }
                    null
                } else {
                    chain.proceed()
                }
            }
        }

        val slot = holder?.let { ctx.resolver.findDeclaredField(it, KugouTargets.HomePromo.OPERATION_SLOT_FIELD) }
            ?.takeIf { ViewGroup::class.java.isAssignableFrom(it.type) }
        if (slot == null) {
            ctx.hooks.reportLoss("vip.ui.carrierOperation", "quick-item operation slot not found")
            return
        }
        val bindMethod = ctx.resolver.findExactVoid(holder, KugouTargets.HomePromo.OPERATION_BIND_METHOD)
        ctx.hooks.install("vip.ui.carrierOperation", bindMethod, requireVoid = true) { chain ->
            val result = chain.proceed()
            val view = slot.get(chain.thisObject) as? ViewGroup
            if (view?.id == KugouTargets.HomePromo.HOME_OPERATION_AD_ID) {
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
            result
        }
    }

    /**
     * 推荐页顶栏第 2 个图标位的「网赚 icon」广告（`home_mstc_icon`）。
     * `HomeMstcIconHelper#l(int)` 是唯一请求入口，早退后顶栏保持原生 T 恤入口。
     */
    private fun installHomeMstcIcon(ctx: FeatureContext) {
        val hookId = "vip.ui.homeMstcIcon"
        val helper = ctx.resolver.findClass(KugouTargets.HomePromo.HOME_MSTC_HELPER)
        val method = helper?.let {
            ctx.resolver.findExactVoid(it, KugouTargets.HomePromo.HOME_MSTC_REQUEST_METHOD, Integer.TYPE)
        }
        if (method == null) {
            ctx.hooks.reportLoss(hookId, "HomeMstcIconHelper#l not found")
            return
        }
        ctx.hooks.install(hookId, method, requireVoid = true) { _ ->
            if (seenHomeMstcIcon.compareAndSet(false, true)) {
                ctx.log.info("suppressed home MSTC icon ad (HomeMstcIconHelper#l -> return)")
            }
            null
        }
    }

    private fun isCarrierPromo(text: String): Boolean =
        ("运营商" in text || "移动积分" in text || "联通积分" in text || "电信积分" in text) &&
            "会员" in text && ("积分" in text || "领会员" in text)

    private fun isOperationPromo(view: View, text: String): Boolean {
        if (text.isBlank()) return false
        return view.tag?.javaClass?.simpleName == KugouTargets.HomePromo.OPERATION_BEAN_SIMPLE_NAME
    }
}
