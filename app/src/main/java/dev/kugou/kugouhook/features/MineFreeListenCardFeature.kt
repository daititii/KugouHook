package dev.kugou.kugouhook.features

import android.view.View
import dev.kugou.kugouhook.runtime.Feature
import dev.kugou.kugouhook.runtime.FeatureContext
import dev.kugou.kugouhook.runtime.HostProfile
import dev.kugou.kugouhook.targets.KugouTargets
import java.lang.reflect.Field
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 「我的」页的免费听卡片：`免费听 / 剩余 4481 分钟 / 分段进度 / 查看详情`。
 *
 * 显示路径是 `com.kugou.android.app.mine.tile.h#Sa(h$e)`——写标题、填时长、把卡片根
 * `id/czy0` 置 VISIBLE。上层 `ia(boolean,String)` 按 `MyPageInfo#canShowAllDayBanner()==1`
 * 在 `Ra → Sa`（全天免费听卡）和老流程 `Na`（免费模式入口广告卡）之间二选一，
 * 所以**不能拦那个判定**，否则只会把这张卡换成另一张老卡。
 *
 * **保留宿主逻辑，只把卡片自己藏掉。** `Sa` 里除了显示这张卡还负责隐藏另一块视图
 * （`z1`）并回调 `Da/Ha/Ca/g8` 刷新同容器其它内容，整条跳过会让那些状态停在上一次。
 * 因此这里先 `proceed()`，再把卡片根置 `GONE`——`czy0` 是这张卡专用的容器，
 * 外层 `mm5` 是多个卡片共用的通用 id（同一个 id 在页面另两处也在用），不能动。
 */
class MineFreeListenCardFeature : Feature {

    override val id = "mine-free-listen-card"

    @Volatile
    private var cardField: Field? = null

    private val logged = AtomicBoolean()

    override fun install(ctx: FeatureContext) {
        val hookId = "vip.ui.mineFreeListenCard"
        val tile = ctx.resolver.findClass(KugouTargets.V20889.MINE_FREE_MODE_TILE)
        if (tile == null) {
            if (ctx.profile == HostProfile.V20649) {
                ctx.log.info(
                    "${KugouTargets.V20889.MINE_FREE_MODE_TILE} not present on ${ctx.hostVersionCode} " +
                        "(all-day free-listen card is new in 20.8.8)"
                )
            } else {
                ctx.hooks.reportLoss(hookId, "${KugouTargets.V20889.MINE_FREE_MODE_TILE} not found")
            }
            return
        }

        val param = ctx.resolver.findClass(KugouTargets.V20889.MINE_FREE_MODE_TILE_PARAM)
        val bind = tile.declaredMethods.firstOrNull {
            !Modifier.isStatic(it.modifiers) &&
                it.returnType == java.lang.Void.TYPE &&
                it.parameterCount == 1 &&
                it.parameterTypes[0] == param &&
                it.name == KugouTargets.V20889.MINE_FREE_MODE_BIND_METHOD
        }
        if (bind == null) {
            ctx.hooks.reportLoss(hookId, "Sa(${KugouTargets.V20889.MINE_FREE_MODE_TILE_PARAM}) not found")
            return
        }
        bind.isAccessible = true

        val cardId = KugouTargets.V20889.MINE_FREE_LISTEN_CARD_ID
        ctx.hooks.install(hookId, bind, requireVoid = true) { chain ->
            val result = chain.proceed()
            val card = findCard(chain.thisObject, cardId)
            if (card != null && card.visibility != View.GONE) {
                card.visibility = View.GONE
                if (logged.compareAndSet(false, true)) {
                    ctx.log.info(
                        "hid mine free-listen card " +
                            "(${KugouTargets.V20889.MINE_FREE_MODE_TILE}#${bind.name} -> view 0x${cardId.toString(16)})"
                    )
                }
            }
            result
        }
    }

    /**
     * 按资源 ID 在宿主对象的字段里找卡片根视图。
     *
     * 不写死字段名 `G1`：那是 R8 产物，逐版本会变；按"字段类型是 View 且 `id` 命中"来认，
     * 第一次找到后缓存字段，后续只做一次 `get`。
     */
    private fun findCard(owner: Any?, cardId: Int): View? {
        if (owner == null) return null
        cardField?.let { field ->
            runCatching { return field.get(owner) as? View }
        }
        var type: Class<*>? = owner.javaClass
        while (type != null && type != Any::class.java) {
            for (field in type.declaredFields) {
                if (!View::class.java.isAssignableFrom(field.type)) continue
                val view = runCatching {
                    field.isAccessible = true
                    field.get(owner) as? View
                }.getOrNull() ?: continue
                if (view.id == cardId) {
                    cardField = field
                    return view
                }
            }
            type = type.superclass
        }
        return null
    }
}
