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
    private val seenListenPrompt = AtomicBoolean()
    private val seenPendant = AtomicBoolean()
    private val seenMenuPrompt = AtomicBoolean()

    override fun install(ctx: FeatureContext) {
        guard.ensureInstalled(ctx)
        installMiniPlayerPrompt(ctx)
        installFeeBanner(ctx)
        installSpecialHeaderAd(ctx)
        installBluetoothPromo(ctx)
        installQueueVipBanner(ctx)
        installPlaybarTrialLabel(ctx)
        installPlaybackPurchasePrompt(ctx)
        installListenPromptBar(ctx)
        installFreeModePendant(ctx)
        installMenuListenPrompt(ctx)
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
    private fun installFreeModePendant(ctx: FeatureContext) {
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

        installPendantInnerVisibility(ctx)

        // 拖动：x0() 给整个外壳装 OnTouchListener，挂件因此能被拖着走。
        // 清掉它，并同时撤掉所有点击监听，避免外壳"看不见但能点"。
        val touch = ctx.resolver.findExactVoid(
            widget,
            KugouTargets.PlayerPromo.PLAYER_PENDANT_TOUCH_METHOD
        )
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

        // 兜底：外壳自身的触摸入口也拦掉。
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
            KugouTargets.PlayerPromo.LISTEN_PROMPT_BIND_METHOD,
            View::class.java
        )
        ctx.hooks.install("$hookId.bind", bind, requireVoid = true) { chain ->
            val result = chain.proceed()
            hideBound(chain.thisObject)
            result
        }

        val show = ctx.resolver.findExactVoid(delegate, KugouTargets.PlayerPromo.LISTEN_PROMPT_SHOW_METHOD)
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
        /** 防重入：置 GONE 会再次进入被 hook 的 `setVisibility`。 */
        val PENDANT_GUARD = ThreadLocal<Unit>()

        val VIP_SONG_COUNT = Regex(
            "含\\s*\\d+\\s*首\\s*(?:VIP|会员)歌曲[，,]\\s*(?:开通?会员享(?:全曲|完整版)|看广告可免费听)",
            RegexOption.IGNORE_CASE
        )
    }
}
