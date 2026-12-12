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
        val m = ctx.symbols.rewardQualificationMethod?.resolve(ctx.resolver)
            ?: ctx.resolver.findMethod(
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
                        // 整表逐条打印会一次刷几十行（实测一次 qualification 66 行），
                        // 而绝大多数时候只关心两件事：有多少条、哪些额度大。
                        // 所以完整字段 dump 只给「大额任务」和 `reward.probeFull=1`；
                        // 普通任务只在**可领**时打一行紧凑格式。
                        //
                        // 两条铁律，来自 2026-11-30 的误判（DEVICE-VERIFICATION「一个必须记下的失误」）：
                        // 1. **可领任务不受任何截断**。当年就是因为只打前 20 条，可领的排在
                        //    34/48/49/50/51 位，日志里看不见，直接误判成「没有可领任务」。
                        //    后来一次日志瘦身又把 `i < MAX_TASKS` 加了回来——同一个坑第三次，
                        //    现在条件里不允许再出现任何下标上限。
                        // 2. **汇总行必须带真实数量**。哪怕只看汇总行，也不允许得出
                        //    「没有可领任务」的结论；`open=` 就是干这个用的。
                        //
                        // 「可领」= 卡片可点性：`total_number == 0` 是**不限次数**
                        // （实测 pushtips 全天 0/0 一直可领），不是「没次数」。
                        // 注意这只是显示状态，反方向（不可点≠领不了）同样成立，
                        // 判定真正的领取权限只认服务端 `canShow` 与频控字段。
                        val full = ctx.flags.enabled(Flags.REWARD_PROBE_FULL)
                        val notable = ArrayList<String>()
                        var total = 0
                        var openCount = 0
                        var unlimitedCount = 0
                        tasks.forEach { t ->
                            val i = total++
                            val id = (invokeGetter(t, "getTask_id") as? String).orEmpty()
                            val seconds = (invokeGetter(t, "getSeconds") as? Int) ?: 0
                            val totalNum = (invokeGetter(t, "getTotal_number") as? Int) ?: 0
                            val usedTimes = (invokeGetter(t, "getUsed_times") as? Int) ?: 0
                            val taskType = (invokeGetter(t, "getTask_type") as? Int) ?: 1
                            val open = totalNum == 0 || usedTimes < totalNum
                            if (open) {
                                openCount++
                                if (totalNum == 0) unlimitedCount++
                            }
                            if (seconds > NOTABLE_SECONDS) {
                                notable += "$id=${seconds}s"
                            }
                            if (full || seconds > NOTABLE_SECONDS) {
                                ctx.log.info("probe reward.task[$i] ${dumpFields(t, null)}")
                            } else if (open) {
                                ctx.log.info(
                                    "probe reward.open[$i] id=$id type=$taskType " +
                                        "seconds=${seconds}s total=$totalNum used=$usedTimes"
                                )
                            }
                        }
                        ctx.log.info(
                            "probe reward.task count=$total open=$openCount " +
                                "unlimited=$unlimitedCount " +
                                "notable=${notable.take(MAX_NOTABLE).joinToString(",")}"
                        )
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
        // 发奖方法的参数个数逐版本漂移（20.6.4 十五个、20.8.8 十六个），
        // 这里同样只认扫描结果，不写死签名。
        val m = ctx.symbols.rewardSubmitMethod?.resolve(ctx.resolver)
            ?: ctx.resolver.findMethod(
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

    /**
     * `RewardAdFreeListenRecordManager#L0` 返回当前剩余秒数，播放页刷新时每秒被调用几十次。
     *
     * 逐次打印会把日志淹掉（实测一次会话 99 行全来自这里）。这里只在这个方法的
     * **返回值发生变化**时才打一行——排查关心的是"什么时候变了"，不是"变了多少次"。
     */
    private fun installStepDuration(ctx: FeatureContext) {
        val m = ctx.resolver.findMethod(
            KugouTargets.Probes.REWARD_RECORD_MANAGER,
            KugouTargets.Probes.STEP_DURATION_METHOD
        )
        ctx.hooks.install("probe.reward.stepDuration", m) { chain ->
            val result = chain.proceed()
            runCatching {
                val text = result.toString()
                if (text != lastStepEmit) {
                    lastStepEmit = text
                    ctx.log.info("probe reward.stepDuration emit=$text")
                }
            }
            result
        }
    }

    @Volatile
    private var lastStepEmit: String? = null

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

        /** 超过这个秒数的任务才算"大额"，值得单独打一行。常规值是 1800。 */
        const val NOTABLE_SECONDS = 3600

        /** 汇总行里最多列几个大额任务。 */
        const val MAX_NOTABLE = 8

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
