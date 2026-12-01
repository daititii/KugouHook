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
 * 播放页、歌单页与迷你播放栏的会员促销与拦截层清理：
 * - 跨版本（Tier 1/2/3）：`vip.ui.feeBanner`、`vip.ui.specialHeaderAd`、`vip.ui.bluetoothPromo`、
 *   `vip.ui.playbackPurchasePrompt`、`vip.ui.freeModePendant`、`vip.ui.playerPendant.touch`/`.intercept`、
 *   `vip.ui.listenPromptBar`、`vip.ui.playbarTrialLabel`、`vip.ui.queueVipBanner`、`vip.ui.menuListenPrompt`
 * - 仅已审计版本：`vip.ui.miniPlayerPrompt`、`vip.ui.playerPendant` 外壳字段绑定
 */
class PlayerPromoFeature(
    private val guard: ViewVisibilityGuard
) : Feature {

    override val id = "player-promo"

    private val seenBar = AtomicBoolean()
    private val seenCarrierBanner = AtomicBoolean()
    private val seenVipSongCount = AtomicBoolean()
    private val seenSpecialHeaderAd = AtomicBoolean()
    private val seenBluetoothPromo = AtomicBoolean()
    private val seenQueueBanner = AtomicBoolean()
    private val seenTrialLabel = AtomicBoolean()
    private val seenBroadcast = AtomicBoolean()
    private val seenActivity = AtomicBoolean()
    private val seenListenPrompt = AtomicBoolean()
    private val seenPendant = AtomicBoolean()
    private val seenMenuPrompt = AtomicBoolean()

    override fun install(ctx: FeatureContext) {
        installFeeBanner(ctx)
        installSpecialHeaderAd(ctx)
        installBluetoothPromo(ctx)
        installPlaybackPurchasePrompt(ctx)
        installPendantInnerAndTouch(ctx)
        installPlaybarTrialLabel(ctx)
        installListenPromptBar(ctx)

        if (ctx.isAuditedVersion) {
            guard.ensureInstalled(ctx)
            installPendantOuterBind(ctx)
            installMiniPlayerPrompt(ctx)
            installQueueVipBanner(ctx)
            installMenuListenPrompt(ctx)
        } else {
            guard.ensureInstalled(ctx)
            installPendantCanShowBlock(ctx)
            installQueueVipBannerCrossVersion(ctx)
            installMenuListenPromptCrossVersion(ctx)
        }
    }

    /**
     * 非审计版本的播放页挂件：直接让 `canShow()` 返回 false。
     *
     * 实测外壳是独立悬窗（layout 只含 pill/pager/×），`canShow()` 是
     * `PlayerFreeModeWidgetUtils` 每次 `WindowManager.addView` 之前的唯一闸门，
     * 拦在这里窗口根本不会挂上去，比压子 View 干净得多。
     * 再用 `setVisibility(int)` 兜一层：任何试图让它 VISIBLE 的调用都不执行。
     *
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

    /** 非审计版本的播放队列会员推广横幅（20.8.8 的更新入口是 `K0(boolean)`）。 */
    private fun installQueueVipBannerCrossVersion(ctx: FeatureContext) {
        val hookId = "vip.ui.queueVipBanner"
        val owner = ctx.resolver.findClass(KugouTargets.PlayerPromo.QUEUE_LAYOUT)
        val bannerField = owner?.let {
            ctx.resolver.findDeclaredField(it, KugouTargets.PlayerPromo.QUEUE_BANNER_FIELD)
        }?.takeIf { View::class.java.isAssignableFrom(it.type) }
        val method = owner?.let {
            ctx.resolver.findExactVoid(
                it,
                KugouTargets.V20889.QUEUE_UPDATE_METHOD,
                Boolean::class.javaPrimitiveType!!
            )
        }
        if (owner == null || bannerField == null || method == null) {
            ctx.hooks.reportLoss(hookId, "queue promotion view not found")
            return
        }
        val bannerId = KugouTargets.V20889.QUEUE_VIP_BANNER_ID
        guard.registerBadgeId(bannerId)
        ctx.hooks.install(hookId, method, requireVoid = true) { chain ->
            val result = chain.proceed()
            val banner = bannerField.get(chain.thisObject) as? View
            guard.hideBadge(
                banner?.takeIf { it.id == bannerId },
                seenQueueBanner,
                "queue VIP banner",
                ctx.log
            )
            result
        }
    }

    /**
     * 非审计版本的「更多」菜单顶部提示条。
     *
     * 20.8.8 上它不在 `PlayerScrollMenu` 的窗口树里（`id/hwl1` 在 `rootView` 里找不到），
     * 之前按 `t2`/字段都不成立。改为在 `TextView#setText` 上按文案前缀识别：
     * 宿主把「免费听歌权益剩余时长…」写进这条专用提示行时，连同它的父行一起压掉。
     * 文案只在少数几个固定位置出现，过滤成本是一次 `contains`。
     */
    private fun installMenuListenPromptCrossVersion(ctx: FeatureContext) {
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

    /**
     * 播放页「更多」菜单顶部那条「免费听歌权益剩余时长 / 赚更多时间」
     * （`vip.ui.menuListenPrompt`）。
     *
     * 链路：`PlayerFragment.sX` → `PlayerMenuHandler.e4`
     * → `PlayerScrollMenu#setSongVIPInfo` → `a1(KGMusicWrapper, boolean)`。
     * `a1` 把 `he5.i#f()`（`FeePromptTextInfo.promptText`）写进字段 `I` 再显示。
     *
     * 只把 `I` 压成 GONE，菜单其它项照常。同样只动渲染，不碰计时与额度。
     */
    private fun installMenuListenPrompt(ctx: FeatureContext) {
        val hookId = "vip.ui.menuListenPrompt"
        val menu = ctx.resolver.findClass(KugouTargets.PlayerPromo.PLAYER_SCROLL_MENU)
        if (menu == null) {
            ctx.hooks.reportLoss(hookId, "PlayerScrollMenu not found")
            return
        }

        val promptFields = KugouTargets.PlayerPromo.PLAYER_SCROLL_MENU_PROMPT_FIELDS.mapNotNull { name ->
            ctx.resolver.findDeclaredField(menu, name)
                ?.takeIf { View::class.java.isAssignableFrom(it.type) }
                ?.let { name to it }
        }
        if (promptFields.isEmpty()) {
            ctx.hooks.reportLoss(hookId, "PlayerScrollMenu prompt fields not found")
            return
        }

        val wrapper = ctx.resolver.findClass(KugouTargets.PlayerPromo.KG_MUSIC_WRAPPER)
        val method = if (wrapper != null) {
            ctx.resolver.findExactVoid(
                menu,
                KugouTargets.PlayerPromo.PLAYER_SCROLL_MENU_VIP_INFO,
                wrapper,
                java.lang.Boolean.TYPE
            )
        } else null
        if (method == null) {
            ctx.hooks.reportLoss(hookId, "PlayerScrollMenu#a1 not found")
            return
        }

        ctx.hooks.install(hookId, method, requireVoid = true) { chain ->
            val result = chain.proceed()
            runCatching {
                val self = chain.thisObject
                var hidden = 0
                for ((_, field) in promptFields) {
                    val v = runCatching { field.get(self) as? View }.getOrNull() ?: continue
                    if (v.visibility != View.GONE) {
                        v.visibility = View.GONE
                        hidden++
                    }
                }
                if (hidden > 0 && seenMenuPrompt.compareAndSet(false, true)) {
                    ctx.log.info(
                        "hidden player menu listen prompt " +
                            "(${promptFields.joinToString(",") { it.first }} -> GONE)"
                    )
                }
            }
            result
        }
    }

    /**
     * 播放页右侧悬浮挂件（`vip.ui.playerPendant`）。
     *
     * **不能隐藏整个 `PlayerPendantWidgetX`**：实测那样做会把播放页封面的容器一起
     * 设成 GONE，封面褪成默认的蓝色底图（KUGOU MUSIC 圆盘）。
     *
     * 这个 widget 只是外壳，推广都在里面：
     * - 内层 `PlayerFreeModeContentViewX`（字段 `y`）：那圈蓝球、「免费听 剩余时长」，
     *   以及剩余一半时显示的「试听」和时间。
     * - 外壳自己还持有一套倒计时文案：`H`/`I` 两个 TextView 与 `J` 线性布局，
     *   由 `l(int)` 的展开动画写成「{time}后看广告 奖励{reward}分钟」。
     *
     * 所以只把 `y`/`H`/`I`/`J` 压成 GONE，外壳保持可见——封面因此不受影响。
     *
     * **只动渲染，不动状态**：计时与免费听额度由 `RewardAdFreeListenTimeManager`
     * 独立维护，隐藏这些 View 既不缩短可听时长，也不改变播放状态。
     */
    private fun installPendantOuterBind(ctx: FeatureContext) {
        val hookId = "vip.ui.playerPendant"
        val widget = ctx.resolver.findClass(KugouTargets.PlayerPromo.PLAYER_PENDANT)
        val bind = widget?.let {
            ctx.resolver.findExactVoid(
                it,
                KugouTargets.PlayerPromo.PLAYER_PENDANT_BIND_METHOD,
                View::class.java
            )
        }
        if (widget == null || bind == null) {
            ctx.hooks.reportLoss(hookId, "PlayerPendantWidgetX#S(View) not found")
            return
        }

        val promoFields = KugouTargets.PlayerPromo.PLAYER_PENDANT_PROMO_FIELDS.mapNotNull { name ->
            ctx.resolver.findDeclaredField(widget, name)
                ?.takeIf { View::class.java.isAssignableFrom(it.type) }
                ?.let { name to it }
        }

        ctx.hooks.install(hookId, bind, requireVoid = true) { chain ->
            val result = chain.proceed()
            runCatching {
                val self = chain.thisObject
                for ((_, field) in promoFields) {
                    val v = runCatching { field.get(self) as? View }.getOrNull() ?: continue
                    if (v.visibility != View.GONE) v.visibility = View.GONE
                }
            }
            result
        }
    }

    private fun installPendantInnerAndTouch(ctx: FeatureContext) {
        installPendantInnerVisibility(ctx)

        val widget = ctx.resolver.findClass(KugouTargets.PlayerPromo.PLAYER_PENDANT) ?: return
        val hookId = "vip.ui.playerPendant"
        val touch = ctx.symbols.pendantTouchMethod?.resolve(ctx.resolver) ?: if (ctx.isAuditedVersion) {
            ctx.resolver.findExactVoid(widget, KugouTargets.PlayerPromo.PLAYER_PENDANT_TOUCH_METHOD)
        } else null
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

    /**
     * 内层免费听页（`PlayerFreeModeContentViewX`）的可见性闸门。
     *
     * 那个 View 在 `PlayerPendantWidgetX#S(View)` 绑定时**还不存在**——
     * 它是在之后的 `i(boolean)` 里 new 出来、再 `setVisibility(0)` 挂上去的。
     * 所以只在 `S` 里压 GONE 没用（实测球会完整出现）。
     *
     * 这里直接对它的 `setVisibility(int)` 下钩：谁让它显示都改成 GONE。
     * 置 GONE 会再次进入本 hook，用 [PENDANT_GUARD] 挡住重入。
     */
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
     * 迷你播放栏上方那条引导条（`vip.ui.listenPromptBar`）。
     *
     * 实测它只有两种形态，且**都是付费引导**，没有中性信息：
     * 「免费听歌权益剩余时长…/赚更多时间」和「会员专属歌曲30秒试听中…/开通会员」。
     *
     * 先前只拦文本入口 `Z0(ne5.d)` 失败过——宿主会从别的路径把文案写回来，
     * 界面上反而换成了另一句推销文案。所以这里不碰文案，直接钉死**根容器**：
     * 绑定完成（`m0`）后就隐藏，并在每次 `w1()`（唯一显示入口）之后再隐藏一次，
     * 覆盖"先 setVisible 再改文案"的时序。
     *
     * 用到的字段名 `c` 来自 `m0` 内的 `this.c = p5.findViewById(id/ubt)`，
     * 隐藏的是这条提示条本身，不触碰播放器、计时器或免费听额度。
     */
    private fun installListenPromptBar(ctx: FeatureContext) {
        val hookId = "vip.ui.listenPromptBar"
        val delegate = ctx.resolver.findClass(KugouTargets.PlayerPromo.LISTEN_PROMPT_DELEGATE)
        val root = delegate?.let {
            ctx.resolver.findDeclaredField(it, KugouTargets.PlayerPromo.LISTEN_PROMPT_ROOT_FIELD)
        }?.takeIf { View::class.java.isAssignableFrom(it.type) }
        if (delegate == null || root == null) {
            ctx.hooks.reportLoss(hookId, "ListenPromptBarDelegate root view field not found")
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

        val bind = ctx.resolver.findExactVoid(
            delegate,
            if (ctx.isAuditedVersion) {
                KugouTargets.PlayerPromo.LISTEN_PROMPT_BIND_METHOD
            } else {
                KugouTargets.V20889.LISTEN_PROMPT_BIND_METHOD
            },
            View::class.java
        )
        ctx.hooks.install("$hookId.bind", bind, requireVoid = true) { chain ->
            val result = chain.proceed()
            hideBound(chain.thisObject)
            result
        }

        val show = ctx.symbols.listenPromptShowMethod?.resolve(ctx.resolver)
            ?: ctx.resolver.findExactVoid(
                delegate,
                if (ctx.isAuditedVersion) {
                    KugouTargets.PlayerPromo.LISTEN_PROMPT_SHOW_METHOD
                } else {
                    KugouTargets.V20889.LISTEN_PROMPT_SHOW_METHOD
                }
            )
        ctx.hooks.install("$hookId.show", show, requireVoid = true) { chain ->
            val result = chain.proceed()
            hideBound(chain.thisObject)
            result
        }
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
        val slot = (if (delegate != null && barViewType != null) {
            ctx.resolver.findUniqueFieldByType(delegate, barViewType)
        } else null) ?: if (ctx.isAuditedVersion && delegate != null) {
            ctx.resolver.findDeclaredField(delegate, KugouTargets.PlayerPromo.FEE_STRENGTHEN_SLOT_FIELD)
                ?.takeIf { ViewGroup::class.java.isAssignableFrom(it.type) }
        } else null

        val marqueeType = ctx.resolver.findClass(KugouTargets.PlayerPromo.MARQUEE_TEXT_VIEW)
        val copyField = if (delegate != null && marqueeType != null) {
            ctx.resolver.findUniqueFieldByType(delegate, marqueeType)
        } else null

        if (slot == null || method == null || (copyField == null && !ctx.isAuditedVersion)) {
            ctx.hooks.reportLoss(hookId, "fee banner method or view fields not found")
            return
        }
        guard.ensureInstalled(ctx)

        ctx.hooks.install(hookId, method) { chain ->
            val result = chain.proceed()
            val self = chain.thisObject
            val view = (slot.get(self) as? ViewGroup)?.takeIf {
                !ctx.isAuditedVersion || it.id == KugouTargets.PlayerPromo.FEE_BANNER_ID
            }
            if (result == true && view != null) {
                val readText: (View) -> String = { banner ->
                    val tv = (copyField?.get(self) as? TextView)
                        ?: if (ctx.isAuditedVersion) {
                            banner.findViewById<TextView>(KugouTargets.PlayerPromo.FEE_BANNER_COPY_ID)
                        } else null
                    tv?.text?.toString().orEmpty()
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
        val resolved = ctx.symbols.specialHeaderCloseMethod?.resolve(ctx.resolver)
        val method = resolved ?: if (ctx.isAuditedVersion) {
            ctx.resolver.findClass(KugouTargets.PlayerPromo.SPECIAL_HEADER_MANAGER)?.let { manager ->
                ctx.resolver.findExactMethod(
                    manager,
                    Boolean::class.javaPrimitiveType!!,
                    KugouTargets.PlayerPromo.SPECIAL_HEADER_CLOSE_FLAG
                )
            }
        } else null
        if (method == null) {
            ctx.hooks.reportLoss(hookId, "SpecialHeaderAdManager close flag method not found")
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
        val resolved = ctx.symbols.bluetoothPromoMethod?.resolve(ctx.resolver)
        val method = resolved ?: if (ctx.isAuditedVersion) {
            ctx.resolver.findClass(KugouTargets.PlayerPromo.BT_AGGREGATION_MGR)?.let { mgr ->
                ctx.resolver.findExactVoid(mgr, KugouTargets.PlayerPromo.BT_PROMO_METHOD, String::class.java)
            }
        } else null
        if (method == null) {
            ctx.hooks.reportLoss(hookId, "SoundEffectAndIotDialogAggregationMgr promo method not found")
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
        val ownerName = if (ctx.isAuditedVersion) {
            KugouTargets.PlayerPromo.PLAYBAR_OWNER
        } else {
            KugouTargets.V20889.PLAYBAR_OWNER
        }
        val methodName = if (ctx.isAuditedVersion) {
            KugouTargets.PlayerPromo.PLAYBAR_TRIAL_METHOD
        } else {
            KugouTargets.V20889.PLAYBAR_TRIAL_METHOD
        }
        val labelId = if (ctx.isAuditedVersion) {
            KugouTargets.PlayerPromo.PLAYBAR_TRIAL_LABEL_ID
        } else {
            KugouTargets.V20889.PLAYBAR_TRIAL_LABEL_ID
        }
        val owner = ctx.resolver.findClass(ownerName)
        val long = Long::class.javaPrimitiveType!!
        val method = owner?.let {
            ctx.resolver.findExactMethod(
                it,
                Boolean::class.javaPrimitiveType!!,
                methodName,
                long,
                long,
                long
            )
        }
        val slot = owner?.let {
            ctx.resolver.findDeclaredField(it, KugouTargets.PlayerPromo.PLAYBAR_TRIAL_FIELD)
        }?.takeIf { TextView::class.java.isAssignableFrom(it.type) }
        if (owner == null || method == null || slot == null) {
            ctx.hooks.reportLoss(hookId, "playbar trial label not found")
            return
        }
        ctx.hooks.install(hookId, method) { chain ->
            val result = chain.proceed()
            val label = slot.get(chain.thisObject) as? TextView
            val text = label?.text?.toString().orEmpty()
            // id 逐版本漂移，文案是这条专用标签的稳定特征，两者任一命中即认。
            val isTrialLabel = label != null && (
                label.id == labelId ||
                    text.contains("剩余免费听歌时长") ||
                    text.contains("续时长") ||
                    text.contains("免费听歌权益")
                )
            guard.hideOnce(if (isTrialLabel) label else null, seenTrialLabel, "playbar trial label", ctx.log)
            result
        }
    }

    private fun installPlaybackPurchasePrompt(ctx: FeatureContext) {
        val hookId = "vip.ui.playbackPurchasePrompt"
        val utils = ctx.resolver.findClass(KugouTargets.PlayerPromo.FEE_FRONT_UTILS)
        val runnerName = ctx.symbols.feeFrontRunnerClass
            ?: if (ctx.isAuditedVersion) KugouTargets.PlayerPromo.FEE_FRONT_RUNNER else null
        val runner = runnerName?.let { ctx.resolver.findClass(it) }
        val cart = ctx.resolver.findClass(KugouTargets.PlayerPromo.SHOPPING_CART)
        val entity = ctx.resolver.findClass(KugouTargets.PlayerPromo.FEE_FRONT_ENTITY)
        val options = ctx.resolver.findClass(KugouTargets.PlayerPromo.FEE_FRONT_OPTIONS)
        val target = runner?.let { r ->
            ctx.resolver.findDeclaredField(r, KugouTargets.PlayerPromo.FEE_FRONT_TARGET_FIELD)
                ?.takeIf { it.type == String::class.java }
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
        /** 防重入：置 GONE 会再次进入被 hook 的 `setVisibility`。 */
        val PENDANT_GUARD = ThreadLocal<Unit>()
        val PENDANT_OUTER_GUARD = ThreadLocal<Unit>()

        val VIP_SONG_COUNT = Regex(
            "含\\s*\\d+\\s*首\\s*(?:VIP|会员)歌曲[，,]\\s*(?:开通?会员享(?:全曲|完整版)|看广告可免费听)",
            RegexOption.IGNORE_CASE
        )
    }
}
