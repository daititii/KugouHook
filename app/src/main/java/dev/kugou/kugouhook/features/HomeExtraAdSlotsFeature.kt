package dev.kugou.kugouhook.features

import dev.kugou.kugouhook.runtime.Feature
import dev.kugou.kugouhook.runtime.FeatureContext
import dev.kugou.kugouhook.runtime.HostProfile
import java.lang.reflect.Modifier
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 清理首页与底部导航栏剩余广告位：
 * - `home_kingkong`：推荐页金刚位「猜你喜欢」广告卡（`HomeCombineDataHelper#m0`，清空 `data.home_kingkong` 后走宿主隐藏分支）；
 * - `home_op_list`：推荐页歌单运营位（`SpecialRecProtocol$e#b(JSONObject)` 直接返回空列表）；
 * - `mobile_bottom_tab`：底部栏网赚/VIP 动态广告 tab（`BottomTabConfigManager#isCanShowTab` / `getMakeMoneyTab` / `getVipTab`）。
 */
class HomeExtraAdSlotsFeature : Feature {

    override val id = "home-extra-ad-slots"

    private val loggedKingKong = AtomicBoolean()
    private val loggedOpList = AtomicBoolean()
    private val loggedBottomTab = AtomicBoolean()

    override fun install(ctx: FeatureContext) {
        installKingKong(ctx)
        installOpList(ctx)
        installBottomTab(ctx)
    }

    private fun installKingKong(ctx: FeatureContext) {
        val hookId = "ad.home.kingkong"
        val update = ctx.symbols.homeKingKongUpdateMethod?.resolve(ctx.resolver)
        if (update == null) {
            if (ctx.profile == HostProfile.V20649) {
                ctx.log.info("home_kingkong not present on ${ctx.hostVersionCode} (new in 20.8.8)")
            } else {
                ctx.hooks.reportLoss(hookId, "homeKingKongUpdateMethod not resolved (${ctx.symbols.summary()})")
            }
            return
        }

        val responseCls = ctx.resolver.findClass(HOME_COMBINE_RESPONSE)
        val dataBeanCls = ctx.resolver.findClass(HOME_COMBINE_DATA)
        val dataField = runCatching { responseCls?.getField("data")?.apply { isAccessible = true } }.getOrNull()
        val kingKongField = runCatching { dataBeanCls?.getField("home_kingkong")?.apply { isAccessible = true } }.getOrNull()
        if (dataField == null || kingKongField == null) {
            ctx.hooks.reportLoss(hookId, "KingKongHomeCombineResponse.data.home_kingkong field missing")
            return
        }

        ctx.hooks.install(hookId, update, requireVoid = true) { chain ->
            val resp = chain.args.getOrNull(0)
            val data = resp?.let { runCatching { dataField.get(it) }.getOrNull() }
            if (data != null) {
                val hadAd = runCatching { kingKongField.get(data) != null }.getOrDefault(false)
                if (hadAd) {
                    runCatching { kingKongField.set(data, null) }
                    if (loggedKingKong.compareAndSet(false, true)) {
                        ctx.log.info("cleared home_kingkong ad data before render")
                    }
                }
            }
            chain.proceed()
        }
    }

    private fun installOpList(ctx: FeatureContext) {
        val hookId = "ad.home.opList"
        val outer = ctx.resolver.findClass(SPECIAL_REC_PROTOCOL)
        if (outer == null) {
            ctx.hooks.reportLoss(hookId, "$SPECIAL_REC_PROTOCOL not found")
            return
        }
        val inners = buildSet {
            addAll(outer.declaredClasses)
            for (ch in 'a'..'z') {
                runCatching { Class.forName("${outer.name}\$$ch", false, outer.classLoader) }
                    .getOrNull()
                    ?.let(::add)
            }
        }
        val parseOpList = inners.flatMap { inner ->
            inner.declaredMethods.filter { m ->
                Modifier.isStatic(m.modifiers) &&
                    m.returnType == java.util.List::class.java &&
                    m.parameterCount == 1 &&
                    m.parameterTypes[0].name == "org.json.JSONObject"
            }
        }.singleOrNull()?.apply { isAccessible = true }
        ctx.hooks.install(hookId, parseOpList) {
            if (loggedOpList.compareAndSet(false, true)) {
                ctx.log.info(
                    "blocked home_op_list (${parseOpList?.declaringClass?.simpleName}#${parseOpList?.name} -> empty)"
                )
            }
            Collections.emptyList<Any>()
        }
    }

    private fun installBottomTab(ctx: FeatureContext) {
        val cls = ctx.resolver.findClass(BOTTOM_TAB_CONFIG_MANAGER)
        if (cls == null) {
            ctx.hooks.reportLoss("ad.app.mobileBottomTab.canShow", "$BOTTOM_TAB_CONFIG_MANAGER not found")
            return
        }

        val canShow = cls.declaredMethods.firstOrNull { m ->
            !Modifier.isStatic(m.modifiers) &&
                m.name == "isCanShowTab" &&
                m.returnType == java.lang.Boolean.TYPE &&
                m.parameterCount == 1
        }?.apply { isAccessible = true }
        ctx.hooks.installBooleanFilter("ad.app.mobileBottomTab.canShow", canShow) {
            if (loggedBottomTab.compareAndSet(false, true)) {
                ctx.log.info("blocked mobile_bottom_tab config entry")
            }
            true
        }

        val makeMoney = ctx.resolver.findMethod(BOTTOM_TAB_CONFIG_MANAGER, "getMakeMoneyTab")
        ctx.hooks.install("ad.app.mobileBottomTab.makeMoney", makeMoney) { null }

        val vipTab = cls.declaredMethods.firstOrNull {
            it.name == "getVipTab" && it.parameterCount == 0
        }?.apply { isAccessible = true }
        if (vipTab != null) {
            ctx.hooks.install("ad.app.mobileBottomTab.vip", vipTab) { null }
        }
    }

    private companion object {
        const val HOME_COMBINE_RESPONSE = "com.kugou.android.app.newtingtab.helper.quickitem.KingKongHomeCombineResponse"
        const val HOME_COMBINE_DATA = "com.kugou.android.app.newtingtab.helper.quickitem.KingKongHomeCombineResponse\$DataBean"
        const val SPECIAL_REC_PROTOCOL = "com.kugou.android.recommend.SpecialRecProtocol"
        const val BOTTOM_TAB_CONFIG_MANAGER = "com.kugou.android.app.tabting.x.manager.BottomTabConfigManager"
    }
}
