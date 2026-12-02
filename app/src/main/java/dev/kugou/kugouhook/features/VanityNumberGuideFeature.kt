package dev.kugou.kugouhook.features

import dev.kugou.kugouhook.runtime.Feature
import dev.kugou.kugouhook.runtime.FeatureContext
import dev.kugou.kugouhook.runtime.HostProfile
import dev.kugou.kugouhook.targets.KugouTargets
import java.lang.reflect.Method
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 昵称右侧的「靓号」引导徽标（六边形小图，无文字）。
 *
 * 首页 `QuickUserInfoBarLayout` 和「我的」页头部共用同一套实现：布局里各放一个
 * `VanityNumberGuideAnimationView`，再由 `ot0.g`（内部名 `VanityNumberGuideContact`）
 * 按服务端 VIP 价格配置里的 `fancy_number_*` 字段决定加载哪张图。两个页面分别由
 * `QuickItemViewBinder$QuickItemViewHolder#E6` 与 `lv.eg#M` 调 `ot0.g$a#a(View,long)` 建容器，
 * 所以拦在视图自己身上就一次覆盖两处，不必碰混淆的 `ot0.*`。
 *
 * **拦的是"加载图片"这一步，不是可见性。** 这个视图的可见性从来不由宿主直接设：
 * 只有图片加载成功后的回调才会 `setVisibility(0)` + 上报"已展示"。把加载掐掉，
 * 视图就永远停在构造时的 GONE，也不会触发 `E0(1)` 那条"靓号引导已展示"的状态回调——
 * 后者会让宿主以为引导在位，进而跳过 VIP 铭牌的首帧渲染
 * （`skip vip nameplate first frame, vanity guide is showing`）。所以这里不能改成
 * 在 `setVisibility` 上拦。
 *
 * 图片只有两个入口，都是 void：
 * - 动态图 `(String,String,String,RequestManager,Function0,Function0,Function1)`
 * - 静态图 `(String,RequestManager,Function0,Function1)`
 *
 * 方法名在 20.8.8 上是 `I0` / `D0`，逐版本会漂，因此按签名形状匹配而不是按名字。
 * 20.6.4 整个 `com.kugou.common.useraccount.widget.VanityNumber*` 包都不存在，
 * 这条运营位是新版本才有的，找不到类不算退化。
 */
class VanityNumberGuideFeature : Feature {

    override val id = "vanity-number-guide"

    private val logged = AtomicBoolean()

    override fun install(ctx: FeatureContext) {
        val viewClass = ctx.resolver.findClass(KugouTargets.V20889.VANITY_GUIDE_VIEW)
        if (viewClass == null) {
            if (ctx.profile == HostProfile.V20649) {
                ctx.log.info(
                    "${KugouTargets.V20889.VANITY_GUIDE_VIEW} not present on ${ctx.hostVersionCode} (new in 20.8.8)"
                )
            } else {
                ctx.hooks.reportLoss(
                    "vanity.ui.guideIcon",
                    "${KugouTargets.V20889.VANITY_GUIDE_VIEW} not found"
                )
            }
            return
        }

        val loaders = viewClass.declaredMethods.filter { isImageLoader(it) }
        if (loaders.isEmpty()) {
            ctx.hooks.reportLoss("vanity.ui.guideIcon", "no image loader in VanityNumberGuideAnimationView")
            return
        }

        for (loader in loaders) {
            val hookId = if (loader.parameterCount >= 7) {
                "vanity.ui.guideIcon.dynamic"
            } else {
                "vanity.ui.guideIcon.static"
            }
            ctx.hooks.install(hookId, loader, requireVoid = true) {
                if (logged.compareAndSet(false, true)) {
                    ctx.log.info(
                        "suppressed vanity-number guide icon " +
                            "(${KugouTargets.V20889.VANITY_GUIDE_VIEW}#${loader.name} skipped)"
                    )
                }
                // 不 proceed：不加载图、不回调、不上屏
                null
            }
        }
    }

    /**
     * 形状判定：`void(String…, RequestManager, Function0…, Function1)`，参数只由这四类组成。
     *
     * 动态图是 3 个 String + 2 个 Function0，静态图是 1 个 String + 1 个 Function0，
     * 其余种类会落空，因此不需要写死方法名。
     */
    private fun isImageLoader(method: Method): Boolean {
        if (method.returnType != java.lang.Void.TYPE) return false
        val types = method.parameterTypes
        if (types.isEmpty() || types[0] != String::class.java) return false

        val strings = types.count { it == String::class.java }
        val requestManager = types.count { it.name == "com.bumptech.glide.RequestManager" }
        val f0 = types.count { it.name == "kotlin.jvm.functions.Function0" }
        val f1 = types.count { it.name == "kotlin.jvm.functions.Function1" }

        return requestManager == 1 &&
            f1 == 1 &&
            (f0 == 1 || f0 == 2) &&
            types.size == strings + requestManager + f0 + f1
    }
}
