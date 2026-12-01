package dev.kugou.kugouhook.features

import dev.kugou.kugouhook.runtime.Feature
import dev.kugou.kugouhook.runtime.FeatureContext
import dev.kugou.kugouhook.targets.KugouTargets
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 播放页三个广告位拦截（`play_card` / `play_top_bubble` / `mobile_live`）。
 */
class PlayerAdFeature : Feature {

    override val id = "player-ad"

    private val seenCard = AtomicBoolean()
    private val seenBubble = AtomicBoolean()
    private val seenLive = AtomicBoolean()

    override fun install(ctx: FeatureContext) {
        installPlayCard(ctx)
        installPlayTopBubble(ctx)
        installMobileLive(ctx)
    }

    private fun installPlayCard(ctx: FeatureContext) {
        val hookId = "play.card.ads"
        val card = ctx.resolver.findClass(KugouTargets.PlayerAd.PLAY_CARD)
        if (card == null) {
            ctx.hooks.reportLoss(hookId, "PlayerCard not found")
            return
        }
        val getAds = ctx.resolver.findExactMethod(
            card,
            java.util.List::class.java,
            KugouTargets.PlayerAd.PLAY_CARD_GET_ADS
        )
        if (getAds == null) {
            ctx.hooks.reportLoss(hookId, "PlayerCard#getAds() not found")
            return
        }

        ctx.hooks.install(hookId, getAds) { chain ->
            val original = chain.proceed()
            if (original == null) {
                null
            } else {
                if (seenCard.compareAndSet(false, true)) {
                    ctx.log.info("disabled player card ads (getAds -> empty)")
                }
                ArrayList<Any?>()
            }
        }
    }

    private fun installPlayTopBubble(ctx: FeatureContext) {
        val hookId = "play.topBubble"
        val result = ctx.resolver.findClass(KugouTargets.PlayerAd.RESULT)
        if (result == null) {
            ctx.hooks.reportLoss(hookId, "PlayerIpAdResult not found")
            return
        }
        val getter = result.declaredMethods.firstOrNull {
            it.name == KugouTargets.PlayerAd.TOP_BUBBLE_GETTER &&
                it.parameterCount == 0 &&
                !Modifier.isStatic(it.modifiers)
        }
        if (getter == null) {
            ctx.hooks.reportLoss(hookId, "getPlay_top_bubble() not found")
            return
        }
        getter.isAccessible = true

        ctx.hooks.install(hookId, getter) { chain ->
            val original = chain.proceed()
            if (original == null) {
                null
            } else {
                if (seenBubble.compareAndSet(false, true)) {
                    ctx.log.info("dropped player top bubble (getPlay_top_bubble -> null)")
                }
                null
            }
        }
    }

    private fun installMobileLive(ctx: FeatureContext) {
        val hookId = "play.mobileLive"
        val adBeanV3 = ctx.resolver.findClass(KugouTargets.PlayerAd.AD_BEAN_V3)
        val fastPath = if (ctx.isAuditedVersion) {
            ctx.resolver.findClass(KugouTargets.PlayerAd.LIVE_CONTROLLER)?.declaredMethods?.firstOrNull {
                it.name == KugouTargets.PlayerAd.LIVE_CALLBACK_METHOD &&
                    it.parameterCount == 1 &&
                    it.parameterTypes[0].name == KugouTargets.PlayerAd.VOID_CLASS_NAME &&
                    (adBeanV3 == null || it.returnType == adBeanV3)
            }?.also { it.isAccessible = true }
        } else null

        val callback = fastPath ?: run {
            val outer = ctx.resolver.findClass(KugouTargets.PlayerAd.CONTROLLER)
            if (outer != null && adBeanV3 != null) {
                val inners = buildSet {
                    addAll(outer.declaredClasses)
                    // R8 可能裁剪 MemberClasses 元数据导致 declaredClasses 为空，静默补扫 $a..$z
                    for (ch in 'a'..'z') {
                        runCatching { Class.forName("${outer.name}\$$ch", false, outer.classLoader) }
                            .getOrNull()
                            ?.let(::add)
                    }
                }
                val matches = inners.flatMap { inner ->
                    inner.declaredMethods.filter {
                        !Modifier.isStatic(it.modifiers) &&
                            !Modifier.isAbstract(it.modifiers) &&
                            it.parameterCount == 1 &&
                            it.parameterTypes[0].name == KugouTargets.PlayerAd.VOID_CLASS_NAME &&
                            it.returnType == adBeanV3
                    }
                }
                matches.singleOrNull()?.also { it.isAccessible = true }
            } else null
        }

        if (callback == null) {
            ctx.hooks.reportLoss(hookId, "PlayerADController live callback(Void): ADBeanV3 not found")
            return
        }

        ctx.hooks.install(hookId, callback) { _ ->
            if (seenLive.compareAndSet(false, true)) {
                ctx.log.info("dropped mobile live card (${callback.declaringClass.simpleName}#${callback.name} -> null)")
            }
            null
        }
    }
}
