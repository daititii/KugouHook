package dev.kugou.kugouhook.features

import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.TextView
import dev.kugou.kugouhook.runtime.Feature
import dev.kugou.kugouhook.runtime.FeatureContext
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 隐藏首页推荐卡片头部的「▶ 免费听」按钮（如「下一首心动 ▶ 免费听」「精选节目 ▶ 免费听」），
 * 同时保留共用同一套头部控件 `TingRecCardHeaderLayout` 的正常功能按钮（如歌单卡片「查看歌单」）。
 *
 * 原理与时序：
 * - `SongRecBinderV20$SongRecViewHolder#W3` 与 `SelectedProgramBinder$SelectedProgramViewHolder#F3`
 *   调用 `TingRecCardHeaderLayout#F()` 创建 `TextView("免费听")` 塞入 `flPlayallViewGroup`，
 *   之后 `SongRecViewHolder#T4` 还会调 `c0()` 把 `flPlayallViewGroup` 重新置为 `VISIBLE`。
 * - `RecPlaySongListV4Binder` 与 `KtvOrderStarListBinder` 也会调 `F()` 创建该 `TextView`，
 *   但紧接着在同一绑定帧内调用 `getPlayAllText().setText("查看歌单" / linkDesc)` 并隐藏播放三角图标。
 *
 * 因此在 `F()` 完成后：
 * 1. 若文案为「免费听」，立刻将 `flPlayallViewGroup` 设为 `GONE`；
 * 2. 通过 [ViewVisibilityGuard.markPlayAllGroup] 拦截 `c0()` 在文案仍为「免费听」时将其重设为 `VISIBLE`；
 * 3. 在 `playAllText` 上挂一次 [TextWatcher]，当复用或同一调用链内把文案改为「查看歌单」等非「免费听」文案时自动恢复显示，
 *    而若宿主调用 `b0()` 移除 `playAllText` 只保留纯「▶」图标（`getPlayAllText() == null`），也不误伤。
 */
class HomeFreeListenButtonFeature(
    private val guard: ViewVisibilityGuard
) : Feature {

    override val id = "home-free-listen-button"

    private val watchedTexts = Collections.synchronizedMap(WeakHashMap<TextView, Unit>())
    private val logged = AtomicBoolean()

    override fun install(ctx: FeatureContext) {
        val hookId = "ad.ui.homeFreeListenButton"
        val addFreeListen = ctx.symbols.homeFreeListenAddMethod?.resolve(ctx.resolver)
        if (addFreeListen == null) {
            ctx.hooks.reportLoss(hookId, "homeFreeListenAddMethod not resolved (${ctx.symbols.summary()})")
            return
        }

        val headerCls = ctx.resolver.findClass(HEADER_CLASS)
        if (headerCls == null) {
            ctx.hooks.reportLoss(hookId, "$HEADER_CLASS not found")
            return
        }

        val getPlayAllGroup = runCatching {
            headerCls.getMethod("getFlPlayallViewGroup").apply { isAccessible = true }
        }.getOrNull()
        val getPlayAllText = runCatching {
            headerCls.getMethod("getPlayAllText").apply { isAccessible = true }
        }.getOrNull()
        if (getPlayAllGroup == null || getPlayAllText == null) {
            ctx.hooks.reportLoss(hookId, "getFlPlayallViewGroup/getPlayAllText not found on $HEADER_CLASS")
            return
        }

        guard.ensureInstalled(ctx)

        ctx.hooks.install(hookId, addFreeListen, requireVoid = true) { chain ->
            val res = chain.proceed()
            val header = chain.thisObject ?: return@install res
            val fl = runCatching { getPlayAllGroup.invoke(header) as? View }.getOrNull()
                ?: return@install res
            val tv = runCatching { getPlayAllText.invoke(header) as? TextView }.getOrNull()
                ?: return@install res

            attachTextWatcherOnce(tv, fl)
            guard.markPlayAllGroup(fl) {
                val currentText = runCatching { getPlayAllText.invoke(header) as? TextView }
                    .getOrNull()
                    ?.text
                    ?.toString()
                currentText == FREE_LISTEN_TEXT
            }
            syncVisibility(fl, tv.text?.toString(), ctx)
            res
        }
    }

    private fun attachTextWatcherOnce(tv: TextView, fl: View) {
        if (watchedTexts.containsKey(tv)) return
        watchedTexts[tv] = Unit
        tv.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                val text = s?.toString()
                if (text == FREE_LISTEN_TEXT) {
                    if (fl.visibility != View.GONE) fl.visibility = View.GONE
                } else if (fl.visibility == View.GONE) {
                    fl.visibility = View.VISIBLE
                }
            }
        })
    }

    private fun syncVisibility(fl: View, text: String?, ctx: FeatureContext) {
        if (text == FREE_LISTEN_TEXT) {
            if (fl.visibility != View.GONE) {
                fl.visibility = View.GONE
                if (logged.compareAndSet(false, true)) {
                    ctx.log.info("hidden home card header '▶ 免费听' button")
                }
            }
        } else if (fl.visibility == View.GONE) {
            fl.visibility = View.VISIBLE
        }
    }

    private companion object {
        const val HEADER_CLASS = "com.kugou.android.app.newtingtab.widget.TingRecCardHeaderLayout"
        const val FREE_LISTEN_TEXT = "免费听"
    }
}
