package dev.kugou.kugouhook.features

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import dev.kugou.kugouhook.runtime.Feature
import dev.kugou.kugouhook.runtime.FeatureContext
import dev.kugou.kugouhook.targets.KugouTargets
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 「我的」页及听书页的会员推广与金币入口清理：
 * - 「我的」页 VIP 角标与中心卡片（`vip.ui.mineBadge` / `vip.ui.mineCards`，20.6.4 与 20.8.8）
 * - 听书页 VIP 角标（`vip.ui.audiobookBadge`，20.6.4 与 20.8.8）
 * - 下拉刷新头金币引导动画与静图（`vip.ui.mineRefreshArtwork.*`，跨版本）
 * - 「我的」页顶栏装扮运营图（`vip.ui.dressBanner`，跨版本）
 * - 下拉到底回弹进入金币中心（`vip.ui.mineCoinPull`，仅已审计版本）
 */
class MinePromoFeature(
    private val guard: ViewVisibilityGuard
) : Feature {

    override val id = "mine-promo"

    private val seenMineBadge = AtomicBoolean()
    private val seenBookBadge = AtomicBoolean()
    private val seenMineVipCard = AtomicBoolean()
    private val seenMineCoinCard = AtomicBoolean()
    private val seenCoinPull = AtomicBoolean()
    private val seenMineCoinEnter = AtomicBoolean()
    private val seenDressBanner = AtomicBoolean()

    override fun install(ctx: FeatureContext) {
        installMineCoinPull(ctx)
        installDressBanner(ctx)
        guard.ensureInstalled(ctx)
        if (ctx.isAuditedVersion) {
            installMineBadge(ctx)
            installAudiobookBadge(ctx)
            installMineCards(ctx)
            installMineCoinEnter(ctx)
        } else {
            installMineHeaderCrossVersion(ctx)
            installAudiobookBadgeCrossVersion(ctx)
        }
    }

    /**
     * 非审计版本（20.8.8）的「我的」页头部：VIP 角标 + 会员中心卡 + 金币中心卡。
     *
     * 三者在同一个头部根 View 里，而这个根 View 恰好是徽章代理绑定方法的第 1 个参数
     * （20.6.4 `us.dd#R` 与 20.8.8 `lv.eg#z` 同构），所以一条 hook 足够。
     * 方法按签名唯一匹配，不依赖混淆方法名；控件 id 走 [KugouTargets.V20889]。
     *
     * 注意 `id/qzh` 是会员自己的静态铭牌，**不在隐藏名单里**。
     */
    private fun installMineHeaderCrossVersion(ctx: FeatureContext) {
        val hookId = "vip.ui.mineBadge"
        val delegate = ctx.resolver.findClass(KugouTargets.V20889.MINE_BADGE_DELEGATE)
        val userInfo = ctx.resolver.findClass(KugouTargets.MinePromo.USER_INFO_HELPER)
        val method = if (delegate != null && userInfo != null) {
            ctx.resolver.findUniqueMethod(delegate) { m ->
                !Modifier.isStatic(m.modifiers) &&
                    m.returnType == Void.TYPE &&
                    m.parameterCount == 3 &&
                    m.parameterTypes[0] == View::class.java &&
                    m.parameterTypes[1] == userInfo
            }
        } else null
        if (method == null) {
            ctx.hooks.reportLoss(hookId, "mine header badge proxy not found")
            return
        }

        val badgeId = KugouTargets.V20889.MINE_VIP_BADGE_ID
        val containerId = KugouTargets.V20889.MINE_VIP_CONTAINER_ID
        val vipCardId = KugouTargets.V20889.MINE_VIP_CARD_ID
        val coinCardId = KugouTargets.V20889.MINE_COIN_CARD_ID
        for (id in intArrayOf(badgeId, containerId, vipCardId, coinCardId)) guard.registerBadgeId(id)

        ctx.hooks.install(hookId, method, requireVoid = true) { chain ->
            val root = chain.args[0] as? View
            val result = chain.proceed()
            if (root != null) {
                guard.hideBadge(
                    root.findViewById<View>(badgeId) as? ImageView,
                    seenMineBadge,
                    "mine VIP badge",
                    ctx.log
                )
                val container = root.findViewById<ViewGroup>(containerId)
                if (container?.childCount == 1) {
                    guard.hideBadge(container, seenMineBadge, "mine VIP badge container", ctx.log)
                }
                guard.hideBadge(
                    root.findViewById<ViewGroup>(vipCardId),
                    seenMineVipCard,
                    "mine VIP center card",
                    ctx.log
                )
                guard.hideBadge(
                    root.findViewById<ViewGroup>(coinCardId),
                    seenMineCoinCard,
                    "mine coin center card",
                    ctx.log
                )
            }
            result
        }
    }

    /** 非审计版本的听书页角标（20.8.8 `yu.d` 绑定入口 `C(yu.c)`）。 */
    private fun installAudiobookBadgeCrossVersion(ctx: FeatureContext) {
        val hookId = "vip.ui.audiobookBadge"
        val holder = ctx.resolver.findClass(KugouTargets.V20889.AUDIOBOOK_HOLDER)
        val model = ctx.resolver.findClass(KugouTargets.V20889.AUDIOBOOK_MODEL)
        val method = if (holder != null && model != null) {
            ctx.resolver.findExactVoid(holder, KugouTargets.V20889.AUDIOBOOK_BIND_METHOD, model)
        } else null
        val slot = holder?.let {
            ctx.resolver.findDeclaredField(it, KugouTargets.MinePromo.AUDIOBOOK_SLOT_FIELD)
        }?.takeIf { ViewGroup::class.java.isAssignableFrom(it.type) }
        if (method == null || slot == null) {
            ctx.hooks.reportLoss(hookId, "audiobook badge container not found")
            return
        }
        val containerId = KugouTargets.V20889.BOOK_VIP_CONTAINER_ID
        guard.registerBadgeId(containerId)
        ctx.hooks.install(hookId, method, requireVoid = true) { chain ->
            val result = chain.proceed()
            val container = slot.get(chain.thisObject) as? ViewGroup
            guard.hideBadge(
                container?.takeIf { it.id == containerId },
                seenBookBadge,
                "audiobook VIP badge",
                ctx.log
            )
            result
        }
    }

    /**
     * 「我的」页顶栏装扮图标的运营素材（`vip.ui.dressBanner`）。
     *
     * 优先挂载 DexKit 定位到的 `DressExpirePrefs`（`"op_image_url"` 读取方法，跨版本稳定）；
     * 在已审计版本上若未启用 DexKit 则回退到 `DressExpireManager#t()`。
     */
    private fun installDressBanner(ctx: FeatureContext) {
        val hookId = "vip.ui.dressBanner"
        val resolved = ctx.symbols.dressOpImageGetter?.resolve(ctx.resolver)
        val getter = resolved ?: if (ctx.isAuditedVersion) {
            ctx.resolver.findClass(KugouTargets.MinePromo.DRESS_EXPIRE_MANAGER)?.let { manager ->
                ctx.resolver.findExactMethod(
                    manager,
                    String::class.java,
                    KugouTargets.MinePromo.DRESS_OP_IMAGE_GETTER
                )
            }
        } else null
        if (getter == null) {
            ctx.hooks.reportLoss(hookId, "dress op_image_url getter not found")
            return
        }
        ctx.hooks.install(hookId, getter) {
            if (seenDressBanner.compareAndSet(false, true)) {
                ctx.log.info("suppressed mine dress banner artwork (${getter.declaringClass.simpleName}#${getter.name} -> empty)")
            }
            ""
        }
    }

    private fun installMineBadge(ctx: FeatureContext) {
        val delegate = ctx.resolver.findClass(KugouTargets.MinePromo.MINE_BADGE_DELEGATE)
        val userInfo = ctx.resolver.findClass(KugouTargets.MinePromo.USER_INFO_HELPER)
        val lifecycle = ctx.resolver.findClass(KugouTargets.MinePromo.LIFECYCLE_PARAM)
        val method = if (delegate != null && userInfo != null && lifecycle != null) {
            ctx.resolver.findExactVoid(
                delegate,
                KugouTargets.MinePromo.MINE_BADGE_METHOD,
                View::class.java,
                userInfo,
                lifecycle
            )
        } else null

        ctx.hooks.install("vip.ui.mineBadge", method, requireVoid = true) { chain ->
            val root = chain.args[0] as? View
            val result = chain.proceed()
            val container = root?.findViewById<ViewGroup>(KugouTargets.MinePromo.MINE_VIP_CONTAINER_ID)
            val badge = container?.findViewById<View>(KugouTargets.MinePromo.MINE_VIP_BADGE_ID) as? ImageView
            guard.hideBadge(badge, seenMineBadge, "mine VIP badge", ctx.log)
            if (badge?.parent === container && container?.childCount == 1) {
                guard.hideBadge(container, seenMineBadge, "mine VIP badge", ctx.log)
            }
            result
        }
    }

    private fun installAudiobookBadge(ctx: FeatureContext) {
        val holder = ctx.resolver.findClass(KugouTargets.MinePromo.AUDIOBOOK_HOLDER)
        val model = ctx.resolver.findClass(KugouTargets.MinePromo.AUDIOBOOK_MODEL)
        val method = if (holder != null && model != null) {
            ctx.resolver.findExactVoid(holder, KugouTargets.MinePromo.AUDIOBOOK_BIND_METHOD, model)
        } else null
        val slot = holder?.let {
            ctx.resolver.findDeclaredField(it, KugouTargets.MinePromo.AUDIOBOOK_SLOT_FIELD)
        }
        if (slot == null || !ViewGroup::class.java.isAssignableFrom(slot.type)) {
            ctx.hooks.reportLoss("vip.ui.audiobookBadge", "audiobook badge container not found")
            return
        }
        ctx.hooks.install("vip.ui.audiobookBadge", method, requireVoid = true) { chain ->
            val result = chain.proceed()
            val container = slot.get(chain.thisObject) as? ViewGroup
            if (container?.id == KugouTargets.MinePromo.BOOK_VIP_CONTAINER_ID &&
                container.findViewById<View>(KugouTargets.MinePromo.BOOK_VIP_BADGE_ID) != null
            ) {
                guard.hideBadge(container, seenBookBadge, "audiobook VIP badge", ctx.log)
            }
            result
        }
    }

    private fun installMineCards(ctx: FeatureContext) {
        val hookId = "vip.ui.mineCards"
        val delegate = ctx.resolver.findClass(KugouTargets.MinePromo.MINE_CARDS_DELEGATE)
        val method = delegate?.let {
            ctx.resolver.findExactVoid(
                it,
                KugouTargets.MinePromo.MINE_CARDS_ON_CREATE_VIEW,
                LayoutInflater::class.java,
                ViewGroup::class.java,
                Bundle::class.java
            )
        }
        val root = delegate?.let {
            ctx.resolver.findDeclaredField(it, KugouTargets.MinePromo.MINE_CARDS_ROOT_FIELD)
        }
        if (root == null || !View::class.java.isAssignableFrom(root.type)) {
            ctx.hooks.reportLoss(hookId, "mine header root not found")
            return
        }
        ctx.hooks.install(hookId, method, requireVoid = true) { chain ->
            val result = chain.proceed()
            val header = root.get(chain.thisObject) as? View
            guard.hideBadge(
                header?.findViewById<View>(KugouTargets.MinePromo.MINE_VIP_CARD_ID) as? ViewGroup,
                seenMineVipCard,
                "mine VIP center card",
                ctx.log
            )
            guard.hideBadge(
                header?.findViewById<View>(KugouTargets.MinePromo.MINE_COIN_CARD_ID) as? ViewGroup,
                seenMineCoinCard,
                "mine coin center card",
                ctx.log
            )
            result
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

    private fun installMineCoinEnter(ctx: FeatureContext) {
        val method = ctx.resolver.findClass(KugouTargets.MinePromo.MINE_COIN_ENTER)?.let {
            ctx.resolver.findExactVoid(it, KugouTargets.MinePromo.MINE_COIN_ENTER_METHOD)
        }
        ctx.hooks.install("vip.ui.mineCoinPull", method, requireVoid = true) {
            if (seenMineCoinEnter.compareAndSet(false, true)) {
                ctx.log.info("suppressed mine pull-to-open coin center")
            }
            null
        }
    }
}
