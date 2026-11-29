package dev.kugou.kugouhook.hooks

import dev.kugou.kugouhook.ClassResolver
import dev.kugou.kugouhook.HookManager
import dev.kugou.kugouhook.ModuleLog
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 播放页的广告位（`play_card` / `play_top_bubble` / `mobile_live`）。
 *
 * ## 这三个位的共同点
 *
 * 它们都来自**播放页那一次聚合请求**的响应体 `PlayerIpAdResult`，但字段之间
 * 的消费方式差别很大 —— 所以不能用一个 hook 通吃，必须逐字段处理。
 *
 * ```
 * PlayerCombileRequester.t().p(...)
 *   └─ PlayerCombileRequester$c#a(String)      ← 构造请求位清单 ad_type
 *        ├─ FilterLogic 循环                  ← 宿主自己的"这一位不请求"接口
 *        └─ h8.a#A(list, ...).execute()       ← ad_type = join(",", list)
 *             └─ PlayerIpAdResult（play_banner / playpage_link / play_card / play_top_bubble）
 * ```
 *
 * `mobile_live` 是**另一条独立请求**（`h8.a#w`，`gateway.kugou.com/ads.gateway/v3/mobile_live`），
 * 不在这条链里。
 *
 * ## 为什么不统一拦 `h8.a`
 *
 * 请求构造器上有 30 个方法各返回一个 `retrofit2.Call`。在这里返回 null 或造一个失败
 * Call，宿主拿到的是"请求失败"而不是"没有广告"，界面会留空白占位甚至崩。
 * 这是本项目 [AdHooks] 头注释里记过的同类错误。
 *
 * ## 各字段的正确拦法（差别很大，别互相套用）
 *
 * | 字段 | 能不能返回 null | 拦在哪 |
 * |---|---|---|
 * | `play_top_bubble` | **能**，3 个消费方全判空 | `getPlay_top_bubble()` 返回 null |
 * | `play_card` | **不能**！`s0#a` 只判 `getPlayerCardStr()` 就 `.getAds()` | 清空 `PlayerCard#getAds()` |
 * | `mobile_live` | 拦在请求回调，不走字段 | `PlayerADController$i#b` 返回 null |
 *
 * `play_card` 那条特别值得记：`getPlay_card()` 是懒解析（`play_card` 字段是原始
 * JsonElement，第一次访问才 `fromJson` 成 `PlayerCard`）。`s0#a` 里写的是
 *
 * ```java
 * String s = p9.getPlayerCardStr();          // play_card.toString()，非空
 * if (s != null && s.length() != 0) {
 *     PlayerIpAdResult$PlayerCard c = p9.getPlay_card();
 *     List ads = c.getAds();                 // c 为 null 直接 NPE
 * ```
 *
 * 也就是说"串非空但 bean 为 null"是可达状态 —— 让 `getPlay_card()` 返回 null
 * 必然崩。所以只能在**列表**这一层清空，让下游走它们本来就有的
 * "ads 为空 → 不展示"分支。
 */
