package dev.kugou.kugouhook.features

import android.view.ViewGroup
import dev.kugou.kugouhook.runtime.Feature
import dev.kugou.kugouhook.runtime.FeatureContext
import dev.kugou.kugouhook.targets.KugouTargets
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 搜索首页横幅广告屏蔽（Tier 2 纯反射签名唯一匹配）：
 * 在 `SearchMainFragment` 上定位唯一 3 参 `BannerAdPresenter$s` 的 void 绑定方法，跳过广告素材绑定，
 * 不隐藏容器本身，保留搜索历史与快捷入口。
 */
class SearchAdFeature : Feature {

    override val id = "search-ad"

    private val seen = AtomicBoolean()

    override fun install(ctx: FeatureContext) {
        val hookId = "ad.search.homeBanner"
        val fragment = ctx.resolver.findClass(KugouTargets.SearchAd.SEARCH_MAIN_FRAGMENT)
        val ad = ctx.resolver.findClass(KugouTargets.SearchAd.SEARCH_BANNER_AD)
        if (fragment == null || ad == null) {
            ctx.hooks.reportLoss(hookId, "SearchMainFragment or BannerAdPresenter\$s not found")
            return
        }

        val bindMethod = ctx.resolver.findUniqueMethod(fragment) {
            !Modifier.isStatic(it.modifiers) &&
                it.returnType == java.lang.Void.TYPE &&
                it.parameterCount == 3 &&
                it.parameterTypes.all { p -> p == ad }
        }
        if (bindMethod == null) {
            ctx.hooks.reportLoss(hookId, "search banner bind method(s, s, s) not found")
            return
        }

        val slot = if (ctx.isAuditedVersion) {
            ctx.resolver.findDeclaredField(fragment, KugouTargets.SearchAd.SEARCH_SLOT_FIELD)
                ?.takeIf { ViewGroup::class.java.isAssignableFrom(it.type) }
        } else null

        ctx.hooks.install(hookId, bindMethod, requireVoid = true) { chain ->
            if (chain.args.all { it == null }) {
                return@install chain.proceed()
            }
            if (slot != null) {
                val page = slot.get(chain.thisObject) as? ViewGroup
                if (page?.id != KugouTargets.SearchAd.SEARCH_HOME_CONTENT_ID) {
                    return@install chain.proceed()
                }
            }
            if (seen.compareAndSet(false, true)) {
                ctx.log.info("blocked search home banner material (${bindMethod.name})")
            }
            null
        }
    }
}
