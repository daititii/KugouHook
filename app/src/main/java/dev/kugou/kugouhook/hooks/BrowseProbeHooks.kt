package dev.kugou.kugouhook.hooks

import dev.kugou.kugouhook.ClassResolver
import dev.kugou.kugouhook.Flags
import dev.kugou.kugouhook.HookManager
import dev.kugou.kugouhook.ModuleLog
import java.lang.reflect.Method

/**
 * 「点击浏览 5 秒」链路的行为观测（只打印，不改行为）。
 *
 * ## 为什么要专门再写一套观测
 *
 * 最初把 5 秒判据定位到 TME 激励 SDK 的 ClickReadMode（`com.tencentmusic.ad.r5.d`），
 * 并在 `r5.o#a(long)` / `r5.d#c(boolean)` 上装了跳过钩子。实机开审计后
 * **两只钩子的 hit 恒为 0** —— 说明这条链路根本没走。
 *
 * 页面结构也印证了这点：任务行是原生 View（`newSupriceGdtTask10/11`），
 * 广告来自**广点通（GDT）Tangram 原生模板**，5 秒倒计时由 GDT 落地页自己判定，
 * 跟 TME 的 ClickReadMode 是两套东西。
 *
 * 所以现在需要的是**证据**，不是更多猜测：把从「点了一下」到「拿到时长」之间
 * 每一个可能的分叉点都照下来，看实际走了哪条。
 *
 * ## 观测点（按链路顺序）
 *
 * | 点 | 说明 |
 * |---|---|
 * | `BusinessJumpBridgeHandler#gdtTangramAdLoad` | H5 请求拉 GDT 广告，参数里带 rewardInfo |
 * | `TangramAdActionParams#setRewardParams` | 宿主把落地页奖励参数交给 GDT |
 * | `BusinessJumpBridgeHandler#claimReward` | H5 领奖（cmdCode 1588） |
 * | `BusinessJumpBridgeHandler#taskSubmit` | 领奖实际执行体 |
 * | `BusinessJumpBridgeHandler#getFreeModeDetailPageTime` | H5 问原生「详情页浏览了多久」 |
 * | `GDT LandingPageListener#a(JSONObject)` | GDT 调回宿主：落地页浏览达标/未达标 |
 * | `we5.i#k` | 真正发奖（`reward.probe` 已覆盖，这里只在开启时复用） |
 *
 * 全部 `proceed()`，返回值原样透传。由 `reward.probe` 控制（与既有观测钩子同一个开关）。
 */
