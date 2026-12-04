package dev.kugou.kugouhook.features

import android.view.View
import dev.kugou.kugouhook.runtime.Feature
import dev.kugou.kugouhook.runtime.FeatureContext
import dev.kugou.kugouhook.runtime.HostProfile
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 彻底屏蔽播放页进度条下方、控制区上方的提示条槽位 [CTRL_TEXT_ENTRY_HOST_VIEW]。
 *
 * 20.8.8 起全屏播放页 `CtrlFuncView` 在时间行与播放控制区之间新增了 `CtrlTextEntryHostView`，
 * 默认 `GONE`，由 `entry.o#T` 接收各类 `CtrlTextEntryDelegate` 投递的文案（例如：
 * - `car_audio_enhance_operation` / `_function`：「开启静噪强音，让蓝牙设备减少噪音干扰 >」
 * - `speaker_enhance_operation` / `_function`：外放增强推广
 * - `auto_mix_promotion`：自动混音推广
 * - `eq_bluetooth_device` / `tuning_space_status` 等状态提示）。
 *
 * 拦截 `CtrlTextEntryHostView` 内所有签名为 `(entryContent, Function0, Function0) -> void`
 * 的展示入口（接口方法 `a` 与内部动画展示方法 `g`），使该宿主视图永远保持 `View.GONE`。
 */
class PlayerCtrlTextEntryFeature : Feature {

    override val id = "player-ctrl-text-entry"

    private val logged = AtomicBoolean()

    override fun install(ctx: FeatureContext) {
        val hookId = "vip.ui.playerCtrlTextEntry"
        val hostViewCls = ctx.resolver.findClass(CTRL_TEXT_ENTRY_HOST_VIEW)
        if (hostViewCls == null) {
            if (ctx.profile == HostProfile.V20649) {
                ctx.log.info("$CTRL_TEXT_ENTRY_HOST_VIEW not present on ${ctx.hostVersionCode} (new in 20.8.8)")
            } else {
                ctx.hooks.reportLoss(hookId, "$CTRL_TEXT_ENTRY_HOST_VIEW not found")
            }
            return
        }

        val showMethods = hostViewCls.declaredMethods.filter { m ->
            !Modifier.isStatic(m.modifiers) &&
                m.returnType == java.lang.Void.TYPE &&
                m.parameterCount == 3 &&
                m.parameterTypes[1].name == KOTLIN_FUNCTION0 &&
                m.parameterTypes[2].name == KOTLIN_FUNCTION0
        }
        if (showMethods.isEmpty()) {
            ctx.hooks.reportLoss(hookId, "no (*, Function0, Function0) show method on $CTRL_TEXT_ENTRY_HOST_VIEW")
            return
        }

        showMethods.forEachIndexed { index, method ->
            method.isAccessible = true
            val siteId = if (index == 0) hookId else "$hookId#$index"
            ctx.hooks.install(siteId, method, requireVoid = true) { chain ->
                val view = chain.thisObject as? View
                if (view != null && view.visibility != View.GONE) {
                    view.visibility = View.GONE
                }
                if (logged.compareAndSet(false, true)) {
                    ctx.log.info("blocked player CtrlTextEntryHostView (${hostViewCls.simpleName}#${method.name})")
                }
                null
            }
        }
    }

    private companion object {
        const val CTRL_TEXT_ENTRY_HOST_VIEW = "com.kugou.android.app.player.domain.func.entry.CtrlTextEntryHostView"
        const val KOTLIN_FUNCTION0 = "kotlin.jvm.functions.Function0"
    }
}
