package dev.kugou.kugouhook.features

import android.os.SystemClock
import dev.kugou.kugouhook.runtime.Feature
import dev.kugou.kugouhook.runtime.FeatureContext
import dev.kugou.kugouhook.runtime.Flags
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * 「按需补时长」：剩余免费听时长低于 [THRESHOLD_SECONDS] 时直接调用宿主发奖 API 补 [CLAIM_SECONDS]。
 *
 * 热重载安全：看门狗线程通过 [HookManager.onTeardown] 绑定生命周期，卸载或重载时立即置 [stopped] 并中断线程。
 */
class AutoClaimFeature : Feature {

    override val id = "auto-claim"

    private val total = AtomicInteger(0)
    private val busy = AtomicBoolean(false)
    private val stopped = AtomicBoolean(false)

    @Volatile
    private var watchdogThread: Thread? = null

    @Volatile
    private var cacheAt = 0L

    @Volatile
    private var cacheLeft = -1

    @Volatile
    private var cacheUsed = -1

    @Volatile
    private var cacheCap = -1

    @Volatile
    private var cacheCanShow = -1

    /** 上一次 qualification 下发的任务候选；`task_type == 5` 的排在前面。 */
    @Volatile
    private var candidateIds: List<TaskCandidate> = emptyList()

    /** 下一轮从任务表的哪一位开始试，避免每次都从同一个失败 id 重来。 */
    @Volatile
    private var taskCursor = 0

    /**
     * 服务端下发的 `area_id`，发奖请求体里是必填。
     *
     * 2026-12-02 实测：留空会被服务端直接拒掉，原文是
     * `{"status":0,"error_code":30028,"data":{"message":"area_id illegal"}}`。
     * 这个值随 qualification 一起下来，照抄即可。
     */
    @Volatile
    private var cacheAreaId: String = ""

    /**
     * 服务端下发的阶梯表，用于估算阶梯任务能发多少。
     *
     * 实测随服务端配置变：20.8.8 那天是 `[2400, 1800×9]`，
     * 20.9.2（2026-12-04）是 `[1800, 1200]` 重复五遍。**不要照抄某一版的值**，
     * 每轮都用 qualification 下发的这一份。
     */
    @Volatile
    private var cacheSteps: List<Int> = emptyList()

    /**
     * 见过的所有 taskId 的并集。
     *
     * 宿主不同入口请求 qualification 时带的 id 数组不一样，这里只增不减，
     * 保证刷新时能把所有见过的任务都问一遍。
     */
    @Volatile
    private var seenTaskIds: List<String> = emptyList()

    @Volatile
    private var sawHostRequest = false

    @Volatile
    private var droughtClaimed = false

    @Volatile
    private var lastAttemptAt = 0L

    /** 诊断开关 `reward.forceClaim` 的一次性闸门，见 [evaluate]。 */
    @Volatile
    private var forceDone = false

    @Volatile
    private var qualificationMethod: Method? = null

    @Volatile
    private var submitMethod: Method? = null

    /** 守护线程的等待监视器，供 [wakeUp] 提前叫醒。 */
    private val wakeLock = java.lang.Object()

    override fun isEnabled(ctx: FeatureContext): Boolean = ctx.flags.enabled(Flags.REWARD_AUTO_CLAIM)

    override fun install(ctx: FeatureContext) {
        val q = resolveQualification(ctx)
        val s = resolveSubmit(ctx)
        ctx.log.info(
            "auto claim enabled (need-based): top up when remaining < ${THRESHOLD_SECONDS}s " +
                "(cooldown ${RETRY_COOLDOWN_MS / 1000}s), amount = task's own quota"
        )
        ctx.log.info(
            "auto claim targets [host ${ctx.hostVersionCode}]: " +
                "qualification=${q?.let { "${it.declaringClass.name}#${it.name}" } ?: "unresolved"} " +
                "submit=${s?.let { "${it.declaringClass.name}#${it.name}(${it.parameterTypes.size})" } ?: "unresolved"}"
        )
        if (q == null || s == null) {
            ctx.log.warn("auto claim: protocol not resolved on this host build, feature inert")
            return
        }
        qualificationMethod = q
        submitMethod = s
        ctx.hooks.onTeardown("reward.autoClaim.watchdog") { stop() }
        installQualificationObserver(ctx)
        startWatchdog(ctx)
    }

    /** 定位资格查询方法（由 DexKit 按 `task_video/qualification` URL 锚点定位）。 */
    private fun resolveQualification(ctx: FeatureContext): Method? =
        ctx.symbols.rewardQualificationMethod?.resolve(ctx.resolver)

    /** 定位发奖方法（由 DexKit 按 `task_video/reward` URL 锚点定位）。 */
    private fun resolveSubmit(ctx: FeatureContext): Method? =
        ctx.symbols.rewardSubmitMethod?.resolve(ctx.resolver)

