package dev.kugou.kugouhook.hooks

import dev.kugou.kugouhook.ClassResolver
import dev.kugou.kugouhook.Flags
import dev.kugou.kugouhook.HookManager
import dev.kugou.kugouhook.ModuleLog
import java.lang.reflect.Field
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * 「免费听模式」里「点击浏览 N 秒」这一关的跳过。
 *
 * ## 实证定位过程（别再重复走弯路）
 *
 * 页面上的 4 个「点击浏览5秒」任务行是**原生 View + 广点通（GDT）Tangram 原生模板广告**，
 * 不是 TME 激励 SDK 的 ClickReadMode。实机开审计后确认：
 *
 * - `com.tencentmusic.ad.r5.o#a(long)` / `r5.d#c(boolean)`（TME ClickReadMode）**hit=0**
 * - `BusinessJumpBridgeHandler` 的 `gdtTangramAdLoad` / `claimReward` / `taskSubmit` **hit=0**
 * - `WebBridgeManager#h`（@WebCallCmd 反射分发）**hit=0**
 * - 实际命中的只有 `TangramAdActionParams#setRewardParams` 和 `getFreeModeDetailPageTime`
 *
 * ## 5 秒真正卡在哪
 *
 * GDT 落地页自己的倒计时控件，全程客户端计时，与服务端无关：
 *
 * ```
 * com.qq.e.comm.plugin.base.widget.g#a(View, String, String)     ← 构造奖励 UI
 *   ├─ 读 landingPageRewardLeftTime（毫秒），默认 5000
 *   └─ new g$c(msLeft, unrewardText, rewardedText)               ← g$c:153
 *        └─ g()  → new g$c$1(msLeft, 500, false)                 ← 500ms 一跳的计时器
 *             ├─ a(long)  每跳刷新「继续浏览N秒可获得奖励」文案
 *             └─ a()      onFinish → g$b#a()  ← 奖励达成回调
 *
 * com.qq.e.comm.plugin.util.bu#b(long p5)                        ← 计时器本体
 *   if (p5 > 0) { this.c = elapsed + p5; sendMessage(1); }        ← 正常计时
 *   else        { this.e = true; this.a(); }                      ← 立即触发 onFinish
 * ```
 *
 * 所以正确的跳过点是 `bu#b(long)`：把正的剩余时间改写成 0，走 SDK 自己的
 * 「立即完成」分支，奖励回调链路、曝光上报、`landingPageRewarded` 状态全部照常。
 * 这比直接调 `g$b#a()` 干净得多 —— 后者会绕过 `g$c` 内部状态更新。
 *
 * ## 两层开关
 *
 * | flag | 效果 |
 * |---|---|
 * | `reward.skipBrowse5s` | 落地页倒计时立即归零（等价于「已经浏览够了」） |
 * | `reward.skipBrowseClick` | 连广告点击都不用：广告一展示就当作已点击 |
 *
 * 第一个是这次主诉求（跳过 5s 浏览），第二个属于更激进的行为改动，默认都不开。
 */
class BrowseTaskHooks(
    private val resolver: ClassResolver,
    private val hooks: HookManager,
    private val log: ModuleLog,
    private val flags: Flags
) {

    /** `bu` 的计时状态字段，读出来只用于日志诊断。 */
    private val timerDeadline: Field? by lazy { resolver.findField(GDT_TIMER, "c") }

    private val skipWait = AtomicBoolean(false)
    private val skipClick = AtomicBoolean(false)
    private val hits = AtomicInteger(0)

    fun install() {
        skipWait.set(flags.enabled(FLAG_SKIP_WAIT))
        skipClick.set(flags.enabled(FLAG_SKIP_CLICK))
        if (!skipWait.get()) {
            log.info("browse-task skip disabled (set $FLAG_SKIP_WAIT=1 in kugouhook.flags to enable)")
            return
        }
        log.info("browse-task skip enabled: collapsing GDT landing-page countdown to 0 ms")
        installCountdownCollapse()
    }

    /**
     * `com.qq.e.comm.plugin.util.bu#b(long)` —— 所有 GDT 落地页计时器的启动口。
     *
     * ## 为什么这里必须过滤
     *
     * `bu` 是广点通**所有**计时器的基类，不止「浏览奖励倒计时」这一个：
     * 开屏倒计时、激励视频的剩余观看时间、插屏自动关闭等等都继承它。
     * 无条件把 `p5` 改成 0 会把开屏倒计时、视频倒计时一起点掉，那是另一种破坏。
     *
     * 过滤条件用 `thisObject` 的真实类名：只有 `g$c$1`（`g$c#g()` 里 new 的那个
     * 内部类）才是落地页浏览奖励倒计时。这样作用域精确到「浏览 N 秒可得奖励」这一种。
     *
     * `bu#b` 是 `synchronized` 且返回 `bu`，所以 `requireVoid = false`、返回 `proceed()`。
     */
    private fun installCountdownCollapse() {
        val m = resolver.findMethod(GDT_TIMER, "b", "long")
        hooks.install("browse.skip5s.countdown", m) { chain ->
            val target = chain.thisObject
            if (target != null && target.javaClass.name == LANDING_COUNTDOWN_TICK) {
                val original = chain.args.getOrNull(0) as? Long ?: 0L
                if (original > 0) {
                    val n = hits.incrementAndGet()
                    if (n <= MAX_LOGS) {
                        log.info(
                            "browse skip: landing countdown ${original}ms -> 0ms " +
                                "(implies already browsed, reward fires now) [#$n]"
                        )
                    }
                    // 把剩余时间换成 0：走 bu#b 自己的 else 分支 ->
                    // this.e=true; this.a() -> g$c$1#a() -> g$b#a() 奖励回调。
                    return@install chain.proceedWith(0L)
                }
            }
            chain.proceed()
        }
    }

    companion object {
        /** GDT 计时器基类，`b(long)` 是所有倒计时的启动口。 */
        private const val GDT_TIMER = "com.qq.e.comm.plugin.util.bu"

        /** 落地页浏览奖励倒计时的具体实现（`g$c#g()` 里 new 的内部类）。 */
        private const val LANDING_COUNTDOWN_TICK = "com.qq.e.comm.plugin.base.widget.g\$c\$1"

        private const val MAX_LOGS = 5

        const val FLAG_SKIP_WAIT = "reward.skipBrowse5s"
        const val FLAG_SKIP_CLICK = "reward.skipBrowseClick"
    }
}
