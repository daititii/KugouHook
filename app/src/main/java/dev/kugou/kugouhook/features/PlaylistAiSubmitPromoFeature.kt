package dev.kugou.kugouhook.features

import android.view.View
import dev.kugou.kugouhook.runtime.Feature
import dev.kugou.kugouhook.runtime.FeatureContext
import dev.kugou.kugouhook.targets.KugouTargets
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 歌单详情页头部的「歌单品味不错，用AI工具投稿赚赏金」投稿引导条。
 *
 * 这一行是**独立布局** `layout/f10`（`res/a/f10.xml`，`0x7f0d1cf9`）：根是
 * `FrameLayout id/v9z`（`0x7f0a6cd0`），里面一个 `KGUILinearLayout id/f3b1` 装着
 * 图标 `f3b0`、文案 `f3i0` 和箭头。文案是**写死在布局属性里**的，所以整包按文案搜
 * 一个字符串都搜不到，也不是服务端下发。
 *
 * 挂点：歌单页外壳 `FragmentViewPlaylistLocal` / `FragmentViewPlaylistNet` 的
 * `c(KGFrameworkFragment, boolean)`——每次进歌单页（含切换歌单复用视图）都会走，
 * 走完按 id 在主线程上扫一次把它收掉，并用几次延迟重扫兜住内容异步 attach。
 *
 * 只在这两类页面上扫，`findViewById` 的成本可忽略；不 hook `LayoutInflater`，
 * 避免为一行推广给全App 的 inflate 加钩子。
 */
class PlaylistAiSubmitPromoFeature : Feature {

    override val id = "playlist-ai-submit-promo"

    private val logged = AtomicBoolean()

    override fun install(ctx: FeatureContext) {
        val hookId = "vip.ui.playlistAiSubmitPromo"
        val pageFragment = ctx.resolver.findClass(KugouTargets.PlaylistPromo.PAGE_FRAGMENT)
        if (pageFragment == null) {
            ctx.hooks.reportLoss(hookId, "${KugouTargets.PlaylistPromo.PAGE_FRAGMENT} not found")
            return
        }

        val rowId = KugouTargets.PlaylistPromo.AI_SUBMIT_ROW_ID
        var installed = 0
        for (className in listOf(
            KugouTargets.PlaylistPromo.PAGE_VIEW_LOCAL,
            KugouTargets.PlaylistPromo.PAGE_VIEW_NET
        )) {
            val owner = ctx.resolver.findClass(className) ?: continue
            // c(KGFrameworkFragment, boolean)：页面内容切换回调
            val bind = owner.declaredMethods.firstOrNull { method ->
                !Modifier.isStatic(method.modifiers) &&
                    method.returnType == java.lang.Void.TYPE &&
                    method.parameterCount == 2 &&
                    method.parameterTypes[0] == pageFragment &&
                    method.parameterTypes[1] == java.lang.Boolean.TYPE
            }
            if (bind == null) continue
            bind.isAccessible = true
            installed++
            ctx.hooks.install(hookId, bind, requireVoid = true) { chain ->
                val result = chain.proceed()
                val host = chain.thisObject as? View
                if (host != null) {
                    // 内容可能是异步 attach 的，多扫几次；每次都便宜（一次 findViewById）
                    for (delay in HIDE_DELAYS_MS) {
                        host.postDelayed(
                            {
                                runCatching {
                                    val row = host.findViewById<View>(rowId) ?: return@runCatching
                                    if (row.visibility != View.GONE) {
                                        row.visibility = View.GONE
                                        if (logged.compareAndSet(false, true)) {
                                            ctx.log.info(
                                                "hid playlist AI-submit promo row " +
                                                    "(${className.substringAfterLast('.')}#${bind.name} -> 0x${rowId.toString(16)})"
                                            )
                                        }
                                    }
                                }
                            },
                            delay
                        )
                    }
                }
                result
            }
        }

        if (installed == 0) {
            ctx.hooks.reportLoss(hookId, "playlist page view bind method not found")
        }
    }

    private companion object {
        val HIDE_DELAYS_MS = longArrayOf(200L, 800L, 2000L)
    }
}