    private fun installQualificationObserver(ctx: FeatureContext) {
        val m = qualificationMethod ?: return
        ctx.hooks.install("reward.autoClaim.qualification", m) { chain ->
            val result = chain.proceed()
            runCatching { captureQualification(ctx, result, chain.args) }
                .onFailure { ctx.log.warn("auto claim: capture failed: ${it.javaClass.simpleName}: ${it.message}") }
            result
        }
    }

    fun stop() {
        stopped.set(true)
        watchdogThread?.interrupt()
        watchdogThread = null
    }

    private fun captureQualification(ctx: FeatureContext, entity: Any?, args: List<Any?>) {
        sawHostRequest = true
        // **累积并集，不是覆盖**。
        //
        // 宿主不同入口会用不同的 id 数组请求 qualification：首页那套带
        // `ImportPlaylist`（86400s），详情页那套不带。早期这里直接覆盖，
        // 结果宿主切到详情页那套之后，刷新请求也跟着只剩那 10 个 id，
        // `ImportPlaylist` 就从候选池里消失了——看起来像"服务端下架"，
        // 实际是自己把候选集缩掉了。
        runCatching {
            val arr = args.getOrNull(0) as? org.json.JSONArray ?: return@runCatching
            val seen = LinkedHashSet(seenTaskIds)
            for (i in 0 until arr.length()) {
                arr.optString(i).takeIf { it.isNotEmpty() }?.let { seen += it }
            }
            seenTaskIds = seen.toList()
        }

        val data = invoke(entity, "getData") ?: return
        val left = (invoke(data, "getAuthLeftSeconds") as? Int) ?: return
        cacheLeft = left
        cacheAt = SystemClock.elapsedRealtime()
        cacheUsed = (invoke(data, "getUsedTimes") as? Int) ?: -1
        cacheCap = (invoke(data, "getNumber") as? Int) ?: -1
        cacheCanShow = (invoke(data, "getCanShow") as? Int) ?: -1
        cacheAreaId = (invoke(data, "getArea_id") as? String).orEmpty()
        cacheSteps = runCatching {
            (invoke(data, "getStepDuration") as? Iterable<*>)?.mapNotNull { it as? Int }.orEmpty()
        }.getOrDefault(emptyList())
        candidateIds = candidateTasks(data, cacheSteps, cacheUsed.coerceAtLeast(0))

        ctx.log.info(
            "auto claim: qualification left=${left}s used=$cacheUsed/$cacheCap " +
                "canShow=$cacheCanShow area=$cacheAreaId steps=$cacheSteps " +
                "candidates=${candidateIds.size} top=" +
                candidateIds.take(3).joinToString(",") {
                    "${it.id}(${it.taskType}/${expectedSeconds(it, cacheSteps, cacheUsed.coerceAtLeast(0))}s)"
                }
        )
        // 数据刚到就是判断的最佳时机，不必等下一轮定时器。
        wakeUp()
    }

