package dev.kugou.kugouhook.features

import dev.kugou.kugouhook.runtime.Feature
import dev.kugou.kugouhook.runtime.FeatureContext
import dev.kugou.kugouhook.targets.KugouTargets
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 从数据层掐掉全屏「运营推广」卡片开屏（content gate `(SplashV4) -> boolean` 恒返回 false）。
 */
class SplashGateFeature : Feature {

    override val id = "splash-gate"

    private val seen = AtomicBoolean()

    override fun install(ctx: FeatureContext) {
        val hookId = "splash.gate.content"
        val splashV4 = ctx.resolver.findClass(KugouTargets.Splash.SPLASH_V4)
        if (splashV4 == null) {
            ctx.hooks.reportLoss(hookId, "SplashV4 not found")
            return
        }

        val resolved = ctx.symbols.splashGateMethod?.resolve(ctx.resolver)?.takeIf {
            it.returnType == java.lang.Boolean.TYPE &&
                it.parameterTypes.size == 1 &&
                it.parameterTypes[0] == splashV4
        }
        val method = resolved ?: if (ctx.isAuditedVersion) {
            ctx.resolver.findClass(KugouTargets.Splash.CONTENT_GATE_HELPER)?.let { gate ->
                ctx.resolver.findExactMethod(
                    gate,
                    java.lang.Boolean.TYPE,
                    KugouTargets.Splash.CONTENT_GATE_METHOD,
                    splashV4
                )
            }
        } else null

        if (method == null) {
            ctx.hooks.reportLoss(hookId, "content gate(SplashV4) not found")
            return
        }
        ctx.hooks.install(hookId, method) { _ ->
            if (seen.compareAndSet(false, true)) {
                ctx.log.info("blocked operation splash (content gate -> false)")
            }
            false
        }
    }
}
