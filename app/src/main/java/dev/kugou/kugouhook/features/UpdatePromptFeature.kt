package dev.kugou.kugouhook.features

import android.app.Activity
import dev.kugou.kugouhook.runtime.Feature
import dev.kugou.kugouhook.runtime.FeatureContext
import dev.kugou.kugouhook.targets.KugouTargets
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 隐藏自动「发现新版本」弹窗，保留用户主动检查更新和强制升级。
 */
class UpdatePromptFeature : Feature {

    override val id = "update-prompt"

    private val seen = AtomicBoolean()

    override fun install(ctx: FeatureContext) {
        val hookId = "update.autoPrompt"
        val manager = ctx.resolver.findClass(KugouTargets.UpdatePrompt.MANAGER)
        if (manager == null) {
            ctx.hooks.reportLoss(hookId, "version upgrade manager not found")
            return
        }

        val dialog = manager.declaredMethods.firstOrNull { m ->
            m.name == KugouTargets.UpdatePrompt.SHOW_DIALOG_METHOD &&
                m.parameterCount == 3 &&
                m.parameterTypes[0] == Activity::class.java &&
                m.parameterTypes[2] == Boolean::class.javaPrimitiveType
        }
        if (dialog == null) {
            ctx.hooks.reportLoss(hookId, "upgrade dialog builder k(Activity, ?, boolean) not found")
            return
        }
        dialog.isAccessible = true
        val infoType = dialog.parameterTypes[1]

        val forceUpdate = ctx.resolver.findExactMethod(
            infoType,
            java.lang.Boolean.TYPE,
            KugouTargets.UpdatePrompt.FORCE_UPDATE_METHOD
        )
        val alertMode = ctx.resolver.findExactMethod(
            infoType,
            Integer.TYPE,
            KugouTargets.UpdatePrompt.ALERT_MODE_METHOD
        )
        if (forceUpdate == null || alertMode == null) {
            ctx.hooks.reportLoss(
                hookId,
                "forced-update accessors o()/b() not found on ${infoType.name}; refusing to guess"
            )
            return
        }

        ctx.hooks.install(hookId, dialog) { chain ->
            val manual = chain.args[2] as? Boolean ?: false
            val info = chain.args[1]

            val forced = if (info == null) {
                true
            } else {
                runCatching {
                    forceUpdate.invoke(info) == true || alertMode.invoke(info) == 1
                }.getOrDefault(true)
            }

            if (manual || forced) {
                chain.proceed()
            } else {
                if (seen.compareAndSet(false, true)) ctx.log.info("suppressed automatic update prompt")
                null
            }
        }
    }
}