    /**
     * 取一个 taskId 用于提交，**不做可用性判断**。
     *
     * ## 为什么不该在这里过滤
     *
     * 连着栽了两次，都是同一个毛病：
     *
     * 1. 先按 `task_type == 3` 挑 → 11-30 那天能领的 7 个任务全是 `task_type == 1`，挑不出来；
     * 2. 改成按 `total_number > used_times` 挑 → 当天那批 `total_number` 全是 0，照样挑不出来。
     *
     * 这两条都是拿**任务卡片自己的状态**去卡整个领取流程。但实际情况是：
     *
     * - `task_type` 在 `p34` 非空分支里只被写进请求体做统计（`we5\i.java:219-232`），
     *   代码根本不按它分支；
     * - `total_number` 管的是"那个任务卡片还能不能点"，和能不能调发奖 API 是两件事；
     * - 真正决定能不能领的是服务端的 `canShow` 与 `usedTimes`/`number`，这两个
     *   [evaluate] 已经在判了。
     *
     * ## 第三次栽在同一个地方（2026-12-02）
     *
     * 前面两条改完之后，`pickTask` 里还剩一句 `sortedByDescending { entrance_id != 0 }`，
     * 本意是"优先挑带真入口的任务"。20.8.8 上它把 `VIPSongNumTask`（`entrance_id=60`）
     * 顶到了第一位，服务端回 `error=30028`；而真正能领的
     * `RecommendationFreeDialog`（`entrance_id=0`）压根轮不到。
     *
     * `entrance_id` 描述的是"这张卡片从哪个入口点进来"，跟服务端认不认这个 taskId
     * 是两回事。**只要还在按任务表字段排序，就还是同一个错误。**
     *
     * ## 现在的做法：按「能不能触发阶梯」排序，再依次试
     *
     * 唯一参与的字段是 `task_type`，而且理由很硬：它是客户端**真的会分支**的字段，
     * 不是显示状态。
     *
     * `pk5\i.java:246-290` 按 `task_type` 分两条完全不同的路：
     * - `task_type == 5` → `qk5.r#b(gradientRewardLevel)`，按 `stepDuration` 阶梯**累加**；
     * - 其它值 → `recordManager.d1(taskId)`，只取该任务卡自己的 `seconds`。
     *
     * ## 排序依据是「预期实发量」，不是 `task_type`
     *
     * 2026-12-02 真机实测（同一天、同一账号，连续三次）：
     *
     * | 任务 | `task_type` | level | 请求 | 实发 | `issued_detail` |
     * |---|---|---|---|---|---|
     * | `ImportPlaylist` | 1 | 1 | 86400 | **86400** | `s_seconds == c_seconds` |
     * | `pushtips` | 5 | 4 | 7200 | **7200** | `stepped_duration cal res 7200, times: 3, ams_count: 4` |
     * | `pushtips`（阶梯领满后） | 1 | 1 | 0 | 1800 | 退回单值分支 |
     *
     * 两条重要结论：
     *
     * 1. **单值分支的任务卡 `seconds` 就是实发量，没有统一封顶。**
     *    之前以为服务端对所有请求封顶 1800，实测是错的——`ImportPlaylist` 报 86400
     *    就发 86400。`max_seconds` 只约束"报得比卡片标称还多"的情况。
     * 2. **`task_type` 会随 `usedTimes` 变**。阶梯任务当天领满后，服务端会把它重新
     *    下发作单值任务。所以不能把 `task_type` 当成稳定属性。
     *
     * 因此按 [expectedSeconds] 从大到小排：谁预期给得多谁先试。
     * 阶梯任务按 `STEPPED_LEVEL` 步的阶梯和估算，单值任务直接用卡片 `seconds`。
     */
    private fun candidateTasks(data: Any, steps: List<Int>, usedTimes: Int): List<TaskCandidate> {
        val tasks = invoke(data, "getTasks_info") as? Iterable<*> ?: return emptyList()
        return tasks.asSequence()
            .filterNotNull()
            .mapNotNull { t ->
                val id = (invoke(t, "getTask_id") as? String)?.takeIf { it.isNotEmpty() }
                    ?: return@mapNotNull null
                TaskCandidate(
                    id = id,
                    taskType = (invoke(t, "getTask_type") as? Int) ?: 1,
                    seconds = (invoke(t, "getSeconds") as? Int) ?: 0
                )
            }
            .distinctBy { it.id }
            .sortedWith(
                // 谁预期给得多谁先试；**预期相同时把动态任务排后面**。
                // h5_task 每天只有一次（`total_number=1`），用完就 `30031`，
                // 而 `ImportPlaylist` 这类单值大额任务不稀缺。
                // 两者的预期实发都是 86400，让不稀缺的先上，稀缺的留作下位。
                compareByDescending<TaskCandidate> {
                    expectedSeconds(it, steps, usedTimes)
                }.thenBy { if (it.taskType == TASK_TYPE_DYNAMIC) 1 else 0 }
            )
            .toList()
    }

    /**
     * 估算这个候选实际能发多少秒，用于排序**和**决定提交时申请多少。
     *
     * 三种分支对应宿主 `qk5\i.java:246-290` 的真实行为：
     * - `task_type == 5`（阶梯）→ 复刻 `qk5.r#b(level)`：从 `usedTimes` 起连续取 [STEPPED_LEVEL] 步；
     * - `task_type == 3`（h5_task / 动态任务）→ **申请多少就发多少**，与卡片无关，按
     *   [DYNAMIC_ASK_SECONDS] 申请；
     * - 其它 → 单值分支 `recordManager.d1(taskId)`，只取卡片自己的 `seconds`。
     *
     * 动态任务这一条是 2026-12-12 真机测出来的：`RecommendationFreeDialog`
     * （`task_type=3`、卡片 `seconds=1800`、`total_number=1`）申请 86400，
     * 实发 86400，`issued_detail=dynamic task, 1800,86400,...`，余额
     * `8821 → 95220`。此前它一直没被选中过，就因为卡片只有 1800、排序排在最后。
     */
    private fun expectedSeconds(candidate: TaskCandidate, steps: List<Int>, usedTimes: Int): Int {
        if (candidate.taskType == TASK_TYPE_DYNAMIC) {
            return maxOf(candidate.seconds, DYNAMIC_ASK_SECONDS)
        }
        if (candidate.taskType != TASK_TYPE_STEPPED || steps.isEmpty()) return candidate.seconds
        var sum = 0
        for (i in 0 until STEPPED_LEVEL) {
            sum += steps[(usedTimes + i).coerceAtMost(steps.size - 1)]
        }
        return sum
    }

    private fun startWatchdog(ctx: FeatureContext) {
        val t = Thread({
            if (!pause(FIRST_DELAY_MS)) return@Thread
            while (!stopped.get() && !Thread.currentThread().isInterrupted) {
                runCatching { tick(ctx) }
                    .onFailure { ctx.log.warn("auto claim: tick failed: ${it.javaClass.simpleName}: ${it.message}") }
                if (!pause(TICK_MS)) break
            }
        }, "KugouAutoClaimWatch")
        t.isDaemon = true
        watchdogThread = t
        runCatching { t.start() }
            .onFailure { ctx.log.warn("auto claim: watchdog start failed: ${it.javaClass.simpleName}") }
    }

