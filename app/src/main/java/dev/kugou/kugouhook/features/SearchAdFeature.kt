package dev.kugou.kugouhook.features

import dev.kugou.kugouhook.runtime.Feature
import dev.kugou.kugouhook.runtime.FeatureContext
import dev.kugou.kugouhook.targets.KugouTargets
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 搜索首页横幅广告屏蔽（Tier 2 纯反射签名唯一匹配）：
 * 在 `SearchMainFragment` 上定位唯一 3 参（同一 `...search.bannerad` 内部模型）的 void 绑定方法，
 * 跳过广告素材绑定，不依赖内部类名 `$s` 与资源 ID。
 */
class SearchAdFeature : Feature {

    override val id = "search-ad"

    private val seen = AtomicBoolean()

    override fun install(ctx: FeatureContext) {
        val hookId = "ad.search.homeBanner"
        val fragment = ctx.resolver.findClass(KugouTargets.SearchAd.SEARCH_MAIN_FRAGMENT)
        if (fragment == null) {
            ctx.hooks.reportLoss(hookId, "SearchMainFragment not found")
            return
        }

        val bindMethod = ctx.resolver.findUniqueMethod(fragment) { m ->
            !Modifier.isStatic(m.modifiers) &&
                m.returnType == java.lang.Void.TYPE &&
                m.parameterCount == 3 &&
                m.parameterTypes[0] == m.parameterTypes[1] &&
                m.parameterTypes[1] == m.parameterTypes[2] &&
                m.parameterTypes[0].name.startsWith(KugouTargets.SearchAd.BANNER_AD_PACKAGE_PREFIX)
        }
        if (bindMethod == null) {
            ctx.hooks.reportLoss(hookId, "search banner bind method(T, T, T) not found")
            return
        }

        ctx.hooks.install(hookId, bindMethod, requireVoid = true) { chain ->
            if (chain.args.all { it == null }) {
                return@install chain.proceed()
            }
            if (seen.compareAndSet(false, true)) {
                ctx.log.info("blocked search home banner material (${bindMethod.name})")
            }
            null
        }
    }
}
