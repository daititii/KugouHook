package dev.kugou.kugouhook.features

import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.kugou.kugouhook.runtime.Feature
import dev.kugou.kugouhook.runtime.FeatureContext
import dev.kugou.kugouhook.targets.KugouTargets
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 歌单详情页头部的「歌单品味不错，用AI工具投稿赚赏金」投稿引导条。
 *
 * 该文案写死在独立布局 XML 属性里，整包字符串表与 Dex 均无常量；因此挂在歌单页外壳
 * `FragmentViewPlaylistLocal` / `FragmentViewPlaylistNet` 的内容切换回调后，仅在该局部
 * 视图树内按文案匹配 `TextView` 并隐藏其外层两级以内的包装容器（零全局钩子、零 `0x7f0a...` ID）。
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

        var installed = 0
        for (className in listOf(
            KugouTargets.PlaylistPromo.PAGE_VIEW_LOCAL,
            KugouTargets.PlaylistPromo.PAGE_VIEW_NET
        )) {
            val owner = ctx.resolver.findClass(className) ?: continue
            // (KGFrameworkFragment, boolean) -> void：页面内容切换回调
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
                    // 内容可能是异步 attach 的，在局部子树上轻量复查几次
                    for (delay in HIDE_DELAYS_MS) {
                        host.postDelayed(
                            {
                                runCatching {
                                    val row = findAiSubmitRow(host) ?: return@runCatching
                                    if (row.visibility != View.GONE) {
                                        row.visibility = View.GONE
                                        if (logged.compareAndSet(false, true)) {
                                            ctx.log.info(
                                                "hid playlist AI-submit promo row " +
                                                    "(${className.substringAfterLast('.')}#${bind.name} -> GONE)"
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

    private fun findAiSubmitRow(root: View): View? {
        val queue = ArrayDeque<View>()
        queue.addLast(root)
        while (queue.isNotEmpty()) {
            val v = queue.removeFirst()
            if (v.visibility == View.GONE) continue
            if (v is TextView && v.text?.toString()?.contains(ANCHOR_TEXT) == true) {
                val linearParent = v.parent as? ViewGroup ?: return v
                val frameParent = linearParent.parent as? FrameLayout
                return if (frameParent != null && frameParent.childCount == 1) {
                    frameParent
                } else {
                    linearParent
                }
            }
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) {
                    queue.addLast(v.getChildAt(i))
                }
            }
        }
        return null
    }

    private companion object {
        const val ANCHOR_TEXT = "AI工具投稿"
        val HIDE_DELAYS_MS = longArrayOf(200L, 800L, 2000L)
    }
}