    /**
     * 可被打断的等待：正常睡满 [ms]，或被 [wakeUp] 提前叫醒。
     *
     * 用 `wait` 而不是 `Thread.sleep`，是因为"宿主刚把 qualification 拉下来"这个时机
     * 不该等下一轮定时器——数据齐了就该立刻判一次。`notifyAll` 在没人等待时会丢失，
     * 这正是想要的语义：唤醒不是事件队列，只是一次"别睡了"的催促。
     */
    private fun pause(ms: Long): Boolean {
        if (stopped.get()) return false
        synchronized(wakeLock) {
            if (stopped.get()) return false
            try {
                (wakeLock as Object).wait(ms)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return false
            }
        }
        return !stopped.get()
    }

    /** 叫醒守护线程立刻判一轮；没有线程在等待时是空操作。 */
    private fun wakeUp() {
        synchronized(wakeLock) {
            runCatching { (wakeLock as Object).notifyAll() }
        }
    }

    private fun tick(ctx: FeatureContext) {
        if (stopped.get()) return
        if (!busy.compareAndSet(false, true)) return
        try {
            evaluate(ctx)
        } finally {
            busy.set(false)
        }
    }

    private fun evaluate(ctx: FeatureContext) {
        if (cacheAt == 0L) {
            ctx.log.info("auto claim: no qualification cached yet, requesting one")
            refreshQualification(ctx)
            return
        }

        val ageSec = (SystemClock.elapsedRealtime() - cacheAt) / 1000
        val remaining = cacheLeft - ageSec

        // 诊断开关：`reward.forceClaim=1` 让本次不看剩余时长，直接走一次提交流程。
        // 只用于真机上单独验证某条任务的发奖路径，正常使用不会打开。
        //
        // 每次进程只放行一次：领取后会 refreshQualification，进而 captureQualification
        // 触发 wakeUp 叫醒下一轮，不加这个闸门就会自己喂自己、连续提交把当日次数打光。
        var force = ctx.flags.enabled(Flags.REWARD_FORCE_CLAIM)
        if (force) {
            if (forceDone) {
                return
            }
            ctx.log.info("auto claim: forceClaim set (once per process), ignoring remaining ${remaining}s")
        }

        if (!force && remaining >= THRESHOLD_SECONDS) {
            if (droughtClaimed) {
                droughtClaimed = false
                ctx.log.info("auto claim: remaining ${remaining}s, drought cleared")
            }
            if (ageSec > STALE_REFRESH_SEC) refreshQualification(ctx)
            return
        }

        // 注意：这里**不能**用 authExpiredTime 判断「是否开通免费听」。
        //
        // 实测 2026-11-30：时长耗尽后服务端下发的是
        // `authExpiredTime=0, authLeftSeconds=0` —— 0 表示「没有剩余时长了」，
        // 而不是「用户没开通」。免费听是每次领来的临时额度，用完天然归零。
        // 早期版本在这里要求 expiredAt 是真实时间戳，结果正是「时长空了需要补」
        // 这一种情况被跳过，比不判还糟。现在只判 left。
        if (!force && droughtClaimed) return

        val sinceAttempt = SystemClock.elapsedRealtime() - lastAttemptAt
        if (!force && lastAttemptAt != 0L && sinceAttempt < RETRY_COOLDOWN_MS) return

        if (cacheCanShow != 1) {
            ctx.log.info("auto claim: canShow=$cacheCanShow, nothing to claim")
            return
        }
        if (cacheCap > 0 && cacheUsed >= cacheCap) {
            ctx.log.info("auto claim: daily cap reached ($cacheUsed/$cacheCap)")
            return
        }

        // `reward.forceTask=<taskId>` 只试这一个。
        //
        // 查不到时**不伪造类型**：早期这里兜底成 `TaskCandidate(forced, 1, 0)`，
        // 于是指定一个不在当前任务表里的 id 会被当成单值任务提交，
        // 表现成"任务退化成只能拿 1800"，把排查带偏过一次。
        // 现在查不到就明说，不提交。
        //
        // 例外：显式给了 `reward.forceSeconds` 时允许构造一个"只为探测服务端上限"的候选，
        // 因为这条路径的全部意义就是绕开任务表去试任意 (taskId, seconds) 组合。
        // 这条分支会打出 WARN，正常使用永远不会走到。
        val forced = ctx.flags.raw(Flags.REWARD_FORCE_TASK)?.trim().orEmpty()
        val forcedSeconds = ctx.flags.raw(Flags.REWARD_FORCE_SECONDS)?.trim()?.toIntOrNull() ?: 0
        val ids = when {
            forced.isNotEmpty() -> {
                val hit = candidateIds.firstOrNull { it.id == forced }
                when {
                    // 显式指定秒数时**无条件覆盖**任务卡的值，哪怕任务在表里。
                    // 否则 `RecommendationFreeDialog` 这种"表里有、卡片 1800"的任务
                    // 永远只能报 1800，根本探不到服务端上限。
                    forcedSeconds > 0 -> {
                        ctx.log.warn(
                            "auto claim: forceTask=$forced forceSeconds=$forcedSeconds " +
                                "(overriding ${hit?.let { "task card ${it.seconds}s" } ?: "missing card"}; diagnostic only)"
                        )
                        listOf(TaskCandidate(forced, 1, forcedSeconds))
                    }
                    hit != null -> listOf(hit)
                    else -> {
                        ctx.log.warn(
                            "auto claim: forceTask=$forced not in current task table " +
                                "(${candidateIds.size} candidates), skipping submit"
                        )
                        return
                    }
                }
            }
            else -> candidateIds.ifEmpty { listOf(TaskCandidate(FALLBACK_TASK_ID, 1, 0)) }
        }
        lastAttemptAt = SystemClock.elapsedRealtime()
        // 闸门在提交前落，提交失败也不再自动重来，保证"打开 forceClaim 就只提交一次"。
        if (force) forceDone = true
        ctx.log.info(
            "auto claim: remaining ${remaining}s < ${THRESHOLD_SECONDS}s -> trying ${ids.size} " +
                "candidates (stepped=${ids.count { it.taskType == TASK_TYPE_STEPPED }})" +
                if (forced.isNotEmpty()) " forced=$forced" else ""
        )

        // 顺序挨个试：这个 id 服务端不认就换下一个，不做任何"哪个更可能成功"的预判。
        var granted = false
        for (step in ids.indices) {
            if (stopped.get()) return
            val candidate = ids[(taskCursor + step) % ids.size]
            if (submit(ctx, candidate)) {
                granted = true
                taskCursor = taskCursor + step + 1
                droughtClaimed = true
                val n = total.incrementAndGet()
                ctx.log.info("auto claim: topped up via ${candidate.id} (total $n this process)")
                break
            }
        }

        if (!granted) {
            taskCursor = 0
            ctx.log.warn("auto claim: all ${ids.size} candidate ids rejected, cooling down")
        }
        refreshQualification(ctx)
    }

