package dev.kugou.kugouhook.features

import android.view.ViewGroup
import dev.kugou.kugouhook.runtime.Feature
import dev.kugou.kugouhook.runtime.FeatureContext
import dev.kugou.kugouhook.targets.KugouTargets
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 搜索首页横幅广告屏蔽（仅对已审计版本生效）：跳过广告素材绑定，保留搜索历史与快捷入口容器。
 */
class SearchAdFeature : Feature {

    override val id = "search-ad"
    override val requiresAuditedVersion = true

    private val seen = AtomicBoolean()

    override fun install(ctx: FeatureContext) {
        val hookId = "ad.search.homeBanner"
        val fragment = ctx.resolver.findClass(KugouTargets.SearchAd.SEARCH_MAIN_FRAGMENT)
        val ad = ctx.resolver.findClass(KugouTargets.SearchAd.SEARCH_BANNER_AD)
        val slot = fragment?.let {
            ctx.resolver.findDeclaredField(it, KugouTargets.SearchAd.SEARCH_SLOT_FIELD)
        }?.takeIf { ViewGroup::class.java.isAssignableFrom(it.type) }
        if (fragment == null || ad == null || slot == null) {
            ctx.hooks.reportLoss(hookId, "search banner callback or container not found")
            return
        }
        val bindMethod = ctx.resolver.findExactVoid(
            fragment,
            KugouTargets.SearchAd.SEARCH_BIND_METHOD,
            ad,
            ad,
            ad
        )
        ctx.hooks.install(hookId, bindMethod, requireVoid = true) { chain ->
            val page = slot.get(chain.thisObject) as? ViewGroup
            if (page?.id != KugouTargets.SearchAd.SEARCH_HOME_CONTENT_ID || chain.args.all { it == null }) {
                chain.proceed()
            } else {
                // q0 同时承载历史记录和快捷入口，只跳过广告绑定，不隐藏容器。
                if (seen.compareAndSet(false, true)) ctx.log.info("blocked search home banner material")
                null
            }
        }
    }
}
