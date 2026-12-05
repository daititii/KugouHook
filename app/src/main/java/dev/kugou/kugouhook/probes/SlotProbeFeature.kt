package dev.kugou.kugouhook.probes

import dev.kugou.kugouhook.runtime.Feature
import dev.kugou.kugouhook.runtime.FeatureCategory
import dev.kugou.kugouhook.runtime.FeatureContext
import dev.kugou.kugouhook.runtime.Flags
import dev.kugou.kugouhook.targets.KugouTargets
import java.lang.reflect.Modifier
import java.util.concurrent.ConcurrentHashMap

/**
 * 广告位**实际出没**统计探针（只打印，不改行为）。开关：`cache/kugouhook.flags` 里
 * `ad.probe.slots=1`。
 *
 * 为什么需要它：登记表（`q8.d` / `ba.d` 构造函数里那 19 / 20 个名字）只说明**代码里声明过**
 * 这些位，不代表账号上真会出广告——空填充时宿主连控件都不插，所以"表里有、界面上永远没有"
 * 是常态。要判断某个位值不值得做，得先用实际数据说话。
 *
 * 统计口径：所有位的曝光/点击最终都汇聚到登记表的静态方法
 * `#n(String slot, String id, c8.e entity)`（`mobile_bottom_tab` 例外，它走
 * `t7.a` 的 `AdSysUnionEntity`，这里统计不到）。挂住它并按 slot 名计数即可。
 *
 * 日志策略：每个位前 3 次逐条打，之后每 100 次打一条，避免刷屏。
 * 用法：开开关 → 冷启动 → 正常用一段时间（播歌、切页、进出播放页/歌手页/我的页）→
 * `grep 'slot '` 日志即可得到真实清单。
 */
class SlotProbeFeature : Feature {

    override val id = "slot-probe"
    override val category = FeatureCategory.PROBE

    override fun isEnabled(ctx: FeatureContext): Boolean = ctx.flags.enabled(Flags.AD_PROBE_SLOTS)

    override fun install(ctx: FeatureContext) {
        val hookId = "probe.slots.report"
        // 登记表类名是混淆的，逐版本变（20.6.4 是 q8.d，20.8.8 起是 ba.d）。
        // 这里按候选顺序探测而不是按版本号判断：多一个候选只是多一次 findClass，
        // 探测失败也只是这个探针自己不出数，不影响任何功能。
        val (className, report) = KugouTargets.AdSlots.REGISTRY_CANDIDATES
            .firstNotNullOfOrNull { name ->
                val cls = ctx.resolver.findClass(name) ?: return@firstNotNullOfOrNull null
                // n(String slot, String id, c8.e entity)：static void，前两个参数都是 String
                val method = cls.declaredMethods.firstOrNull { m ->
                    Modifier.isStatic(m.modifiers) &&
                        m.returnType == java.lang.Void.TYPE &&
                        m.parameterCount == 3 &&
                        m.parameterTypes[0] == String::class.java &&
                        m.parameterTypes[1] == String::class.java
                } ?: return@firstNotNullOfOrNull null
                name to method
            }
            ?: run {
                ctx.hooks.reportLoss(
                    hookId,
                    "no candidate in ${KugouTargets.AdSlots.REGISTRY_CANDIDATES} matched #n(String,String,?)"
                )
                return
            }

        val counts = ConcurrentHashMap<String, Int>()
        ctx.log.info("slot probe enabled: tracing $className#${report.name} (广告位实际出没)")

        ctx.hooks.install(hookId, report, requireVoid = true) { chain ->
            val result = chain.proceed()
            runCatching {
                val slot = chain.args.getOrNull(0) as? String
                if (!slot.isNullOrEmpty()) {
                    val adId = chain.args.getOrNull(1) as? String ?: ""
                    val seen = counts.merge(slot, 1, Int::plus) ?: 1
                    if (seen <= 3 || seen % 100 == 0) {
                        ctx.log.info("slot $slot n=$seen id=$adId")
                    }
                }
            }
            result
        }
    }
}
