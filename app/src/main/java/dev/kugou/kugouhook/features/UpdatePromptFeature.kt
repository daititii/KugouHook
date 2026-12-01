package dev.kugou.kugouhook.features

import android.app.Activity
import dev.kugou.kugouhook.runtime.Feature
import dev.kugou.kugouhook.runtime.FeatureContext
import dev.kugou.kugouhook.targets.KugouTargets
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 隐藏自动「发现新版本」弹窗，保留用户主动检查更新和强制升级。
 *
 * Tier 2 跨版本策略：
 * - 在 `com.kugou.version.upgrade.b` 上按唯一签名 `(Activity, ?, boolean): void` 定位弹窗构造点；
 * - 强制升级判定优先解析 `info.toString()` 的 `forceUpdate=` / `alertMode=`（在 20.6.4 与 20.8.8 均保持一致），
 *   解析不到时在已审计版本回退 `o()`/`b()`，否则 fail-open 放行（宁可放行也不误拦强制升级）。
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

        val dialog = ctx.resolver.findUniqueMethod(manager) { m ->
            !Modifier.isStatic(m.modifiers) &&
                m.returnType == java.lang.Void.TYPE &&
                m.parameterCount == 3 &&
                m.parameterTypes[0] == Activity::class.java &&
                m.parameterTypes[2] == Boolean::class.javaPrimitiveType
        }
        if (dialog == null) {
            ctx.hooks.reportLoss(hookId, "upgrade dialog builder (Activity, ?, boolean) not found")
            return
        }
        val infoType = dialog.parameterTypes[1]

        val forceUpdateMethod = if (ctx.isAuditedVersion) {
            ctx.resolver.findExactMethod(
                infoType,
                java.lang.Boolean.TYPE,
                KugouTargets.UpdatePrompt.FORCE_UPDATE_METHOD
            )
        } else null
        val alertModeMethod = if (ctx.isAuditedVersion) {
            ctx.resolver.findExactMethod(
                infoType,
                Integer.TYPE,
                KugouTargets.UpdatePrompt.ALERT_MODE_METHOD
            )
        } else null

        ctx.hooks.install(hookId, dialog) { chain ->
            val manual = chain.args[2] as? Boolean ?: false
            val info = chain.args[1]

            val forced = isForcedUpdate(info, forceUpdateMethod, alertModeMethod)
            if (manual || forced) {
                chain.proceed()
            } else {
                if (seen.compareAndSet(false, true)) ctx.log.info("suppressed automatic update prompt")
                null
            }
        }
    }

    private fun isForcedUpdate(
        info: Any?,
        forceUpdateMethod: java.lang.reflect.Method?,
        alertModeMethod: java.lang.reflect.Method?
    ): Boolean {
        if (info == null) return true
        if (forceUpdateMethod != null && alertModeMethod != null) {
            val reflected = runCatching {
                forceUpdateMethod.invoke(info) == true || alertModeMethod.invoke(info) == 1
            }.getOrNull()
            if (reflected != null) return reflected
        }
        val text = runCatching { info.toString() }.getOrNull() ?: return true
        val forceMatch = FORCE_UPDATE_REGEX.find(text)?.groupValues?.getOrNull(1)?.toIntOrNull()
        val alertMatch = ALERT_MODE_REGEX.find(text)?.groupValues?.getOrNull(1)?.toIntOrNull()
        if (forceMatch == null || alertMatch == null) {
            // 解析不到明确字段时按强制更新放行，避免误杀。
            return true
        }
        return forceMatch != 0 || alertMatch == 1
    }

    private companion object {
        val FORCE_UPDATE_REGEX = Regex("""forceUpdate=(-?\d+)""")
        val ALERT_MODE_REGEX = Regex("""alertMode=(-?\d+)""")
    }
}
