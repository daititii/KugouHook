package dev.kugou.kugouhook.features

import android.app.AlertDialog
import android.app.Application
import android.app.Dialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.text.InputType
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import dev.kugou.kugouhook.runtime.Feature
import dev.kugou.kugouhook.runtime.FeatureContext
import dev.kugou.kugouhook.runtime.ModuleLog
import dev.kugou.kugouhook.seamless.LoopCandidate
import dev.kugou.kugouhook.seamless.SeamlessIpc
import dev.kugou.kugouhook.targets.KugouTargets
import java.lang.ref.WeakReference
import java.lang.reflect.Modifier

/**
 * 播放页无缝循环入口（主进程 UI）。
 *
 * 挂钩 `CtrlFuncView` 的播放模式刷新方法（按 `(boolean, Enum) -> void` 跨版本定位），
 * 在左下角循环模式按钮上绑定长按入口与 `ViewOverlay` 状态圆点，长按弹出纯代码绘制的深色圆角卡片控制面板：
 * - 全局无缝循环开关 + 全局循环次数选择（无限 / 1 / 2 / 3 / 5 / 自定义）；
 * - 当前歌曲单曲启用/禁用开关 + 候选循环段卡片切换 + 重新采样；
 * - 弹窗打开期间实时响应 `:support` 状态广播刷新，无需关闭重开。
 */
class SeamlessLoopUiFeature : Feature {

    override val id = "seamless-loop-ui"

    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var receiverRegistered = false

    @Volatile
    private var receiverApp: Application? = null

    @Volatile
    private var modeBtnRef: WeakReference<View>? = null

    @Volatile
    private var latestState: UiState = UiState()

    @Volatile
    private var lastQueryMs: Long = 0L

    @Volatile
    private var activePanel: PanelHolder? = null

    private data class UiState(
        val state: String = SeamlessIpc.STATE_OFF,
        val globalEnabled: Boolean = false,
        val loopCount: Int = 0,
        val trackSkip: Boolean = false,
        val trackAnalyzed: Boolean = false,
        val passiveRec: Boolean = false,
        val songHash: String = "",
        val songName: String = "",
        val message: String = "",
        val recSeconds: Int = 0,
        val loopWraps: Long = 0L,
        val selectedIdx: Int = 0,
        val candidates: List<LoopCandidate> = emptyList(),
        val hookReady: Boolean = false
    )

    private class PanelHolder(
        val dialog: Dialog,
        val refresh: (UiState) -> Unit
    )

    companion object {
        private const val CTRL_FUNC_VIEW_CLASS =
            "com.kugou.android.app.player.domain.func.view.CtrlFuncView"
        private const val LISTENER_TAG_KEY = 0x534C4F50     // "SLOP"
        private const val BADGE_TAG_KEY = 0x534C4244        // "SLBD"
        private const val BADGE_LAYOUT_TAG_KEY = 0x534C424C // "SLBL"
        private val PLAY_MODE_DESCS = setOf(
            "单曲循环",
            "顺序播放",
            "随机播放",
            "顺序预览播放",
            "随机预览播放",
            "列表循环"
        )

        private val PRESET_COUNTS = intArrayOf(0, 1, 2, 3, 5)

        // 深色音乐卡片调色板
        private val COLOR_PANEL_BG = Color.parseColor("#F5171B24")
        private val COLOR_PANEL_STROKE = Color.parseColor("#24FFFFFF")
        private val COLOR_CARD_BG = Color.parseColor("#12FFFFFF")
        private val COLOR_CARD_STROKE = Color.parseColor("#18FFFFFF")
        private val COLOR_TEXT_PRIMARY = Color.parseColor("#F3F6FB")
        private val COLOR_TEXT_SECONDARY = Color.parseColor("#9AA5B8")
        private val COLOR_TEXT_MUTED = Color.parseColor("#6B768B")
        private val COLOR_GREEN = Color.parseColor("#22C55E")
        private val COLOR_GREEN_BG = Color.parseColor("#2422C55E")
        private val COLOR_AMBER = Color.parseColor("#F59E0B")
        private val COLOR_AMBER_BG = Color.parseColor("#24F59E0B")
        private val COLOR_BLUE = Color.parseColor("#3B82F6")
        private val COLOR_GRAY_BG = Color.parseColor("#1CFFFFFF")
        private val COLOR_DIVIDER = Color.parseColor("#14FFFFFF")
    }

