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
    private var cacheExpiredAt = 0L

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
        cacheExpiredAt = (invoke(data, "getAuthExpiredTime") as? Long) ?: 0L
        cacheUsed = (invoke(data, "getUsedTimes") as? Int) ?: -1
        cacheCap = (invoke(data, "getNumber") as? Int) ?: -1
        cacheCanShow = (invoke(data, "getCanShow") as? Int) ?: -1
        cacheTaskId = pickTask(data)

        ctx.log.info(
            "auto claim: qualification left=${left}s used=$cacheUsed/$cacheCap " +
                "canShow=$cacheCanShow task=$cacheTaskId"
        )
    }

    private fun pickTask(data: Any): String {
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

        if (cacheExpiredAt < MIN_PLAUSIBLE_TS) {
            ctx.log.info("auto claim: free listen not provisioned (expiredAt=$cacheExpiredAt), skip")
            return
        }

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

        val taskId = cacheTaskId ?: DEFAULT_TASK_ID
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
        const val DEFAULT_TASK_ID = "Surprisetask"
        const val MIN_PLAUSIBLE_TS = 1_000_000_000L
        const val FIRST_DELAY_MS = 45_000L
        const val TICK_MS = 60_000L
        const val STALE_REFRESH_SEC = 1800L
        const val RETRY_COOLDOWN_MS = 600_000L
    }
}
