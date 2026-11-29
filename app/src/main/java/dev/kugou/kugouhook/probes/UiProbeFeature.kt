package dev.kugou.kugouhook.probes

import android.app.Dialog
import android.content.Context
import android.view.LayoutInflater
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import dev.kugou.kugouhook.runtime.Feature
import dev.kugou.kugouhook.runtime.FeatureCategory
import dev.kugou.kugouhook.runtime.FeatureContext
import dev.kugou.kugouhook.runtime.Flags
import dev.kugou.kugouhook.targets.KugouTargets
import java.util.concurrent.atomic.AtomicInteger

/**
 * UI 观测探针：记录弹窗、浮层、SurfaceView 与标志性推广容器的创建调用栈，只观测不拦截。
 */
class UiProbeFeature : Feature {

    override val id = "ui-probe"
    override val category = FeatureCategory.PROBE

    private val dialogHits = AtomicInteger()
    private val popupHits = AtomicInteger()
    private val windowHits = AtomicInteger()
    private val surfaceHits = AtomicInteger()
    private val dialogInitHits = AtomicInteger()
    private val dialogFragmentHits = AtomicInteger()
    private val adCardHits = AtomicInteger()
    private val playlistPromoHits = AtomicInteger()

    override fun isEnabled(ctx: FeatureContext): Boolean = ctx.flags.enabled(Flags.UI_PROBE)

    override fun install(ctx: FeatureContext) {
        ctx.log.info("ui probe enabled: recording dialog/popup/window creators")
        installDialogShow(ctx)
        installPopupWindow(ctx)
        installWindowManager(ctx)
        installSurfaceView(ctx)
        installDialogConstructor(ctx)
        installDialogFragmentShow(ctx)
        installAdCardInflate(ctx)
    }

    private fun installAdCardInflate(ctx: FeatureContext) {
        val hookId = "probe.adCard.parse"
        val inflate = runCatching {
            LayoutInflater::class.java.getDeclaredMethod(
                "inflate",
                Integer.TYPE,
                ViewGroup::class.java,
                java.lang.Boolean.TYPE
            ).apply { isAccessible = true }
        }.getOrNull() ?: run {
            ctx.log.info("probe inflate unavailable")
            return
        }
        ctx.hooks.install(hookId, inflate) { chain ->
            val result = chain.proceed()
            runCatching {
                val layout = chain.args[0] as? Int
                val root = result as? View
                val hit = root != null && KugouTargets.Probes.AD_CARD_MARKERS.any {
                    root.findViewById<View>(it) != null
                }
                if (hit) {
                    val n = adCardHits.incrementAndGet()
                    if (n <= MAX_LOGS || n % LOG_EVERY == 0) {
                        ctx.log.info(
                            "probe adCard[$n] layout=0x${layout?.toString(16)} root=${root?.javaClass?.name}\n" +
                                stackOf()
                        )
                    }
                }
                val promo = root != null && KugouTargets.Probes.PLAYLIST_PROMO_MARKERS.any {
                    root.findViewById<View>(it) != null
                }
                if (promo) {
                    val n = playlistPromoHits.incrementAndGet()
                    if (n <= MAX_LOGS || n % LOG_EVERY == 0) {
                        ctx.log.info(
                            "probe playlistPromo[$n] layout=0x${layout?.toString(16)} root=${root?.javaClass?.name}\n" +
                                stackOf()
                        )
                    }
                }
            }
            result
        }
    }

    private fun installDialogConstructor(ctx: FeatureContext) {
        val ctor = runCatching {
            Dialog::class.java.getDeclaredConstructor(Context::class.java)
                .apply { isAccessible = true }
        }.getOrNull() ?: run {
            ctx.log.info("probe dialog.<init> unavailable")
            return
        }
        ctx.hooks.install("probe.dialog.init", ctor) { chain ->
            runCatching {
                val n = dialogInitHits.incrementAndGet()
                if (n <= MAX_LOGS || n % LOG_EVERY == 0) {
                    ctx.log.info("probe dialogInit[$n] ${chain.thisObject?.javaClass?.name}\n${stackOf()}")
                }
            }
            chain.proceed()
        }
    }

