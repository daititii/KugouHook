package dev.kugou.kugouhook.features

import dev.kugou.kugouhook.runtime.Feature
import dev.kugou.kugouhook.runtime.FeatureContext
import dev.kugou.kugouhook.targets.KugouTargets
import java.lang.reflect.Method
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 歌曲评论页信息流广告拦截（`comment_flow`）：掐掉请求发起入口；已审计版本保留写入兜底。
 */
class CommentAdFeature : Feature {

    override val id = "comment-ad"

    private val seenGate = AtomicBoolean()

    override fun install(ctx: FeatureContext) {
        installRequestGate(ctx)
        if (ctx.isAuditedVersion) {
            installWriteGate(ctx)
        }
    }

    private fun installRequestGate(ctx: FeatureContext) {
        val hookId = "comment.flow.gate"
        val resolved = ctx.symbols.commentAdEntryMethod?.resolve(ctx.resolver)
        val entry = resolved ?: if (ctx.isAuditedVersion) {
            val host = ctx.resolver.findClass(KugouTargets.CommentAd.HOST)
            host?.declaredMethods?.firstOrNull {
                it.name == KugouTargets.CommentAd.ENTRY_METHOD &&
                    it.parameterCount == 0 &&
                    it.returnType == java.lang.Void.TYPE
            }?.also { it.isAccessible = true }
        } else null

        if (entry == null) {
            ctx.hooks.reportLoss(hookId, "CommentADFragment request gate not found")
            return
        }

        ctx.hooks.install(hookId, entry, requireVoid = true) {
            if (seenGate.compareAndSet(false, true)) {
                ctx.log.info("blocked comment flow ad (${entry.name} -> no request)")
            }
            null
        }
    }

    private fun installWriteGate(ctx: FeatureContext) {
        val host = ctx.resolver.findClass(KugouTargets.CommentAd.HOST) ?: return
        for ((methodName, paramType) in KugouTargets.CommentAd.WRITERS) {
            val hookId = "comment.flow.drop.$methodName"
            val method = findWriter(ctx, host, methodName, paramType) ?: continue
            ctx.hooks.install(hookId, method, requireVoid = true) {
                ctx.log.info("dropped comment flow ad write ($methodName)")
                null
            }
        }
    }

    private fun findWriter(
        ctx: FeatureContext,
        host: Class<*>,
        name: String,
        paramType: String
    ): Method? {
        val candidates = host.declaredMethods.filter {
            it.name == name && it.parameterCount == 1 && it.returnType == java.lang.Void.TYPE
        }
        if (candidates.isEmpty()) return null

        val expected = ctx.resolver.findClass(paramType)
        val exact = candidates.firstOrNull { expected != null && it.parameterTypes[0] == expected }
        return (exact ?: candidates.first()).also { it.isAccessible = true }
    }
}
