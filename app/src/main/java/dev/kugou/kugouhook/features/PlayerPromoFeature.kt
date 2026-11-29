package dev.kugou.kugouhook.features

import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.kugou.kugouhook.runtime.Feature
import dev.kugou.kugouhook.runtime.FeatureContext
import dev.kugou.kugouhook.targets.KugouTargets
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 播放页、歌单页与迷你播放栏的会员促销与拦截层清理（仅对已审计版本生效）：
 * - 迷你播放栏试听提示（`vip.ui.miniPlayerPrompt`）
 * - 歌单/专辑页运营商积分及会员歌曲提示横幅（`vip.ui.feeBanner`）
 * - 歌单/专辑详情页头部横向推广位（`vip.ui.specialHeaderAd`）
 * - 蓝牙耳机连接后的会员促销弹窗（`vip.ui.bluetoothPromo`）
 * - 播放队列推广横幅（`vip.ui.queueVipBanner`）
 * - 迷你播放栏试听标签（`vip.ui.playbarTrialLabel`）
 * - 点击 VIP 歌曲后弹出的付费购买推广层（`vip.ui.playbackPurchasePrompt`）
 */
class PlayerPromoFeature(
    private val guard: ViewVisibilityGuard
) : Feature {

    override val id = "player-promo"
    override val requiresAuditedVersion = true

    private val seenBar = AtomicBoolean()
    private val seenCarrierBanner = AtomicBoolean()
    private val seenVipSongCount = AtomicBoolean()
    private val seenSpecialHeaderAd = AtomicBoolean()
    private val seenBluetoothPromo = AtomicBoolean()
    private val seenQueueBanner = AtomicBoolean()
    private val seenTrialLabel = AtomicBoolean()
    private val seenBroadcast = AtomicBoolean()
    private val seenActivity = AtomicBoolean()

    override fun install(ctx: FeatureContext) {
        guard.ensureInstalled(ctx)
        installMiniPlayerPrompt(ctx)
        installFeeBanner(ctx)
        installSpecialHeaderAd(ctx)
        installBluetoothPromo(ctx)
        installQueueVipBanner(ctx)
        installPlaybarTrialLabel(ctx)
        installPlaybackPurchasePrompt(ctx)
    }

    private fun installMiniPlayerPrompt(ctx: FeatureContext) {
        val hookId = "vip.ui.miniPlayerPrompt"
        val renderer = ctx.resolver.findClass(KugouTargets.PlayerPromo.MINI_PLAYER_RENDERER)
        val contact = ctx.resolver.findClass(KugouTargets.PlayerPromo.MINI_PLAYER_CONTACT)
        val params = ctx.resolver.findClass(KugouTargets.PlayerPromo.MINI_PLAYER_PARAMS)
        val text = ctx.resolver.findClass(KugouTargets.PlayerPromo.MINI_PLAYER_TEXT)
        val flag = ctx.resolver.findClass(KugouTargets.PlayerPromo.KOTLIN_REF_BOOLEAN)
        val method = if (renderer != null && contact != null && params != null && text != null && flag != null) {
            ctx.resolver.findExactVoid(
                renderer,
                KugouTargets.PlayerPromo.MINI_PLAYER_RENDER_METHOD,
                renderer,
                contact,
                params,
                ViewGroup::class.java,
                text,
                text,
                flag
            )?.takeIf { Modifier.isStatic(it.modifiers) }
        } else null

        ctx.hooks.install(hookId, method, requireVoid = true) { chain ->
            val prompt = chain.args[3] as? ViewGroup
            val result = chain.proceed()
            guard.hideOnce(
                prompt?.takeIf { it.id == KugouTargets.PlayerPromo.MINI_PLAYER_VIP_PROMPT_ID },
                seenBar,
                "mini-player VIP prompt",
                ctx.log
            )
            result
        }
    }

    private fun installFeeBanner(ctx: FeatureContext) {
        val hookId = "vip.ui.feeBanner"
        val delegate = ctx.resolver.findClass(KugouTargets.PlayerPromo.FEE_STRENGTHEN_DELEGATE)
        val model = ctx.resolver.findClass(KugouTargets.PlayerPromo.FEE_STRENGTHEN_MODEL)
        val method = if (delegate != null && model != null) {
            ctx.resolver.findExactMethod(
                delegate,
                Boolean::class.javaPrimitiveType!!,
                KugouTargets.PlayerPromo.FEE_STRENGTHEN_BIND_METHOD,
                model,
                Boolean::class.javaPrimitiveType!!,
                Boolean::class.javaPrimitiveType!!
            )
        } else null
        val slot = delegate?.let {
            ctx.resolver.findDeclaredField(it, KugouTargets.PlayerPromo.FEE_STRENGTHEN_SLOT_FIELD)
        }?.takeIf { ViewGroup::class.java.isAssignableFrom(it.type) }
        if (slot == null) {
            ctx.hooks.reportLoss(hookId, "fee banner root not found")
            return
        }
        ctx.hooks.install(hookId, method) { chain ->
            val result = chain.proceed()
            val view = (slot.get(chain.thisObject) as? ViewGroup)
                ?.takeIf { it.id == KugouTargets.PlayerPromo.FEE_BANNER_ID }
            if (result == true && view != null) {
                guard.markFeeBanner(view) { feeBannerKind(it) != null }
                val kind = feeBannerKind(view)
                if (kind != null) {
                    view.visibility = View.GONE
                    val seen = if (kind == FeeBannerKind.CARRIER) seenCarrierBanner else seenVipSongCount
                    if (seen.compareAndSet(false, true)) ctx.log.info("suppressed fee banner: ${kind.name}")
                }
            }
            result
        }
    }

    private fun installSpecialHeaderAd(ctx: FeatureContext) {
        val hookId = "vip.ui.specialHeaderAd"
        val manager = ctx.resolver.findClass(KugouTargets.PlayerPromo.SPECIAL_HEADER_MANAGER)
        val method = manager?.let {
            ctx.resolver.findExactMethod(
                it,
                Boolean::class.javaPrimitiveType!!,
                KugouTargets.PlayerPromo.SPECIAL_HEADER_CLOSE_FLAG
            )
        }
        if (method == null) {
            ctx.hooks.reportLoss(hookId, "SpecialHeaderAdManager#f not found")
            return
        }
        ctx.hooks.install(hookId, method) { _ ->
            if (seenSpecialHeaderAd.compareAndSet(false, true)) {
                ctx.log.info("suppressed special page header ad (SpecialHeaderAdManager#f -> true)")
            }
            true
        }
    }

    private fun installBluetoothPromo(ctx: FeatureContext) {
        val hookId = "vip.ui.bluetoothPromo"
        val mgr = ctx.resolver.findClass(KugouTargets.PlayerPromo.BT_AGGREGATION_MGR)
        val method = mgr?.let {
            ctx.resolver.findExactVoid(it, KugouTargets.PlayerPromo.BT_PROMO_METHOD, String::class.java)
        }
        if (method == null) {
            ctx.hooks.reportLoss(hookId, "SoundEffectAndIotDialogAggregationMgr#J not found")
            return
        }
        ctx.hooks.install(hookId, method, requireVoid = true) { chain ->
            if (seenBluetoothPromo.compareAndSet(false, true)) {
                ctx.log.info("suppressed bluetooth promotion dialog (Mgr#J -> return, device=[${chain.args.getOrNull(0)}])")
            }
            null
        }
    }

    private fun installQueueVipBanner(ctx: FeatureContext) {
        val hookId = "vip.ui.queueVipBanner"
        val owner = ctx.resolver.findClass(KugouTargets.PlayerPromo.QUEUE_LAYOUT)
        val bannerField = owner?.let {
            ctx.resolver.findDeclaredField(it, KugouTargets.PlayerPromo.QUEUE_BANNER_FIELD)
        }?.takeIf { View::class.java.isAssignableFrom(it.type) }
        if (owner == null || bannerField == null) {
            ctx.hooks.reportLoss(hookId, "queue promotion view not found")
            return
        }
        val method = ctx.resolver.findExactVoid(
            owner,
            KugouTargets.PlayerPromo.QUEUE_UPDATE_METHOD,
            Boolean::class.javaPrimitiveType!!
        )
        ctx.hooks.install(hookId, method, requireVoid = true) { chain ->
            val result = chain.proceed()
            val banner = (bannerField.get(chain.thisObject) as? View)
                ?.takeIf { it.id == KugouTargets.PlayerPromo.QUEUE_VIP_BANNER_ID }
            guard.hideBadge(banner, seenQueueBanner, "queue VIP banner", ctx.log)
            result
        }
    }

    private fun installPlaybarTrialLabel(ctx: FeatureContext) {
        val hookId = "vip.ui.playbarTrialLabel"
        val owner = ctx.resolver.findClass(KugouTargets.PlayerPromo.PLAYBAR_OWNER)
        val long = Long::class.javaPrimitiveType!!
        val method = owner?.let {
            ctx.resolver.findExactMethod(
                it,
                Boolean::class.javaPrimitiveType!!,
                KugouTargets.PlayerPromo.PLAYBAR_TRIAL_METHOD,
                long,
                long,
                long
            )
        }
        val slot = owner?.let {
            ctx.resolver.findDeclaredField(it, KugouTargets.PlayerPromo.PLAYBAR_TRIAL_FIELD)
        }?.takeIf { TextView::class.java.isAssignableFrom(it.type) }
        if (slot == null) {
            ctx.hooks.reportLoss(hookId, "playbar trial label not found")
            return
        }
        ctx.hooks.install(hookId, method) { chain ->
            val result = chain.proceed()
            val view = (slot.get(chain.thisObject) as? TextView)
                ?.takeIf { it.id == KugouTargets.PlayerPromo.PLAYBAR_TRIAL_LABEL_ID }
            guard.hideOnce(view, seenTrialLabel, "playbar trial label", ctx.log)
            result
        }
    }

    private fun installPlaybackPurchasePrompt(ctx: FeatureContext) {
        val hookId = "vip.ui.playbackPurchasePrompt"
        val utils = ctx.resolver.findClass(KugouTargets.PlayerPromo.FEE_FRONT_UTILS)
        val runner = ctx.resolver.findClass(KugouTargets.PlayerPromo.FEE_FRONT_RUNNER)
        val cart = ctx.resolver.findClass(KugouTargets.PlayerPromo.SHOPPING_CART)
        val policy = ctx.resolver.findClass(KugouTargets.PlayerPromo.FEE_FRONT_POLICY)
        val entity = ctx.resolver.findClass(KugouTargets.PlayerPromo.FEE_FRONT_ENTITY)
        val options = ctx.resolver.findClass(KugouTargets.PlayerPromo.FEE_FRONT_OPTIONS)
        val target = runner?.let {
            ctx.resolver.findDeclaredField(it, KugouTargets.PlayerPromo.FEE_FRONT_TARGET_FIELD)
        }?.takeIf { it.type == String::class.java }
        val run = runner?.let { ctx.resolver.findExactVoid(it, "run") }
        if (utils == null || cart == null || policy == null || entity == null || options == null ||
            target == null || run == null
        ) {
            ctx.hooks.reportLoss(hookId, "playback popup presentation not found")
            return
        }

        val capture = ctx.resolver.findExactMethod(
            utils,
            Boolean::class.javaPrimitiveType!!,
            KugouTargets.PlayerPromo.FEE_FRONT_ORIGIN_METHOD,
            cart,
            policy,
            entity,
            options
        )
        ctx.hooks.install("$hookId.origin", capture) { chain -> chain.proceed() }

        ctx.hooks.install(hookId, run, requireVoid = true) { chain ->
            val where = runCatching { target.get(chain.thisObject) as? String }.getOrNull().orEmpty()
            val viaActivity = where == KugouTargets.PlayerPromo.FEE_INTERCEPT_ACTIVITY
            val flag = if (viaActivity) seenActivity else seenBroadcast
            if (flag.compareAndSet(false, true)) {
                ctx.log.info(
                    "suppressed playback purchase prompt " +
                        "(via=${if (viaActivity) "activity" else "broadcast"}, target=$where)"
                )
            }
            null
        }
    }

    private enum class FeeBannerKind { CARRIER, VIP_SONG_COUNT }

    private fun feeBannerKind(view: View): FeeBannerKind? {
        val text = view.findViewById<TextView>(KugouTargets.PlayerPromo.FEE_BANNER_COPY_ID)
            ?.text?.toString().orEmpty()
        return when {
            isCarrierPromo(text) -> FeeBannerKind.CARRIER
            VIP_SONG_COUNT.containsMatchIn(text) -> FeeBannerKind.VIP_SONG_COUNT
            else -> null
        }
    }

    private fun isCarrierPromo(text: String): Boolean =
        ("运营商" in text || "移动积分" in text || "联通积分" in text || "电信积分" in text) &&
            "会员" in text && ("积分" in text || "领会员" in text)

    private companion object {
        val VIP_SONG_COUNT = Regex(
            "含\\s*\\d+\\s*首\\s*(?:VIP|会员)歌曲[，,]\\s*(?:开通?会员享(?:全曲|完整版)|看广告可免费听)",
            RegexOption.IGNORE_CASE
        )
    }
}
