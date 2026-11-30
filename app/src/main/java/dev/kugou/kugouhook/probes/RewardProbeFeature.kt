package dev.kugou.kugouhook.probes

import dev.kugou.kugouhook.runtime.Feature
import dev.kugou.kugouhook.runtime.FeatureCategory
import dev.kugou.kugouhook.runtime.FeatureContext
import dev.kugou.kugouhook.runtime.Flags
import dev.kugou.kugouhook.targets.KugouTargets
import java.lang.reflect.Field
import java.lang.reflect.Modifier

/**
 * 「免费听模式」激励视频发奖链路观测探针（只打印，不改行为）。
 */
class RewardProbeFeature : Feature {

    override val id = "reward-probe"
    override val category = FeatureCategory.PROBE

    override fun isEnabled(ctx: FeatureContext): Boolean = ctx.flags.enabled(Flags.REWARD_PROBE)

    override fun install(ctx: FeatureContext) {
        ctx.log.info("reward probe enabled: recording task_video qualification/reward traffic")
        installQualification(ctx)
        installRewardSubmit(ctx)
        installRewardOrchestrator(ctx)
        installStepDuration(ctx)
        installRecordCount(ctx)
    }

    private fun installQualification(ctx: FeatureContext) {
        val m = ctx.resolver.findMethod(
            KugouTargets.AutoClaim.REWARD_API_CLASS,
            KugouTargets.AutoClaim.QUALIFICATION_METHOD,
            "org.json.JSONArray",
            "String",
            "boolean"
        )
        ctx.hooks.install("probe.reward.qualification", m) { chain ->
            val result = chain.proceed()
            runCatching {
                ctx.log.info("probe reward.qualification args=${chain.args.map { brief(it) }}")
                val data = invokeGetter(result, "getData")
                if (data != null) {
                    ctx.log.info("probe reward.qualification data: ${dumpFields(data, QUALIFICATION_FIELDS)}")
                    val tasks = invokeGetter(data, "getTasks_info")
                    if (tasks is Iterable<*>) {
                        tasks.forEachIndexed { i, t ->
                            val totalNum = (invokeGetter(t, "getTotal_number") as? Int) ?: 0
                            val usedTimes = (invokeGetter(t, "getUsed_times") as? Int) ?: 0
                            // 只打前 MAX_TASKS 条；但"还能领"的任务无论排多后都要打出来，
                            // 否则会像 11-30 那次一样，在只看前 20 条的情况下
                            // 误判成"今天没有可领的浏览任务"（实际 52 条里有）。
                            if (i < MAX_TASKS || (totalNum > 0 && usedTimes < totalNum)) {
                                ctx.log.info("probe reward.task[$i] ${dumpFields(t, null)}")
                            }
                        }
                        ctx.log.info("probe reward.task count=${tasks.count()}")
                    }
                    val step = invokeGetter(data, "getStepDuration")
                    if (step != null) ctx.log.info("probe reward.stepDuration=$step")
                } else {
                    ctx.log.info(
                        "probe reward.qualification status=${invokeGetter(result, "getStatus")} " +
                            "error=${invokeGetter(result, "getError_code")}"
                    )
                }
            }
            result
        }
    }

    private fun installRewardSubmit(ctx: FeatureContext) {
        val m = ctx.resolver.findMethod(
            KugouTargets.AutoClaim.REWARD_API_CLASS,
            KugouTargets.AutoClaim.SUBMIT_REWARD_METHOD,
            "String", "String", "String", "int", "int", "int", "String", "String",
            "long", "String", "String", "long", "long", "boolean", "String"
        )
        ctx.hooks.install("probe.reward.submit", m) { chain ->
            val result = chain.proceed()
            runCatching {
                chain.args.forEachIndexed { i, a ->
                    ctx.log.info("probe reward.submit arg[$i]=${brief(a)}")
                }
                ctx.log.info("probe reward.submit result=${dumpFields(result, null)}")
            }
            result
        }
    }