    override fun isEnabled(ctx: FeatureContext): Boolean = Process.is64Bit()

    override fun install(ctx: FeatureContext) {
        val log = ctx.log
        val ctrlCls = ctx.resolver.findClass(CTRL_FUNC_VIEW_CLASS)
        if (ctrlCls == null) {
            ctx.hooks.reportLoss("seamless.ui.ctrlFuncView", "CtrlFuncView not found")
            return
        }

        val targets = ctrlCls.declaredMethods.filter { m ->
            !Modifier.isStatic(m.modifiers) &&
                m.returnType == java.lang.Void.TYPE &&
                m.parameterCount == 2 &&
                m.parameterTypes[0] == java.lang.Boolean.TYPE &&
                m.parameterTypes[1].isEnum
        }

        if (targets.isEmpty()) {
            ctx.hooks.reportLoss("seamless.ui.updateMode", "no (boolean, Enum) method on CtrlFuncView")
            return
        }

        targets.forEachIndexed { idx, method ->
            ctx.hooks.install("seamless.ui.updateMode.$idx", method) { chain ->
                val res = chain.proceed()
                val root = chain.thisObject as? View
                if (root != null) {
                    onCtrlFuncViewUpdated(root, log)
                }
                res
            }
        }

        ctx.hooks.onTeardown("seamless-loop-ui") {
            teardown(log)
        }
    }