class PlayerAdHooks(
    private val resolver: ClassResolver,
    private val hooks: HookManager,
    private val log: ModuleLog
) {

    companion object {
        const val RESULT = "com.kugou.android.ads.model.bean.PlayerIpAdResult"
        const val PLAY_CARD = "com.kugou.android.ads.model.bean.PlayerIpAdResult\$PlayerCard"

        /** `mobile_live` 的请求回调内部类。 */
        const val LIVE_CONTROLLER = "com.kugou.android.app.player.domain.ad.PlayerADController\$i"

        /** 空列表只报一次，避免每个播放页都刷一行。 */
        private val seenCard = AtomicBoolean()
        private val seenBubble = AtomicBoolean()
        private val seenLive = AtomicBoolean()
    }

    fun install() {
        installPlayCard()
        installPlayTopBubble()
        installMobileLive()
    }

    /**
     * `play_card`（播放页「音乐推」卡片）。
     *
     * 清空 `PlayerCard#getAds()` 而不是让 `getPlay_card()` 返回 null —— 原因见类注释。
     * 这个列表的 4 个消费方全部只读、全部能处理空列表，没有一个会
     * `add` / `clear`，所以每次都返回**新的可变空列表**最安全：
     * 用 `Collections.emptyList()` 万一以后有调用方 `.clear()` 会抛
     * `UnsupportedOperationException`。
     */
    private fun installPlayCard() {
        val id = "play.card.ads"
        val card = resolver.findClass(PLAY_CARD)
        if (card == null) {
            hooks.reportLoss(id, "PlayerCard not found")
            return
        }
        val getAds = exactMethod(card, java.util.List::class.java, "getAds")
        if (getAds == null) {
            hooks.reportLoss(id, "PlayerCard#getAds() not found")
            return
        }

        hooks.install(id, getAds) { chain ->
            val original = chain.proceed()
            // 宿主本来就没给 ads 赋值（null）时也没必要造列表，直接透传 null——
            // 下游全是 `isEmpty()` 判断，但多一层 `!= null` 才能防 NPE，
            // 造一个空列表反而把"字段缺失"和"字段为空"两种状态搅在一起。
            if (original == null) {
                null
            } else {
                if (seenCard.compareAndSet(false, true)) {
                    log.info("disabled player card ads (getAds -> empty)")
                }
                java.util.ArrayList<Any?>()
            }
        }
    }

    /**
     * `play_top_bubble`（播放页顶部气泡）。
     *
     * 这个字段可以直接返回 null：`findrefs` 出来的 3 个消费方都对返回值判空，
     * 其中 `oi0.f$a#a` 还会走它自己的收起分支
     * （`b1(this.a, 0, p13)` → `s1(null, ...)` → `g.H(0, 1)`）。
     */
    private fun installPlayTopBubble() {
        val id = "play.topBubble"
        val result = resolver.findClass(RESULT)
        if (result == null) {
            hooks.reportLoss(id, "PlayerIpAdResult not found")
            return
        }
        val getter = result.declaredMethods.firstOrNull {
            it.name == "getPlay_top_bubble" && it.parameterCount == 0 && !Modifier.isStatic(it.modifiers)
        }
        if (getter == null) {
            hooks.reportLoss(id, "getPlay_top_bubble() not found")
            return
        }
        getter.isAccessible = true

        hooks.install(id, getter) { chain ->
            val original = chain.proceed()
            // 宿主本来就没有气泡时保持 null，不制造噪音。
            if (original == null) {
                null
            } else {
                if (seenBubble.compareAndSet(false, true)) {
                    log.info("dropped player top bubble (getPlay_top_bubble -> null)")
                }
                null
            }
        }
    }

    /**
     * `mobile_live`（播放页 live 卡片）。
     *
     * ## 为什么不能靠现有的 `AdHooks`
     *
     * 那条规则要求 bean 的类名以 `com.kugou.android.app.newtingtab.bean.` 开头，
     * 而 `mobile_live` 的 bean 是 `PlayerAdEntity$ADBeanV3`，并且它根本不进
     * `CopyOnWriteArrayList` —— `PlayerADController` 自己持有一条字段。
     * 所以之前记的"间接覆盖"不成立。
     *
     * ## 为什么拦在这里
     *
     * `PlayerADController$i#b(Ljava/lang/Void;)` 是 rx 链上的消费回调，
     * 下游 `$h#a` 本来就在做 null 过滤，`L0` 会正常把"请求中"状态清掉。
     * 返回 null 走的是宿主自己的"没拿到数据"分支，不是伪造失败。
     *
     * ⚠️ 形参类型是 `Ljava/lang/Void;` 而不是 `Object` —— 这是 rx 的
     * `Action1<Void>`，方法签名按 Void 精确匹配才不会找错重载。
     */
    private fun installMobileLive() {
        val id = "play.mobileLive"
        val controller = resolver.findClass(LIVE_CONTROLLER)
        if (controller == null) {
            hooks.reportLoss(id, "PlayerADController\$i not found")
            return
        }
        val callback = controller.declaredMethods.firstOrNull {
            it.name == "b" &&
                it.parameterCount == 1 &&
                it.parameterTypes[0].name == "java.lang.Void"
        }
        if (callback == null) {
            hooks.reportLoss(id, "PlayerADController\$i#b(Void) not found")
            return
        }
        callback.isAccessible = true

        hooks.install(id, callback) { _ ->
            if (seenLive.compareAndSet(false, true)) {
                log.info("dropped mobile live card (PlayerADController\$i#b -> null)")
            }
            null
        }
    }

    private fun exactMethod(owner: Class<*>, returnType: Class<*>, name: String): Method? =
        runCatching { owner.getDeclaredMethod(name) }.getOrNull()?.takeIf {
            it.returnType == returnType && !Modifier.isAbstract(it.modifiers)
        }
}
