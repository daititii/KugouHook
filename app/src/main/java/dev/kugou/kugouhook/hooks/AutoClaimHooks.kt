package dev.kugou.kugouhook.hooks

import android.os.SystemClock
import dev.kugou.kugouhook.ClassResolver
import dev.kugou.kugouhook.Flags
import dev.kugou.kugouhook.HookManager
import dev.kugou.kugouhook.ModuleLog
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * 「按需补时长」：剩余免费听时长掉到 [THRESHOLD_SECONDS] 以下时，
 * 直接调宿主自己的发奖 API 补 [CLAIM_SECONDS]，不经过广告播放。
 *
 * ## 为什么这条路成立（实证依据）
 *
 * 实机抓到的真实发奖调用（`probe.reward.submit`，20:48:38）：
 *
 * ```
 * we5.i#k(arg0="" arg1="" arg2="DetailPageProcessBar" arg3=0 arg4=1 arg5=0
 *         arg6={"seconds":10800,"receiveReason":8,"h5_source_id":13,
 *               "gdtPlacement":"10061901","gdt_type_svar1":2}
 *         arg7="" arg8=0 arg9="f6baa2d3-..." arg10="02" arg11=1795956518644
 *         arg12=36 arg13=false arg14=null)
 *  → status=1 seconds=10800
 *    issued_detail='dynamic task, 1800,10800,s_seconds < c_seconds'
 * ```
 *
 * 三个关键事实：
 *
 * 1. **`seconds` 由调用方给定**。`we5.i#k` 在 `p34`（arg6）非空时走
 *    `we5\i.java:424-433` 分支：把 arg6 的所有 key 原样 `put` 进请求体，
 *    `seconds` 直接取自 arg6。服务端只做 `s_seconds < c_seconds` 的上限校验
 *    （`issued_detail` 里写得很清楚），**不校验「是否真的浏览了 5 秒」**。
 * 2. **签名在方法内部算**。`auth_sign = MD5(kugouid + seconds + <宿主内置盐值>)`
 *    （`we5\i.java:327-331`），kugouid 走 `yc3.a.s1()`，`user_auth` 走
 *    `com.kugou.framework.musicfees.server.d.o()`。这些全在 `we5.i#k` 内部完成，
 *    外部不需要拿到任何密钥。
 * 3. **`we5.i#k` 在整个宿主里只有一个调用方**
 *    （`StrenDialogPlayAdVideoManager$n:49`，全树确认）。所以我们直接调它，
 *    不经过任何广告 SDK、不触发曝光、不需要 uni_token。
 *
 * ## 为什么不是「伪造 HTTP 请求」
 *
 * 手搓 `POST /ads.gateway/v5/task_video/reward` 要自己复刻：kugouid、dfid、
 * user_auth、q36、clienttoken、plat/channel/networktype/operator，外加
 * `auth_sign` 和 `ParamGenerator.j0()` 的公共参数。任何一项错都会被判为非法请求，
 * 而且这些值随会话变化。**直接调 `we5.i#k` 等于让宿主自己组装这些**，
 * 稳定性和成功率都远高于手搓。
 *
 * ## 策略：按需补，不是能领就领
 *
 * 唯一的硬约束是**次数**（服务端 `usedTimes` vs `number=10`），每次请求固定消耗 1 次，
 * 与报多少秒无关。所以「能领就领」等于一开机就把当天额度烧光，
 * 真正需要时长的时候反而没得领。
 *
 * 这里改成纯按需：
 *
 * - 只在 `剩余 < 1800s（0.5h）` 时动手，一次补 `10800s（3h）`；
 * - 一个「枯水期」只补一次（[droughtClaimed]），补完剩余变正，阈值自然不再触发；
 * - 失败有 10 分钟冷却，不会连点。
 *
 * ## 剩余时间从哪来
 *
 * 不用 `RewardAdFreeListenTimeManager#g()`：它的 `a` 字段只在 `o()` 里赋值，
 * 领取之后不会被重算，会一直停在旧值上，导致补完立刻又判成「该补」。
 *
 * 改用发奖资格响应里的 `authLeftSeconds` —— 那是服务端算好的剩余秒数，
 * 每次 `we5.i#n` 都会刷新，补完刷新一次就立刻反映新值。缓存后按
 * [SystemClock.elapsedRealtime] 自然衰减，不依赖服务器与手机的时钟对齐。
 *
 * ## 安全性设计
 *
 * - 默认关闭，由 `reward.autoClaim` 打开。
 * - 不绕过频控：`canShow != 1` 或 `usedTimes >= number` 直接停手，
 *   服务端也会按 `usedTimes` 拒绝超额请求，这里只是不去做无意义的请求。
 * - `authExpiredTime` 不像真实时间戳时（用户根本没开通免费听）不动手。
 * - 失败只记日志，不重试风暴、不改宿主状态，绝不抛到宿主线程。
 */
