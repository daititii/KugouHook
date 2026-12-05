package dev.kugou.kugouhook.features

import android.view.View
import dev.kugou.kugouhook.runtime.Feature
import dev.kugou.kugouhook.runtime.FeatureContext
import dev.kugou.kugouhook.targets.KugouTargets
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 歌单详情页头部的「歌单品味不错，用AI工具投稿赚赏金」投稿引导条。
 *
 * 原方案在页面切换后延迟 200/800/2000ms 扫树置 `GONE`，虽然能收掉行，但 `BannerRewardView#a`
 * 会先调 `RewardActionListener#onShow(46dp)` 展开头图高度，用户仍能看到弹出后再缩回的动画。
 *
 * 根因与前置拦截点（`20.6.4` / `20.8.8` / `20.9.2` 三版类与签名完全一致）：
 * - `BannerRewardView#a(View, Playlist, int count, RewardActionListener)` 在 `count < 15` 时
 *   根本不 inflate 布局，也不触发 `onShow(46dp)` 与曝光埋点，直接走宿主自带的
 *   `ViewUtils.h1(this.a, 8)` + `listener.onHide()`（将槽位 2 预留高度归 0）。
 * - 拦截该方法将第 3 个参数 `count` 改为 `0`，实现零动画、零布局展开、零闪烁前置屏蔽。
 */
class PlaylistAiSubmitPromoFeature : Feature {

    override val id = "playlist-ai-submit-promo"

    private val logged = AtomicBoolean()

    override fun install(ctx: FeatureContext) {
        val hookId = "vip.ui.playlistAiSubmitPromo"
        val owner = ctx.resolver.findClass(KugouTargets.PlaylistPromo.BANNER_REWARD_VIEW)
        val listener = ctx.resolver.findClass(KugouTargets.PlaylistPromo.BANNER_REWARD_LISTENER)
        if (owner == null || listener == null) {
            ctx.hooks.reportLoss(hookId, "${KugouTargets.PlaylistPromo.BANNER_REWARD_VIEW} not found")
            return
        }

        val bind = ctx.resolver.findUniqueMethod(owner) { m ->
            !Modifier.isStatic(m.modifiers) &&
                m.returnType == Void.TYPE &&
                m.parameterCount == 4 &&
                m.parameterTypes[0] == View::class.java &&
                m.parameterTypes[2] == Int::class.javaPrimitiveType &&
                m.parameterTypes[3] == listener
        }
        if (bind == null) {
            ctx.hooks.reportLoss(hookId, "BannerRewardView#a(View,Playlist,int,Listener) not matched")
            return
        }

        ctx.hooks.install(hookId, bind, requireVoid = true) { chain ->
            val args = chain.args
            val count = args.getOrNull(2) as? Int ?: 0
            if (count >= SHOW_THRESHOLD && logged.compareAndSet(false, true)) {
                ctx.log.info(
                    "suppressed playlist AI-submit reward banner before show " +
                        "(BannerRewardView#${bind.name} count=$count -> 0)"
                )
            }
            chain.proceed(arrayOf(args.getOrNull(0), args.getOrNull(1), 0, args.getOrNull(3)))
        }
    }

    private companion object {
        const val SHOW_THRESHOLD = 15
    }
}
