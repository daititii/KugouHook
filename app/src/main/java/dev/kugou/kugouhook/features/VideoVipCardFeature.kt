package dev.kugou.kugouhook.features

import dev.kugou.kugouhook.runtime.Feature
import dev.kugou.kugouhook.runtime.FeatureContext
import dev.kugou.kugouhook.runtime.Flags
import dev.kugou.kugouhook.targets.KugouTargets
import org.json.JSONObject
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.lang.reflect.Proxy
import java.time.LocalDate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * 福利页「看视频必领1天会员」自动任务（Hippy 卡片，taskid=2238）。
 *
 * 这条链路和免费听时长（[AutoClaimFeature]）完全无关，是宿主的「音乐符号」任务体系：
 *
 * 1. **提交进度**：`v72.a#g(long uid, JSONObject body)`（22.0.2 为 `l32.a#g`）
 *    是宿主处理 Hippy `CmdModule.callCmd(1079)` 时最终调用的原生方法；它自己补
 *    `user_label` 与按秒计时的 `ticket`，然后 POST `musicsymbol/v1/task/submit`。
 *    提交 5 次、每次推进 `data.state.done_count` 一档（1000..4000 金币 + 第 5 次
 *    的 `extra_gift` 1 天会员）。实测同一秒内重复提交 ticket 相同会被服务端静默
 *    忽略（status=1 但无 `ts`、无 `data`），跨过整秒才算新的一次；服务端没有冷却。
 *    进度满 5/5 时 `data.awards.detail.extra_gift` 里带 `gift_id`/`coins`。
 * 2. **兑换到账**：宿主的 `x20.a`（22.0.2 为 `z00.a`）协议类负责 POST
 *    `gift/excharge`，请求体只有 `gift_id` 与 `coins`。它返回 rx.Observable，
 *    本类反射构造它的请求对象并订阅回调，全程不打开福利页、不合成触摸。
 *
 * 所有混淆类名/方法名都不写死：提交方法来自 DexKit 符号（`support_more_count`），
 * 兑换协议类来自 DexKit 符号（`gift/excharge` URL），内部成员按签名/字段类型反射。
 *
 * 默认关闭，与免费听时长共用 `reward.autoClaim=1` 总开关（见 [Flags.REWARD_AUTO_CLAIM]）。
 * 全部动作在独立守护线程里做；通过 `hooks.onTeardown` 绑定生命周期，卸载/重载时停掉。
 */
class VideoVipCardFeature : Feature {

    override val id = "video-vip-card"

    private val stopped = AtomicBoolean(false)

    @Volatile
    private var watchdogThread: Thread? = null

    /** 已确认今日完成的本地日期（yyyy-MM-dd）；同一天内不再发起任何请求。 */
    @Volatile
    private var finishedDay: String = ""

    /** 最近一次 tick 的本地日期；跨天时清掉上一天的进度与兑换凭据。 */
    @Volatile
    private var lastDay: String = ""

    /** 本次进程内已知的 done_count（-1 = 尚未知）。 */
    @Volatile
    private var knownDone: Int = -1

    /** 提交进度时拿到的兑换凭据（最后一次成功的响应里解析出来的）。 */
    @Volatile
    private var giftId: Int = 0

    @Volatile
    private var giftCoins: Long = 0L

    private val wakeLock = java.lang.Object()

    @Volatile
    private var submitMethod: Method? = null

    @Volatile
    private var exchangeClass: Class<*>? = null

    override fun isEnabled(ctx: FeatureContext): Boolean = ctx.flags.enabled(Flags.REWARD_AUTO_CLAIM)

    override fun install(ctx: FeatureContext) {
        val submit = ctx.symbols.videoVipSubmitMethod?.resolve(ctx.resolver)
        val exchange = ctx.symbols.videoVipExchangeClass?.let { ctx.resolver.findClass(it) }
        ctx.log.info(
            "video vip card: task=${KugouTargets.VideoVipCard.TASK_ID} " +
                "submit=${submit?.let { "${it.declaringClass.name}#${it.name}" } ?: "unresolved"} " +
                "exchange=${exchange?.name ?: "unresolved"}"
        )
        if (submit == null || exchange == null) {
            if (!ctx.hasSymbols) {
                ctx.log.info("video vip card: waiting for symbol scan")
            } else {
                ctx.log.warn("video vip card: protocol not resolved on this host build, feature inert")
            }
            return
        }
        submitMethod = submit
        exchangeClass = exchange
        ctx.hooks.onTeardown("reward.videoVip.watchdog") { stop() }
        startWatchdog(ctx)
    }