    private fun installRewardOrchestrator(ctx: FeatureContext) {
        val m = ctx.resolver.findMethod(
            KugouTargets.Probes.REWARD_ORCHESTRATOR,
            KugouTargets.Probes.REWARD_ORCHESTRATOR_METHOD,
            "android.content.Context",
            KugouTargets.Probes.REWARD_ENTITY,
            "String",
            "boolean"
        )
        ctx.hooks.install("probe.reward.orchestrate", m) { chain ->
            runCatching {
                val e = chain.args.getOrNull(1)
                ctx.log.info(
                    "probe reward.orchestrate skipRewardApi=${invokeGetter(e, "t")} " +
                        "missionCode=${invokeGetter(e, "a")} posId=${invokeGetter(e, "b")} " +
                        "extraFinish=${invokeGetter(e, "i")} uniToken=${brief(invokeGetter(e, "v"))} " +
                        "sdkType=${chain.args.getOrNull(2)}"
                )
                ctx.log.info("probe reward.orchestrate entity: ${dumpFields(e, REWARD_ENTITY_FIELDS)}")
            }
            chain.proceed()
        }
    }

    private fun installStepDuration(ctx: FeatureContext) {
        val m = ctx.resolver.findMethod(
            KugouTargets.Probes.REWARD_RECORD_MANAGER,
            KugouTargets.Probes.STEP_DURATION_METHOD
        )
        ctx.hooks.install("probe.reward.stepDuration", m) { chain ->
            val result = chain.proceed()
            runCatching { ctx.log.info("probe reward.stepDuration emit=$result") }
            result
        }
    }

    private fun installRecordCount(ctx: FeatureContext) {
        val m = ctx.resolver.findMethod(
            KugouTargets.Probes.REWARD_RECORD_MANAGER,
            KugouTargets.Probes.RECORD_COUNT_METHOD
        )
        ctx.hooks.install("probe.reward.recordCount", m) { chain ->
            val result = chain.proceed()
            runCatching { ctx.log.info("probe reward.recordCount local=$result") }
            result
        }
    }

    private fun invokeGetter(target: Any?, name: String): Any? {
        if (target == null) return null
        return runCatching {
            target.javaClass.getMethod(name).apply { isAccessible = true }.invoke(target)
        }.getOrNull()
    }

    private fun dumpFields(target: Any?, only: Set<String>?): String {
        if (target == null) return "null"
        return runCatching {
            target.javaClass.declaredFields
                .filterNot { Modifier.isStatic(it.modifiers) }
                .filter { only == null || it.name in only }
                .joinToString(", ") { f: Field ->
                    runCatching {
                        f.isAccessible = true
                        "${f.name}=${brief(f.get(target))}"
                    }.getOrDefault("${f.name}=<err>")
                }
        }.getOrDefault("<dump failed: ${target.javaClass.simpleName}>")
    }

    private fun brief(v: Any?): String = when (v) {
        null -> "null"
        is String -> if (v.length <= MAX_STR) "\"$v\"" else "\"${v.take(MAX_STR)}…\"(${v.length})"
        is Collection<*> -> "[${v.size} items]"
        is Map<*, *> -> "{${v.size} keys}"
        is BooleanArray, is IntArray, is LongArray, is ByteArray -> "[array]"
        else -> runCatching { v.toString().take(MAX_STR) }.getOrDefault("<toString err>")
    }

    private companion object {
        const val MAX_STR = 200
        const val MAX_TASKS = 20

        val QUALIFICATION_FIELDS = setOf(
            "canShow", "status", "taskTime", "seconds", "usedTimes", "number",
            "userAuth", "authMode", "authLeftSeconds", "authExpiredTime",
            "timestamp", "freeModeUser", "moduleId", "area_id"
        )

        val REWARD_ENTITY_FIELDS = setOf(
            "x", "u", "d", "e", "f", "g", "l", "q", "r", "s", "v"
        )
    }
}
