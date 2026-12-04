package dev.kugou.kugouhook.features

import dev.kugou.kugouhook.runtime.Feature
import dev.kugou.kugouhook.runtime.FeatureContext
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 歌曲评论页信息流广告拦截（`comment_flow`）：掐掉请求发起入口（由 DexKit 按日志字符串定位）。
 */
class CommentAdFeature : Feature {

    override val id = "comment-ad"

    private val seenGate = AtomicBoolean()

    override fun install(ctx: FeatureContext) {
        val hookId = "comment.flow.gate"
        val entry = ctx.symbols.commentAdEntryMethod?.resolve(ctx.resolver)
        if (entry == null) {
            ctx.hooks.reportLoss(hookId, "CommentADFragment request gate not resolved (${ctx.symbols.summary()})")
            return
        }

        ctx.hooks.install(hookId, entry, requireVoid = true) {
            if (seenGate.compareAndSet(false, true)) {
                ctx.log.info("blocked comment flow ad (${entry.name} -> no request)")
            }
            null
        }
    }
}