    fun stop() {
        stopped.set(true)
        synchronized(wakeLock) {
            (wakeLock as Object).notifyAll()
        }
        watchdogThread?.interrupt()
        watchdogThread = null
    }

    private fun startWatchdog(ctx: FeatureContext) {
        val t = Thread({
            if (!pause(FIRST_DELAY_MS)) return@Thread
            while (!stopped.get() && !Thread.currentThread().isInterrupted) {
                runCatching { tick(ctx) }
                    .onFailure { ctx.log.warn("video vip card: tick failed: ${describe(it)}") }
                if (!pause(TICK_MS)) break
            }
        }, "KugouVideoVipWatch")
        t.isDaemon = true
        watchdogThread = t
        runCatching { t.start() }
            .onFailure { ctx.log.warn("video vip card: watchdog start failed: ${describe(it)}") }
    }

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

    private fun tick(ctx: FeatureContext) {
        if (stopped.get()) return
        val today = LocalDate.now().toString()
        if (finishedDay == today) return
        if (lastDay != today) {
            // 进程可能跨过零点：昨天的 done_count / gift 凭据对新的一天无效。
            lastDay = today
            knownDone = -1
            giftId = 0
            giftCoins = 0L
        }

        // 诊断开关：直接用指定 giftId:coins 调一次兑换协议（不提交进度）。
        val forcedExchange = ctx.flags.raw(Flags.REWARD_VIDEO_VIP_EXCHANGE)?.trim().orEmpty()
        if (forcedExchange.isNotEmpty()) {
            val parts = forcedExchange.split(":", limit = 2)
            val id = parts.getOrNull(0)?.trim()?.toIntOrNull() ?: 0
            val coins = parts.getOrNull(1)?.trim()?.toLongOrNull() ?: 0L
            if (id > 0 && coins > 0L) {
                ctx.log.warn("video vip card: forced exchange gift=$id coins=$coins (diagnostic only)")
                val outcome = exchange(ctx, id, coins)
                ctx.log.warn("video vip card: forced exchange outcome=${outcome.describe}")
                finishedDay = today
                return
            }
        }

        val uid = resolveUid(ctx)
        if (uid <= 0L) {
            ctx.log.warn("video vip card: no logged-in uid yet, will retry")
            return
        }
        ctx.log.info("video vip card: run for uid=$uid today=$today (knownDone=$knownDone)")

        // 1) 把今日进度推到 5/5。所有请求都在本线程同步执行。
        var done = if (knownDone >= 0) knownDone else 0
        var attempts = 0
        var finished = knownDone >= MAX_DONE
        var limitReached = false

        while (!finished && attempts < MAX_SUBMIT_ATTEMPTS && !stopped.get()) {
            attempts++
            val res = submitOnce(ctx, uid)
            if (res == null) {
                ctx.log.warn("video vip card: submit returned null (attempt $attempts)")
                break
            }
            if (res.status != 1) {
                if (res.errcode == ERRCODE_LIMIT) {
                    // 50003「已到达领取上限」：今天 5 次提交额度已满/不可再做。
                    ctx.log.info(
                        "video vip card: submit limit reached (errcode=${res.errcode} ${res.error}), " +
                            "treating today's task as unavailable"
                    )
                    limitReached = true
                } else {
                    ctx.log.warn(
                        "video vip card: submit failed status=${res.status} " +
                            "errcode=${res.errcode} error=${res.error}"
                    )
                }
                break
            }
            if (res.doneCount >= 0) {
                done = res.doneCount
                knownDone = done
            }
            if (res.giftId > 0 && res.giftCoins > 0L) {
                giftId = res.giftId
                giftCoins = res.giftCoins
            }
            ctx.log.info(
                "video vip card: submit#$attempts done=$done/$MAX_DONE " +
                    "coins=${res.coins} gift=${res.giftId}/${res.giftCoins} " +
                    "canExchange=${res.canExchange}"
            )
            if (done >= MAX_DONE) {
                finished = true
                break
            }
            // 同一秒内 ticket 相同会被服务端静默忽略，间隔必须跨过整秒。
            if (!pause(SUBMIT_GAP_MS)) break
        }

        if (!finished) {
            if (limitReached) {
                // 若之前已经拿到凭据（例如重进进程前的同一轮），仍尝试兑换一次。
                if (giftId > 0 && giftCoins > 0L) {
                    val outcome = exchange(ctx, giftId, giftCoins)
                    ctx.log.info("video vip card: exchange after limit outcome=${outcome.describe}")
                }
                finishedDay = today
            }
            return
        }

        // 2) 5/5 了 → 调兑换协议把 1 天会员换到账。
        val gid = giftId
        val gcoins = giftCoins
        if (gid <= 0 || gcoins <= 0L) {
            ctx.log.warn("video vip card: done 5/5 but no gift info (gift=$gid coins=$gcoins); cannot exchange")
            return
        }
        val outcome = exchange(ctx, gid, gcoins)
        ctx.log.info("video vip card: exchange outcome=${outcome.describe}")
        if (outcome.ok || outcome.limit) {
            finishedDay = today
        }
    }

