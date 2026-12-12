package dev.kugou.kugouhook.features

import dev.kugou.kugouhook.runtime.Feature
import dev.kugou.kugouhook.runtime.FeatureContext
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 拦截首页/全局顶部悬浮运营通知条（`notifikation_bar` / `FxNotificationViewV2`）。
 *
 * 宿主收到服务端推送的 `notifikation_bar` 消息后，经 `MediaReceiver` 解析为 `FxShowBean` 并调用
 * `FxNotificationMsgPresenter#tryShow(FxShowBean, RequestManager, long)`（20.6.4/20.9.2 `j8.e#u`、
 * 20.8.8 `u9.e#u`），随后由 `FxNotificationViewManager` 直接向 `android.R.id.content` 顶栏注入
 * 浮动卡片 `FxNotificationViewV2`（例如 `adType=14`「hi～你来啦，把现金红包领一下 / 去领取」）。
 *
 * 本规则在 `tryShow` 入口前置拦截并放行合法用户功能通知（`4`=私聊、`5`=导入歌单完成、`10`=AIK 创作进度），
 * 其余推广/导流类型（如 `14`=现金红包/H5 活动、`1`/`2`/`11`=直播与 K 歌推广、`6`/`15`=音效/VIP 试用）
 * 直接返回，避免视图创建、Glide 请求与互斥锁占用，零弹出动画。
 */
class InAppNotificationPromoFeature : Feature {

    override val id = "in-app-notification-promo"

    private val loggedTypes = Collections.newSetFromMap(ConcurrentHashMap<Int, Boolean>())
    private val loggedUnparsed = AtomicBoolean()

    override fun install(ctx: FeatureContext) {
        val hookId = HOOK_ID
        val tryShow = ctx.symbols.fxNotificationShowMethod?.resolve(ctx.resolver)
        if (tryShow == null) {
            ctx.hooks.reportLoss(
                hookId,
                "FxNotificationMsgPresenter#tryShow not resolved (${ctx.symbols.summary()})"
            )
            return
        }

        ctx.hooks.install(hookId, tryShow, requireVoid = true) { chain ->
            val bean = chain.args.getOrNull(0) ?: return@install chain.proceed()
            val text = runCatching { bean.toString() }.getOrNull().orEmpty()
            val adType = AD_TYPE_REGEX.find(text)?.groupValues?.getOrNull(1)?.toIntOrNull()
            if (adType == null) {
                if (loggedUnparsed.compareAndSet(false, true)) {
                    ctx.log.warn("in-app notification bean missing adType; allowing pass-through")
                }
                return@install chain.proceed()
            }
            if (adType in ALLOWED_AD_TYPES) {
                return@install chain.proceed()
            }
            if (loggedTypes.add(adType)) {
                val aid = AID_REGEX.find(text)?.groupValues?.getOrNull(1) ?: "?"
                val title = TITLE_REGEX.find(text)?.groupValues?.getOrNull(1).orEmpty()
                ctx.log.info(
                    "blocked in-app top notification promo (${tryShow.declaringClass.simpleName}#${tryShow.name} " +
                        "adType=$adType aid=$aid title='$title')"
                )
            }
            null
        }
    }

    private companion object {
        const val HOOK_ID = "ad.notification.inAppPromo"

        // 4: 私聊消息; 5: 导入歌单完成; 10: AIK 用户创作发行通知
        val ALLOWED_AD_TYPES = setOf(4, 5, 10)
        val AD_TYPE_REGEX = Regex("""\badType=(-?\d+)""")
        val AID_REGEX = Regex("""\baid=(-?\d+)""")
        val TITLE_REGEX = Regex("""\btitle='([^']*)'""")
    }
}
