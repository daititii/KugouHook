package dev.kugou.kugouhook.features

import dev.kugou.kugouhook.runtime.Feature
import dev.kugou.kugouhook.runtime.FeatureContext
import dev.kugou.kugouhook.runtime.HostProfile
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 清理「我喜欢」「最近播放」顶部歌单列表前的轮播横幅槽位（20.8.8 `pe2.d1` / 20.6.4 `w92.f`）。
 *
 * 在 20.8.8 中，`FavAudioBannerDelegate`（`pe2.j`）与 `RecentAgentBanner`（`pe2.r2`）
 * 共用 `pe2.d1` 将最多四类条幅放进同一个 `ViewFlipper`（`height = 157px`）插进歌单头部：
 * - `VIP`：`FrameLayout` 包裹的 `FeeStrengthenBarView`（原 `vip.ui.feeBanner` 只隐藏了内层，外层仍占空框）；
 * - `AIK`：AI 一键翻唱推广条；
 * - `RADAR`：红心雷达推广条；
 * - `AGENT`：蓝宠唤醒推广条（`听听收藏夹里...的歌 / 一键播放` 等，来自 `/searchnofocus/v1/favor_carousel`）。
 *
 * 传给 `pe2.d1#t(List)` 空列表时：若尚未创建 `ViewFlipper` 则直接跳过不创建/不插入；
 * 若已存在则清空子视图并 `View.GONE`，同步停掉轮播并彻底消除空白占位框。
 * 同时关闭 `pe2.i2#a()`（`"TMEAB0Myfavorite0agentban"`），省掉无效的 `/v1/favor_carousel` 请求。
 * 在 20.6.4（无 `pe2.d1` / `Agent`）上则由 `w92.f#a(FeeStrengthenBarView, boolean)` 拦截 `AIK`/`RADAR`。
 */
class FavBannerCarouselFeature : Feature {

    override val id = "fav-banner-carousel"

    private val seenCarousel = AtomicBoolean()
    private val seenAgentAb = AtomicBoolean()
    private val seenLegacy = AtomicBoolean()

    override fun install(ctx: FeatureContext) {
        val carouselMethod = ctx.symbols.favBannerCarouselMethod?.resolve(ctx.resolver)
        if (carouselMethod != null) {
            ctx.hooks.install("vip.ui.favBannerCarousel", carouselMethod, requireVoid = true) { chain ->
                val entries = chain.args.getOrNull(0) as? List<*>
                if (!entries.isNullOrEmpty()) {
                    if (seenCarousel.compareAndSet(false, true)) {
                        ctx.log.info(
                            "cleared fav/recent banner carousel " +
                                "(${carouselMethod.declaringClass.simpleName}#${carouselMethod.name} " +
                                "${entries.size} -> 0)"
                        )
                    }
                    chain.proceed(arrayOf(Collections.emptyList<Any>()))
                } else {
                    chain.proceed()
                }
            }
        } else {
            if (ctx.profile != HostProfile.V20649) {
                ctx.hooks.reportLoss(
                    "vip.ui.favBannerCarousel",
                    "favBannerCarouselMethod not resolved (${ctx.symbols.summary()})"
                )
            }
            installLegacyBannerDelegate(ctx)
        }

        val agentAbMethod = ctx.symbols.favAgentAbMethod?.resolve(ctx.resolver)
        if (agentAbMethod != null) {
            ctx.hooks.install("vip.ui.favAgentCarouselAb", agentAbMethod) {
                if (seenAgentAb.compareAndSet(false, true)) {
                    ctx.log.info(
                        "disabled fav/recent agent carousel AB " +
                            "(${agentAbMethod.declaringClass.simpleName}#${agentAbMethod.name} -> false)"
                    )
                }
                false
            }
        } else if (ctx.profile != HostProfile.V20649) {
            ctx.hooks.reportLoss(
                "vip.ui.favAgentCarouselAb",
                "favAgentAbMethod not resolved (${ctx.symbols.summary()})"
            )
        }
    }

    private fun installLegacyBannerDelegate(ctx: FeatureContext) {
        val hookId = "vip.ui.favBannerSetupLegacy"
        val setup = ctx.symbols.favBannerSetupMethod?.resolve(ctx.resolver)
        if (setup == null) {
            ctx.hooks.reportLoss(hookId, "favBannerSetupMethod not resolved (${ctx.symbols.summary()})")
            return
        }
        ctx.hooks.install(hookId, setup, requireVoid = true) {
            if (seenLegacy.compareAndSet(false, true)) {
                ctx.log.info(
                    "suppressed legacy fav banner delegate " +
                        "(${setup.declaringClass.simpleName}#${setup.name})"
                )
            }
            null
        }
    }
}
