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
        val controller = ctx.resolver.findClass(KugouTargets.PlayerAd.LIVE_CONTROLLER)
        if (controller == null) {
            ctx.hooks.reportLoss(hookId, "PlayerADController\$i not found")
            return
        }
        val callback = controller.declaredMethods.firstOrNull {
            it.name == KugouTargets.PlayerAd.LIVE_CALLBACK_METHOD &&
                it.parameterCount == 1 &&
                it.parameterTypes[0].name == KugouTargets.PlayerAd.VOID_CLASS_NAME
        }
        if (callback == null) {
            ctx.hooks.reportLoss(hookId, "PlayerADController\$i#b(Void) not found")
            return
        }
        callback.isAccessible = true

        ctx.hooks.install(hookId, callback) { _ ->
            if (seenLive.compareAndSet(false, true)) {
                ctx.log.info("dropped mobile live card (PlayerADController\$i#b -> null)")
            }
            null
        }
    }
}