    // ---------------------------------------------------------------- uid

    private fun resolveUid(ctx: FeatureContext): Long {
        val cls = ctx.resolver.findClass(KugouTargets.VideoVipCard.LOGIN_HELPER) ?: return -1L
        val getter = ctx.resolver.findUniqueMethod(cls) {
            Modifier.isStatic(it.modifiers) &&
                it.parameterCount == 0 &&
                it.returnType == cls
        } ?: return -1L
        val helper = runCatching { getter.invoke(null) }.getOrNull() ?: return -1L
        val uidMethod = ctx.resolver.findUniqueMethod(cls) {
            !Modifier.isStatic(it.modifiers) &&
                it.parameterCount == 0 &&
                it.returnType == java.lang.Long.TYPE
        }
        if (uidMethod != null) {
            return runCatching { (uidMethod.invoke(helper) as? Long) ?: -1L }.getOrDefault(-1L)
        }
        val account = runCatching { helper.javaClass.getMethod("o").invoke(helper) }.getOrNull() ?: return -1L
        val field = account.javaClass.fields.firstOrNull { it.type == java.lang.Long.TYPE } ?: return -1L
        return runCatching { field.getLong(account) }.getOrDefault(-1L)
    }

    // ---------------------------------------------------------------- submit

    private class SubmitResult(
        var status: Int = -1,
        var errcode: Int = -1,
        var error: String = "",
        var doneCount: Int = -1,
        var coins: Int = 0,
        var giftId: Int = 0,
        var giftCoins: Long = 0L,
        var canExchange: Boolean = false,
    )

    private fun submitOnce(ctx: FeatureContext, uid: Long): SubmitResult? {
        val m = submitMethod ?: return null
        val body = JSONObject()
            .put("source", "46")
            .put("taskid", KugouTargets.VideoVipCard.TASK_ID)
            .put("show_coins", 0)
            .put("show_miles", 0)
            .put("user_label", JSONObject())
            .put("is_vip", 0)
            .put("extra", JSONObject())
            .put("framework", "hp")
            .put("appver", 1072)
            .put("uni_ad_type", 1)

        val startedAt = System.currentTimeMillis()
        val raw = runCatching { m.invoke(null, uid, body) }.getOrElse {
            ctx.log.warn("video vip card: submit invoke failed: ${describe(it)}")
            return null
        } ?: return null
        val elapsed = System.currentTimeMillis() - startedAt

        val result = SubmitResult()
        result.status = (invokeNoArg(raw, "getStatus") as? Int) ?: -1
        result.errcode = (invokeNoArg(raw, "getErrcode") as? Int) ?: -1
        result.error = (invokeNoArg(raw, "getError") as? String).orEmpty()

        val origin = invokeNoArg(raw, "getOriginJsonStr") as? String
        if (!origin.isNullOrEmpty()) {
            runCatching { parseSubmitJson(origin, result) }
                .onFailure { ctx.log.warn("video vip card: parse submit json failed: ${describe(it)}") }
        }
        ctx.log.debug("video vip card: submit ${elapsed}ms status=${result.status} errcode=${result.errcode}")
        return result
    }

