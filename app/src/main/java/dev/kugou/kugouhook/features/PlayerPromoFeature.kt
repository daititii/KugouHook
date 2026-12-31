package dev.kugou.kugouhook.features

import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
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
    private val seenLimitTimeBanner = AtomicBoolean()
    private val seenLBookTopVip = AtomicBoolean()
    private val seenLBookSoundEffectGuide = AtomicBoolean()
    private val seenLBookRightVip = AtomicBoolean()
    private val seenEncryptSongBar = AtomicBoolean()
    private val seenListMorePromoBar = AtomicBoolean()
    private val seenDownloadingVipBar = AtomicBoolean()
    private val seenPlayerMenuVipPromo = AtomicBoolean()
    private val seenPlayerMenuSingleBuy = AtomicBoolean()
    private val seenPlayerMenuLongAudioBar = AtomicBoolean()
    private val seenCloudBackupBar = AtomicBoolean()
    @Volatile
    private var playerScrollMenuClass: Class<*>? = null

    override fun install(ctx: FeatureContext) {
        playerScrollMenuClass = ctx.resolver.findClass(PLAYER_SCROLL_MENU_CLASS)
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
        installPlayerScrollMenuVipPromo(ctx)
        installPlayerMedalPopup(ctx)
        installLBookTopVipGuide(ctx)
        installLBookSoundEffectGuide(ctx)
        installLBookRightVipEntry(ctx)
        installEncryptSongBar(ctx)
        installCloudBackupBar(ctx)
        installListMorePromoBar(ctx)
        installDownloadingVipBar(ctx)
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
        // 同一批会员文案还会写进歌单/播放页顶部的 `FeeStrengthenBarView`。条里那两段
        // 跑马灯（「剩余版权收听时间…」「赚金币时间」）的父容器一旦被这里钉成 GONE，
        // 整条只剩一个 30dp 空壳；而它是 `ListView` 表头，表头一旦按 30dp 测量过就
        // **不会再收缩**（实测 `forceLayout` / `invalidateViews` / LP 归零均无效），
        // 于是歌单页「N 首歌曲」和第一首之间永远留一条空带。
        // 该条由 `vip.ui.feeBanner` 整条处理，这里必须放过。
        val barType = ctx.resolver.findClass(KugouTargets.PlayerPromo.FEE_STRENGTHEN_BAR_VIEW)
        ctx.hooks.install(hookId, setText, requireVoid = true) { chain ->
            val result = chain.proceed()
            val text = chain.args.getOrNull(0) as? CharSequence
            if (text != null && text.length in 4..120) {
                runCatching {
                    val tv = chain.thisObject as? TextView ?: return@runCatching
                    val s = text.toString()
                    if (isListenPromptText(s)) {
                        if (barType != null && insideFeeStrengthenBar(tv, barType)) return@runCatching
                        val parent = tv.parent as? View
                        if (parent != null) {
                            guard.registerBadgeId(parent.id)
                            guard.hideBadge(parent, seenMenuPrompt, "player menu listen prompt row", ctx.log)
                        }
                        return@runCatching
                    }
                    val menuCls = playerScrollMenuClass ?: return@runCatching
                    val isSingleBuy = s.trim() == SINGLE_BUY_TEXT
                    if (isSingleBuy) {
                        if (insideClass(tv, menuCls, maxDepth = 20)) {
                            guard.registerBadgeId(tv.id)
                            guard.hideBadge(tv, seenPlayerMenuSingleBuy, "player menu single-buy button", ctx.log)
                        }
                    } else if (
                        !s.contains(PERMANENT_PLAY_TEXT) &&
                        tv.parent is android.widget.LinearLayout &&
                        (tv.parent as View).parent is android.widget.LinearLayout &&
                        insideClass(tv, menuCls, maxDepth = 20)
                    ) {
                        tryHideStructuralPlayerMenuVipRow(tv, ctx)
                    }
                }
            }
            result
        }
    }

    /**
     * 播放页「更多 / 调音空间」面板（`PlayerScrollMenu`）顶部会员促销条
     * （「限时特惠季，1折开月卡」「开通/升级超级VIP…」）、「单曲购买」按钮与长音频 VIP 条。
     *
     * 仅依赖跨版本未混淆的 `setSongVIPInfo(boolean)` / `setLongAudioSongInfo()` 入口，
     * 及唯一的 `private void (KGMusicWrapper, boolean)` 渲染方法（20.6.4 `a1` / 22.0.x `T2`），
     * 不硬编码混淆字段名或资源 ID。
     */
    private fun installPlayerScrollMenuVipPromo(ctx: FeatureContext) {
        val hookId = "vip.ui.playerScrollMenuPromo"
        val menuCls = playerScrollMenuClass ?: run {
            ctx.hooks.reportLoss(hookId, "$PLAYER_SCROLL_MENU_CLASS not found")
            return
        }
        val setVipInfo = ctx.resolver.findExactVoid(menuCls, "setSongVIPInfo", java.lang.Boolean.TYPE)
        if (setVipInfo == null) {
            ctx.hooks.reportLoss("$hookId.vipInfo", "PlayerScrollMenu#setSongVIPInfo(boolean) not found")
        } else {
            ctx.hooks.install("$hookId.vipInfo", setVipInfo, requireVoid = true) { chain ->
                val result = chain.proceed()
                val menu = chain.thisObject as? ViewGroup
                if (menu != null) {
                    hidePlayerScrollMenuPromo(menu, ctx)
                    menu.post { runCatching { hidePlayerScrollMenuPromo(menu, ctx) } }
                }
                result
            }
        }
        val wrapperCls = ctx.resolver.findClass(KG_MUSIC_WRAPPER_CLASS)
        val renderVip = wrapperCls?.let { w ->
            ctx.resolver.findUniqueMethod(menuCls) { m ->
                !Modifier.isStatic(m.modifiers) &&
                    Modifier.isPrivate(m.modifiers) &&
                    m.returnType == java.lang.Void.TYPE &&
                    m.parameterCount == 2 &&
                    m.parameterTypes[0] == w &&
                    m.parameterTypes[1] == java.lang.Boolean.TYPE
            }
        }
        if (renderVip != null) {
            ctx.hooks.install("$hookId.render", renderVip, requireVoid = true) { chain ->
                val result = chain.proceed()
                val menu = chain.thisObject as? ViewGroup
                if (menu != null) {
                    hidePlayerScrollMenuPromo(menu, ctx)
                }
                result
            }
        } else {
            ctx.hooks.reportLoss("$hookId.render", "PlayerScrollMenu private (KGMusicWrapper,Z)V not found")
        }
        val setLongAudio = ctx.resolver.findExactVoid(menuCls, "setLongAudioSongInfo")
        if (setLongAudio != null) {
            ctx.hooks.install("$hookId.longAudio", setLongAudio, requireVoid = true) { _ ->
                if (seenPlayerMenuLongAudioBar.compareAndSet(false, true)) {
                    ctx.log.info("suppressed PlayerScrollMenu long-audio VIP bar")
                }
                null
            }
        }
    }

    private fun hidePlayerScrollMenuPromo(root: ViewGroup, ctx: FeatureContext, depth: Int = 0) {
        if (depth > 20) return
        for (i in 0 until root.childCount) {
            val child = root.getChildAt(i) ?: continue
            if (child is TextView) {
                val s = child.text?.toString()?.trim().orEmpty()
                if (s == SINGLE_BUY_TEXT) {
                    guard.registerBadgeId(child.id)
                    guard.hideBadge(child, seenPlayerMenuSingleBuy, "player menu single-buy button", ctx.log)
                } else if (s.isNotEmpty() && !s.contains(PERMANENT_PLAY_TEXT)) {
                    tryHideStructuralPlayerMenuVipRow(child, ctx)
                }
            } else if (child is ViewGroup && child.visibility != View.GONE) {
                hidePlayerScrollMenuPromo(child, ctx, depth + 1)
            }
        }
    }

    /**
     * 结构化定位 `PlayerScrollMenu` 标题下方的会员促销条（`cn81 -> itn1 -> i6c1`）：
     * 两层 `LinearLayout` 嵌套且与含「复制」的标题行同属歌曲头部容器（`i6d1`），
     * 不依赖任何服务端下发的促销文案词表。
     */
    private fun tryHideStructuralPlayerMenuVipRow(tv: TextView, ctx: FeatureContext): Boolean {
        val inner = tv.parent as? android.widget.LinearLayout ?: return false
        val wrapper = inner.parent as? android.widget.LinearLayout ?: return false
        val header = wrapper.parent as? ViewGroup ?: return false
        if (inner.childCount > 8 || wrapper.childCount > 2) return false
        if (containsText(wrapper, COPY_TEXT) || !containsText(header, COPY_TEXT)) return false
        guard.registerBadgeId(inner.id)
        guard.hideBadge(inner, seenPlayerMenuVipPromo, "player menu VIP promo row", ctx.log)
        guard.registerBadgeId(wrapper.id)
        guard.hideBadge(wrapper, seenPlayerMenuVipPromo, "player menu VIP promo row", ctx.log)
        return true
    }

    private fun containsText(group: ViewGroup, target: String, depth: Int = 0): Boolean {
        if (depth > 3) return false
        for (i in 0 until group.childCount) {
            val child = group.getChildAt(i) ?: continue
            if (child is TextView && child.text?.toString()?.contains(target) == true) return true
            if (child is ViewGroup && containsText(child, target, depth + 1)) return true
        }
        return false
    }

    private fun insideClass(view: View, type: Class<*>, maxDepth: Int): Boolean {
        var cur: Any? = view
        var depth = 0
        while (cur is View && depth < maxDepth) {
            if (type.isInstance(cur)) return true
            cur = cur.parent
            depth++
        }
        return false
    }

    /** 该 `TextView` 是否属于付费强化条内部（只向上看几层，命中即止）。 */
    private fun insideFeeStrengthenBar(view: View, barType: Class<*>): Boolean =
        insideClass(view, barType, maxDepth = 5)

    private fun isListenPromptText(text: String): Boolean =
        text.contains("免费听歌权益") ||
            text.contains("剩余免费听歌时长") ||
            text.contains("赚更多时间")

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

    /**
     * 听书播放页左上角「限时会员优惠 / 特惠价续费 / 特惠价开通」胶囊。
     * 该视图为单一用途促销控件，重写 `setVisibility(int)` 参数为 `GONE`，保留宿主自身状态回调。
     */
    private fun installLBookTopVipGuide(ctx: FeatureContext) {
        val hookId = "vip.ui.lbookTopVipGuide"
        val viewCls = ctx.resolver.findClass(LBOOK_TOP_VIP_GUIDE_CLASS) ?: return
        val setVisibility = ctx.resolver.findExactVoid(viewCls, "setVisibility", Integer.TYPE)
        if (setVisibility == null) {
            ctx.hooks.reportLoss(hookId, "PlayerLBookVipOverdueTopGuideButtonView#setVisibility(int) not found")
            return
        }
        ctx.hooks.install(hookId, setVisibility, requireVoid = true) { chain ->
            if ((chain.args.getOrNull(0) as? Int) != View.GONE) {
                if (seenLBookTopVip.compareAndSet(false, true)) {
                    ctx.log.info("suppressed audiobook player top VIP guide (PlayerLBookVipOverdueTopGuideButtonView -> GONE)")
                }
                chain.proceed(arrayOf(View.GONE))
            } else {
                chain.proceed()
            }
        }
    }

    /**
     * 听书播放页中部「体验全新听书音效」引导条。
     * 复用 `PlayerTopEQView` 的正常音效标签，因此不隐藏整个视图，只在唯一签名的
     * `PlayerTopViewDelegate#H(boolean, String, boolean)` 入口拦截「体验全新听书音效」文案与动画。
     */
    private fun installLBookSoundEffectGuide(ctx: FeatureContext) {
        val hookId = "vip.ui.playerTopSoundEffectGuide"
        val delegateCls = ctx.resolver.findClass(PLAYER_TOP_VIEW_DELEGATE_CLASS) ?: return
        val b = java.lang.Boolean.TYPE
        val startGuide = ctx.resolver.findUniqueMethod(delegateCls) { m ->
            !Modifier.isStatic(m.modifiers) &&
                m.returnType == java.lang.Void.TYPE &&
                m.parameterCount == 3 &&
                m.parameterTypes[0] == b &&
                m.parameterTypes[1] == String::class.java &&
                m.parameterTypes[2] == b
        }
        if (startGuide == null) {
            ctx.hooks.reportLoss(hookId, "PlayerTopViewDelegate guide method (Z,String,Z)V not found")
            return
        }
        ctx.hooks.install(hookId, startGuide, requireVoid = true) { chain ->
            val label = chain.args.getOrNull(1) as? String
            if (label != null && label.contains("体验全新听书音效")) {
                if (seenLBookSoundEffectGuide.compareAndSet(false, true)) {
                    ctx.log.info("suppressed audiobook sound effect guide (${delegateCls.simpleName}#${startGuide.name})")
                }
                return@install null
            }
            chain.proceed()
        }
    }

    /**
     * 听书播放页右侧「仅需￥1」黄皮 VIP 按钮（`LBMoreStoryLayout` 内的 `this.G` 容器）。
     * `GlowImageView` 在全 APK 仅用于这一处按钮，挂载后向上 3 层定位外层 `LinearLayout`
     * 交由 [ViewVisibilityGuard] 固定为 `GONE`，避免依赖混淆类 `p80.e` 或写死资源 ID。
     */
    private fun installLBookRightVipEntry(ctx: FeatureContext) {
        val hookId = "vip.ui.lbookRightVipEntry"
        val glowCls = ctx.resolver.findClass(LBOOK_GLOW_IMAGE_VIEW_CLASS) ?: return
        val onAttached = ctx.resolver.findExactVoid(glowCls, "onAttachedToWindow")
        if (onAttached == null) {
            ctx.hooks.reportLoss(hookId, "GlowImageView#onAttachedToWindow() not found")
            return
        }
        ctx.hooks.install(hookId, onAttached, requireVoid = true) { chain ->
            val result = chain.proceed()
            val glow = chain.thisObject as? View
            val frame = glow?.parent as? android.widget.FrameLayout
            val inner = frame?.parent as? android.widget.LinearLayout
            val container = inner?.parent as? android.widget.LinearLayout
            if (container != null && container.childCount >= 2) {
                guard.registerBadgeId(container.id)
                guard.hideBadge(container, seenLBookRightVip, "audiobook player right VIP entry", ctx.log)
            }
            result
        }
    }

    /**
     * 本地歌曲/下载管理/已下载/失效歌曲等 5 个页面的加密歌曲 VIP 到期与续费提醒条
     * （「会员1天后过期，续费畅享N首VIP歌曲 / 立即续费」及同族 6 种文案分支）。
     *
     * 直接让 `EncryptSongBarDelegate#C()`（20.6.4–22.0.0 均为同名私有无参 `boolean` 闸门）返回 `false`，
     * 走宿主自身的隐藏分支 `J(false)` / `callback.c(false)`，不伪造任何会员状态或剩余天数。
     */
    private fun installEncryptSongBar(ctx: FeatureContext) {
        val hookId = "vip.ui.encryptSongBar"
        val delegateCls = ctx.resolver.findClass(ENCRYPT_SONG_BAR_DELEGATE_CLASS) ?: run {
            ctx.hooks.reportLoss(hookId, "$ENCRYPT_SONG_BAR_DELEGATE_CLASS not found")
            return
        }
        val gate = delegateCls.declaredMethods.firstOrNull { m ->
            !Modifier.isStatic(m.modifiers) &&
                Modifier.isPrivate(m.modifiers) &&
                m.returnType == java.lang.Boolean.TYPE &&
                m.parameterCount == 0 &&
                m.name == "C"
        }?.apply { isAccessible = true }
        if (gate == null) {
            ctx.hooks.reportLoss(hookId, "EncryptSongBarDelegate#C()Z not found")
            return
        }
        ctx.hooks.install(hookId, gate) { _ ->
            if (seenEncryptSongBar.compareAndSet(false, true)) {
                ctx.log.info("suppressed encrypt-song VIP bar (EncryptSongBarDelegate#${gate.name} -> false)")
            }
            false
        }
    }

    /**
     * 本地歌曲 / 下载管理 / 已下载页面底部「%d首本地/已下载歌曲可上传到云盘备份」推广条。
     *
     * 拦住 `MusicCloudBackUpDelegate` 唯一的 `public void (boolean, boolean)` 刷新展示入口
     * （`20.6.4` 为 `e0`、`22.0.x` 为 `b0`），`L()` 初始即为 `GONE`，同时省去后台 Rx 扫描。
     */
    private fun installCloudBackupBar(ctx: FeatureContext) {
        val hookId = "vip.ui.cloudBackupBar"
        val delegateCls = ctx.resolver.findClass(MUSIC_CLOUD_BACKUP_DELEGATE_CLASS) ?: run {
            ctx.hooks.reportLoss(hookId, "$MUSIC_CLOUD_BACKUP_DELEGATE_CLASS not found")
            return
        }
        val b = java.lang.Boolean.TYPE
        val refresh = ctx.resolver.findUniqueMethod(delegateCls) { m ->
            !Modifier.isStatic(m.modifiers) &&
                Modifier.isPublic(m.modifiers) &&
                m.returnType == java.lang.Void.TYPE &&
                m.parameterCount == 2 &&
                m.parameterTypes[0] == b &&
                m.parameterTypes[1] == b
        }
        if (refresh == null) {
            ctx.hooks.reportLoss(hookId, "MusicCloudBackUpDelegate public (Z,Z)V not found")
            return
        }
        ctx.hooks.install(hookId, refresh, requireVoid = true) { _ ->
            if (seenCloudBackupBar.compareAndSet(false, true)) {
                ctx.log.info("suppressed cloud backup promo bar (MusicCloudBackUpDelegate#${refresh.name})")
            }
            null
        }
    }

    /**
     * 歌曲「…」更多操作弹窗（`ListMoreDialog`）标题下方的会员促销条（`f0` / `h3_1`）：
     * 覆盖「老用户专享，3个月VIP仅18元 / 前往开通」、「升级至超级VIP可免费听此单曲」等。
     *
     * 按唯一无参实例方法 `() -> LinearLayout` 定位 `f0` getter（`20.6.4`–`22.0.0` 均唯一），
     * 在 `show()` 前后登记至 [ViewVisibilityGuard] 并置 `GONE`，前置拦截避免弹出闪烁。
     */
    private fun installListMorePromoBar(ctx: FeatureContext) {
        val hookId = "vip.ui.listMorePromoBar"
        val dialogCls = ctx.resolver.findClass(LIST_MORE_DIALOG_CLASS) ?: run {
            ctx.hooks.reportLoss(hookId, "$LIST_MORE_DIALOG_CLASS not found")
            return
        }
        val getPromoBar = ctx.resolver.findUniqueMethod(dialogCls) { m ->
            !Modifier.isStatic(m.modifiers) &&
                m.parameterCount == 0 &&
                m.returnType == android.widget.LinearLayout::class.java
        }
        val showMethod = ctx.resolver.findExactVoid(dialogCls, "show")
        if (getPromoBar == null || showMethod == null) {
            ctx.hooks.reportLoss(hookId, "ListMoreDialog promoBar getter or show() not found")
            return
        }

        fun hideBar(dialog: Any?) {
            val bar = runCatching { getPromoBar.invoke(dialog) as? View }.getOrNull() ?: return
            guard.registerBadgeId(bar.id)
            guard.hideBadge(bar, seenListMorePromoBar, "song more-menu VIP promo bar", ctx.log)
        }

        ctx.hooks.install(hookId, showMethod, requireVoid = true) { chain ->
            hideBar(chain.thisObject)
            val result = chain.proceed()
            hideBar(chain.thisObject)
            result
        }
    }

    /**
     * 「正在下载」页顶部的 VIP 下载加速提醒/到期续费条（`DownLoadingVipBar`）：
     * 覆盖「您的豪华VIP下载加速还有N天到期 / ¥1 续费」、「开通豪华VIP下载加速最高提升6倍」等全部 11 种文案。
     *
     * 拦截 `c()`（`20.6.4`–`22.0.0` 同名公有无参方法）直接置 `GONE` 并登记至 [ViewVisibilityGuard]，
     * 跳过曝光上报与文案渲染，不影响下载任务本身。
     */
    private fun installDownloadingVipBar(ctx: FeatureContext) {
        val hookId = "vip.ui.downloadingVipBar"
        val barCls = ctx.resolver.findClass(DOWNLOADING_VIP_BAR_CLASS) ?: run {
            ctx.hooks.reportLoss(hookId, "$DOWNLOADING_VIP_BAR_CLASS not found")
            return
        }
        val bindMethod = ctx.resolver.findExactVoid(barCls, "c")
        if (bindMethod == null) {
            ctx.hooks.reportLoss(hookId, "DownLoadingVipBar#c() not found")
            return
        }
        ctx.hooks.install(hookId, bindMethod, requireVoid = true) { chain ->
            val view = chain.thisObject as? View
            if (view != null) {
                guard.registerBadgeId(view.id)
                guard.hideBadge(view, seenDownloadingVipBar, "downloading VIP speedup bar", ctx.log)
            }
            null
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
                // 守卫按「此刻是否仍该藏」动态判断：文案改成非促销内容时自动放行。
                // 歌单页这条被 `installMenuListenPrompt` 钉死过一次（父容器进了
                // `boundBadges`，内容永远 GONE），不能再用静态布尔值做判据。
                guard.markFeeBanner(view) { v -> feeBannerKind(readText(v)) != null }
                val kind = feeBannerKind(readText(view))
                if (kind != null) {
                    collapseBarSlot(view)
                    val seen = when (kind) {
                        FeeBannerKind.CARRIER -> seenCarrierBanner
                        FeeBannerKind.VIP_SONG_COUNT -> seenVipSongCount
                        FeeBannerKind.LIMIT_TIME -> seenLimitTimeBanner
                    }
                    if (seen.compareAndSet(false, true)) {
                        ctx.log.info("suppressed fee banner: ${kind.name}")
                    }
                }
            }
            result
        }
    }

    /**
     * 把付费强化条连同它占的高度一起收掉。
     *
     * 歌单页这条是 `ui.a#W0` 加进 `ListView` 的**表头**，条自身 LP 被写死 30dp；
     * 而 `AbsListView` 的表头一旦按 30dp 测量过就**不会再收缩**（实测 `forceLayout`、
     * `invalidateViews`、把 LP 改成 0 都无效），只置 `GONE` 会留下 105px 空带，
     * 看起来就是「N 首歌曲」和第一首之间多一块。因此必须连 LP 高度一起归零，
     * 让表头从一开始就测量成 0。
     */
    private fun collapseBarSlot(bar: View) {
        val parent = bar.parent as? View
        if (parent != null && parent.layoutParams is AbsListView.LayoutParams) {
            val lp = bar.layoutParams
            if (lp != null && lp.height != 0) {
                lp.height = 0
                bar.layoutParams = lp
            }
        }
        if (bar.visibility != View.GONE) bar.visibility = View.GONE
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

        // 之前只拦了实时连接入口 `J(String)`；蓝牙耳机已连接状态冷启动/登录/回前台会走 `c0(String, DialogRequestStrategy)`，
        // 其他触发场景会走 `T(int, List, DialogRequestStrategy)`。两个实现类（`SoundEffectActivationDialogManager` 与
        // `IotGuideSSVIPManagerLog`）均为纯音效/IoT 推广弹窗，这里按唯一参数签名一并拦掉。
        val mgrCls = method.declaringClass
        val fromStart = ctx.resolver.findUniqueMethod(mgrCls) { m ->
            !Modifier.isStatic(m.modifiers) &&
                m.returnType == java.lang.Void.TYPE &&
                m.parameterCount == 2 &&
                m.parameterTypes[0] == String::class.java &&
                m.parameterTypes[1].name == DIALOG_REQUEST_STRATEGY_CLASS
        }
        if (fromStart != null) {
            ctx.hooks.install("$hookId.start", fromStart, requireVoid = true) { chain ->
                ctx.log.info(
                    "suppressed bluetooth/3D startup promo dialog (Mgr#${fromStart.name} -> return, source=[${chain.args.getOrNull(0)}])"
                )
                null
            }
        } else {
            ctx.hooks.reportLoss("$hookId.start", "requestDialogFromStart(String, DialogRequestStrategy) not found")
        }

        val fromOther = ctx.resolver.findUniqueMethod(mgrCls) { m ->
            !Modifier.isStatic(m.modifiers) &&
                m.returnType == java.lang.Void.TYPE &&
                m.parameterCount == 3 &&
                m.parameterTypes[0] == Integer.TYPE &&
                m.parameterTypes[1] == List::class.java &&
                m.parameterTypes[2].name == DIALOG_REQUEST_STRATEGY_CLASS
        }
        if (fromOther != null) {
            ctx.hooks.install("$hookId.other", fromOther, requireVoid = true) { chain ->
                ctx.log.info(
                    "suppressed bluetooth/3D scene promo dialog (Mgr#${fromOther.name} -> return, scene=[${chain.args.getOrNull(0)}])"
                )
                null
            }
        } else {
            ctx.hooks.reportLoss("$hookId.other", "requestDialogFromOther(int, List, DialogRequestStrategy) not found")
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
        val stringFields = runner?.declaredFields
            ?.filter { !Modifier.isStatic(it.modifiers) && it.type == String::class.java }
            ?.onEach { it.isAccessible = true }
            .orEmpty()
        val run = runner?.let { ctx.resolver.findExactVoid(it, "run") }
        if (utils == null || cart == null || entity == null || options == null ||
            stringFields.isEmpty() || run == null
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
            val values = stringFields.mapNotNull { field ->
                runCatching { field.get(chain.thisObject) as? String }.getOrNull()
                    ?.takeIf { it.isNotEmpty() }
            }
            val viaActivity = KugouTargets.PlayerPromo.FEE_INTERCEPT_ACTIVITY in values
            val where = if (viaActivity) {
                KugouTargets.PlayerPromo.FEE_INTERCEPT_ACTIVITY
            } else {
                values.firstOrNull().orEmpty()
            }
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

    private enum class FeeBannerKind { CARRIER, VIP_SONG_COUNT, LIMIT_TIME }

    private fun feeBannerKind(text: String): FeeBannerKind? {
        return when {
            isCarrierPromo(text) -> FeeBannerKind.CARRIER
            VIP_SONG_COUNT.containsMatchIn(text) -> FeeBannerKind.VIP_SONG_COUNT
            // 「剩余版权收听时间1478:36」「赚金币时间」：歌单/播放页顶部同一条付费强化条的另两种形态。
            LIMIT_TIME_MARKERS.any { it in text } -> FeeBannerKind.LIMIT_TIME
            else -> null
        }
    }

    private fun isCarrierPromo(text: String): Boolean =
        ("运营商" in text || "移动积分" in text || "联通积分" in text || "电信积分" in text) &&
            "会员" in text && ("积分" in text || "领会员" in text)

    private companion object {
        const val PLAYER_SCROLL_MENU_CLASS =
            "com.kugou.android.app.player.domain.menu.PlayerScrollMenu"
        const val KG_MUSIC_WRAPPER_CLASS =
            "com.kugou.framework.service.entity.KGMusicWrapper"
        const val SINGLE_BUY_TEXT = "单曲购买"
        const val COPY_TEXT = "复制"
        const val PERMANENT_PLAY_TEXT = "可永久播放"
        const val PLAYER_LISTEN_PANEL_CLASS = "com.kugou.android.app.player.musicpkg.PlayerListenPanel"
        const val LBOOK_TOP_VIP_GUIDE_CLASS =
            "com.kugou.android.app.player.domain.func.title.PlayerLBookVipOverdueTopGuideButtonView"
        const val PLAYER_TOP_VIEW_DELEGATE_CLASS =
            "com.kugou.android.app.player.domain.func.view.PlayerTopViewDelegate"
        const val LBOOK_GLOW_IMAGE_VIEW_CLASS =
            "com.kugou.android.audiobook.novel.widget.GlowImageView"
        const val ENCRYPT_SONG_BAR_DELEGATE_CLASS =
            "com.kugou.android.common.delegate.EncryptSongBarDelegate"
        const val MUSIC_CLOUD_BACKUP_DELEGATE_CLASS =
            "com.kugou.android.common.delegate.musiccloud.MusicCloudBackUpDelegate"
        const val LIST_MORE_DIALOG_CLASS =
            "com.kugou.common.dialog8.ListMoreDialog"
        const val DOWNLOADING_VIP_BAR_CLASS =
            "com.kugou.android.download.downloading.DownLoadingVipBar"
        const val DIALOG_REQUEST_STRATEGY_CLASS =
            "com.kugou.android.app.eq.userattraction.DialogRequestStrategy"

        /** 防重入：置 GONE 会再次进入被 hook 的 `setVisibility`。 */
        val PENDANT_GUARD = ThreadLocal<Unit>()
        val PENDANT_OUTER_GUARD = ThreadLocal<Unit>()

        val VIP_SONG_COUNT = Regex(
            "含\\s*\\d+\\s*首\\s*(?:VIP|会员)歌曲[，,]\\s*(?:开通?会员享(?:全曲|完整版)|看广告可免费听)",
            RegexOption.IGNORE_CASE
        )

        /**
         * 付费强化条几种形态的文案锚点，均取自 20.9.2 真机 `FeeStrengthenBarView`：
         * - 「免费听歌权益剩余时长1466:47 … 赚更多时间 >」（歌单页表头，默认形态）
         * - 「剩余版权收听时间1478:36」
         * - 「赚金币时间」
         */
        val LIMIT_TIME_MARKERS = listOf("免费听歌权益", "版权收听时间", "赚金币时间")
    }
}