    private fun installDialogFragmentShow(ctx: FeatureContext) {
        val cls = runCatching { Class.forName("androidx.fragment.app.DialogFragment") }.getOrNull()
        val fm = runCatching { Class.forName("androidx.fragment.app.FragmentManager") }.getOrNull()
        val show = if (cls != null && fm != null) {
            runCatching {
                cls.getDeclaredMethod("show", fm, String::class.java).apply { isAccessible = true }
            }.getOrNull()
        } else null
        if (show == null) {
            ctx.log.info("probe dialogFragment.show unavailable")
            return
        }
        ctx.hooks.install("probe.dialogFragment.show", show, requireVoid = true) { chain ->
            runCatching {
                val n = dialogFragmentHits.incrementAndGet()
                if (n <= MAX_LOGS || n % LOG_EVERY == 0) {
                    ctx.log.info(
                        "probe dialogFragment[$n] ${chain.thisObject?.javaClass?.name} " +
                            "tag=${chain.args.getOrNull(1)}\n${stackOf()}"
                    )
                }
            }
            chain.proceed()
        }
    }

    private fun installSurfaceView(ctx: FeatureContext) {
        val ctor = runCatching {
            SurfaceView::class.java.getDeclaredConstructor(Context::class.java)
                .apply { isAccessible = true }
        }.getOrNull()
        ctx.hooks.install("probe.surfaceView", ctor) { chain ->
            val result = chain.proceed()
            runCatching {
                val view = result as? View
                val n = surfaceHits.incrementAndGet()
                if (n <= MAX_LOGS || n % LOG_EVERY == 0) {
                    ctx.log.info(
                        "probe surfaceView[$n] id=0x${view?.id?.toString(16)} " +
                            "desc=${view?.contentDescription}\n${stackOf()}"
                    )
                }
            }
            result
        }
    }

    private fun installDialogShow(ctx: FeatureContext) {
        val show = runCatching {
            Dialog::class.java.getDeclaredMethod("show").apply { isAccessible = true }
        }.getOrNull()
        ctx.hooks.install("probe.dialog.show", show, requireVoid = true) { chain ->
            val result = chain.proceed()
            runCatching {
                val dialog = chain.thisObject as? Dialog
                if (dialog != null) {
                    val n = dialogHits.incrementAndGet()
                    if (n <= MAX_LOGS || n % LOG_EVERY == 0) {
                        ctx.log.info(
                            "probe dialog[$n] ${dialog.javaClass.name} " +
                                "ctx=${dialog.context?.javaClass?.name}\n" +
                                stackOf()
                        )
                    }
                }
            }
            result
        }
    }

    private fun installPopupWindow(ctx: FeatureContext) {
        val popupClass = ctx.resolver.findClass("android.widget.PopupWindow") ?: return
        val showAt = runCatching {
            popupClass.getDeclaredMethod(
                "showAtLocation",
                View::class.java,
                Integer.TYPE,
                Integer.TYPE,
                Integer.TYPE
            ).apply { isAccessible = true }
        }.getOrNull()
        ctx.hooks.install("probe.popup.showAt", showAt, requireVoid = true) { chain ->
            val result = chain.proceed()
            runCatching {
                val n = popupHits.incrementAndGet()
                if (n <= MAX_LOGS || n % LOG_EVERY == 0) {
                    ctx.log.info("probe popup[$n] ${chain.thisObject?.javaClass?.name}\n${stackOf()}")
                }
            }
            result
        }
    }

    private fun installWindowManager(ctx: FeatureContext) {
        val addView = runCatching {
            WindowManager::class.java.getDeclaredMethod(
                "addView",
                View::class.java,
                ViewGroup.LayoutParams::class.java
            )
        }.getOrNull()
        if (addView == null) {
            ctx.log.info("probe window.addView unavailable on this host")
            return
        }
        ctx.hooks.install("probe.window.addView", addView, requireVoid = true) { chain ->
            val result = chain.proceed()
            runCatching {
                val n = windowHits.incrementAndGet()
                if (n <= MAX_LOGS || n % LOG_EVERY == 0) {
                    val view = chain.args[0] as? View
                    ctx.log.info(
                        "probe addView[$n] view=${view?.javaClass?.name} " +
                            "id=0x${view?.id?.toString(16)}\n${stackOf()}"
                    )
                }
            }
            result
        }
    }

    private fun stackOf(): String {
        val frames = Throwable().stackTrace
            .drop(SKIP_FRAMES)
            .filterNot { f ->
                val n = f.className
                n.startsWith("java.") || n.startsWith("android.") ||
                    n.startsWith("androidx.") || n.startsWith("dev.kugou.kugouhook.") ||
                    n.startsWith("io.github.libxposed.")
            }
            .take(MAX_FRAMES)
        if (frames.isEmpty()) return "    (no host frames)"
        return frames.joinToString("\n") { "    at $it" }
    }

    private companion object {
        const val MAX_LOGS = 12
        const val LOG_EVERY = 200
        const val SKIP_FRAMES = 2
        const val MAX_FRAMES = 12
    }
}
