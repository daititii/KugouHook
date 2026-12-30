package dev.kugou.kugouhook.runtime

import dev.kugou.kugouhook.features.AutoClaimFeature
import dev.kugou.kugouhook.features.CommentAdFeature
import dev.kugou.kugouhook.features.FavBannerCarouselFeature
import dev.kugou.kugouhook.features.FeedAdFeature
import dev.kugou.kugouhook.features.HomeExtraAdSlotsFeature
import dev.kugou.kugouhook.features.HomeFreeListenButtonFeature
import dev.kugou.kugouhook.features.HomePromoFeature
import dev.kugou.kugouhook.features.HomeRefreshTipFeature
import dev.kugou.kugouhook.features.HomeTabCustomGuardFeature
import dev.kugou.kugouhook.features.InAppNotificationPromoFeature
import dev.kugou.kugouhook.features.PerformanceGuideBannerFeature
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
import dev.kugou.kugouhook.features.SeamlessLoopUiFeature
import dev.kugou.kugouhook.features.SidebarWebPromoFeature
import dev.kugou.kugouhook.features.SingerPageBannerFeature
import dev.kugou.kugouhook.features.SplashAdFeature
import dev.kugou.kugouhook.features.SplashGateFeature
import dev.kugou.kugouhook.features.UpdatePromptFeature
import dev.kugou.kugouhook.features.VanityNumberGuideFeature
import dev.kugou.kugouhook.features.VideoVipCardFeature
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
            VideoVipCardFeature(),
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
            InAppNotificationPromoFeature(),
            PerformanceGuideBannerFeature(),
            HomeTabCustomGuardFeature(),
            SeamlessLoopUiFeature(),
            // Probes
            UiProbeFeature(),
            RewardProbeFeature(),
            BrowseProbeFeature(),
            SlotProbeFeature(),
        )
    }

    /**
     * 逐条隔离装配，并在装配后用 [HostBaseline] 对账。
     *
     * **这里刻意不读宿主版本号做任何分支判断。** 早先靠 `HostProfile.V20649` 之类判断
     * "这个功能是不是新版本才有"，效果是每升一个宿主版本都得回来补一条，补错还会把真回归静音。
     * 现在改成：装上了什么就记什么，下一轮同一版本拿它当基线对账，丢失的当场报出来。
     */
    fun installAll(ctx: FeatureContext, baseline: HostBaseline) {
        val expected = baseline.expectedFor(ctx.hostVersionCode)
        val features = createFeatures()
        val enabled = LinkedHashSet<String>()
        val installed = LinkedHashSet<String>()

        for (feature in features) {
            if (!feature.isEnabled(ctx)) {
                ctx.log.info("${feature.id} disabled")
                continue
            }
            enabled += feature.id
            val installedBefore = ctx.hooks.installedCount()
            val startNs = System.nanoTime()
            ctx.hooks.beginFeature(feature.id)
            try {
                runCatching { feature.install(ctx) }
                    .onSuccess {
                        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000
                        ctx.log.debug(
                            "feature ${feature.id} [${feature.category}] finished in ${elapsedMs}ms"
                        )
                    }
                    .onFailure { ctx.log.error("${feature.id} failed", it) }
            } finally {
                ctx.hooks.endFeature()
            }
            if (ctx.hooks.installedCount() > installedBefore) {
                installed += feature.id
            } else if (feature.category == FeatureCategory.CORE) {
                // 一条 hook 都没装上：要么这个宿主版本没这个入口，要么真的破了。
                ctx.log.info("feature ${feature.id}: no hooks on host ${ctx.hostVersionCode}")
            }
        }

        // 只在拿到过符号缓存的那一轮对账并落盘：首启符号未就绪时全体装不上，
        // 这时候写基线会把"暂时没装上"记成"本来就该没有"，之后真破了反而静音。
        if (!ctx.hasSymbols) {
            ctx.log.info("host baseline not updated (symbols not ready): ${baseline.describe(ctx.hostVersionCode)}")
            return
        }

        if (ctx.flags.list(Flags.HOOKS_OFF).isNotEmpty() || ctx.hooks.hasSuppressed()) {
            ctx.log.info("host baseline not updated (hooks.off active): ${baseline.describe(ctx.hostVersionCode)}")
            return
        }

        if (expected != null) {
            for (id in (expected intersect enabled) - installed) {
                ctx.log.warn(
                    "REGRESSION: feature $id installed no hooks on host ${ctx.hostVersionCode} " +
                        "(it worked before on this build)"
                )
            }
        }

        val disabled = features.map { it.id }.filterTo(LinkedHashSet()) { it !in enabled }
        baseline.record(ctx.hostVersionCode, installed)
        ctx.log.info(
            "host baseline updated (${baseline.describe(ctx.hostVersionCode)}): " +
                "features=${installed.size}/${enabled.size} enabled (disabled=${disabled.size})"
        )
    }
}