    private fun refreshQualification(ctx: FeatureContext) {
        if (!sawHostRequest || stopped.get()) return
        val ids = seenTaskIds
        if (ids.isEmpty()) return
        val m = qualificationMethod ?: return
        runCatching {
            val arr = org.json.JSONArray()
            ids.forEach { arr.put(it) }
            m.invoke(null, *buildQualificationArgs(m, arr))
        }.onFailure {
            ctx.log.warn("auto claim: refresh qualification failed: ${it.javaClass.simpleName}: ${it.message}")
        }
    }

    /**
     * 按**参数个数**构造资格查询的实参。
     *
     * DexKit 用 `task_video/qualification` 这个 URL 串定位，命中的是真正发请求的那个方法，
     * 而它每个版本都可能包一层：
     *
     * | 宿主 | 方法 | 参数 |
     * |---|---|---|
     * | 20.6.4 | `we5.i#l` | `(JSONArray, String, boolean)` |
     * | 20.8.8 | `pk5.i#l` | `(JSONArray, String, boolean)` |
     * | 20.9.2 | `xj5.i#s` | `(JSONArray, String, boolean, boolean)` |
     *
     * 20.9.2 上 3 参的 `l()` 只是委托 `s(ids, ext, withDefaults, true)`，所以锚点扫到的是 `s`。
     * 按 3 个实参去 invoke 会直接抛
     * `IllegalArgumentException: Wrong number of arguments; expected 4, got 3`
     * ——2026-12-04 实测，领完奖后刷新资格就是这么失败的（缓存停在领取前，
     * 只能等宿主自己下一次请求来纠正）。
     *
     * 不去猜哪一个才是"真正对外的方法"：照宿主自己的装配方式补参数。
     * - 下标 0 = 任务 id 数组；
     * - 下标 1 = 扩展请求体，空串；
     * - boolean 参数：首个 boolean（`withDefaults`）始终传 `false`（不追加宿主默认的那批 id），
     *   当有 2 个及以上 boolean（如 20.9.2 的 4 参 `s(ids, ext, withDefaults, full)`）时，
     *   仅末位（`full`）传 `true`（等价于 `l()`，回写 `area_id` 与 auto-open 配置）。
     */
    private fun buildQualificationArgs(m: Method, ids: org.json.JSONArray): Array<Any?> {
        val types = m.parameterTypes
        val totalBooleans = types.count { it == java.lang.Boolean.TYPE }
        var seenBooleans = 0
        val args = arrayOfNulls<Any?>(types.size)
        for (i in args.indices) {
            args[i] = when (types[i]) {
                org.json.JSONArray::class.java -> ids
                String::class.java -> ""
                Integer.TYPE -> 0
                java.lang.Long.TYPE -> 0L
                java.lang.Boolean.TYPE -> {
                    seenBooleans++
                    totalBooleans >= 2 && seenBooleans == totalBooleans
                }
                else -> null
            }
        }
        return args
    }

