package dev.kugou.kugouhook.features

import dev.kugou.kugouhook.runtime.Feature
import dev.kugou.kugouhook.runtime.FeatureContext
import dev.kugou.kugouhook.targets.KugouTargets
import java.lang.reflect.Modifier

/**
 * 「我的」页顶部动态 banner 广告（数据层置空 + 写入吞掉）。
 *
 * Tier 2 纯反射签名唯一匹配：在稳定类 `MineAdBannerMainDelegate` 上按 `MineTopBannerEntity$Data$Ad`
 * 的参数/返回类型唯一锁定 getter 与 setter，不依赖随版本漂移的方法名 `i`/`j` 或 `i0`/`s0`。
 */
class MineBannerFeature : Feature {

    override val id = "mine-banner"

    override fun install(ctx: FeatureContext) {
        val delegate = ctx.resolver.findClass(KugouTargets.MineBanner.DELEGATE) ?: run {
            ctx.hooks.reportLoss("mine.banner.block", "delegate class missing")
            return
        }
        val adEntity = ctx.resolver.findClass(KugouTargets.MineBanner.AD_ENTITY)

        val getter = if (adEntity != null) {
            ctx.resolver.findUniqueMethod(delegate) {
                Modifier.isStatic(it.modifiers) &&
                    it.parameterTypes.size == 1 &&
                    it.parameterTypes[0] == delegate &&
                    it.returnType == adEntity
            }
        } else null
        if (getter != null) {
            ctx.hooks.install("mine.banner.nullData", getter) {
                ctx.log.info("blocked mine banner data (${getter.name} -> null)")
                null
            }
        } else {
            ctx.hooks.reportLoss("mine.banner.nullData", "ad getter(delegate): Ad not found")
        }

        val setter = if (adEntity != null) {
            ctx.resolver.findUniqueMethod(delegate) {
                !Modifier.isStatic(it.modifiers) &&
                    it.returnType == java.lang.Void.TYPE &&
                    it.parameterTypes.size == 1 &&
                    it.parameterTypes[0] == adEntity
            }
        } else null
        if (setter != null) {
            ctx.hooks.install("mine.banner.dropWrite", setter, requireVoid = true) {
                ctx.log.info("dropped mine banner write (${setter.name})")
                null
            }
        } else {
            ctx.hooks.reportLoss("mine.banner.dropWrite", "ad setter(Ad): void not found")
        }
    }
}
