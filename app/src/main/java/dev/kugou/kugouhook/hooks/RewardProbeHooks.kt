package dev.kugou.kugouhook.hooks

import dev.kugou.kugouhook.ClassResolver
import dev.kugou.kugouhook.Flags
import dev.kugou.kugouhook.HookManager
import dev.kugou.kugouhook.ModuleLog
import java.lang.reflect.Field
import java.lang.reflect.Modifier

/**
 * 「免费听模式」激励视频的观测钩子：只打印，不改行为。
 *
 * ## 要回答的问题
 *
 * 能不能做「自动领取看广告激励」，卡在一个事实上：
 * **时长到底由谁算、服务端认不认客户端报的数**。
 *
 * 静态反编译已经看到：发奖请求体里 `seconds` 是客户端算的，
 * 配 `auth_sign = MD5(kugouid + seconds + 硬编码盐)`。但静态只能看到「代码这么写」，
 * 看不到「服务端实际下发什么、实际接受什么」。假如下发的资格数据里
 * `skipRewardApi` 普遍为 true，那自动领取就是服务端本来就允许的路径，风险极低；
 * 如果为 false，就必须伪造一次真实的看广告流程 —— 那是另一回事。
 *
 * 所以这里挂三个点，把**真实的一次领奖**完整照下来：
 *
 * 1. `we5.i#n(JSONArray, String, boolean)` —— 领资格：任务表、时长、频控、auth。
 * 2. `we5.i#k(...)` —— 发奖：15 个参数里含 `uni_token` 和自算签名，这是能否重放的关键。
 * 3. `StrenDialogPlayAdVideoManager#G(Context, entity.e, String, boolean)` —— 领奖编排：
 *    `entity.e#t()`（skipRewardApi）就是「要不要真的调发奖接口」的开关。
 *
 * ## 为什么默认关闭
 *
 * 这条链路带用户身份相关的字段（kugouid / dfid / user_auth / uni_token）。
 * 常开会把这些写进日志文件，既没必要也有泄露风险。由 `kugouhook.flags` 的
 * `reward.probe=1` 控制，排查完就关。
 *
 * ## 为什么一个都没有「不 proceed」
 *
 * 观测和拦截混在一起，就会出现"以为在观测、其实已经改了行为"。
 * 这三个方法全部 `proceed()`，返回值原样透传。
 */