    /**
     * 提交一次发奖。
     *
     * 请求参数跟着候选任务走，**不再有全局的固定申请值**：
     * - `task_type == 5` → `gradientRewardLevel = STEPPED_LEVEL`，宿主用 `qk5.r#b()` 按阶梯表
     *   累加出真正要申请多少；`seconds` 传同样算出来的值，保持请求体自洽。
     * - `task_type == 3`（h5_task）→ `gradientRewardLevel = 1` 与原版一致，但 `seconds`
     *   **按 [DYNAMIC_ASK_SECONDS] 报，不看卡片**：服务端对这类任务是「申请多少发多少」。
     * - 其它类型 → `gradientRewardLevel = 1`，宿主走 `d1(taskId)` 取该任务卡自己的 `seconds`。
     *
     * 2026-12-02 实测得到的上限规则：`max_seconds` 就是**该任务卡自己的 `seconds`**——
     * 拿 `HomePageIconRedDot`（卡片 1800）报 10800 会被截成 1800 并写 `c_seconds > max_seconds`；
     * 拿 `ImportPlaylist`（卡片 86400）报 86400 则 `s_seconds == c_seconds` 原样通过。
     * 所以对**普通任务**报得比卡片标称更多纯属无效，直接照卡片的来。
     *
     * 唯一的例外就是 h5_task：它没有 `max_seconds` 这一层，
     * 2026-12-05 报 10800 被 `30031`（当天次数已用完）挡住，2026-12-12 换新的一天报
     * 86400 直接足额发放。所以「不超过卡片」这条规则**不适用于 `task_type == 3`**，
     * 在 [expectedSeconds] 里已经分流。
     */
    private fun submit(ctx: FeatureContext, candidate: TaskCandidate): Boolean {
        val m = submitMethod ?: return false
        val stepped = candidate.taskType == TASK_TYPE_STEPPED
        val level = if (stepped) STEPPED_LEVEL else 1
        val asked = expectedSeconds(candidate, cacheSteps, cacheUsed.coerceAtLeast(0))

        val ext = org.json.JSONObject().apply {
            put("seconds", asked)
            put("receiveReason", 8)
            put("promotion_long_term_user", 0)
            put("h5_source_id", 13)
            put("extra_tasks_info", org.json.JSONArray())
        }
        ctx.log.info(
            "auto claim: submit ${candidate.id} type=${candidate.taskType} " +
                "level=$level asked=${asked}s"
        )
        val res = runCatching {
            m.invoke(null, *buildSubmitArgs(m, candidate.id, ext.toString(), cacheAreaId, level))
        }.onFailure {
            ctx.log.warn("auto claim: submit invoke failed: ${it.javaClass.simpleName}: ${it.message}")
        }.getOrNull()

        val entity = extractRewardEntity(res) ?: return false
        val status = (invoke(entity, "getStatus") as? Int) ?: 0
        if (status == 1) {
            val data = invoke(entity, "getData")
            val granted = (invoke(data, "getSeconds") as? Int) ?: 0
            val detail = invoke(data, "getIssued_detail") ?: ""
            if (granted in 1 until asked) {
                // 20.8.8 起服务端对单次发放封顶，超出部分直接截断：
                // `detail` 里会写 `c_seconds > max_seconds`。
                // 这不是失败，但"要 3 小时只给 30 分钟"必须说出来，
                // 否则会误以为额度够用。
                ctx.log.warn(
                    "auto claim: granted ${granted}s (asked ${asked}s, server capped) detail=$detail"
                )
            } else {
                ctx.log.info("auto claim: granted=${granted}s detail=$detail")
            }
            return true
        }
        // 服务端把真正的原因放在响应体里（例如 `{"data":{"message":"area_id illegal"}}`），
        // 只看 error_code 会一直猜。响应体 getter 返回唯一非 toString 的 String。
        ctx.log.warn(
            "auto claim: status=$status error=${invoke(entity, "getError_code")} " +
                "raw=${extractRawResponse(res)}"
        )
        return false
    }

    private fun extractRewardEntity(res: Any?): Any? {
        if (res == null) return null
        val getter = res.javaClass.declaredMethods.filter { m ->
            !Modifier.isStatic(m.modifiers) &&
                m.parameterCount == 0 &&
                m.returnType.simpleName == REWARD_ENTITY_SIMPLE_NAME
        }.singleOrNull()
        return if (getter != null) {
            runCatching {
                getter.isAccessible = true
                getter.invoke(res)
            }.getOrNull()
        } else {
            invoke(res, "c")
        }
    }

