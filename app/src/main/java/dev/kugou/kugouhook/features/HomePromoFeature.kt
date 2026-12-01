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
 * 推荐页/首页的会员推广与广告入口清理：
 * - 快捷入口 VIP 角标（`vip.ui.homeBadge`，跨版本）
 * - 推荐页定时促销卡片预备（`vip.ui.homePromoCard`，跨版本）
 * - 推荐页顶部运营推广槽位（`vip.ui.carrierOperation`，跨版本）
 * - 顶栏第 2 个图标位的网赚 icon 广告（`vip.ui.homeMstcIcon`，跨版本）
 * - 推荐页运营商积分兑换气泡（`vip.ui.carrierBubble`，仅已审计版本）
 */
class HomePromoFeature(
    private val guard: ViewVisibilityGuard
) : Feature {

    override val id = "home-promo"

    private val seenBadge = AtomicBoolean()
    private val seenPromo = AtomicBoolean()
    private val seenCarrierBubble = AtomicBoolean()
    private val seenCarrierOperation = AtomicBoolean()
    private val seenCarrierOperationText = AtomicBoolean()
    private val seenHomeMstcIcon = AtomicBoolean()

    override fun install(ctx: FeatureContext) {
        installHomeMstcIcon(ctx)
        guard.ensureInstalled(ctx)
        if (ctx.isAuditedVersion) {
            installHomeBadge(ctx)
            installHomePromoCard(ctx)
            installCarrierHooks(ctx)
        } else {
            installHomeBadgeCrossVersion(ctx)
            installHomePromoCardCrossVersion(ctx)
            installHomeOperationCrossVersion(ctx)
        }
    }

    /**
     * 非审计版本的推荐页 VIP 角标（`vip.ui.homeBadge`）。
     *
     * 绑定方法由 DexKit 按字符串 `NameplateContainer updateView` 定位
     * （20.6.4 `S6` / 20.8.8 `B8`，签名都是 `void(TingRecQuickBean)`），
     * 角标控件按版本 id 取；该槽位是「铭牌槽」，会员态会显示真实铭牌，
     * 所以只按 id 命中才藏，不做「第一个 PlateImageView 就藏」。
     */
    private fun installHomeBadgeCrossVersion(ctx: FeatureContext) {
        val hookId = "vip.ui.homeBadge"
        val holder = ctx.resolver.findClass(KugouTargets.HomePromo.HOME_QUICK_HOLDER)
        val itemView = holder?.let { runCatching { it.getField("itemView") }.getOrNull() }
        val method = ctx.symbols.homeBadgeBindMethod?.resolve(ctx.resolver)
        if (itemView == null || !View::class.java.isAssignableFrom(itemView.type) || method == null) {
            ctx.hooks.reportLoss(hookId, "home badge bind not resolved")
            return
        }
        val badgeId = KugouTargets.V20889.HOME_VIP_BADGE_ID
        guard.registerBadgeId(badgeId)
        ctx.hooks.install(hookId, method) { chain ->
            val result = chain.proceed()
            val root = itemView.get(chain.thisObject) as? View
            guard.hideBadge(
                root?.findViewById<View>(badgeId) as? ImageView,
                seenBadge,
                "home VIP badge",
                ctx.log
            )
            result
        }
    }

    /**
     * 非审计版本的快捷入口下方运营推广槽位（`vip.ui.carrierOperation`）。
     *
     * 方法由字符串 `renderOperationAd` 定位（20.6.4 `#y7` / 20.8.8 `#b9`），
     * 内部将 `ViewStub` 展开并填充 `HomeUserInfoAdBean` 到 `V20889.HOME_OPERATION_AD_ID`。
     */
    private fun installHomeOperationCrossVersion(ctx: FeatureContext) {
        val hookId = "vip.ui.carrierOperation"
        val holder = ctx.resolver.findClass(KugouTargets.HomePromo.HOME_QUICK_HOLDER)
        val itemView = holder?.let { runCatching { it.getField("itemView") }.getOrNull() }
        val bindMethod = ctx.symbols.homeOperationRenderMethod?.resolve(ctx.resolver)
        if (itemView == null || !View::class.java.isAssignableFrom(itemView.type) || bindMethod == null) {
            ctx.hooks.reportLoss(hookId, "home operation render method not resolved")
            return
        }
        val expectedId = KugouTargets.V20889.HOME_OPERATION_AD_ID
        ctx.hooks.install(hookId, bindMethod, requireVoid = true) { chain ->
            val result = chain.proceed()
            val root = itemView.get(chain.thisObject) as? View
            val view = root?.findViewById<ViewGroup>(expectedId)
            handleOperationSlot(view, expectedId, ctx)
            result
        }
    }

    /**
     * 非审计版本的「广告 VIP 自动起播卡」预备（`vip.ui.homePromoCard`）。
     * 方法由字符串 `prepareShow cardview` 定位（20.6.4 `pc5.j#J` / 20.8.8 `ei5.j#J`）。
     */
    private fun installHomePromoCardCrossVersion(ctx: FeatureContext) {
        val hookId = "vip.ui.homePromoCard"
        val method = ctx.symbols.homePromoCardPrepareMethod?.resolve(ctx.resolver)
        if (method == null) {
            ctx.hooks.reportLoss(hookId, "home VIP promo card prepare not resolved")
            return
        }
        ctx.hooks.install(hookId, method, requireVoid = true) {
            if (seenPromo.compareAndSet(false, true)) ctx.log.info("suppressed home VIP promo card preparation")
            null
        }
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
            handleOperationSlot(view, KugouTargets.HomePromo.HOME_OPERATION_AD_ID, ctx)
            result
        }
    }

    private fun handleOperationSlot(view: ViewGroup?, expectedId: Int, ctx: FeatureContext) {
        if (view?.id != expectedId) return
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

    /**
     * 推荐页顶栏第 2 个图标位的「网赚 icon」广告（`home_mstc_icon`）。
     * `HomeMstcIconHelper#l(int)`（20.8.8 为 `p(int)`）是唯一请求入口，早退后顶栏保持原生 T 恤入口。
     */
    private fun installHomeMstcIcon(ctx: FeatureContext) {
        val hookId = "vip.ui.homeMstcIcon"
        val resolved = ctx.symbols.homeMstcRequestMethod?.resolve(ctx.resolver)
        val method = resolved ?: if (ctx.isAuditedVersion) {
            ctx.resolver.findClass(KugouTargets.HomePromo.HOME_MSTC_HELPER)?.let { helper ->
                ctx.resolver.findExactVoid(
                    helper,
                    KugouTargets.HomePromo.HOME_MSTC_REQUEST_METHOD,
                    Integer.TYPE
                )
            }
        } else null
        if (method == null) {
            ctx.hooks.reportLoss(hookId, "HomeMstcIconHelper request(int) not found")
            return
        }
        ctx.hooks.install(hookId, method, requireVoid = true) { _ ->
            if (seenHomeMstcIcon.compareAndSet(false, true)) {
                ctx.log.info("suppressed home MSTC icon ad (HomeMstcIconHelper#${method.name} -> return)")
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