    private fun parseSubmitJson(origin: String, out: SubmitResult) {
        val root = JSONObject(origin)
        val data = root.optJSONObject("data") ?: return
        val state = data.optJSONObject("state") ?: return
        out.doneCount = state.optInt("done_count", -1)
        out.coins = state.optInt("coins", 0)
        val awards = data.optJSONObject("awards")
        val detail = awards?.optJSONObject("detail")
        val gift = detail?.optJSONObject("extra_gift") ?: return
        val id = gift.optInt("gift_id", 0)
        val coins = gift.optLong("coins", 0L)
        val isOk = gift.optInt("is_ok", 0)
        val exchangeStatus = gift.optInt("exchange_status", 0)
        if (id > 0 && coins > 0L) {
            out.giftId = id
            out.giftCoins = coins
            out.canExchange = isOk == 1 && exchangeStatus == 1
        }
    }

    // ---------------------------------------------------------------- exchange

    private class ExchangeOutcome(val ok: Boolean, val limit: Boolean, val detail: String) {
        val describe: String
            get() = "ok=$ok limit=$limit $detail"
    }

    private fun findExchangeRequestClass(ex: Class<*>): Class<*>? {
        val declared = ex.declaredClasses.toList()
        val candidates = if (declared.isNotEmpty()) {
            declared
        } else {
            ('a'..'f').mapNotNull { ch ->
                runCatching { Class.forName("${ex.name}\$$ch", false, ex.classLoader) }.getOrNull()
            }
        }
        val matched = candidates.filter { cls ->
            !cls.isInterface &&
                !Modifier.isAbstract(cls.modifiers) &&
                runCatching { cls.getDeclaredConstructor() }.isSuccess &&
                cls.declaredFields.any { !Modifier.isStatic(it.modifiers) && it.type == java.lang.Integer.TYPE } &&
                cls.declaredFields.any { !Modifier.isStatic(it.modifiers) && it.type == java.lang.Long.TYPE }
        }
        return matched.singleOrNull() ?: matched.minByOrNull { it.declaredFields.size }
    }

