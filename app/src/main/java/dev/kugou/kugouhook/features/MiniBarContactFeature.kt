package dev.kugou.kugouhook.features

import dev.kugou.kugouhook.runtime.Feature
import dev.kugou.kugouhook.runtime.FeatureContext
import java.lang.reflect.Modifier
import java.util.concurrent.ConcurrentHashMap

/**
 * 统一屏蔽迷你播放条上方通过 VIP 触达框架（`VipContactFrame`）下发的所有推广条。
 *
 * 除现有 `vip.ui.listenPromptBar` 覆盖的 `ListenPromptBarDelegate`（`id/umw`）外，
 * `PlayingBarRootLayout` 还挂载了多个由 `VipPlayBarContactCoordinator` / `le.t0`
 * （`VipPlayBarContactContainer`）以及 `le.j0`（`VipDiscoveryPlayPageBarContactContainer`）
 * 控制的同级条位（例如 `BluetoothIotContactView`「您的设备支持播放高品质音频 ¥9.9升级听感 >」、
 * `VipListenBarContactView`、`VipQualityEffectBarContactView`、`VipDiscoverPlayPageBarContactView` 等）。
 *
 * 这里在统一的框架展示入口（20.6.4 `vip.contact.a#K` / 20.8.8 `#O`，由 DexKit 语义定位）
 * 按容器身份拦截，只短路播放条相关触达容器并直接返回 `false`，绝不影响其它无关业务位。
 */
class MiniBarContactFeature : Feature {

    override val id = "mini-bar-contact"

    private val targetCache = ConcurrentHashMap<Class<*>, Boolean>()
    private val loggedTags = ConcurrentHashMap.newKeySet<String>()

    override fun install(ctx: FeatureContext) {
        val hookId = "vip.ui.miniBarContact"
        val showContact = ctx.symbols.vipContactShowMethod?.resolve(ctx.resolver)
        if (showContact == null) {
            ctx.hooks.reportLoss(hookId, "vipContactShowMethod not resolved (${ctx.symbols.summary()})")
            return
        }
        if (showContact.returnType != java.lang.Boolean.TYPE) {
            ctx.hooks.reportLoss(hookId, "unexpected return type: ${showContact.returnType.name}")
            return
        }

        ctx.hooks.install(hookId, showContact) { chain ->
            val owner = chain.thisObject
            if (owner != null && isTargetContainer(owner)) {
                val tag = detectTag(owner) ?: owner.javaClass.simpleName
                if (loggedTags.add(tag)) {
                    ctx.log.info("blocked playing-bar contact container: $tag")
                }
                false
            } else {
                chain.proceed()
            }
        }
    }

    private fun isTargetContainer(owner: Any): Boolean =
        targetCache.computeIfAbsent(owner.javaClass) { detectTag(owner) != null }

    private fun detectTag(owner: Any): String? {
        var cls: Class<*>? = owner.javaClass
        while (cls != null && cls != Any::class.java) {
            for (field in cls.declaredFields) {
                if (Modifier.isStatic(field.modifiers) || field.type != String::class.java) continue
                val value = runCatching {
                    field.isAccessible = true
                    field.get(owner) as? String
                }.getOrNull()
                if (value in TARGET_CONTAINER_TAGS) return value
            }
            cls = cls.superclass
        }
        return null
    }

    private companion object {
        val TARGET_CONTAINER_TAGS = setOf(
            "VipPlayBarContactContainer",
            "VipDiscoveryPlayPageBarContactContainer"
        )
    }
}
