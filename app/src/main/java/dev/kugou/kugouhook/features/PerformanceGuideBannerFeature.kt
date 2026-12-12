package dev.kugou.kugouhook.features

import dev.kugou.kugouhook.runtime.Feature
import dev.kugou.kugouhook.runtime.FeatureContext
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/**
 * 首页「听歌性能模式」引导条（`PerformanceModeHomeController#y(d0$b, boolean)`）。
 *
 * 宿主在推荐页搜索框下方插一条常驻推荐条，按触发条件渲染不同文案：「手机电量低，开启省电模式
 * 延长听歌时间」「手机过热，开启守护模式低功耗听歌」「网络不佳，开启智能播放模式更流畅」，
 * 右侧「立即开启」加关闭按钮；用户开启后同一位置换成「已开启省电模式，延长你的听歌时间 ›」
 * 状态条。电量/温度/网络条件随时机随机出现，普通环境很难主动复现。
 *
 * 这条引导由 `PerformanceModeHomeController` 用一个**专用** `LinearLayout` 容器现场拼装，
 * 容器只服务于这条引导（宿主自己的 `TingRecMainFragment#FZ` 按它的可见性算吸顶偏移，
 * 保持 GONE 后不留空隙，也不会影响列表滚动位置）。`y()` 是渲染的唯一入口，在这里前置返回
 * 即可：不创建子 View、不注册布局回调、不触发「提示条」曝光埋点。
 *
 * 只拦呈现：省电/守护/智能播放模式的状态机、触发阈值与设置页
 * （`PerformanceModeSettingFragment`，另由「设置」与音质选择弹窗独立进入）都不受影响。
 */
class PerformanceGuideBannerFeature : Feature {

    override val id = "home-performance-guide"

    private val loggedVariants = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())

    override fun install(ctx: FeatureContext) {
        val hookId = HOOK_ID
        val render = ctx.symbols.perfModeGuideRenderMethod?.resolve(ctx.resolver)
        if (render == null) {
            ctx.hooks.reportLoss(
                hookId,
                "PerformanceModeHomeController#y not resolved (${ctx.symbols.summary()})"
            )
            return
        }

        ctx.hooks.install(hookId, render, requireVoid = true) { chain ->
            val mode = chain.args.getOrNull(0)?.toString().orEmpty()
            val active = chain.args.getOrNull(1) as? Boolean ?: false
            if (loggedVariants.add("$mode/$active")) {
                ctx.log.info(
                    "blocked home performance guide bar (${render.declaringClass.simpleName}#" +
                        "${render.name} mode=$mode active=$active)"
                )
            }
            // 返回 null 且不 proceed：容器保持初始 GONE，宿主不会创建任何子 View。
            null
        }
    }

    private companion object {
        const val HOOK_ID = "home.performanceGuide"
    }
}
