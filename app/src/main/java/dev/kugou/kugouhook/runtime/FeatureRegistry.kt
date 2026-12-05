package dev.kugou.kugouhook.runtime

import dev.kugou.kugouhook.features.AutoClaimFeature
import dev.kugou.kugouhook.features.CommentAdFeature
import dev.kugou.kugouhook.features.FavBannerCarouselFeature
import dev.kugou.kugouhook.features.FeedAdFeature
import dev.kugou.kugouhook.features.HomeExtraAdSlotsFeature
import dev.kugou.kugouhook.features.HomeFreeListenButtonFeature
import dev.kugou.kugouhook.features.HomePromoFeature
import dev.kugou.kugouhook.features.HomeRefreshTipFeature
import dev.kugou.kugouhook.features.LBookCardPromoFeature
import dev.kugou.kugouhook.features.MineBannerFeature
import dev.kugou.kugouhook.features.MineExtraAdSlotsFeature
import dev.kugou.kugouhook.features.MineFreeListenCardFeature
import dev.kugou.kugouhook.features.MinePromoFeature
import dev.kugou.kugouhook.features.MiniBarContactFeature
import dev.kugou.kugouhook.features.PlayerAdFeature
import dev.kugou.kugouhook.features.PlayerCtrlTextEntryFeature
import dev.kugou.kugouhook.features.PlayerExtraSlotsFeature
import dev.kugou.kugouhook.features.PlayerPromoFeature
import dev.kugou.kugouhook.features.PlaylistAiRecommendFeature
import dev.kugou.kugouhook.features.PlaylistAiSubmitPromoFeature
import dev.kugou.kugouhook.features.PopupAndPendantAdFeature
import dev.kugou.kugouhook.features.SearchAdFeature
import dev.kugou.kugouhook.features.SidebarWebPromoFeature
import dev.kugou.kugouhook.features.SingerPageBannerFeature
import dev.kugou.kugouhook.features.SplashAdFeature
import dev.kugou.kugouhook.features.SplashGateFeature
import dev.kugou.kugouhook.features.UpdatePromptFeature
import dev.kugou.kugouhook.features.VanityNumberGuideFeature
import dev.kugou.kugouhook.features.ViewVisibilityGuard
import dev.kugou.kugouhook.probes.BrowseProbeFeature
import dev.kugou.kugouhook.probes.RewardProbeFeature
import dev.kugou.kugouhook.probes.SlotProbeFeature
import dev.kugou.kugouhook.probes.UiProbeFeature

/**
 * 声明式装配中心：每次包就绪时创建全新 Feature 实例，按类别和版本策略逐条隔离安装。
 */
object FeatureRegistry {

    fun createFeatures(): List<Feature> {
        val visibilityGuard = ViewVisibilityGuard()
        return listOf(
            // Core features
            FeedAdFeature(),
            MineBannerFeature(),
            SplashAdFeature(),
            SplashGateFeature(),
            CommentAdFeature(),
            PlayerAdFeature(),
            UpdatePromptFeature(),
            AutoClaimFeature(),
            HomePromoFeature(visibilityGuard),
            MinePromoFeature(visibilityGuard),
            PlayerPromoFeature(visibilityGuard),
            SearchAdFeature(),
            LBookCardPromoFeature(),
            VanityNumberGuideFeature(),
            MineFreeListenCardFeature(),
            SidebarWebPromoFeature(),
            SingerPageBannerFeature(),
            PlaylistAiSubmitPromoFeature(),
            PlaylistAiRecommendFeature(),
            FavBannerCarouselFeature(),
            HomeFreeListenButtonFeature(visibilityGuard),
            HomeRefreshTipFeature(),
            MiniBarContactFeature(),
            PlayerCtrlTextEntryFeature(),
            PlayerExtraSlotsFeature(),
            PopupAndPendantAdFeature(),
            HomeExtraAdSlotsFeature(),
            MineExtraAdSlotsFeature(),
            // Probes
            UiProbeFeature(),
            RewardProbeFeature(),
            BrowseProbeFeature(),
            SlotProbeFeature(),
        )
    }

    fun installAll(ctx: FeatureContext) {
        for (feature in createFeatures()) {
            if (feature.requiresAuditedVersion && !ctx.isAuditedVersion) {
                ctx.log.info("skip ${feature.id}: unsupported host version ${ctx.hostVersionCode}")
                continue
            }
            if (!feature.isEnabled(ctx)) {
                ctx.log.info("${feature.id} disabled")
                continue
            }
            val startNs = System.nanoTime()
            runCatching { feature.install(ctx) }
                .onSuccess {
                    val elapsedMs = (System.nanoTime() - startNs) / 1_000_000
                    ctx.log.debug("feature ${feature.id} [${feature.category}] finished in ${elapsedMs}ms")
                }
                .onFailure { ctx.log.error("${feature.id} failed", it) }
        }
    }
}