    private fun extractRawResponse(res: Any?): Any? {
        if (res == null) return null
        val getter = res.javaClass.declaredMethods.filter { m ->
            !Modifier.isStatic(m.modifiers) &&
                m.parameterCount == 0 &&
                m.returnType == String::class.java &&
                m.name != "toString"
        }.singleOrNull()
        return if (getter != null) {
            runCatching {
                getter.isAccessible = true
                getter.invoke(res)
            }.getOrNull()
        } else {
            invoke(res, "b")
        }
    }

    /**
     * 按**参数位置**构造发奖调用的实参。
     *
     * 发奖方法的签名逐版本漂移，而且不是简单追加——20.8.8 在 20.6.4 的下标 9 位置
     * **插入**了一个 `int savedTime`（试听已保存时长），其余参数整体后移：
     *
     * | 下标 | 20.6.4 (`we5.i#k`) | 20.8.8 (`pk5.i#m`) |
     * |---|---|---|
     * | 0 | adId | adId |
     * | 1 | adType | adType |
     * | 2 | **taskId** | **taskId** |
     * | 3 | extraSeconds | extraSeconds |
     * | 4 | gradientRewardLevel | gradientRewardLevel |
     * | 5 | recovered | recovered |
     * | 6 | **extJson** | **extJson** |
     * | 7 | externJson | externJson |
     * | 8 | playDuration | playDuration |
     * | 9 | orderNum(String) | **savedTime(int)** ← 新增 |
     * | 10 | areaId | orderNum |
     * | 11 | recoveredTime | areaId |
     * | 12 | sourceId | recoveredTime |
     * | 13 | autoOpen | sourceId |
     * | 14 | uniToken | autoOpen |
     * | 15 | — | uniToken |
     *
     * 所以前 9 位按下标写死、尾部 6 位从末尾锚定，中间的标量按反射拿到的类型补零值，
     * 这样再插一个参数也不至于整体错位。
     *
     * 关键约束：**下标 3 必须为 0**。非 0 时 `pk5\i.java` 会按 `&1`/`&2`/`&4`
     * 叠加 ClickIncentive / DownloadIncentive / LandingPageIncentive 奖励，
     * 使请求秒数和 `auth_sign` 的语义都不再单纯。
     *
     * 下标 6 必须非空：走空 extJson 分支时会用宿主内置盐值计算
     * `auth_sign = MD5(kugouid + seconds + <宿主内置盐值>)`，那条路算出来的值我们无法复现。
     */
    private fun buildSubmitArgs(
        m: Method,
        taskId: String,
        extJson: String,
        areaId: String,
        gradientLevel: Int
    ): Array<Any?> {
        val n = m.parameterTypes.size
        val args = arrayOfNulls<Any?>(n)

        // 前 9 个两版一致，按下标写死。
        args[0] = ""            // adId
        args[1] = ""            // adType
        args[2] = taskId
        args[3] = 0             // extraSeconds：必须 0，否则叠加额外激励
        args[4] = gradientLevel // gradientRewardLevel：阶梯任务要 >1 才会累加
        args[5] = 0             // recovered
        args[6] = extJson       // 非空 -> 跳过宿主内部 auth_sign 计算
        args[7] = ""            // externJson
        args[8] = 0L            // playDuration

        // 尾部 6 个也两版一致，从末尾锚定，中间多出来的 int 自然落到 args[9]。
        // 逐位写死会踩到"新版本插参"的坑：2026-12-02 实测把 sourceId(long) 填成了 "02"，
        // 报 `argument 14 has type long, got java.lang.String`。
        if (n >= 15) {
            args[n - 6] = UUID.randomUUID().toString() // orderNum
            args[n - 5] = areaId                       // areaId：必须用服务端下发的值
            args[n - 4] = 0L                           // recoveredTime
            args[n - 3] = 36L                          // sourceId
            args[n - 2] = false                        // autoOpen
            args[n - 1] = null                         // uniToken
        }

        // 中间新增的标量参数（20.8.8 的 savedTime）一律给类型零值。
        for (i in 9 until (n - 6).coerceAtLeast(9)) {
            args[i] = when (m.parameterTypes[i]) {
                Integer.TYPE -> 0
                java.lang.Long.TYPE -> 0L
                java.lang.Boolean.TYPE -> false
                else -> args[i]
            }
        }
        return args
    }

    private fun invoke(target: Any?, name: String): Any? {
        if (target == null) return null
        return runCatching {
            target.javaClass.getMethod(name).apply { isAccessible = true }.invoke(target)
        }.getOrNull()
    }

    /**
     * 一个可提交的发奖候选。
     *
     * `taskType` 决定宿主走哪条算秒数的路；`seconds` 是该任务卡标称的时长
     * （只用于单值分支，且服务端仍会按 `max_seconds` 截断）。
     */
    private data class TaskCandidate(
        val id: String,
        val taskType: Int,
        val seconds: Int
    )