    private fun exchange(ctx: FeatureContext, giftId: Int, coins: Long): ExchangeOutcome {
        val ex = exchangeClass ?: return ExchangeOutcome(false, false, "no exchange class")
        return try {
            val loader = ex.classLoader
            val reqClass = findExchangeRequestClass(ex)
                ?: return ExchangeOutcome(false, false, "request inner class not found on ${ex.name}")
            val req = reqClass.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
            val giftField = reqClass.declaredFields.firstOrNull { it.type == java.lang.Integer.TYPE }
                ?: return ExchangeOutcome(false, false, "request gift_id field not found")
            giftField.isAccessible = true
            giftField.setInt(req, giftId)
            val coinsField = reqClass.declaredFields.firstOrNull { it.type == java.lang.Long.TYPE }
                ?: return ExchangeOutcome(false, false, "request coins field not found")
            coinsField.isAccessible = true
            coinsField.setLong(req, coins)

            val proto = ex.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
            // 请求在协议类继承链的泛型桥梁方法里，参数擦除成 Object；按「单参 + 返回 rx.Observable」找。
            val candidates = ex.methods.filter { m ->
                m.parameterCount == 1 &&
                    m.parameterTypes[0].isAssignableFrom(reqClass) &&
                    m.returnType.name == "rx.Observable"
            }
            val call = candidates.firstOrNull { it.name == "s" }
                ?: candidates.firstOrNull { it.name == "q" }
                ?: candidates.firstOrNull()
                ?: return ExchangeOutcome(false, false, "no Observable-returning method on ${ex.name}")

            val obs = call.invoke(proto, req)
                ?: return ExchangeOutcome(false, false, "null observable")

            val action1 = Class.forName("rx.functions.Action1", false, loader)
            val nextRef = AtomicReference<Any?>()
            val errRef = AtomicReference<Throwable?>()
            val latch = CountDownLatch(1)
            val next = Proxy.newProxyInstance(loader, arrayOf(action1)) { _, method, args ->
                when (method.name) {
                    "call" -> {
                        nextRef.set(args?.getOrNull(0))
                        latch.countDown()
                        null
                    }
                    "toString" -> "kh.OnNext"
                    "hashCode" -> System.identityHashCode(nextRef)
                    "equals" -> false
                    else -> null
                }
            }
            val err = Proxy.newProxyInstance(loader, arrayOf(action1)) { _, method, args ->
                when (method.name) {
                    "call" -> {
                        errRef.set(args?.getOrNull(0) as? Throwable ?: RuntimeException("rx error"))
                        latch.countDown()
                        null
                    }
                    "toString" -> "kh.OnError"
                    "hashCode" -> System.identityHashCode(errRef)
                    "equals" -> false
                    else -> null
                }
            }

            // 22009 里 subscribe(Action1, Action1) 被混淆成 l1；按参数类型找，不认名字。
            val subscribe = obs.javaClass.methods.firstOrNull { m ->
                m.parameterCount == 2 &&
                    m.parameterTypes[0].name == "rx.functions.Action1" &&
                    m.parameterTypes[1].name == "rx.functions.Action1"
            } ?: return ExchangeOutcome(false, false, "Observable.subscribe(Action1, Action1) not found")

            subscribe.invoke(obs, next, err)
            val arrived = latch.await(EXCHANGE_TIMEOUT_SEC, TimeUnit.SECONDS)
            if (!arrived) return ExchangeOutcome(false, false, "timeout waiting for exchange response")

            errRef.get()?.let { return ExchangeOutcome(false, false, "rx error: ${describe(it)}") }
            val resp = nextRef.get() ?: return ExchangeOutcome(false, false, "no response object")
            val success = (invokeNoArg(resp, "isSuccess") as? Boolean) ?: false
            val code = (invokeNoArg(resp, "getErrCode") as? Int) ?: -1
            val msg = (invokeNoArg(resp, "getMessage") as? String).orEmpty()
            val data = invokeNoArg(resp, "getData")
            val inner = data?.let { d ->
                d.javaClass.methods
                    .firstOrNull {
                        it.parameterCount == 0 &&
                            it.returnType == java.lang.Integer.TYPE &&
                            it.declaringClass != Any::class.java
                    }
                    ?.apply { isAccessible = true }
                    ?.invoke(d) as? Int
            } ?: -1
            val detail = "success=$success code=$code msg=${msg.take(120)} inner=$inner"
            if (success && inner == 1) return ExchangeOutcome(true, false, detail)
            // 61016「兑换个数限制」：该账号今日该礼品的兑换次数已用完/不可再兑 → 今日不再重试。
            val limit = code == 61016 || msg.contains("兑换个数限制") || msg.contains("已兑换")
            ExchangeOutcome(false, limit, detail)
        } catch (t: Throwable) {
            ExchangeOutcome(false, false, "exception: ${describe(t)}")
        }
    }

    // ---------------------------------------------------------------- helpers

    private fun invokeNoArg(target: Any, name: String): Any? = runCatching {
        target.javaClass.getMethod(name).apply { isAccessible = true }.invoke(target)
    }.getOrNull()

    private fun describe(t: Throwable): String {
        val cause = (t as? java.lang.reflect.InvocationTargetException)?.targetException ?: t
        return "${cause.javaClass.simpleName}: ${cause.message.orEmpty()}"
    }

    private companion object {
        const val MAX_DONE = 5
        const val MAX_SUBMIT_ATTEMPTS = 14
        const val FIRST_DELAY_MS = 20_000L
        const val TICK_MS = 10 * 60_000L
        const val SUBMIT_GAP_MS = 1_200L
        const val EXCHANGE_TIMEOUT_SEC = 25L
        const val ERRCODE_LIMIT = 50003
    }
}