class AutoClaimHooks(
    private val resolver: ClassResolver,
    private val hooks: HookManager,
    private val log: ModuleLog,
    private val flags: Flags
) {

    private val total = AtomicInteger(0)

    /** 一轮评估只跑一个，避免看门狗和 hook 回调撞车。 */
    private val busy = AtomicBoolean(false)

    // ---- 资格缓存：全部由 `we5.i#n` 的返回值填充 ----

    /** 缓存时刻（[SystemClock.elapsedRealtime]），`0` 表示还没拿到过。 */
    @Volatile
    private var cacheAt = 0L

    /** 服务端算好的剩余秒数（`authLeftSeconds`）。 */
    @Volatile
    private var cacheLeft = -1

    /** 到期时间戳，用来判断「用户到底有没有开通免费听」。 */
    @Volatile
    private var cacheExpiredAt = 0L

    @Volatile
    private var cacheUsed = -1

    @Volatile
    private var cacheCap = -1

    @Volatile
    private var cacheCanShow = -1

    /** 本次该拿哪个 taskId 提交，从任务表里挑一个还能领的。 */
    @Volatile
    private var cacheTaskId: String? = null

    /**
     * 最近一次 `we5.i#n` 任务 id 数组的**快照**，用于我们自己主动刷新资格。
     *
     * 存 `List<String>` 而不是原始 `JSONArray`：`we5.i#e(p4, p5)` 在 `p5`
     * 为 true 时会**原地** `put` 14 个额外 id（`we5\i.java:14-29`），
     * 复用同一个数组会让它每次刷新都变长。这里只留字符串，每次重建。
     */
    @Volatile
    private var baseTaskIds: List<String>? = null

    /** 是否见过宿主自己发起过资格请求。没有的话我们也不主动造请求。 */
    @Volatile
    private var sawHostRequest = false

    /** 当前「枯水期」是否已经补过，避免补完还没刷新时就重复提交。 */
    @Volatile
    private var droughtClaimed = false

    /** 上次尝试提交的时刻，用于失败冷却。 */
    @Volatile
    private var lastAttemptAt = 0L

    fun install() {
        if (!flags.enabled(FLAG_AUTO_CLAIM)) {
            log.info("auto claim disabled (set $FLAG_AUTO_CLAIM=1 in kugouhook.flags to enable)")
            return
        }
        log.info(
            "auto claim enabled (need-based): top up ${CLAIM_SECONDS}s when remaining " +
                "< ${THRESHOLD_SECONDS}s, bypassing ad playback"
        )
        installQualificationObserver()
        startWatchdog()
    }

    /**
     * 观测 `we5.i#n` 的返回值，只做缓存，不做决策。
     *
     * 选这个时机而不是「启动时」或「轮询」：资格响应里带 `canShow` / `usedTimes` /
     * `number` / `authLeftSeconds` / `tasks_info`，是唯一能同时拿到
     * 「还剩多少时长」「能不能领」「领哪个任务」的地方。
     */
    private fun installQualificationObserver() {
        val m = resolver.findMethod(
            "we5.i", "n",
            "org.json.JSONArray", "String", "boolean"
        )
        hooks.install("reward.autoClaim.qualification", m) { chain ->
            val result = chain.proceed()
            runCatching { captureQualification(result, chain.args) }
                .onFailure { log.warn("auto claim: capture failed: ${it.javaClass.simpleName}: ${it.message}") }
            result
        }
    }

    /** 把一份资格响应折进缓存。任何字段缺失都只是少记一项，不影响其余。 */
    private fun captureQualification(entity: Any?, args: List<Any?>) {
        sawHostRequest = true
        // 快照任务 id 列表（去重），供我们自己刷新时重建数组。
        baseTaskIds = runCatching {
            val arr = args.getOrNull(0) as? org.json.JSONArray ?: return@runCatching null
            (0 until arr.length()).mapNotNull { arr.optString(it) }
                .filter { it.isNotEmpty() }
                .distinct()
        }.getOrNull()

        val data = invoke(entity, "getData") ?: return

        val left = (invoke(data, "getAuthLeftSeconds") as? Int) ?: return
        cacheLeft = left
        cacheAt = SystemClock.elapsedRealtime()
        cacheExpiredAt = (invoke(data, "getAuthExpiredTime") as? Long) ?: 0L
        cacheUsed = (invoke(data, "getUsedTimes") as? Int) ?: -1
        cacheCap = (invoke(data, "getNumber") as? Int) ?: -1
        cacheCanShow = (invoke(data, "getCanShow") as? Int) ?: -1
        cacheTaskId = pickTask(data)

        log.info(
            "auto claim: qualification left=${left}s used=$cacheUsed/$cacheCap " +
                "canShow=$cacheCanShow task=$cacheTaskId"
        )
    }

    /**
     * 挑一个还没领满的浏览类任务（`task_type == 3`）。
     *
     * `taskId` 会经 `xe5.p#c(p30)` 换算成请求体里的 `task_type`，所以不能乱填。
     * 挑不到时退回 [DEFAULT_TASK_ID]（已实证可用的那个）。
     */
    private fun pickTask(data: Any): String? {
        val tasks = invoke(data, "getTasks_info") as? Iterable<*> ?: return DEFAULT_TASK_ID
        return tasks.asSequence()
            .filterNotNull()
            .firstOrNull { t ->
                val id = invoke(t, "getTask_id") as? String ?: return@firstOrNull false
                val type = (invoke(t, "getTask_type") as? Int) ?: 0
                val totalNum = (invoke(t, "getTotal_number") as? Int) ?: 0
                val usedTimes = (invoke(t, "getUsed_times") as? Int) ?: 0
                id.isNotEmpty() && type == 3 && totalNum > 0 && usedTimes < totalNum
            }
            ?.let { invoke(it, "getTask_id") as? String }
            ?: DEFAULT_TASK_ID
    }

    /**
     * 看门狗：每 [TICK_MS] 评估一次「要不要补」。
     *
     * 用独立线程而不是定时器 / `Handler`：宿主会抢主 Looper
     * （`com.kugou.snow.LooperThreadThief.snowLoop`），任何依赖主线程时序的设计都不稳。
     * 线程是 daemon，进程死了自然结束，不需要宿主配合。
     */
    private fun startWatchdog() {
        val t = Thread({
            sleepQuietly(FIRST_DELAY_MS)
            while (true) {
                runCatching { tick() }
                    .onFailure { log.warn("auto claim: tick failed: ${it.javaClass.simpleName}: ${it.message}") }
                sleepQuietly(TICK_MS)
            }
        }, "KugouAutoClaimWatch")
        t.isDaemon = true
        runCatching { t.start() }
            .onFailure { log.warn("auto claim: watchdog start failed: ${it.javaClass.simpleName}") }
    }

    private fun tick() {
        if (!busy.compareAndSet(false, true)) return
        try {
            evaluate()
        } finally {
            busy.set(false)
        }
    }

    private fun evaluate() {
        if (cacheAt == 0L) {
            // 还没有任何资格数据：主动拉一次，下一次 tick 再判断。
            log.info("auto claim: no qualification cached yet, requesting one")
            refreshQualification()
            return
        }

        val ageSec = (SystemClock.elapsedRealtime() - cacheAt) / 1000
        val remaining = cacheLeft - ageSec

        // 剩余充足：抖掉的枯水期标记，顺手按需刷新缓存。
        if (remaining >= THRESHOLD_SECONDS) {
            if (droughtClaimed) {
                droughtClaimed = false
                log.info("auto claim: remaining ${remaining}s, drought cleared")
            }
            if (ageSec > STALE_REFRESH_SEC) refreshQualification()
            return
        }

        // 用户根本没开通免费听（没有真实的到期时间戳）时不动手，别白烧额度。
        if (cacheExpiredAt < MIN_PLAUSIBLE_TS) {
            log.info("auto claim: free listen not provisioned (expiredAt=$cacheExpiredAt), skip")
            return
        }

        if (droughtClaimed) return

        val sinceAttempt = SystemClock.elapsedRealtime() - lastAttemptAt
        if (lastAttemptAt != 0L && sinceAttempt < RETRY_COOLDOWN_MS) return

        if (cacheCanShow != 1) {
            log.info("auto claim: canShow=$cacheCanShow, nothing to claim")
            return
        }
        if (cacheCap > 0 && cacheUsed >= cacheCap) {
            log.info("auto claim: daily cap reached ($cacheUsed/$cacheCap)")
            return
        }

        val taskId = cacheTaskId ?: DEFAULT_TASK_ID
        lastAttemptAt = SystemClock.elapsedRealtime()
        log.info(
            "auto claim: remaining ${remaining}s < ${THRESHOLD_SECONDS}s " +
                "-> topping up ${CLAIM_SECONDS}s via $taskId"
        )
        if (submit(taskId, CLAIM_SECONDS)) {
            droughtClaimed = true
            val n = total.incrementAndGet()
            log.info("auto claim: topped up +${CLAIM_SECONDS}s (total $n this process)")
        } else {
            log.warn("auto claim: top-up rejected for $taskId, cooling down")
        }
        // 无论成败都刷新一次，把最新的 left / usedTimes 拿回来。
        refreshQualification()
    }

    /**
     * 主动拉一次资格。
     *
     * 只在**见过宿主自己发起过请求之后**才做 —— 我们需要它的 `tasks_id` 数组作为模板。
     * 自己凭空造一个数组也能发请求，但那就等于替宿主决定「查哪些任务位」，
     * 属于多余的臆造；拿真实入参重建则与宿主行为一致。
     */
    private fun refreshQualification() {
        if (!sawHostRequest) return
        val ids = baseTaskIds ?: return
        if (ids.isEmpty()) return
        runCatching {
            val m = resolver.findMethod(
                "we5.i", "n",
                "org.json.JSONArray", "String", "boolean"
            ) ?: return
            val arr = org.json.JSONArray()
            ids.forEach { arr.put(it) }
            // p13="" / p14=false：与观测到的第一种真实调用同形。
            m.invoke(null, arr, "", false)
        }.onFailure {
            log.warn("auto claim: refresh qualification failed: ${it.javaClass.simpleName}: ${it.message}")
        }
    }

    private fun sleepQuietly(ms: Long) {
        runCatching { Thread.sleep(ms) }
    }

    /**
     * 调用宿主自己的发奖 API：`we5.i#k`。
     *
     * 15 个参数按 `we5.i#k` 的签名（`we5\i.java:134`）逐个对应：
     *
     * | # | 形参 | 实测值 | 这里给 |
     * |---|---|---|---|
     * | 0 | p28 adId | "" | ""  —— 非广告任务本来就是空 |
     * | 1 | p29 adType | "" | "" |
     * | 2 | p30 taskId | "DetailPageProcessBar" | 选中的 taskId |
     * | 3 | p31 extraSeconds | 0 | 0 —— 非 0 会触发 ClickIncentive 加成，见下 |
     * | 4 | p32 gradientLevel | 1 | 1 |
     * | 5 | p33 recovered | 0 | 0 |
     * | 6 | p34 extJson | {"seconds":10800,...} | {"seconds":N,"receiveReason":8,...} |
     * | 7 | p35 externExtra | "" | "" |
     * | 8 | p36 finishTime | 0 | 0 |
     * | 9 | p38 orderNum | uuid | 每次新 UUID（幂等键） |
     * | 10 | p39 areaId | "02" | "02" |
     * | 11 | p40 recoveredTime | ts | 0 |
     * | 12 | p42 sourceId | 36 | 36 |
     * | 13 | p44 autoOpenBonus | false | false |
     * | 14 | p45 uniToken | null | null —— 非广告任务不需要 |
     *
     * `p31` 必须为 0：`we5\i.java:265-309` 里 `(p31 & 1/2/4)` 会分别追加
     * ClickIncentive / DownloadIncentive / LandingPageIncentive 的加成时长，
     * 那是「真的点了广告」才该拿的，这里不该伪造。
     */
    private fun submit(taskId: String, seconds: Int): Boolean {
        val ext = org.json.JSONObject().apply {
            put("seconds", seconds)
            put("receiveReason", 8)
            put("promotion_long_term_user", 0)
            put("h5_source_id", 13)
            put("extra_tasks_info", org.json.JSONArray())
        }
        val res = runCatching {
            val m = resolver.findMethod(
                "we5.i", "k",
                "String", "String", "String", "int", "int", "int", "String", "String",
                "long", "String", "String", "long", "long", "boolean", "String"
            ) ?: return@runCatching null
            m.invoke(
                null,
                "", "", taskId,
                0, 1, 0,
                ext.toString(), "",
                0L,
                java.util.UUID.randomUUID().toString(),
                "02",
                0L, 36L,
                false, null
            )
        }.onFailure {
            log.warn("auto claim: we5.i#k invoke failed: ${it.javaClass.simpleName}: ${it.message}")
        }.getOrNull()

        val entity = invoke(res, "c") ?: return false
        val status = (invoke(entity, "getStatus") as? Int) ?: 0
        if (status == 1) {
            val data = invoke(entity, "getData")
            val granted = (invoke(data, "getSeconds") as? Int) ?: 0
            val detail = invoke(data, "getIssued_detail") ?: ""
            log.info("auto claim: granted=${granted}s detail=$detail")
            return true
        }
        log.warn("auto claim: status=$status error=${invoke(entity, "getError_code")}")
        return false
    }

    /** 反射调 getter：任何异常都吞掉，绝不影响宿主。 */
    private fun invoke(target: Any?, name: String): Any? {
        if (target == null) return null
        return runCatching {
            target.javaClass.getMethod(name).apply { isAccessible = true }.invoke(target)
        }.getOrNull()
    }

    companion object {
        const val FLAG_AUTO_CLAIM = "reward.autoClaim"

        /**
         * 低于这个剩余秒数才补：0.5 小时。
         *
         * 用户明确要求的阈值。设太高的后果是「一直很满也一直补」，把当天次数白烧掉。
         */
        private const val THRESHOLD_SECONDS = 1800

        /**
         * 一次补多少秒：3 小时（10800）。
         *
         * 这个值是**实测通过**的：`10800 → 10800`，`issued_detail` 里
         * `s_seconds < c_seconds`，说明还在服务端上限之内，不是绕过校验。
         * 不取更大的值，是为了在「够用」和「别把账号行为做得太扎眼」之间取平衡。
         */
        private const val CLAIM_SECONDS = 10800

        /** 挑不到任务时的兜底 taskId，已实证可提交成功。 */
        private const val DEFAULT_TASK_ID = "Surprisetask"

        /** 小于这个值的「到期时间」肯定不是真实时间戳。 */
        private const val MIN_PLAUSIBLE_TS = 1_000_000_000L

        /** 看门狗首次评估前的等待：给宿主把启动期网络和初始化跑完。 */
        private const val FIRST_DELAY_MS = 45_000L

        /** 评估间隔。60 秒对「0.5 小时」这个量级的阈值绰绰有余。 */
        private const val TICK_MS = 60_000L

        /** 缓存超过这个时长就顺手刷一次，避免长时间前台挂着时值越来越旧。 */
        private const val STALE_REFRESH_SEC = 1800L

        /** 提交失败后的冷却，避免连点。 */
        private const val RETRY_COOLDOWN_MS = 600_000L
    }
}
