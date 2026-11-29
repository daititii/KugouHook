package dev.kugou.kugouhook.probes

import dev.kugou.kugouhook.runtime.Feature
import dev.kugou.kugouhook.runtime.FeatureCategory
import dev.kugou.kugouhook.runtime.FeatureContext
import dev.kugou.kugouhook.runtime.Flags
import dev.kugou.kugouhook.targets.KugouTargets

/**
 * 「点击浏览 5 秒」链路行为观测探针（只打印，不改行为）。
 */
class BrowseProbeFeature : Feature {

    override val id = "browse-probe"
    override val category = FeatureCategory.PROBE

    override fun isEnabled(ctx: FeatureContext): Boolean = ctx.flags.enabled(Flags.REWARD_PROBE)

    override fun install(ctx: FeatureContext) {
        ctx.log.info("browse probe enabled: tracing click-browse task reward chain")
        installSuperCall(ctx)
        installBridgeDispatch(ctx)
        installGdtTangramLoad(ctx)
        installSetRewardParams(ctx)
        installClaimReward(ctx)
        installTaskSubmit(ctx)
        installDetailPageTime(ctx)
        installLandingPageCallback(ctx)
    }

    private fun installBridgeDispatch(ctx: FeatureContext) {
        val m = ctx.resolver.findMethod(
            KugouTargets.Probes.BRIDGE_MANAGER,
            KugouTargets.Probes.BRIDGE_DISPATCH_METHOD,
            KugouTargets.Probes.BRIDGE_REQUEST_TYPE
        )
        ctx.hooks.install("probe.browse.bridgeDispatch", m) { chain ->
            val result = chain.proceed()
            runCatching {
                ctx.log.info("probe browse.bridge ${brief(chain.args.getOrNull(0))} -> ${brief(result)}")
            }
            result
        }
    }

    private fun installSuperCall(ctx: FeatureContext) {
        val c1 = ctx.resolver.findMethod(KugouTargets.Probes.JS_EXTERNAL, "superCall", "int")
        ctx.hooks.install("probe.browse.superCall1", c1) { chain ->
            val result = chain.proceed()
            runCatching { ctx.log.info("probe browse.superCall(${chain.args.getOrNull(0)}) -> ${brief(result)}") }
            result
        }
        val c2 = ctx.resolver.findMethod(KugouTargets.Probes.JS_EXTERNAL, "superCall", "int", "String")
        ctx.hooks.install("probe.browse.superCall2", c2) { chain ->
            val result = chain.proceed()
            runCatching {
                ctx.log.info(
                    "probe browse.superCall(${chain.args.getOrNull(0)}) " +
                        "data=${brief(chain.args.getOrNull(1))} -> ${brief(result)}"
                )
            }
            result
        }
    }

    private fun installGdtTangramLoad(ctx: FeatureContext) {
        val m = ctx.resolver.findMethod(KugouTargets.Probes.BRIDGE, "gdtTangramAdLoad", "String")
        ctx.hooks.install("probe.browse.gdtTangramAdLoad", m) { chain ->
            runCatching {
                ctx.log.info("probe browse.gdtTangramAdLoad json=${brief(chain.args.getOrNull(0))}")
            }
            chain.proceed()
        }
    }

    private fun installSetRewardParams(ctx: FeatureContext) {
        val m = ctx.resolver.findMethod(
            KugouTargets.Probes.TANGRAM_PARAMS,
            "setRewardParams",
            "org.json.JSONObject"
        )
        ctx.hooks.install("probe.browse.setRewardParams", m, requireVoid = true) { chain ->
            runCatching {
                ctx.log.info("probe browse.setRewardParams json=${brief(chain.args.getOrNull(0))}")
            }
            chain.proceed()
        }
    }

    private fun installClaimReward(ctx: FeatureContext) {
        val m = ctx.resolver.findMethod(KugouTargets.Probes.BRIDGE, "claimReward", "String")
        ctx.hooks.install("probe.browse.claimReward", m) { chain ->
            val result = chain.proceed()
            runCatching {
                ctx.log.info(
                    "probe browse.claimReward req=${brief(chain.args.getOrNull(0))} ret=${brief(result)}"
                )
            }
            result
        }
    }

    private fun installTaskSubmit(ctx: FeatureContext) {
        val m = ctx.resolver.findMethod(
            KugouTargets.Probes.BRIDGE,
            "taskSubmit",
            KugouTargets.Probes.WEB_CALLBACK,
            "String"
        )
        ctx.hooks.install("probe.browse.taskSubmit", m, requireVoid = true) { chain ->
            runCatching {
                ctx.log.info("probe browse.taskSubmit json=${brief(chain.args.getOrNull(1))}")
            }
            chain.proceed()
        }
    }

    private fun installDetailPageTime(ctx: FeatureContext) {
        val m = ctx.resolver.findMethod(KugouTargets.Probes.BRIDGE, "getFreeModeDetailPageTime", "String")
        ctx.hooks.install("probe.browse.detailPageTime", m) { chain ->
            val result = chain.proceed()
            runCatching {
                ctx.log.info("probe browse.detailPageTime ret=${brief(result)}")
            }
            result
        }
    }

    private fun installLandingPageCallback(ctx: FeatureContext) {
        val cls = ctx.resolver.findClass(KugouTargets.Probes.GDT_LP_LISTENER)
        if (cls == null) {
            ctx.hooks.reportLoss("probe.browse.landingPageCallback", "GDT LandingPageListener not found")
            return
        }
        val m = cls.declaredMethods.firstOrNull {
            it.name == "a" && it.parameterCount == 1 &&
                it.parameterTypes[0].name == "org.json.JSONObject"
        }?.also { it.isAccessible = true }
        ctx.hooks.install("probe.browse.landingPageCallback", m, requireVoid = true) { chain ->
            runCatching {
                ctx.log.info("probe browse.landingPageCallback json=${brief(chain.args.getOrNull(0))}")
            }
            chain.proceed()
        }
    }

    private fun brief(v: Any?): String = when (v) {
        null -> "null"
        is String -> if (v.length <= MAX_STR) "\"$v\"" else "\"${v.take(MAX_STR)}…\"(${v.length})"
        else -> runCatching { v.toString().take(MAX_STR) }.getOrDefault("<toString err>")
    }

    private companion object {
        const val MAX_STR = 400
    }
}
