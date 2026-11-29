package dev.kugou.kugouhook.features

import dev.kugou.kugouhook.runtime.Feature
import dev.kugou.kugouhook.runtime.FeatureContext
import dev.kugou.kugouhook.targets.KugouTargets

/**
 * 「我的」页顶部动态 banner 广告（数据层置空 + 写入吞掉）。
 */
class MineBannerFeature : Feature {

    override val id = "mine-banner"

    override fun install(ctx: FeatureContext) {
        val delegate = ctx.resolver.findClass(KugouTargets.MineBanner.DELEGATE) ?: run {
            ctx.hooks.reportLoss("mine.banner.block", "delegate class missing")
            return
        }

        val getter = delegate.declaredMethods.firstOrNull {
            it.name == KugouTargets.MineBanner.GET_AD_METHOD &&
                it.parameterTypes.size == 1 &&
                it.returnType != java.lang.Void.TYPE
        }
        if (getter != null) {
            getter.isAccessible = true
            ctx.hooks.install("mine.banner.nullData", getter) {
                ctx.log.info("blocked mine banner data (i -> null)")
                null
            }
        } else {
            ctx.hooks.reportLoss("mine.banner.nullData", "i(delegate) not found")
        }

        val setter = delegate.declaredMethods.firstOrNull {
            it.name == KugouTargets.MineBanner.SET_AD_METHOD && it.parameterTypes.size == 1
        }
        if (setter != null && setter.returnType == java.lang.Void.TYPE) {
            setter.isAccessible = true
            ctx.hooks.install("mine.banner.dropWrite", setter, requireVoid = true) {
                ctx.log.info("dropped mine banner write (i0)")
                null
            }
        } else if (setter != null) {
            ctx.hooks.reportLoss("mine.banner.dropWrite", "i0 is not void")
        }
    }
}