    private companion object {
        const val REWARD_ENTITY_SIMPLE_NAME = "RewardAdEntity"

        /** `task_type` 为 5 时宿主走 `qk5.r#b(gradientRewardLevel)` 阶梯累加。 */
        const val TASK_TYPE_STEPPED = 5

        /**
         * `task_type` 为 3 时是 h5_task（宿主侧叫 dynamic task），**申请多少发多少**。
         *
         * 服务端在 `issued_detail` 首段写 `dynamic task` 的就是这一类；
         * 首段为空的是普通任务，一律被截到卡片自己的 `seconds`（`c_seconds > max_seconds`）。
         *
         * 判定不能看 `total_number == 1`——`freemodebanner` 也是 1 次，但它照样被截断。
         * 2026-12-05 真机四次对照实验定下的判据只有 `task_type`。
         */
        const val TASK_TYPE_DYNAMIC = 3

        /**
         * 动态任务的申请量。**没有服务端封顶**，实测所以按「一天」报。
         *
         * 2026-12-12 真机：`RecommendationFreeDialog`（`task_type=3`、卡片 1800、`total_number=1`）
         * 申请 86400 → 实发 86400，`issued_detail=dynamic task, 1800,86400,s_seconds < c_seconds`，
         * 余额 `8821 → 95220`。再高的值（172800 之类）没测过，等下一次 `used_times` 重置再验。
         *
         * 报 86400 的实际意义：`ImportPlaylist` 一次也是 86400，两个任务各领一次就是 48 h；
         * 但日常一天只需要一次 24 h，所以它真正的价值是**在 `ImportPlaylist` 不在任务表里时顶上**
         * （宿主有两套任务表，歌单页那套只有 19 条、没有 `ImportPlaylist`）。
         */
        const val DYNAMIC_ASK_SECONDS = 86_400

        /**
         * 阶梯任务的 `gradientRewardLevel`：本次覆盖几步阶梯。
         *
         * `qk5.r#b(level)`（20.9.2 是 `yj5.t#b(level)`）从 `usedTimes` 起连续累加 level 步。
         * 具体多少秒完全取决于服务端下发的阶梯表，例如：
         * - `[2400, 1800×9]` 时 4 步约 7200s（20.8.8 实测）；
         * - `[1800, 1200]×5` 时 4 步 = 6000s（20.9.2 实测）。
         *
         * 所以这里的估算只是**用来排序候选**，真实值以服务端回包里的 `seconds` 为准。
         */
        const val STEPPED_LEVEL = 4

        /**
         * 剩余低于这个值就补。
         *
         * 这里有两个约束，方向相反，必须同时满足：
         *
         * 1. **必须大于 [RETRY_COOLDOWN_MS]**（秒）。任务全被拒时会进冷却，
         *    如果阈值 <= 冷却时长，冷却结束时剩余时长已经归零，一次重试机会都拿不到。
         *    曾经是 600s 阈值配 600s 冷却，正好踩在这个坑上。
         * 2. **必须小于最小可发放量 1800s**（阶梯单步 / 单值任务卡的常见值）。
         *    阈值如果 >= 1800，刚补完就又低于阈值，会每轮都触发、每轮消耗一次当日次数。
         *
         * 900s 落在 `(180s, 1800s)` 之间，两头都留了余量。
         *
         * 补得再早也不浪费次数：每日上限 `number=10` × 1800s = 18000s = 5 小时，
         * 正好等于单次 1800s 时的额度天花板，阈值大小不影响这条上限。
         * 而当候选里有 `ImportPlaylist`（86400s）时，一次就够 24 小时，一天只需一次。
         */
        const val THRESHOLD_SECONDS = 900

        /**
         * 任务表完全读不到时的兜底 taskId，也是首次实测走通的 `DetailPageProcessBar` 同类。
         *
         * 仅在 `getTasks_info` 取不到任何 id 时使用；正常情况下总是优先用服务端下发
         * 的真实任务 id。
         */
        const val FALLBACK_TASK_ID = "Surprisetask"

        /**
         * 冷启动后首轮检查的兜底延迟。
         *
         * 正常情况下用不到——宿主自己一请求 qualification，[captureQualification] 就会
         * [wakeUp] 把线程叫起来。这个值只是"宿主迟迟不发请求"时的保险。
         * 原来写 45s 是为了等登录态就绪，但缓存里已经有 `authLeftSeconds` 就说明
         * 宿主已经就绪，继续等纯属浪费。
         */
        const val FIRST_DELAY_MS = 5_000L
        const val TICK_MS = 60_000L
        const val STALE_REFRESH_SEC = 1800L

        /**
         * 全部候选被拒后的冷却。
         *
         * 必须显著小于 [THRESHOLD_SECONDS]，否则冷却跑完剩余时长已归零，
         * 一次重试窗口都留不出来。600s 阈值配 600s 冷却就踩过这个坑，现在改成
         * 900s 阈值配 180s 冷却，冷却期内能再试约 5 次。
         */
        const val RETRY_COOLDOWN_MS = 180_000L
    }
}
