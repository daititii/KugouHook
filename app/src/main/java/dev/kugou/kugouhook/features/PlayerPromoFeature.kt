package dev.kugou.kugouhook.features

import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.kugou.kugouhook.runtime.Feature
import dev.kugou.kugouhook.runtime.FeatureContext
import dev.kugou.kugouhook.targets.KugouTargets
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 播放页、歌单页与迷你播放栏的会员促销与拦截层清理（单轨跨版本语义定位）：
 * `vip.ui.feeBanner`、`vip.ui.specialHeaderAd`、`vip.ui.bluetoothPromo`、
 * `vip.ui.playbackPurchasePrompt`、`vip.ui.freeModePendant`、`vip.ui.playerPendant`、
 * `vip.ui.listenPromptBar`、`vip.ui.playbarTrialLabel`、`vip.ui.queueVipBanner`、
 * `vip.ui.menuListenPrompt`、`vip.ui.playerMedalPopup`。
 */
class PlayerPromoFeature(
    private val guard: ViewVisibilityGuard
) : Feature {

    override val id = "player-promo"

    private val seenCarrierBanner = AtomicBoolean()
    private val seenVipSongCount = AtomicBoolean()
    private val seenSpecialHeaderAd = AtomicBoolean()
    private val seenBluetoothPromo = AtomicBoolean()
    private val seenQueueBanner = AtomicBoolean()
    private val seenTrialLabel = AtomicBoolean()
    private val seenBroadcast = AtomicBoolean()
    private val seenActivity = AtomicBoolean()
    private val seenListenPrompt = AtomicBoolean()
    private val seenListenPanel = AtomicBoolean()
    private val seenPlayerMedal = AtomicBoolean()
    private val seenPendant = AtomicBoolean()
    private val seenMenuPrompt = AtomicBoolean()

    override fun install(ctx: FeatureContext) {
        guard.ensureInstalled(ctx)
        installFeeBanner(ctx)
        installSpecialHeaderAd(ctx)
        installBluetoothPromo(ctx)
        installPlaybackPurchasePrompt(ctx)
        installPendantInnerAndTouch(ctx)
        installPendantCanShowBlock(ctx)
        installPlaybarTrialLabel(ctx)
        installListenPromptBar(ctx)
        installQueueVipBanner(ctx)
        installMenuListenPrompt(ctx)
        installPlayerMedalPopup(ctx)
    }

    /**
     * 播放页挂件外壳：直接让 `canShow()` 返回 false，并用 `setVisibility(int)` 兜底保持 GONE。
     * `setVisibility(boolean)` 是宿主状态机（计时/上报），**不碰**。
     */
    private fun installPendantCanShowBlock(ctx: FeatureContext) {
        val hookId = "vip.ui.playerPendant"
        val widget = ctx.resolver.findClass(KugouTargets.PlayerPromo.PLAYER_PENDANT)
        if (widget == null) {
            ctx.hooks.reportLoss(hookId, "PlayerPendantWidgetX not found")
            return
        }
        val canShow = ctx.resolver.findExactMethod(widget, java.lang.Boolean.TYPE, "canShow")
            ?: ctx.resolver.findUniqueMethod(widget) { m ->
                !Modifier.isStatic(m.modifiers) &&
                    m.parameterCount == 0 &&
                    m.returnType == java.lang.Boolean.TYPE
            }
        ctx.hooks.install("$hookId.canShow", canShow) { _ -> false }

        val setVisibility = ctx.resolver.findExactVoid(widget, "setVisibility", Integer.TYPE)
        ctx.hooks.install("$hookId.hide", setVisibility, requireVoid = true) { chain ->
            if ((chain.args.getOrNull(0) as? Int) == View.GONE || PENDANT_OUTER_GUARD.get() != null) {
                chain.proceed()
            } else {
                val view = chain.thisObject as? View
                if (view != null && view.visibility != View.GONE) {
                    PENDANT_OUTER_GUARD.set(Unit)
                    try {
                        view.visibility = View.GONE
                    } finally {
                        PENDANT_OUTER_GUARD.remove()
                    }
                }
                null
            }
        }
    }

    /** 播放队列会员推广横幅（由 DexKit 语义定位更新方法与横幅 View 字段）。 */
    private fun installQueueVipBanner(ctx: FeatureContext) {
        val hookId = "vip.ui.queueVipBanner"
        val method = ctx.symbols.queueBannerUpdateMethod?.resolve(ctx.resolver)
        val bannerField = ctx.symbols.queueBannerField?.resolve(ctx.resolver)
            ?.takeIf { View::class.java.isAssignableFrom(it.type) }
        if (method == null || bannerField == null) {
            ctx.hooks.reportLoss(hookId, "queue banner update/field not resolved (${ctx.symbols.summary()})")
            return
        }
        ctx.hooks.install(hookId, method, requireVoid = true) { chain ->
            val result = chain.proceed()
            val banner = runCatching { bannerField.get(chain.thisObject) as? View }.getOrNull()
            if (banner != null) {
                guard.registerBadgeId(banner.id)
                guard.hideBadge(banner, seenQueueBanner, "queue VIP banner", ctx.log)
            }
            result
        }
    }

    /**
     * 播放页「更多」菜单顶部提示条：在 `TextView#setText` 上按文案前缀识别，
     * 宿主写入「免费听歌权益剩余时长…」时连同父行一起压掉。
     */
    private fun installMenuListenPrompt(ctx: FeatureContext) {
        val hookId = "vip.ui.menuListenPrompt"
        val setText = ctx.resolver.findExactVoid(TextView::class.java, "setText", CharSequence::class.java)
        if (setText == null) {
            ctx.hooks.reportLoss(hookId, "TextView#setText not found")
            return
        }
        ctx.hooks.install(hookId, setText, requireVoid = true) { chain ->
            val result = chain.proceed()
            val text = chain.args.getOrNull(0) as? CharSequence
            if (text != null && isListenPromptText(text)) {
                runCatching {
                    val tv = chain.thisObject as? View ?: return@runCatching
                    val parent = tv.parent as? View
                    if (parent != null) {
                        guard.registerBadgeId(parent.id)
                        guard.hideBadge(parent, seenMenuPrompt, "player menu listen prompt row", ctx.log)
                    }
                }
            }
            result
        }
    }

    private fun isListenPromptText(text: CharSequence): Boolean {
        val s = text.toString()
        return s.contains("免费听歌权益") ||
            s.contains("剩余免费听歌时长") ||
            s.contains("赚更多时间")
    }

    private fun installPendantInnerAndTouch(ctx: FeatureContext) {
        installPendantInnerVisibility(ctx)

        val widget = ctx.resolver.findClass(KugouTargets.PlayerPromo.PLAYER_PENDANT) ?: return
        val hookId = "vip.ui.playerPendant"
        val touch = ctx.symbols.pendantTouchMethod?.resolve(ctx.resolver)
        ctx.hooks.install("$hookId.touch", touch, requireVoid = true) { chain ->
            chain.proceed()
            runCatching {
                val v = chain.thisObject as? View ?: return@runCatching
                v.setOnTouchListener(null)
                v.setOnClickListener(null)
                v.isClickable = false
                v.isFocusable = false
            }
            null
        }

        val intercept = ctx.resolver.findExactMethod(
            widget,
            java.lang.Boolean.TYPE,
            "onInterceptTouchEvent",
            android.view.MotionEvent::class.java
        )
        ctx.hooks.install("$hookId.intercept", intercept) { _ -> false }
    }

    /** 内层免费听页（`PlayerFreeModeContentViewX`）的可见性闸门。 */
    private fun installPendantInnerVisibility(ctx: FeatureContext) {
        val hookId = "vip.ui.freeModePendant"
        val inner = ctx.resolver.findClass(KugouTargets.PlayerPromo.PLAYER_PENDANT_INNER)
        val method = inner?.let {
            ctx.resolver.findExactVoid(it, "setVisibility", Integer.TYPE)
        }
        if (method == null) {
            ctx.hooks.reportLoss(hookId, "PlayerFreeModeContentViewX#setVisibility(int) not found")
            return
        }
        ctx.hooks.install(hookId, method, requireVoid = true) { chain ->
            chain.proceed()
            runCatching {
                val view = chain.thisObject as? View ?: return@runCatching
                if (PENDANT_GUARD.get() != null) return@runCatching
                PENDANT_GUARD.set(Unit)
                try {
                    if (view.visibility != View.GONE) {
                        view.visibility = View.GONE
                        if (seenPendant.compareAndSet(false, true)) {
                            ctx.log.info("hidden free-mode pendant view (setVisibility -> GONE)")
                        }
                    }
                } finally {
                    PENDANT_GUARD.remove()
                }
            }
            null
        }
    }

    /**
     * 迷你播放栏上方引导条（`vip.ui.listenPromptBar`）。
     * 根容器字段、绑定入口与显示入口均由 DexKit 语义定位，不写死字段名 `c` 或方法名。
     */
    private fun installListenPromptBar(ctx: FeatureContext) {
        val hookId = "vip.ui.listenPromptBar"
        val root = ctx.symbols.listenPromptRootField?.resolve(ctx.resolver)
            ?.takeIf { View::class.java.isAssignableFrom(it.type) }
        val bind = ctx.symbols.listenPromptBindMethod?.resolve(ctx.resolver)
        val show = ctx.symbols.listenPromptShowMethod?.resolve(ctx.resolver)
        if (root == null || (bind == null && show == null)) {
            ctx.hooks.reportLoss(hookId, "listenPromptBar targets not resolved (${ctx.symbols.summary()})")
            return
        }

        fun hideBound(target: Any?) {
            val view = runCatching { root.get(target) as? View }.getOrNull() ?: return
            if (view.visibility == View.GONE) return
            view.visibility = View.GONE
            if (seenListenPrompt.compareAndSet(false, true)) {
                ctx.log.info("suppressed listen prompt bar (root id=0x${view.id.toString(16)} -> GONE)")
            }
        }

        if (bind != null) {
            ctx.hooks.install("$hookId.bind", bind, requireVoid = true) { chain ->
                val result = chain.proceed()
                hideBound(chain.thisObject)
                result
            }
        }

        if (show != null) {
            ctx.hooks.install("$hookId.show", show, requireVoid = true) { chain ->
                val result = chain.proceed()
                hideBound(chain.thisObject)
                result
            }
        }

        // PlayerListenPanel 即使内层 VipBarArchLayout 已 GONE，每次切入播放页仍会走
        // setPanelStatus(true, ...) 触发 400ms "Radio" 上滑动画并发 EventBus 抬升底栏；
        // 拦截展示态请求，保持面板 GONE 且彻底消除底栏开屏上移动作。
        val panelCls = ctx.resolver.findClass(PLAYER_LISTEN_PANEL_CLASS)
        val panelStatus = panelCls?.let {
            val b = java.lang.Boolean.TYPE
            ctx.resolver.findExactVoid(it, "setPanelStatus", b, b, b, b, b, Bundle::class.java)
        }
        ctx.hooks.install("$hookId.panelStatus", panelStatus, requireVoid = true) { chain ->
            val canVisible = chain.args[0] as? Boolean ?: false
            if (canVisible) {
                val panel = chain.thisObject as? View
                if (panel != null && panel.visibility != View.GONE) {
                    panel.visibility = View.GONE
                }
                if (seenListenPanel.compareAndSet(false, true)) {
                    ctx.log.info("suppressed PlayerListenPanel slide-up animation (setPanelStatus(true) -> GONE)")
                }
                return@install null
            }
            chain.proceed()
        }
    }

    /** 播放页音乐勋章弹出展示，返回 false 后宿主自动走清理态。 */
    private fun installPlayerMedalPopup(ctx: FeatureContext) {
        val hookId = "vip.ui.playerMedalPopup"
        val isShow = ctx.symbols.playerMedalShowMethod?.resolve(ctx.resolver)
        if (isShow == null) {
            ctx.hooks.reportLoss(hookId, "playerMedalShowMethod not resolved (${ctx.symbols.summary()})")
            return
        }
        ctx.hooks.install(hookId, isShow) { _ ->
            if (seenPlayerMedal.compareAndSet(false, true)) {
                ctx.log.info("blocked player medal popup (${isShow.declaringClass.name}#${isShow.name} -> false)")
            }
            false
        }
    }

    private fun installFeeBanner(ctx: FeatureContext) {
        val hookId = "vip.ui.feeBanner"
        val delegate = ctx.resolver.findClass(KugouTargets.PlayerPromo.FEE_STRENGTHEN_DELEGATE)
        val method = delegate?.let {
            ctx.resolver.findUniqueMethod(it) { m ->
                !Modifier.isStatic(m.modifiers) &&
                    m.returnType == Boolean::class.javaPrimitiveType &&
                    m.parameterCount == 3 &&
                    m.parameterTypes[1] == Boolean::class.javaPrimitiveType &&
                    m.parameterTypes[2] == Boolean::class.javaPrimitiveType
            }
        }
        val barViewType = ctx.resolver.findClass(KugouTargets.PlayerPromo.FEE_STRENGTHEN_BAR_VIEW)
        val slot = if (delegate != null && barViewType != null) {
            ctx.resolver.findUniqueFieldByType(delegate, barViewType)
        } else null
        val marqueeType = ctx.resolver.findClass(KugouTargets.PlayerPromo.MARQUEE_TEXT_VIEW)
        val copyField = if (delegate != null && marqueeType != null) {
            ctx.resolver.findUniqueFieldByType(delegate, marqueeType)
        } else null

        if (slot == null || method == null || copyField == null) {
            ctx.hooks.reportLoss(hookId, "fee banner method or view fields not found")
            return
        }

        ctx.hooks.install(hookId, method) { chain ->
            val result = chain.proceed()
            val self = chain.thisObject
            val view = slot.get(self) as? ViewGroup
            if (result == true && view != null) {
                val readText: (View) -> String = { _ ->
                    (copyField.get(self) as? TextView)?.text?.toString().orEmpty()
                }
                guard.markFeeBanner(view) { feeBannerKind(readText(it)) != null }
                val kind = feeBannerKind(readText(view))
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
        val method = ctx.symbols.specialHeaderCloseMethod?.resolve(ctx.resolver)
        if (method == null) {
            ctx.hooks.reportLoss(hookId, "SpecialHeaderAdManager close flag not resolved (${ctx.symbols.summary()})")
            return
        }
        ctx.hooks.install(hookId, method) { _ ->
            if (seenSpecialHeaderAd.compareAndSet(false, true)) {
                ctx.log.info("suppressed special page header ad (SpecialHeaderAdManager#${method.name} -> true)")
            }
            true
        }
    }

    private fun installBluetoothPromo(ctx: FeatureContext) {
        val hookId = "vip.ui.bluetoothPromo"
        val method = ctx.symbols.bluetoothPromoMethod?.resolve(ctx.resolver)
        if (method == null) {
            ctx.hooks.reportLoss(hookId, "SoundEffectAndIotDialogAggregationMgr promo method not resolved (${ctx.symbols.summary()})")
            return
        }
        ctx.hooks.install(hookId, method, requireVoid = true) { chain ->
            if (seenBluetoothPromo.compareAndSet(false, true)) {
                ctx.log.info(
                    "suppressed bluetooth promotion dialog (Mgr#${method.name} -> return, device=[${chain.args.getOrNull(0)}])"
                )
            }
            null
        }
    }

    private fun installPlaybarTrialLabel(ctx: FeatureContext) {
        val hookId = "vip.ui.playbarTrialLabel"
        val method = ctx.symbols.playbarTrialMethod?.resolve(ctx.resolver)
        val slot = ctx.symbols.playbarTrialField?.resolve(ctx.resolver)
            ?.takeIf { TextView::class.java.isAssignableFrom(it.type) }
        if (method == null || slot == null) {
            ctx.hooks.reportLoss(hookId, "playbar trial label not resolved (${ctx.symbols.summary()})")
            return
        }
        ctx.hooks.install(hookId, method) { chain ->
            val result = chain.proceed()
            val label = runCatching { slot.get(chain.thisObject) as? TextView }.getOrNull()
            guard.hideOnce(label, seenTrialLabel, "playbar trial label", ctx.log)
            result
        }
    }

    private fun installPlaybackPurchasePrompt(ctx: FeatureContext) {
        val hookId = "vip.ui.playbackPurchasePrompt"
        val utils = ctx.resolver.findClass(KugouTargets.PlayerPromo.FEE_FRONT_UTILS)
        val runner = ctx.symbols.feeFrontRunnerClass?.let { ctx.resolver.findClass(it) }
        val cart = ctx.resolver.findClass(KugouTargets.PlayerPromo.SHOPPING_CART)
        val entity = ctx.resolver.findClass(KugouTargets.PlayerPromo.FEE_FRONT_ENTITY)
        val options = ctx.resolver.findClass(KugouTargets.PlayerPromo.FEE_FRONT_OPTIONS)
        val target = runner?.let { r ->
            ctx.resolver.findUniqueFieldByType(r, String::class.java)
                ?: r.declaredFields.firstOrNull {
                    !Modifier.isStatic(it.modifiers) && it.type == String::class.java
                }?.also { it.isAccessible = true }
        }
        val run = runner?.let { ctx.resolver.findExactVoid(it, "run") }
        if (utils == null || cart == null || entity == null || options == null ||
            target == null || run == null
        ) {
            ctx.hooks.reportLoss(hookId, "playback popup presentation not found")
            return
        }

        val capture = ctx.resolver.findUniqueMethod(utils) { m ->
            m.returnType == Boolean::class.javaPrimitiveType &&
                m.parameterCount == 4 &&
                m.parameterTypes[0] == cart &&
                m.parameterTypes[2] == entity &&
                m.parameterTypes[3] == options
        }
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

    private fun feeBannerKind(text: String): FeeBannerKind? {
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
        const val PLAYER_LISTEN_PANEL_CLASS = "com.kugou.android.app.player.musicpkg.PlayerListenPanel"

        /** 防重入：置 GONE 会再次进入被 hook 的 `setVisibility`。 */
        val PENDANT_GUARD = ThreadLocal<Unit>()
        val PENDANT_OUTER_GUARD = ThreadLocal<Unit>()

        val VIP_SONG_COUNT = Regex(
            "含\\s*\\d+\\s*首\\s*(?:VIP|会员)歌曲[，,]\\s*(?:开通?会员享(?:全曲|完整版)|看广告可免费听)",
            RegexOption.IGNORE_CASE
        )
    }
}