class BrowseProbeHooks(
    private val resolver: ClassResolver,
    private val hooks: HookManager,
    private val log: ModuleLog,
    private val flags: Flags
) {

    fun install() {
        if (!flags.enabled(FLAG_PROBE)) {
            log.info("browse probe disabled (set $FLAG_PROBE=1 in kugouhook.flags to enable)")
            return
        }
        log.info("browse probe enabled: tracing click-browse task reward chain")
        installSuperCall()
        installBridgeDispatch()
        installGdtTangramLoad()
        installSetRewardParams()
        installClaimReward()
        installTaskSubmit()
        installDetailPageTime()
        installLandingPageCallback()
    }

    /**
     * **全量桥调用入口** —— `WebBridgeManager#h(wo.a)`。
     *
     * 这是所有 H5 → 原生调用的唯一汇合点：`findClientMethod` 找到带 `@WebCallCmd`
     * 的方法后统一从这里 `invoke`。前面几个按方法名挂的观测点全部零命中，
     * 说明「点击浏览」任务走的不是我猜的那几个 cmd；在这里打一发就能看到
     * **实际用了哪个 cmdCode、data 里是什么**，不用再猜。
     *
     * `wo.a#toString()` 自带 cmd / apiName / url / data 四段，直接用它。
     */
    private fun installBridgeDispatch() {
        val m = resolver.findMethod(BRIDGE_MANAGER, "h", "wo.a")
        hooks.install("probe.browse.bridgeDispatch", m) { chain ->
            val result = chain.proceed()
            runCatching {
                log.info("probe browse.bridge ${brief(chain.args.getOrNull(0))} -> ${brief(result)}")
            }
            result
        }
    }

    /**
     * **H5 调原生的通用入口** —— `AbsBaseFlexoWebFragment$JavaWebExternal#superCall`。
     *
     * 任务列表页是 `AbsBaseFlexoWebFragment` 里的 WebView，它注入的 JS 接口名叫 `external`，
     * 里面 `superCall(int)` / `superCall(int, String)` 就是「网页回调 代号：N」那条路。
     * 前面按 `BusinessJumpBridgeHandler` 猜的几个方法全部零命中，说明任务页用的是
     * 这套 cmd 代号分发，不是 WebBridgeManager 的 @WebCallCmd 反射分发。
     *
     * 两个重载都挂：只挂一个会漏掉带数据的那种。
     */
    private fun installSuperCall() {
        val c1 = resolver.findMethod(JS_EXTERNAL, "superCall", "int")
        hooks.install("probe.browse.superCall1", c1) { chain ->
            val result = chain.proceed()
            runCatching { log.info("probe browse.superCall(${chain.args.getOrNull(0)}) -> ${brief(result)}") }
            result
        }
        val c2 = resolver.findMethod(JS_EXTERNAL, "superCall", "int", "String")
        hooks.install("probe.browse.superCall2", c2) { chain ->
            val result = chain.proceed()
            runCatching {
                log.info(
                    "probe browse.superCall(${chain.args.getOrNull(0)}) " +
                        "data=${brief(chain.args.getOrNull(1))} -> ${brief(result)}"
                )
            }
            result
        }
    }

    /** H5 侧请求加载 GDT Tangram 广告，`data.rewardInfo` 就在这里。 */
    private fun installGdtTangramLoad() {
        val m = resolver.findMethod(BRIDGE, "gdtTangramAdLoad", "String")
        hooks.install("probe.browse.gdtTangramAdLoad", m) { chain ->
            runCatching {
                log.info("probe browse.gdtTangramAdLoad json=${brief(chain.args.getOrNull(0))}")
            }
            chain.proceed()
        }
    }

    /** 宿主把 `{supportLandingPageReward, landingPageRewarded, landingPageRewardStuff}` 递给 GDT。 */
    private fun installSetRewardParams() {
        val m = resolver.findMethod(TANGRAM_PARAMS, "setRewardParams", "org.json.JSONObject")
        hooks.install("probe.browse.setRewardParams", m, requireVoid = true) { chain ->
            runCatching {
                log.info("probe browse.setRewardParams json=${brief(chain.args.getOrNull(0))}")
            }
            chain.proceed()
        }
    }

    /** H5 领奖入口（1588）。 */
    private fun installClaimReward() {
        val m = resolver.findMethod(BRIDGE, "claimReward", "String")
        hooks.install("probe.browse.claimReward", m) { chain ->
            val result = chain.proceed()
            runCatching {
                log.info(
                    "probe browse.claimReward req=${brief(chain.args.getOrNull(0))} ret=${brief(result)}"
                )
            }
            result
        }
    }

    /**
     * 领奖实际执行体。`bodyData` 里是 H5 想提交的任务/时长，
     * 响应里的 `data.awards.frm_info.duration_info` 才是最终下发。
     */
    private fun installTaskSubmit() {
        val m = resolver.findMethod(
            BRIDGE, "taskSubmit",
            "com.kugou.common.web.IKugouBaseWebCallback", "String"
        )
        hooks.install("probe.browse.taskSubmit", m, requireVoid = true) { chain ->
            runCatching {
                log.info("probe browse.taskSubmit json=${brief(chain.args.getOrNull(1))}")
            }
            chain.proceed()
        }
    }

    /** H5 问「详情页浏览了多久」。`xe5.q.e/f` 就是那对标志位。 */
    private fun installDetailPageTime() {
        val m = resolver.findMethod(BRIDGE, "getFreeModeDetailPageTime", "String")
        hooks.install("probe.browse.detailPageTime", m) { chain ->
            val result = chain.proceed()
            runCatching {
                log.info("probe browse.detailPageTime ret=${brief(result)}")
            }
            result
        }
    }

    /**
     * GDT 落地页回调：`{"extraRewardPageClicked":...}` 这类。
     *
     * 这是「浏览够没够 5 秒」最有价值的观测点 —— 奖励判定结果由它带给宿主。
     * 目标`com.qq.e.comm.plugin.base.ad.c.c#a(JSONObject)` 是所有落地页回调的汇合处。
     */
    private fun installLandingPageCallback() {
        val cls = resolver.findClass(GDT_LP_LISTENER)
        if (cls == null) {
            hooks.reportLoss("probe.browse.landingPageCallback", "GDT LandingPageListener not found")
            return
        }
        val m: Method? = cls.declaredMethods.firstOrNull {
            it.name == "a" && it.parameterCount == 1 &&
                it.parameterTypes[0].name == "org.json.JSONObject"
        }?.also { it.isAccessible = true }
        hooks.install("probe.browse.landingPageCallback", m, requireVoid = true) { chain ->
            runCatching {
                log.info("probe browse.landingPageCallback json=${brief(chain.args.getOrNull(0))}")
            }
            chain.proceed()
        }
    }

    // ---- 反射小工具 ----
    private fun brief(v: Any?): String = when (v) {
        null -> "null"
        is String -> if (v.length <= MAX_STR) "\"$v\"" else "\"${v.take(MAX_STR)}…\"(${v.length})"
        else -> runCatching { v.toString().take(MAX_STR) }.getOrDefault("<toString err>")
    }

    companion object {
        private const val FLAG_PROBE = "reward.probe"
        private const val MAX_STR = 400

        private const val BRIDGE =
            "com.kugou.android.app.flexowebview.jsbridge.webcallhandlers.pagejump.BusinessJumpBridgeHandler"
        private const val BRIDGE_MANAGER = "com.kugou.android.app.flexowebview.jsbridge.WebBridgeManager"
        private const val JS_EXTERNAL =
            "com.kugou.android.app.flexowebview.AbsBaseFlexoWebFragment\$JavaWebExternal"
        private const val TANGRAM_PARAMS = "com.qq.e.tg.tangram.action.TangramAdActionParams"
        private const val GDT_LP_LISTENER = "com.qq.e.comm.plugin.base.ad.c.c"
    }
}
