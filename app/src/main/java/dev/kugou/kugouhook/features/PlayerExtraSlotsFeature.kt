package dev.kugou.kugouhook.features

import dev.kugou.kugouhook.runtime.Feature
import dev.kugou.kugouhook.runtime.FeatureContext
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 清理播放页其余 CPM 广告字段：`play_banner`（播放页顶部弹出横幅）与 `playpage_link`（播放页链接卡）。
 *
 * 与 `PlayerAdFeature` 同一套模型载体 `PlayerIpAdResult`（PtcBaseEntity 不混淆字段），
 * 在 getter 层直接返回 `null`，避免任何空位控件插入与后续曝光上报。
 */
class PlayerExtraSlotsFeature : Feature {

    override val id = "player-extra-ad-slots"

    private val loggedBanner = AtomicBoolean()
    private val loggedLink = AtomicBoolean()

    override fun install(ctx: FeatureContext) {
        installNullGetter(ctx, "ad.play.banner", "getPlay_banner", loggedBanner, "play_banner")
        installNullGetter(ctx, "ad.play.pageLink", "getPlaypage_link", loggedLink, "playpage_link")
    }

    private fun installNullGetter(
        ctx: FeatureContext,
        hookId: String,
        methodName: String,
        seen: AtomicBoolean,
        slotName: String
    ) {
        val method = ctx.resolver.findMethod(PLAYER_IP_AD_RESULT, methodName)
        ctx.hooks.install(hookId, method) {
            if (seen.compareAndSet(false, true)) {
                ctx.log.info("blocked player slot $slotName ($methodName -> null)")
            }
            null
        }
    }

    private companion object {
        const val PLAYER_IP_AD_RESULT = "com.kugou.android.ads.model.bean.PlayerIpAdResult"
    }
}
