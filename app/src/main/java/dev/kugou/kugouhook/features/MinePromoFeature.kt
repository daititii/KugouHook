package dev.kugou.kugouhook.features

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import dev.kugou.kugouhook.runtime.Feature
import dev.kugou.kugouhook.runtime.FeatureContext
import dev.kugou.kugouhook.targets.KugouTargets
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 「我的」页及听书页的会员推广与金币入口清理（仅对已审计版本生效）：
 * - 「我的」页 VIP 角标（`vip.ui.mineBadge`）
 * - 听书页 VIP 角标（`vip.ui.audiobookBadge`）
 * - 「我的」页会员中心 / 金币中心卡片（`vip.ui.mineCards`）
 * - 下拉刷新头金币引导动画与静图（`vip.ui.mineRefreshArtwork.*`）
 * - 下拉到底回弹进入金币中心（`vip.ui.mineCoinPull`）
 */
class MinePromoFeature(
    private val guard: ViewVisibilityGuard
) : Feature {

    override val id = "mine-promo"
    override val requiresAuditedVersion = true

    private val seenMineBadge = AtomicBoolean()
    private val seenBookBadge = AtomicBoolean()
    private val seenMineVipCard = AtomicBoolean()
    private val seenMineCoinCard = AtomicBoolean()
    private val seenCoinPull = AtomicBoolean()
    private val seenMineCoinEnter = AtomicBoolean()
    private val seenDressBanner = AtomicBoolean()

    override fun install(ctx: FeatureContext) {
        guard.ensureInstalled(ctx)
        installMineBadge(ctx)
        installAudiobookBadge(ctx)
        installMineCards(ctx)
        installMineCoinPull(ctx)
        installMineCoinEnter(ctx)
        installDressBanner(ctx)
    }

    /**
     * 「我的」页顶栏装扮图标的运营素材（`vip.ui.dressBanner`）。
     *
     * 这条和其它规则的形态不同：素材不是立刻画上去的，而是
     * `DressExpireManager#p()` 拉到 URL 后存进 `DressExpirePrefs`，
     * 下次 `yn0.o.z()` 读 `t()` 时再用 Glide 盖到原生图标上。
     *
     * 只在"写入那一刻"拦截 `p()` 不够 —— 已经缓存下来的 URL 会继续生效。
     * 所以拦**读取端** `t()`：返回空串后 `z()` 走 `else` 分支调用 `u()`，
     * 由宿主自己恢复默认图标（`restoreDefaultImage`），不伪造任何状态。
     */
    private fun installDressBanner(ctx: FeatureContext) {
        val hookId = "vip.ui.dressBanner"
        val manager = ctx.resolver.findClass(KugouTargets.MinePromo.DRESS_EXPIRE_MANAGER)
        val getter = manager?.let {
            ctx.resolver.findExactMethod(
                it,
                String::class.java,
                KugouTargets.MinePromo.DRESS_OP_IMAGE_GETTER
            )
        }
        if (getter == null) {
            ctx.hooks.reportLoss(hookId, "DressExpireManager#t() not found")
            return
        }
        ctx.hooks.install(hookId, getter) {
            if (seenDressBanner.compareAndSet(false, true)) {
                ctx.log.info("suppressed mine dress banner artwork (DressExpireManager#t -> empty)")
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
