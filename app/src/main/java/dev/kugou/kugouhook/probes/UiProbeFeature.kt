package dev.kugou.kugouhook.probes

import android.app.Dialog
import android.content.Context
import android.view.LayoutInflater
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.TextView
import dev.kugou.kugouhook.runtime.Feature
import dev.kugou.kugouhook.runtime.FeatureCategory
import dev.kugou.kugouhook.runtime.FeatureContext
import dev.kugou.kugouhook.runtime.Flags
import dev.kugou.kugouhook.targets.KugouTargets
import java.util.concurrent.atomic.AtomicInteger

/**
 * UI 观测探针：记录弹窗、浮层、SurfaceView 与标志性推广容器的创建调用栈，只观测不拦截。
 *
 * 支持两种触发模式（可叠加）：
 * - `ui.probe=1`：全量弹窗/SurfaceView/Window 探针（及 20.6.4 已知推广容器 inflate 探针）；
 * - `ui.probe.text=...` / `ui.probe.id=0x...,0x...`：按运行期开关动态过滤 `setText`/`inflate`/`setVisibility`，
 *   无需改代码重编译即可在任意宿主版本抓调用栈。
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
    private val inflateIdHits = AtomicInteger()
    private val textHits = AtomicInteger()
    private val visibilityHits = AtomicInteger()

    override fun isEnabled(ctx: FeatureContext): Boolean =
        ctx.flags.enabled(Flags.UI_PROBE) ||
            ctx.flags.list(Flags.UI_PROBE_TEXT).isNotEmpty() ||
            parseIds(ctx.flags.list(Flags.UI_PROBE_ID)).isNotEmpty()

    override fun install(ctx: FeatureContext) {
        val broad = ctx.flags.enabled(Flags.UI_PROBE)
        val textFilters = ctx.flags.list(Flags.UI_PROBE_TEXT).toList()
        val idFilters = parseIds(ctx.flags.list(Flags.UI_PROBE_ID))
        ctx.log.info(
            "ui probe enabled: broad=$broad textFilters=$textFilters " +
                "idFilters=[${idFilters.joinToString(",") { "0x${it.toUInt().toString(16)}" }}]"
        )

        if (broad) {
            installDialogShow(ctx)
            installPopupWindow(ctx)
            installWindowManager(ctx)
            installSurfaceView(ctx)
            installDialogConstructor(ctx)
            installDialogFragmentShow(ctx)
        }

        val includeAuditedMarkers = broad && ctx.isAuditedVersion
        if (includeAuditedMarkers || idFilters.isNotEmpty()) {
            installInflateProbe(ctx, idFilters, includeAuditedMarkers)
        }
        if (textFilters.isNotEmpty() || idFilters.isNotEmpty()) {
            installTextProbe(ctx, textFilters, idFilters)
        }
        if (idFilters.isNotEmpty()) {
            installVisibilityProbe(ctx, idFilters)
        }
    }

    private fun installInflateProbe(
        ctx: FeatureContext,
        idFilters: IntArray,
        includeAuditedMarkers: Boolean
    ) {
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
                val root = result as? View ?: return@runCatching
                if (idFilters.isNotEmpty()) {
                    for (targetId in idFilters) {
                        if (root.findViewById<View>(targetId) != null) {
                            val n = inflateIdHits.incrementAndGet()
                            if (n <= MAX_LOGS || n % LOG_EVERY == 0) {
                                ctx.log.info(
                                    "probe inflateId[$n] targetId=0x${targetId.toUInt().toString(16)} " +
                                        "(${resName(root, targetId)}) layout=0x${layout?.toUInt()?.toString(16)} " +
                                        "root=${root.javaClass.name}\n${stackOf()}"
                                )
                            }
                        }
                    }
                }
                if (!includeAuditedMarkers) return@runCatching
                val hit = KugouTargets.Probes.AD_CARD_MARKERS.any {
                    root.findViewById<View>(it) != null
                }
                if (hit) {
                    val n = adCardHits.incrementAndGet()
                    if (n <= MAX_LOGS || n % LOG_EVERY == 0) {
                        ctx.log.info(
                            "probe adCard[$n] layout=0x${layout?.toUInt()?.toString(16)} root=${root.javaClass.name}\n" +
                                stackOf()
                        )
                    }
                }
                val promo = KugouTargets.Probes.PLAYLIST_PROMO_MARKERS.any {
                    root.findViewById<View>(it) != null
                }
                if (promo) {
                    val n = playlistPromoHits.incrementAndGet()
                    if (n <= MAX_LOGS || n % LOG_EVERY == 0) {
                        ctx.log.info(
                            "probe playlistPromo[$n] layout=0x${layout?.toUInt()?.toString(16)} root=${root.javaClass.name}\n" +
                                stackOf()
                        )
                    }
                }
            }
            result
        }
    }

    private fun installTextProbe(
        ctx: FeatureContext,
        textFilters: List<String>,
        idFilters: IntArray
    ) {
        val setText = runCatching {
            TextView::class.java.getDeclaredMethod(
                "setText",
                CharSequence::class.java,
                TextView.BufferType::class.java
            ).apply { isAccessible = true }
        }.getOrNull() ?: run {
            ctx.log.info("probe TextView#setText unavailable")
            return
        }
        ctx.hooks.install("probe.text.set", setText, requireVoid = true) { chain ->
            val result = chain.proceed()
            runCatching {
                val cs = chain.args.getOrNull(0) as? CharSequence
                val view = chain.thisObject as? View ?: return@runCatching
                val id = view.id
                val idMatch = idFilters.isNotEmpty() && containsId(idFilters, id)
                val textMatch = cs != null && textFilters.any { kw -> cs.contains(kw, ignoreCase = true) }
                val matched = when {
                    textFilters.isNotEmpty() && idFilters.isNotEmpty() -> idMatch || textMatch
                    textFilters.isNotEmpty() -> textMatch
                    else -> idMatch
                }
                if (matched) {
                    val n = textHits.incrementAndGet()
                    if (n <= MAX_FILTER_LOGS || n % LOG_EVERY == 0) {
                        val preview = cs?.toString()?.take(120).orEmpty()
                        ctx.log.info(
                            "probe setText[$n] id=${idLabel(view, id)} cls=${view.javaClass.name} " +
                                "text=[$preview] parents=[${parentSummary(view)}]\n${stackOf()}"
                        )
                    }
                }
            }
            result
        }
    }

    private fun installVisibilityProbe(ctx: FeatureContext, idFilters: IntArray) {
        val setVis = runCatching {
            View::class.java.getDeclaredMethod("setVisibility", Integer.TYPE)
                .apply { isAccessible = true }
        }.getOrNull() ?: run {
            ctx.log.info("probe View#setVisibility unavailable")
            return
        }
        ctx.hooks.install("probe.view.visibility", setVis, requireVoid = true) { chain ->
            val view = chain.thisObject as? View
            val id = view?.id ?: View.NO_ID
            val matched = view != null && containsId(idFilters, id)
            val result = chain.proceed()
            if (matched && view != null) {
                runCatching {
                    val n = visibilityHits.incrementAndGet()
                    if (n <= MAX_FILTER_LOGS || n % LOG_EVERY == 0) {
                        val vis = chain.args.getOrNull(0) as? Int
                        ctx.log.info(
                            "probe setVisibility[$n] id=${idLabel(view, id)} vis=$vis " +
                                "cls=${view.javaClass.name} parents=[${parentSummary(view)}]\n${stackOf()}"
                        )
                    }
                }
            }
            result
        }
    }

    private fun parseIds(tokens: Set<String>): IntArray {
        val out = ArrayList<Int>(tokens.size)
        for (raw in tokens) {
            val s = raw.trim()
            if (s.isEmpty()) continue
            val parsed = if (s.startsWith("0x", ignoreCase = true)) {
                s.substring(2).toLongOrNull(16)?.toInt()
            } else {
                s.toLongOrNull()?.toInt()
            }
            if (parsed != null && parsed != 0 && parsed != View.NO_ID && parsed !in out) {
                out += parsed
            }
        }
        return out.toIntArray()
    }

    private fun containsId(ids: IntArray, target: Int): Boolean {
        if (target == View.NO_ID) return false
        for (i in ids.indices) {
            if (ids[i] == target) return true
        }
        return false
    }

    private fun resName(view: View, id: Int): String {
        if (id == View.NO_ID || id == 0) return ""
        return runCatching { view.resources.getResourceEntryName(id) }.getOrDefault("")
    }

    private fun idLabel(view: View, id: Int): String {
        if (id == View.NO_ID) return "NO_ID"
        val hex = "0x${id.toUInt().toString(16)}"
        val name = resName(view, id)
        return if (name.isEmpty()) hex else "$hex/$name"
    }

    private fun parentSummary(view: View): String {
        val out = ArrayList<String>(3)
        var cur = view.parent
        while (cur is View && out.size < 3) {
            out += "${cur.javaClass.simpleName}(${idLabel(cur, cur.id)})"
            cur = cur.parent
        }
        return out.joinToString(" -> ")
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
        const val MAX_FILTER_LOGS = 24
        const val LOG_EVERY = 200
        const val SKIP_FRAMES = 2
        const val MAX_FRAMES = 12
    }
}