class RewardProbeHooks(
    private val resolver: ClassResolver,
    private val hooks: HookManager,
    private val log: ModuleLog,
    private val flags: Flags
) {

    fun install() {
        if (!flags.enabled(FLAG_KEY)) {
            log.info("reward probe disabled (set $FLAG_KEY=1 in kugouhook.flags to enable)")
            return
        }
        log.info("reward probe enabled: recording task_video qualification/reward traffic")
        installQualification()
        installRewardSubmit()
        installRewardOrchestrator()
        installStepDuration()
        installRecordCount()
    }

    /** 领资格：`POST /ads.gateway/v5/task_video/qualification`。 */
    private fun installQualification() {
        val m = resolver.findMethod(
            "we5.i", "n",
            "org.json.JSONArray", "String", "boolean"
        )
        hooks.install("probe.reward.qualification", m) { chain ->
            val result = chain.proceed()
            runCatching {
                log.info("probe reward.qualification args=${chain.args.map { brief(it) }}")
                val data = invokeGetter(result, "getData")
                if (data != null) {
                    log.info("probe reward.qualification data: ${dumpFields(data, QUALIFICATION_FIELDS)}")
                    // tasks_info 是任务表本身：task_id / seconds / 次数限制都在这里。
                    val tasks = invokeGetter(data, "getTasks_info")
                    if (tasks is Iterable<*>) {
                        tasks.forEachIndexed { i, t ->
                            if (i < MAX_TASKS) log.info("probe reward.task[$i] ${dumpFields(t, null)}")
                        }
                        log.info("probe reward.task count=${tasks.count()}")
                    }
                    val step = invokeGetter(data, "getStepDuration")
                    if (step != null) log.info("probe reward.stepDuration=$step")
                } else {
                    log.info("probe reward.qualification status=${invokeGetter(result, "getStatus")} " +
                        "error=${invokeGetter(result, "getError_code")}")
                }
            }
            result
        }
    }

    /**
     * 发奖：`POST /ads.gateway/v5/task_video/reward`。
     *
     * 15 个入参按反编译顺序是：
     * adId, adType, taskId, extraSeconds, gradientLevel, recovered, finishTime,
     * posId, orderNum, areaId, recoveredTime, uniToken...
     * 具体对应关系不在这里猜 —— 直接把原始参数按序号打出来，对着日志看哪几个是服务端返回的。
     */
    private fun installRewardSubmit() {
        val m = resolver.findMethod(
            "we5.i", "k",
            "String", "String", "String", "int", "int", "int", "String", "String",
            "long", "String", "String", "long", "long", "boolean", "String"
        )
        hooks.install("probe.reward.submit", m) { chain ->
            val result = chain.proceed()
            runCatching {
                chain.args.forEachIndexed { i, a ->
                    log.info("probe reward.submit arg[$i]=${brief(a)}")
                }
                log.info("probe reward.submit result=${dumpFields(result, null)}")
            }
            result
        }
    }

    /**
     * 领奖编排：这里能看到 `skipRewardApi` 到底是不是 true。
     *
     * `entity.e#t()` 为 true 时宿主直接跳过发奖接口、走成功回调
     * （见 `StrenDialogPlayAdVideoManager#G` 里的 `skipRewardApi=true, directly call onRewardAdSuc`）。
     * 这条如果是常态，自动领取就是官方预留路径。
     */
    private fun installRewardOrchestrator() {
        val m = resolver.findMethod(
            "com.kugou.framework.musicfees.utils.StrenDialogPlayAdVideoManager", "G",
            "android.content.Context",
            "com.kugou.framework.musicfees.freelisten.rewardad.entity.e",
            "String", "boolean"
        )
        hooks.install("probe.reward.orchestrate", m) { chain ->
            runCatching {
                val e = chain.args.getOrNull(1)
                log.info(
                    "probe reward.orchestrate skipRewardApi=${invokeGetter(e, "t")} " +
                        "missionCode=${invokeGetter(e, "a")} posId=${invokeGetter(e, "b")} " +
                        "extraFinish=${invokeGetter(e, "i")} uniToken=${brief(invokeGetter(e, "v"))} " +
                        "sdkType=${chain.args.getOrNull(2)}"
                )
                log.info("probe reward.orchestrate entity: ${dumpFields(e, REWARD_ENTITY_FIELDS)}")
            }
            chain.proceed()
        }
    }

    /**
     * `L0()`：把服务端下发的 `step_duration` 阶梯数组原样拼进发奖请求。
     *
     * 这是判断「发多少时长由谁定」的直接证据：数组来自资格响应，
     * 客户端只负责搬运，所以改本地数值没有意义 —— 服务端会按自己的档位复核。
     */
    private fun installStepDuration() {
        val m = resolver.findMethod(
            "com.kugou.framework.musicfees.freelisten.rewardad.RewardAdFreeListenRecordManager",
            "L0"
        )
        hooks.install("probe.reward.stepDuration", m) { chain ->
            val result = chain.proceed()
            runCatching { log.info("probe reward.stepDuration emit=$result") }
            result
        }
    }

    /**
     * `K0()`：本地记录的发奖次数（`RewardRecordCount`），会被当作请求里的 `times` 上报。
     *
     * 与服务端响应里的 `usedTimes` 对照，就能看出「本地计数」和「服务端计数」
     * 是不是同一套 —— 如果是，说明这段没有可乘之机。
     */
    private fun installRecordCount() {
        val m = resolver.findMethod(
            "com.kugou.framework.musicfees.freelisten.rewardad.RewardAdFreeListenRecordManager",
            "K0"
        )
        hooks.install("probe.reward.recordCount", m) { chain ->
            val result = chain.proceed()
            runCatching { log.info("probe reward.recordCount local=$result") }
            result
        }
    }

    // ---- 反射小工具：都带 runCatching，观测失败绝不影响宿主 ----
    private fun invokeGetter(target: Any?, name: String): Any? {
        if (target == null) return null
        return runCatching {
            target.javaClass.getMethod(name).apply { isAccessible = true }.invoke(target)
        }.getOrNull()
    }

    /**
     * 打一个 bean 的字段。`only` 为 null 时打全部非静态字段。
     *
     * 用字段反射而不是逐条 getter：`entity.e` 的 getter 是单字母，
     * 与其猜 `t()` 对应哪个字段，不如把字段名一起打出来。
     */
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

    /** 单个值的紧凑表示：字符串截断，容器只报大小，避免日志被 base64 撑爆。 */
    private fun brief(v: Any?): String = when (v) {
        null -> "null"
        is String -> if (v.length <= MAX_STR) "\"$v\"" else "\"${v.take(MAX_STR)}…\"(${v.length})"
        is Collection<*> -> "[${v.size} items]"
        is Map<*, *> -> "{${v.size} keys}"
        is BooleanArray, is IntArray, is LongArray, is ByteArray -> "[array]"
        else -> runCatching { v.toString().take(MAX_STR) }.getOrDefault("<toString err>")
    }

    companion object {
        private const val FLAG_KEY = "reward.probe"
        private const val MAX_STR = 200
        private const val MAX_TASKS = 20

        /** 资格里跟「能不能领、领多少」直接相关的字段。 */
        private val QUALIFICATION_FIELDS = setOf(
            "canShow", "status", "taskTime", "seconds", "usedTimes", "number",
            "userAuth", "authMode", "authLeftSeconds", "authExpiredTime",
            "timestamp", "freeModeUser", "moduleId", "area_id"
        )

        /** 编排对象里跟发奖路径相关的字段。 */
        private val REWARD_ENTITY_FIELDS = setOf(
            "x", "u", "d", "e", "f", "g", "l", "q", "r", "s", "v"
        )
    }
}
