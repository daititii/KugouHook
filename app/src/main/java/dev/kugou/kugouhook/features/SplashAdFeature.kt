package dev.kugou.kugouhook.features

import dev.kugou.kugouhook.runtime.Feature
import dev.kugou.kugouhook.runtime.FeatureContext
import dev.kugou.kugouhook.targets.KugouTargets
import java.lang.reflect.Constructor
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/**
 * 拦截 TME 运营开屏的素材成功回调，改走 `onNoAD`。
 */
class SplashAdFeature : Feature {

    override val id = "splash-ad"

    override fun install(ctx: FeatureContext) {
        val dispatcherName = ctx.symbols.splashDispatcherClass
            ?: if (ctx.isAuditedVersion) KugouTargets.Splash.DISPATCHER else null
        val dispatcher = dispatcherName?.let { ctx.resolver.findClass(it) }
        val listener = ctx.resolver.findClass(KugouTargets.Splash.LISTENER)
        if (dispatcher == null || listener == null || !listener.isAssignableFrom(dispatcher) ||
            Modifier.isAbstract(dispatcher.modifiers)
        ) {
            skipAll(ctx, "concrete dispatcher ${dispatcherName ?: "<unresolved>"} not found")
            return
        }

        val errorClass = ctx.resolver.findClass(KugouTargets.Splash.AD_ERROR)
        val callback = errorClass?.let {
            ctx.resolver.findExactVoid(dispatcher, KugouTargets.Splash.ON_NO_AD_METHOD, it)
        }
        val errorConstructor = errorClass?.let {
            runCatching { it.getDeclaredConstructor(Int::class.javaPrimitiveType, String::class.java) }
                .getOrNull()
        }
        if (callback == null || errorConstructor == null) {
            skipAll(ctx, "onNoAD(AdError) or AdError(int, String) not found")
            return
        }

        for ((name, parameter) in KugouTargets.Splash.FETCH_CALLBACKS) {
            val paramType = ctx.resolver.findClass(parameter)
            val method = paramType?.let { ctx.resolver.findExactVoid(dispatcher, name, it) }
            ctx.hooks.install("splash.block.$name", method, requireVoid = true) { chain ->
                if (fireNoAd(ctx, chain.thisObject, callback, errorConstructor)) {
                    ctx.log.info("blocked splash $name (onNoAD returned)")
                    null
                } else {
                    chain.proceed()
                }
            }
        }
    }

    private fun skipAll(ctx: FeatureContext, reason: String) {
        for (name in KugouTargets.Splash.FETCH_CALLBACKS.keys) {
            ctx.hooks.reportLoss("splash.block.$name", reason)
        }
    }

    private fun fireNoAd(
        ctx: FeatureContext,
        self: Any?,
        callback: Method,
        errorConstructor: Constructor<*>
    ): Boolean {
        if (self == null) return false
        return runCatching {
            callback.invoke(self, errorConstructor.newInstance(KugouTargets.Splash.NO_AD_CODE, "no ad"))
        }.onFailure {
            ctx.log.warn("fireNoAd failed; continuing original fetch callback: ${it.javaClass.simpleName}: ${it.message}")
        }.isSuccess
    }
}