    private fun onCtrlFuncViewUpdated(root: View, log: ModuleLog) {
        ensureReceiverRegistered(root.context.applicationContext, log)
        val btn = findPlayModeButton(root) ?: return
        modeBtnRef = WeakReference(btn)

        if (btn.getTag(LISTENER_TAG_KEY) != true) {
            btn.setTag(LISTENER_TAG_KEY, true)
            btn.isLongClickable = true
            btn.setOnLongClickListener { view ->
                sendCommand(view.context, SeamlessIpc.CMD_QUERY_STATE)
                mainHandler.postDelayed({
                    showControlPanel(view.context, log)
                }, 60L)
                true
            }
            btn.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    modeBtnRef = WeakReference(v)
                    queryStateThrottled(v.context)
                    applyButtonBadge(v, latestState.state)
                }

                override fun onViewDetachedFromWindow(v: View) {}
            })
            log.info("seamless: attached long-click entry to play mode button (${btn.contentDescription})")
        }
        queryStateThrottled(btn.context)
        applyButtonBadge(btn, latestState.state)
    }

    private fun queryStateThrottled(context: Context) {
        val now = System.currentTimeMillis()
        if (now - lastQueryMs >= 500L) {
            lastQueryMs = now
            sendCommand(context, SeamlessIpc.CMD_QUERY_STATE)
        }
    }

    private fun findPlayModeButton(root: View): View? {
        val desc = root.contentDescription?.toString()
        if (desc != null && desc in PLAY_MODE_DESCS) {
            return root
        }
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                val found = findPlayModeButton(root.getChildAt(i))
                if (found != null) return found
            }
        }
        return null
    }

    private fun showControlPanel(context: Context, log: ModuleLog) {
        val activity = context as? android.app.Activity
        if (activity != null && (activity.isFinishing || activity.isDestroyed)) {
            return
        }
        runCatching {
            activePanel?.dialog?.dismiss()
            activePanel = null

            val density = context.resources.displayMetrics.density
            val dp: (Float) -> Int = { v -> (v * density + 0.5f).toInt() }

            val dialog = Dialog(context).apply {
                requestWindowFeature(Window.FEATURE_NO_TITLE)
                setCanceledOnTouchOutside(true)
            }

            // 外层容器（留出屏幕左右与底部安全边距）
            val outer = FrameLayout(context).apply {
                setPadding(dp(14f), dp(12f), dp(14f), dp(22f))
            }

            // 主卡片
            val panel = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = roundedRect(COLOR_PANEL_BG, dp(22f).toFloat(), dp(1f), COLOR_PANEL_STROKE)
                setPadding(dp(18f), dp(12f), dp(18f), dp(18f))
            }
            outer.addView(
                panel,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )

            // 顶部拖拽指示条
            val handle = View(context).apply {
                background = roundedRect(Color.parseColor("#38FFFFFF"), dp(2f).toFloat())
            }
            panel.addView(
                handle,
                LinearLayout.LayoutParams(dp(36f), dp(4f)).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    bottomMargin = dp(14f)
                }
            )

            // 1. 顶部标题 + 状态胶囊
            val headerRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val titleText = TextView(context).apply {
                text = "无缝循环"
                setTextColor(COLOR_TEXT_PRIMARY)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
                typeface = Typeface.DEFAULT_BOLD
            }
            headerRow.addView(
                titleText,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            )

            val statusPill = TextView(context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(10f), dp(4f), dp(10f), dp(4f))
            }
            headerRow.addView(statusPill)
            panel.addView(headerRow)

            val songSubtitle = TextView(context).apply {
                setTextColor(COLOR_TEXT_SECONDARY)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            panel.addView(
                songSubtitle,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = dp(4f)
                    bottomMargin = dp(14f)
                }
            )

            // 可滚动内容区（小屏设备防溢出）
            val scroll = ScrollView(context).apply {
                isVerticalScrollBarEnabled = false
            }
            val body = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
            }
            scroll.addView(body)
            panel.addView(
                scroll,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )

            // 2. 全局设置卡片
            val globalCard = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = roundedRect(COLOR_CARD_BG, dp(16f).toFloat(), dp(1f), COLOR_CARD_STROKE)
                setPadding(dp(14f), dp(12f), dp(14f), dp(14f))
            }

            // 全局开关行
            val globalSwitchRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val globalLabelCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
            }
            globalLabelCol.addView(TextView(context).apply {
                text = "全局无缝循环"
                setTextColor(COLOR_TEXT_PRIMARY)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                typeface = Typeface.DEFAULT_BOLD
            })
            globalLabelCol.addView(TextView(context).apply {
                text = "切歌自动生效，新歌静默采样入库"
                setTextColor(COLOR_TEXT_MUTED)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            })
            globalSwitchRow.addView(
                globalLabelCol,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            )

            var suppressSwitchEvent = false
            val globalSwitch = createStyledSwitch(context).apply {
                setOnCheckedChangeListener { _, isChecked ->
                    if (!suppressSwitchEvent) {
                        sendCommand(context, SeamlessIpc.CMD_SET_GLOBAL_ENABLED, flag = isChecked)
                    }
                }
            }
            globalSwitchRow.addView(globalSwitch)
            globalCard.addView(globalSwitchRow)

            // 分割线
            globalCard.addView(
                View(context).apply { setBackgroundColor(COLOR_DIVIDER) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1f)).apply {
                    topMargin = dp(12f)
                    bottomMargin = dp(12f)
                }
            )

            // 全局无缝次数行
            val countHeader = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            countHeader.addView(
                TextView(context).apply {
                    text = "无缝循环次数"
                    setTextColor(COLOR_TEXT_PRIMARY)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    typeface = Typeface.DEFAULT_BOLD
                },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            )
            val countHint = TextView(context).apply {
                setTextColor(COLOR_TEXT_MUTED)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            }
            countHeader.addView(countHint)
            globalCard.addView(countHeader)

            val pillScroll = HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
            }
            val pillRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            pillScroll.addView(pillRow)
            globalCard.addView(
                pillScroll,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(10f) }
            )

            body.addView(
                globalCard,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(12f) }
            )

            // 3. 当前歌曲卡片（动态渲染）
            val trackCard = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = roundedRect(COLOR_CARD_BG, dp(16f).toFloat(), dp(1f), COLOR_CARD_STROKE)
                setPadding(dp(14f), dp(12f), dp(14f), dp(14f))
            }
            body.addView(
                trackCard,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )

            fun rebuildLoopCountPills(currentCount: Int) {
                pillRow.removeAllViews()
                val isPreset = PRESET_COUNTS.any { it == currentCount }
                countHint.text = if (currentCount == 0) "循环至手动切歌" else "循环 $currentCount 次后播尾奏"

                for (preset in PRESET_COUNTS) {
                    val selected = currentCount == preset
                    val label = if (preset == 0) "无限 ∞" else "${preset}次"
                    val pill = makeChoicePill(context, label, selected, dp) {
                        sendCommand(context, SeamlessIpc.CMD_SET_LOOP_COUNT, count = preset)
                    }
                    pillRow.addView(
                        pill,
                        LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { rightMargin = dp(8f) }
                    )
                }

                val customSelected = !isPreset
                val customLabel = if (customSelected) "${currentCount}次 ✎" else "自定义"
                val customPill = makeChoicePill(context, customLabel, customSelected, dp) {
                    showCustomCountDialog(context, currentCount) { entered ->
                        sendCommand(context, SeamlessIpc.CMD_SET_LOOP_COUNT, count = entered)
                    }
                }
                pillRow.addView(customPill)
            }

            fun rebuildTrackCard(s: UiState) {
                trackCard.removeAllViews()

                if (s.trackAnalyzed && s.candidates.isNotEmpty()) {
                    // 单曲启用/禁用行
                    val trackToggleRow = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                    }
                    val trackLabelCol = LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                    }
                    trackLabelCol.addView(TextView(context).apply {
                        text = "本曲启用无缝循环"
                        setTextColor(COLOR_TEXT_PRIMARY)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                        typeface = Typeface.DEFAULT_BOLD
                    })
                    trackLabelCol.addView(TextView(context).apply {
                        text = if (s.trackSkip) "已对本曲关闭（仅影响当前歌曲）" else "已探测 ${s.candidates.size} 组循环段"
                        setTextColor(COLOR_TEXT_MUTED)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    })
                    trackToggleRow.addView(
                        trackLabelCol,
                        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    )

                    val trackSwitch = createStyledSwitch(context).apply {
                        isChecked = !s.trackSkip
                        setOnCheckedChangeListener { _, isChecked ->
                            sendCommand(context, SeamlessIpc.CMD_SET_TRACK_SKIP, flag = !isChecked)
                        }
                    }
                    trackToggleRow.addView(trackSwitch)
                    trackCard.addView(trackToggleRow)

                    trackCard.addView(
                        View(context).apply { setBackgroundColor(COLOR_DIVIDER) },
                        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1f)).apply {
                            topMargin = dp(12f)
                            bottomMargin = dp(10f)
                        }
                    )

                    // 候选循环段列表
                    s.candidates.forEachIndexed { idx, c ->
                        val selected = idx == s.selectedIdx
                        val item = LinearLayout(context).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            background = if (selected) {
                                roundedRect(COLOR_GREEN_BG, dp(12f).toFloat(), dp(1.2f), COLOR_GREEN)
                            } else {
                                roundedRect(Color.parseColor("#0DFFFFFF"), dp(12f).toFloat(), dp(1f), Color.TRANSPARENT)
                            }
                            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
                            alpha = if (s.trackSkip) 0.55f else 1f
                            setOnClickListener {
                                sendCommand(context, SeamlessIpc.CMD_SELECT_CANDIDATE, index = idx)
                            }
                        }

                        val idxBadge = TextView(context).apply {
                            text = "#${idx + 1}"
                            setTextColor(if (selected) COLOR_GREEN else COLOR_TEXT_MUTED)
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                            typeface = Typeface.DEFAULT_BOLD
                        }
                        item.addView(
                            idxBadge,
                            LinearLayout.LayoutParams(dp(26f), ViewGroup.LayoutParams.WRAP_CONTENT)
                        )

                        val rangeCol = LinearLayout(context).apply {
                            orientation = LinearLayout.VERTICAL
                        }
                        rangeCol.addView(TextView(context).apply {
                            text = "${formatUs(c.ptsAUs)}  →  ${formatUs(c.ptsBUs)}"
                            setTextColor(if (selected) COLOR_TEXT_PRIMARY else COLOR_TEXT_SECONDARY)
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                            typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                        })
                        rangeCol.addView(TextView(context).apply {
                            text = "循环时长 ${"%.1f".format(c.durationSec)}s"
                            setTextColor(COLOR_TEXT_MUTED)
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                        })
                        item.addView(
                            rangeCol,
                            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        )

                        val scoreBadge = TextView(context).apply {
                            text = "${"%.2f".format(c.score)}"
                            setTextColor(if (selected) COLOR_GREEN else COLOR_TEXT_SECONDARY)
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                            typeface = Typeface.DEFAULT_BOLD
                            background = roundedRect(
                                if (selected) Color.parseColor("#2E22C55E") else COLOR_GRAY_BG,
                                dp(8f).toFloat()
                            )
                            setPadding(dp(8f), dp(3f), dp(8f), dp(3f))
                        }
                        item.addView(scoreBadge)

                        trackCard.addView(
                            item,
                            LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT
                            ).apply { bottomMargin = dp(8f) }
                        )
                    }

                    // 重新采样按钮
                    val resampleBtn = TextView(context).apply {
                        text = "从头重新采样分析"
                        gravity = Gravity.CENTER
                        setTextColor(COLOR_TEXT_SECONDARY)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                        background = roundedRect(COLOR_GRAY_BG, dp(12f).toFloat(), dp(1f), COLOR_CARD_STROKE)
                        setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
                        setOnClickListener {
                            sendCommand(context, SeamlessIpc.CMD_REANALYZE)
                        }
                    }
                    trackCard.addView(
                        resampleBtn,
                        LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { topMargin = dp(4f) }
                    )
                } else {
                    // 未探测歌曲卡片
                    val infoTitle = TextView(context).apply {
                        text = when {
                            s.state == SeamlessIpc.STATE_RECORDING && s.passiveRec ->
                                "正在后台静默采样（已录 ${s.recSeconds}s）"
                            s.state == SeamlessIpc.STATE_RECORDING ->
                                "正在采样分析中（已录 ${s.recSeconds}s）"
                            s.state == SeamlessIpc.STATE_ANALYZING ->
                                "正在计算最佳循环点..."
                            else ->
                                "当前歌曲尚未探测循环点"
                        }
                        setTextColor(COLOR_TEXT_PRIMARY)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                        typeface = Typeface.DEFAULT_BOLD
                    }
                    trackCard.addView(infoTitle)

                    val infoSub = TextView(context).apply {
                        text = when {
                            s.state == SeamlessIpc.STATE_RECORDING && s.passiveRec ->
                                "播完本首自动入库不打断队列，也可点击下方立即采样并循环"
                            s.state == SeamlessIpc.STATE_RECORDING ->
                                "播完本首后将自动分析并无缝切入循环"
                            s.globalEnabled ->
                                "下次从头完整播放会自动采样入库，或现在从头采样"
                            else ->
                                "开启「全局无缝循环」后自动采样，或手动立即采样"
                        }
                        setTextColor(COLOR_TEXT_MUTED)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    }
                    trackCard.addView(
                        infoSub,
                        LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply {
                            topMargin = dp(4f)
                            bottomMargin = dp(12f)
                        }
                    )

                    val startSampleBtn = TextView(context).apply {
                        text = "立即从头采样并循环"
                        gravity = Gravity.CENTER
                        setTextColor(Color.WHITE)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                        typeface = Typeface.DEFAULT_BOLD
                        background = roundedRect(COLOR_BLUE, dp(12f).toFloat())
                        setPadding(dp(12f), dp(11f), dp(12f), dp(11f))
                        setOnClickListener {
                            sendCommand(context, SeamlessIpc.CMD_REANALYZE)
                        }
                    }
                    trackCard.addView(startSampleBtn)
                }
            }

            fun render(s: UiState) {
                songSubtitle.text = s.songName.ifBlank { "未获取到当前歌曲" }

                val (pillText, pillFg, pillBg) = when (s.state) {
                    SeamlessIpc.STATE_LOOPING -> {
                        val suffix = if (s.loopCount > 0) "${s.loopWraps + 1}/${s.loopCount}" else "∞ · 第${s.loopWraps + 1}次"
                        Triple("● 循环中 $suffix", COLOR_GREEN, COLOR_GREEN_BG)
                    }
                    SeamlessIpc.STATE_CAPTURING ->
                        Triple("● 蓄水中", COLOR_GREEN, COLOR_GREEN_BG)
                    SeamlessIpc.STATE_ARMED ->
                        Triple("● 等待 A 点", COLOR_AMBER, COLOR_AMBER_BG)
                    SeamlessIpc.STATE_RECORDING ->
                        Triple(
                            if (s.passiveRec) "● 静默采样 ${s.recSeconds}s" else "● 采样中 ${s.recSeconds}s",
                            COLOR_AMBER,
                            COLOR_AMBER_BG
                        )
                    SeamlessIpc.STATE_ANALYZING ->
                        Triple("● 分析中", COLOR_AMBER, COLOR_AMBER_BG)
                    SeamlessIpc.STATE_SKIPPED ->
                        Triple("● 本曲已跳过", COLOR_TEXT_SECONDARY, COLOR_GRAY_BG)
                    SeamlessIpc.STATE_OUTRO ->
                        Triple("● 尾奏播放中", COLOR_TEXT_SECONDARY, COLOR_GRAY_BG)
                    SeamlessIpc.STATE_ERROR ->
                        Triple("● 异常", Color.parseColor("#EF4444"), Color.parseColor("#24EF4444"))
                    else ->
                        Triple(
                            if (s.globalEnabled) "● 待机" else "● 已关闭",
                            COLOR_TEXT_MUTED,
                            COLOR_GRAY_BG
                        )
                }
                statusPill.text = pillText
                statusPill.setTextColor(pillFg)
                statusPill.background = roundedRect(pillBg, dp(99f).toFloat())

                suppressSwitchEvent = true
                globalSwitch.isChecked = s.globalEnabled
                suppressSwitchEvent = false

                rebuildLoopCountPills(s.loopCount)
                rebuildTrackCard(s)
            }

            render(latestState)
            dialog.setContentView(outer)
            dialog.window?.apply {
                setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                setGravity(Gravity.BOTTOM)
                setLayout(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.WRAP_CONTENT
                )
                setDimAmount(0.55f)
            }
            dialog.setOnDismissListener {
                if (activePanel?.dialog === dialog) {
                    activePanel = null
                }
            }

            activePanel = PanelHolder(dialog, ::render)
            dialog.show()
        }.onFailure {
            log.warn("seamless: showControlPanel failed: ${it.message}")
        }
    }

    private fun createStyledSwitch(context: Context): Switch {
        return Switch(context).apply {
            val states = arrayOf(
                intArrayOf(android.R.attr.state_checked),
                intArrayOf(-android.R.attr.state_checked)
            )
            thumbTintList = ColorStateList(
                states,
                intArrayOf(Color.WHITE, Color.parseColor("#D0D6E2"))
            )
            trackTintList = ColorStateList(
                states,
                intArrayOf(COLOR_GREEN, Color.parseColor("#40FFFFFF"))
            )
        }
    }

    private fun makeChoicePill(
        context: Context,
        label: String,
        selected: Boolean,
        dp: (Float) -> Int,
        onClick: () -> Unit
    ): TextView {
        return TextView(context).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            setTextColor(if (selected) Color.WHITE else COLOR_TEXT_SECONDARY)
            background = if (selected) {
                roundedRect(COLOR_GREEN, dp(99f).toFloat())
            } else {
                roundedRect(COLOR_GRAY_BG, dp(99f).toFloat(), dp(1f), COLOR_CARD_STROKE)
            }
            setPadding(dp(14f), dp(7f), dp(14f), dp(7f))
            setOnClickListener { onClick() }
        }
    }

    private fun showCustomCountDialog(context: Context, current: Int, onConfirm: (Int) -> Unit) {
        val input = EditText(context).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            hint = "输入循环次数（0 表示无限）"
            if (current > 0) setText(current.toString())
            setSelection(text.length)
        }
        AlertDialog.Builder(context)
            .setTitle("自定义无缝循环次数")
            .setView(input)
            .setPositiveButton("确定") { _, _ ->
                val v = input.text.toString().trim().toIntOrNull()
                if (v != null && v >= 0) {
                    onConfirm(v)
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun roundedRect(
        fillColor: Int,
        radiusPx: Float,
        strokeWidthPx: Int = 0,
        strokeColor: Int = Color.TRANSPARENT
    ): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = radiusPx
        setColor(fillColor)
        if (strokeWidthPx > 0) {
            setStroke(strokeWidthPx, strokeColor)
        }
    }

    private fun applyButtonBadge(btn: View, state: String) {
        val color: Int? = when (state) {
            SeamlessIpc.STATE_CAPTURING,
            SeamlessIpc.STATE_LOOPING -> COLOR_GREEN
            SeamlessIpc.STATE_RECORDING,
            SeamlessIpc.STATE_ANALYZING,
            SeamlessIpc.STATE_ARMED -> COLOR_AMBER
            SeamlessIpc.STATE_SKIPPED -> Color.parseColor("#889AA5B8")
            else -> null
        }

        val prevListener = btn.getTag(BADGE_LAYOUT_TAG_KEY) as? View.OnLayoutChangeListener
        if (prevListener != null) {
            btn.removeOnLayoutChangeListener(prevListener)
            btn.setTag(BADGE_LAYOUT_TAG_KEY, null)
        }
        val prev = btn.getTag(BADGE_TAG_KEY) as? GradientDrawable
        if (prev != null) {
            btn.overlay.remove(prev)
            btn.setTag(BADGE_TAG_KEY, null)
        }
        if (color == null) {
            btn.invalidate()
            return
        }

        val density = btn.resources.displayMetrics.density
        val sizePx = (8f * density).toInt().coerceAtLeast(10)
        val strokePx = (1.5f * density).toInt().coerceAtLeast(2)
        val marginPx = (3f * density).toInt().coerceAtLeast(4)

        val dot = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(color)
            setStroke(strokePx, Color.argb(200, 0, 0, 0))
        }

        fun positionDot() {
            val w = btn.width
            if (w <= 0) return
            val right = (w - marginPx).coerceAtLeast(sizePx)
            val left = (right - sizePx).coerceAtLeast(0)
            val top = marginPx
            val bottom = top + sizePx
            dot.setBounds(left, top, right, bottom)
        }

        btn.setTag(BADGE_TAG_KEY, dot)
        if (btn.width > 0) {
            positionDot()
            btn.overlay.add(dot)
            btn.invalidate()
        } else {
            val listener = object : View.OnLayoutChangeListener {
                override fun onLayoutChange(
                    v: View,
                    left: Int,
                    top: Int,
                    right: Int,
                    bottom: Int,
                    oldLeft: Int,
                    oldTop: Int,
                    oldRight: Int,
                    oldBottom: Int
                ) {
                    if (v.width > 0) {
                        v.removeOnLayoutChangeListener(this)
                        if (v.getTag(BADGE_LAYOUT_TAG_KEY) === this) {
                            v.setTag(BADGE_LAYOUT_TAG_KEY, null)
                        }
                        if (v.getTag(BADGE_TAG_KEY) === dot) {
                            positionDot()
                            v.overlay.add(dot)
                            v.invalidate()
                        }
                    }
                }
            }
            btn.setTag(BADGE_LAYOUT_TAG_KEY, listener)
            btn.addOnLayoutChangeListener(listener)
        }
    }

    private fun sendCommand(
        context: Context,
        cmd: String,
        index: Int = 0,
        flag: Boolean = false,
        count: Int = 0
    ) {
        val intent = Intent(SeamlessIpc.ACTION_CMD).apply {
            setPackage(KugouTargets.TARGET_PACKAGE)
            putExtra(SeamlessIpc.EXTRA_CMD, cmd)
            putExtra(SeamlessIpc.EXTRA_INDEX, index)
            putExtra(SeamlessIpc.EXTRA_BOOL, flag)
            putExtra(SeamlessIpc.EXTRA_COUNT, count)
        }
        runCatching { context.applicationContext.sendBroadcast(intent) }
    }

    private val stateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent == null || intent.action != SeamlessIpc.ACTION_STATE) return
            val next = UiState(
                state = intent.getStringExtra(SeamlessIpc.EXTRA_STATE) ?: SeamlessIpc.STATE_OFF,
                globalEnabled = intent.getBooleanExtra(SeamlessIpc.EXTRA_GLOBAL_ENABLED, false),
                loopCount = intent.getIntExtra(SeamlessIpc.EXTRA_LOOP_COUNT, 0),
                trackSkip = intent.getBooleanExtra(SeamlessIpc.EXTRA_TRACK_SKIP, false),
                trackAnalyzed = intent.getBooleanExtra(SeamlessIpc.EXTRA_TRACK_ANALYZED, false),
                passiveRec = intent.getBooleanExtra(SeamlessIpc.EXTRA_PASSIVE_REC, false),
                songHash = intent.getStringExtra(SeamlessIpc.EXTRA_SONG_HASH).orEmpty(),
                songName = intent.getStringExtra(SeamlessIpc.EXTRA_SONG_NAME).orEmpty(),
                message = intent.getStringExtra(SeamlessIpc.EXTRA_MESSAGE).orEmpty(),
                recSeconds = intent.getIntExtra(SeamlessIpc.EXTRA_REC_SECONDS, 0),
                loopWraps = intent.getLongExtra(SeamlessIpc.EXTRA_LOOP_WRAPS, 0L),
                selectedIdx = intent.getIntExtra(SeamlessIpc.EXTRA_SELECTED_IDX, 0),
                candidates = LoopCandidate.listFromJson(
                    intent.getStringExtra(SeamlessIpc.EXTRA_CANDIDATES_JSON)
                ),
                hookReady = intent.getBooleanExtra(SeamlessIpc.EXTRA_HOOK_READY, false)
            )
            latestState = next
            mainHandler.post {
                modeBtnRef?.get()?.let { applyButtonBadge(it, next.state) }
                activePanel?.let { holder ->
                    if (holder.dialog.isShowing) {
                        runCatching { holder.refresh(next) }
                    }
                }
            }
        }
    }

    private fun ensureReceiverRegistered(appCtx: Context?, log: ModuleLog) {
        if (receiverRegistered) return
        val app = appCtx as? Application ?: return
        synchronized(this) {
            if (receiverRegistered) return
            val filter = IntentFilter(SeamlessIpc.ACTION_STATE)
            runCatching {
                if (Build.VERSION.SDK_INT >= 33) {
                    app.registerReceiver(stateReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
                } else {
                    @Suppress("DEPRECATION")
                    app.registerReceiver(stateReceiver, filter)
                }
                receiverApp = app
                receiverRegistered = true
                log.info("seamless: state BroadcastReceiver registered in main process")
            }.onFailure {
                log.warn("seamless: main registerReceiver failed: ${it.message}")
            }
        }
    }

    private fun teardown(log: ModuleLog) {
        mainHandler.post {
            runCatching { activePanel?.dialog?.dismiss() }
            activePanel = null
        }
        receiverApp?.let { app ->
            runCatching { app.unregisterReceiver(stateReceiver) }
        }
        receiverRegistered = false
        receiverApp = null
        modeBtnRef = null
        log.debug("seamless: UI feature torn down")
    }

    private fun formatUs(us: Long): String {
        val totalSec = (us / 1_000_000L).coerceAtLeast(0L)
        val m = totalSec / 60L
        val s = totalSec % 60L
        return "%02d:%02d".format(m, s)
    }
}
