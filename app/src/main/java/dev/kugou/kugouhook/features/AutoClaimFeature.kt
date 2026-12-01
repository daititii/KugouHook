package dev.kugou.kugouhook.features

import android.os.SystemClock
import dev.kugou.kugouhook.runtime.Feature
import dev.kugou.kugouhook.runtime.FeatureContext
import dev.kugou.kugouhook.runtime.Flags
import dev.kugou.kugouhook.targets.KugouTargets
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
    override val requiresAuditedVersion = true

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

    @Volatile
    private var cacheTaskId: String? = null

    @Volatile
    private var baseTaskIds: List<String>? = null

    @Volatile
    private var sawHostRequest = false

    @Volatile
    private var droughtClaimed = false

    @Volatile
    private var lastAttemptAt = 0L

    override fun isEnabled(ctx: FeatureContext): Boolean = ctx.flags.enabled(Flags.REWARD_AUTO_CLAIM)

    override fun install(ctx: FeatureContext) {
        ctx.log.info(
            "auto claim enabled (need-based): top up ${CLAIM_SECONDS}s when remaining " +
                "< ${THRESHOLD_SECONDS}s, bypassing ad playback"
        )
        ctx.hooks.onTeardown("reward.autoClaim.watchdog") { stop() }
        installQualificationObserver(ctx)
        startWatchdog(ctx)
    }

    fun stop() {
        stopped.set(true)
        watchdogThread?.interrupt()
        watchdogThread = null
    }

    private fun installQualificationObserver(ctx: FeatureContext) {
        val m = ctx.resolver.findMethod(
            KugouTargets.AutoClaim.REWARD_API_CLASS,
            KugouTargets.AutoClaim.QUALIFICATION_METHOD,
            "org.json.JSONArray",
            "String",
            "boolean"
        )
        ctx.hooks.install("reward.autoClaim.qualification", m) { chain ->
            val result = chain.proceed()
            runCatching { captureQualification(ctx, result, chain.args) }
                .onFailure { ctx.log.warn("auto claim: capture failed: ${it.javaClass.simpleName}: ${it.message}") }
            result
        }
    }

    private fun captureQualification(ctx: FeatureContext, entity: Any?, args: List<Any?>) {
        sawHostRequest = true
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
        cacheUsed = (invoke(data, "getUsedTimes") as? Int) ?: -1
        cacheCap = (invoke(data, "getNumber") as? Int) ?: -1
        cacheCanShow = (invoke(data, "getCanShow") as? Int) ?: -1
        cacheTaskId = pickTask(data)

        ctx.log.info(
            "auto claim: qualification left=${left}s used=$cacheUsed/$cacheCap " +
                "canShow=$cacheCanShow task=$cacheTaskId"
        )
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
     * 所以这里只负责"**给出一个像样的 taskId**"：优先带 `entrance_id` 的真入口任务，
     * 否则取第一个非空 id，最后兜底 [FALLBACK_TASK_ID]。永远返回非空。
     */
    private fun pickTask(data: Any): String {
        val tasks = invoke(data, "getTasks_info") as? Iterable<*> ?: return FALLBACK_TASK_ID
        return tasks.asSequence()
            .filterNotNull()
            .mapNotNull { t ->
                val id = invoke(t, "getTask_id") as? String ?: return@mapNotNull null
                if (id.isEmpty()) return@mapNotNull null
                val entrance = (invoke(t, "getEntrance_id") as? Int) ?: 0
                id to entrance
            }
            .sortedByDescending { it.second != 0 }
            .firstOrNull()
            ?.first
            ?: FALLBACK_TASK_ID
    }

    private fun startWatchdog(ctx: FeatureContext) {
        val t = Thread({
            if (!sleepQuietly(FIRST_DELAY_MS)) return@Thread
            while (!stopped.get() && !Thread.currentThread().isInterrupted) {
                runCatching { tick(ctx) }
                    .onFailure { ctx.log.warn("auto claim: tick failed: ${it.javaClass.simpleName}: ${it.message}") }
                if (!sleepQuietly(TICK_MS)) break
            }
        }, "KugouAutoClaimWatch")
        t.isDaemon = true
        watchdogThread = t
        runCatching { t.start() }
            .onFailure { ctx.log.warn("auto claim: watchdog start failed: ${it.javaClass.simpleName}") }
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

        if (remaining >= THRESHOLD_SECONDS) {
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
        if (droughtClaimed) return

        val sinceAttempt = SystemClock.elapsedRealtime() - lastAttemptAt
        if (lastAttemptAt != 0L && sinceAttempt < RETRY_COOLDOWN_MS) return

        if (cacheCanShow != 1) {
            ctx.log.info("auto claim: canShow=$cacheCanShow, nothing to claim")
            return
        }
        if (cacheCap > 0 && cacheUsed >= cacheCap) {
            ctx.log.info("auto claim: daily cap reached ($cacheUsed/$cacheCap)")
            return
        }

        val taskId = cacheTaskId ?: FALLBACK_TASK_ID
        lastAttemptAt = SystemClock.elapsedRealtime()
        ctx.log.info(
            "auto claim: remaining ${remaining}s < ${THRESHOLD_SECONDS}s " +
                "-> topping up ${CLAIM_SECONDS}s via $taskId"
        )
        if (submit(ctx, taskId, CLAIM_SECONDS)) {
            droughtClaimed = true
            val n = total.incrementAndGet()
            ctx.log.info("auto claim: topped up +${CLAIM_SECONDS}s (total $n this process)")
        } else {
            ctx.log.warn("auto claim: top-up rejected for $taskId, cooling down")
        }
        refreshQualification(ctx)
    }

    private fun refreshQualification(ctx: FeatureContext) {
        if (!sawHostRequest || stopped.get()) return
        val ids = baseTaskIds ?: return
        if (ids.isEmpty()) return
        runCatching {
            val m = ctx.resolver.findMethod(
                KugouTargets.AutoClaim.REWARD_API_CLASS,
                KugouTargets.AutoClaim.QUALIFICATION_METHOD,
                "org.json.JSONArray",
                "String",
                "boolean"
            ) ?: return
            val arr = org.json.JSONArray()
            ids.forEach { arr.put(it) }
            m.invoke(null, arr, "", false)
        }.onFailure {
            ctx.log.warn("auto claim: refresh qualification failed: ${it.javaClass.simpleName}: ${it.message}")
        }
    }

    private fun sleepQuietly(ms: Long): Boolean {
        if (stopped.get()) return false
        return try {
            Thread.sleep(ms)
            !stopped.get()
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
    }

    private fun submit(ctx: FeatureContext, taskId: String, seconds: Int): Boolean {
        val ext = org.json.JSONObject().apply {
            put("seconds", seconds)
            put("receiveReason", 8)
            put("promotion_long_term_user", 0)
            put("h5_source_id", 13)
            put("extra_tasks_info", org.json.JSONArray())
        }
        val res = runCatching {
            val m = ctx.resolver.findMethod(
                KugouTargets.AutoClaim.REWARD_API_CLASS,
                KugouTargets.AutoClaim.SUBMIT_REWARD_METHOD,
                "String", "String", "String", "int", "int", "int", "String", "String",
                "long", "String", "String", "long", "long", "boolean", "String"
            ) ?: return@runCatching null
            m.invoke(
                null,
                "", "", taskId,
                0, 1, 0,
                ext.toString(), "",
                0L,
                UUID.randomUUID().toString(),
                "02",
                0L, 36L,
                false, null
            )
        }.onFailure {
            ctx.log.warn("auto claim: we5.i#k invoke failed: ${it.javaClass.simpleName}: ${it.message}")
        }.getOrNull()

        val entity = invoke(res, "c") ?: return false
        val status = (invoke(entity, "getStatus") as? Int) ?: 0
        if (status == 1) {
            val data = invoke(entity, "getData")
            val granted = (invoke(data, "getSeconds") as? Int) ?: 0
            val detail = invoke(data, "getIssued_detail") ?: ""
            ctx.log.info("auto claim: granted=${granted}s detail=$detail")
            return true
        }
        ctx.log.warn("auto claim: status=$status error=${invoke(entity, "getError_code")}")
        return false
    }

    private fun invoke(target: Any?, name: String): Any? {
        if (target == null) return null
        return runCatching {
            target.javaClass.getMethod(name).apply { isAccessible = true }.invoke(target)
        }.getOrNull()
    }

    private companion object {
        const val THRESHOLD_SECONDS = 1800
        const val CLAIM_SECONDS = 10800

        /**
         * 任务表完全读不到时的兜底 taskId，也是首次实测走通的 `DetailPageProcessBar` 同类。
         *
         * 仅在 `getTasks_info` 取不到任何 id 时使用；正常情况下总是优先用服务端下发
         * 的真实任务 id。
         */
        const val FALLBACK_TASK_ID = "Surprisetask"

        const val FIRST_DELAY_MS = 45_000L
        const val TICK_MS = 60_000L
        const val STALE_REFRESH_SEC = 1800L
        const val RETRY_COOLDOWN_MS = 600_000L
    }
}
