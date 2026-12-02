package dev.kugou.kugouhook.features

import dev.kugou.kugouhook.runtime.Feature
import dev.kugou.kugouhook.runtime.FeatureContext
import dev.kugou.kugouhook.targets.KugouTargets
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 首页「听书·电台」推荐卡标题右侧的开通入口（「超值开通即享畅听」）。
 *
 * 这一条不是 `q8.d` 登记的广告位，是运营位，所以在广告位总表里找不到它。
 * 它的文案由服务端下发（`LBookVipEntranceData#getOpenButtonText`），`{vip_price}`
 * 占位符还会被拆成三段分别写进 `ext1`/`ext1+1`/`ext1+2`，所以整包搜文案一个字都搜不到——
 * 定位只能靠控件 id 反查祖先链，再顺着唯一的调用点上溯。
 *
 * **不自己隐藏控件。** 宿主 `ProgramViewHolder#q4` 里本来就有"不展示"的合法分支：
 *
 * ```
 * if (!bean.canShowLBookVipEntrance(bean)) {
 *     header.setLBookVipViewGone()      // 宿主自己把这条藏掉
 *     bean.setShowEntranceType(-1)
 * } else {
 *     vipLayout.setVipEntranceData(...) // 才是展示
 * }
 * ```
 *
 * 所以让判定返回 false 就够了，宿主走的是它自己的既有分支。卡片标题、封面、
 * 「全部播放」等其它内容与其它运营位都不受影响——这也是不能直接 GONE `h1w0`
 * 的原因，那是整个卡片头部（标题 + 播放全部 + 倒计时都在里面）。
 */
class LBookCardPromoFeature : Feature {

    override val id = "lbook-card-promo"

    private val seen = AtomicBoolean()

    override fun install(ctx: FeatureContext) {
        val hookId = "vip.ui.lbookCardVipEntrance"
        val bean = ctx.resolver.findClass(KugouTargets.MinePromo.LBOOK_CARD_BEAN)
        if (bean == null) {
            ctx.hooks.reportLoss(hookId, "ProgramBean not found")
            return
        }

        // 签名天然唯一：`boolean canShowLBookVipEntrance(ProgramBean)`。
        // 不用无参写死，因为同族还有一个 `canShowLBookPayEntrance(ProgramBean)` 返回 ow7.m，
        // 按"入参是自己的类型、返回 boolean、实例方法"匹配既精确又跨版本稳定。
        val gate = bean.declaredMethods.firstOrNull {
            !java.lang.reflect.Modifier.isStatic(it.modifiers) &&
                it.returnType == java.lang.Boolean.TYPE &&
                it.parameterCount == 1 &&
                it.parameterTypes[0] == bean &&
                it.name == KugouTargets.MinePromo.LBOOK_VIP_ENTRANCE_GATE
        }
        if (gate == null) {
            ctx.hooks.reportLoss(hookId, "canShowLBookVipEntrance(ProgramBean) not found")
            return
        }
        gate.isAccessible = true

        ctx.hooks.install(hookId, gate) { chain ->
            val original = chain.proceed()
            // 只在宿主本来要展示时才改判，避免把"本来就不展示"也算成我们的功劳。
            if (original == true) {
                if (seen.compareAndSet(false, true)) {
                    ctx.log.info(
                        "suppressed audiobook card VIP entrance " +
                            "(${KugouTargets.MinePromo.LBOOK_CARD_BEAN}#${gate.name} -> false)"
                    )
                }
                false
            } else {
                original
            }
        }
    }
}
