package dev.kugou.kugouhook.features

import dev.kugou.kugouhook.runtime.Feature
import dev.kugou.kugouhook.runtime.FeatureContext
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/**
 * 首页顶部栏目「用户删过的栏目又被服务端加回来」的防回写。
 *
 * 两条链路配合：
 *
 * 1. `s0.b(List, boolean)`（DexKit 符号，见 [installResponseFilter]）
 *    实测链路（20.9.4 / 20949）：下拉刷新时首页 KingKong 聚合响应里的 `tingTabResponse` 带
 *    `is_custom=1` 的栏目列表，`TingTabManager.R1` 把响应栏目和 `p2()`（用户是否自定义过）
 *    交给 `s0.b(tabList, customized)`。宿主自己的语义是「已自定义且响应没有 custom 栏目 →
 *    返回空 → defer_to_full_config 不落盘」，但只要响应带了 custom 栏目，`s0.b` 就无视
 *    customized 直接把它返回，走 `response_custom` → `c2` → `S1` → `Z1("full_config_save")`
 *    覆盖本地 `user_ting_tag` 并写回 g/i，用户之前去掉的「短剧」就又被加回顶部。
 *    这里在「用户自定义过」且筛选结果非空时把结果换成空列表，让 R1 先走它自己的 defer 分支。
 *
 * 2. `c2(List, boolean, List, boolean)`（纯反射结构化签名，不依赖 DexKit 符号，见
 *    [installApplyGuard]）
 *    22.0.0 / 22009 实测：defer_to_full_config 并不等于「不落盘」——R1 随后仍会调用
 *    `d2(默认参数) → c2(full, true, null, false) → S1 → w1(full, Q(), n0(), p2()) →
 *    Z1("full_config_save")`。`w1` 的「已自定义」分支虽然以本地列表为底，但还会把响应里
 *    每个 `status==1`、又不在本地全量缓存 `Q()` 里的栏目按 sort 插回去。服务端在启动阶段
 *    推送（时机不固定）带进来的新栏目（年报 / 福利）正是这样在旧缓存上被重新加进 i/g，
 *    只有等下一轮 `Q()` 里也有了它才「看起来稳定」。
 *
 *    因此最终闸门落在 `c2` 上：它是 R1 把响应应用到本地的唯一入口（第一参是响应栏目，
 *    第二参为 true 表示来自 R1 的默认参数路径），另一个调用方「恢复默认」走的是
 *    第二参 false，不受影响。仅当「来自响应」且宿主的 `p2()` 明确说用户已自定义过时，
 *    不调用原方法、直接返回（void），本轮不写 `f` / `g` / `i` / `user_ting_tag`。
 *    - 没自定义过的用户（p2() false）：原样 proceed，服务端默认栏目照旧下发；
 *    - 用户自己在设置页的增删（f2/g2 → e2 → Z1）、栏目点击、播放、恢复默认都不经过这里；
 *    - 这条路径是纯反射（类名 + 参数类型签名），首启符号缓存未就绪时也能立即安装，
 *      不受「启动时服务器推送时间不确定」影响。
 *
 * 已知代价：自定义用户的这条响应不再刷新本地「全量栏目列表」`f`（宿主对已自定义用户走
 * defer 时本来也不保证刷新），下次能落盘的时机再更新。
 */
class HomeTabCustomGuardFeature : Feature {

    override val id = "home-tab-custom-guard"

    override fun install(ctx: FeatureContext) {
        // 先装不依赖 DexKit 的纯反射闸门：宿主升级后首启符号扫描期间它也能生效。
        installApplyGuard(ctx)
        installResponseFilter(ctx)
    }

    /**
     * 把服务端响应合并保存到本地栏目的入口（22.0.0 的 `TingTabManager#c2`）。
     *
     * 通过「类名 + 实例方法 + void + (List, boolean, List, boolean)」这一结构化签名唯一定位，
     * 不写混淆方法名，也不看宿主版本号；找不到时按普通丢失记账，fail-open。
     */
    private fun installApplyGuard(ctx: FeatureContext) {
        val hookId = HOOK_ID_APPLY
        val manager = ctx.resolver.findClass(TAB_MANAGER_CLASS)
        if (manager == null) {
            ctx.hooks.reportLoss(hookId, "$TAB_MANAGER_CLASS not found")
            return
        }
        val apply = ctx.resolver.findUniqueMethod(manager) { m ->
            !Modifier.isStatic(m.modifiers) &&
                m.returnType == Void.TYPE &&
                m.parameterCount == 4 &&
                m.parameterTypes[0] == List::class.java &&
                m.parameterTypes[1] == Boolean::class.javaPrimitiveType &&
                m.parameterTypes[2] == List::class.java &&
                m.parameterTypes[3] == Boolean::class.javaPrimitiveType
        }
        if (apply == null) {
            ctx.hooks.reportLoss(hookId, "$TAB_MANAGER_CLASS#applyTabs(List,boolean,List,boolean) not matched")
            return
        }
        val customizedQuery = ctx.symbols.tabCustomizedQueryMethod?.resolve(ctx.resolver)
            ?.takeIf { it.returnType == Boolean::class.javaPrimitiveType && it.parameterCount == 0 }
        if (customizedQuery == null) {
            ctx.hooks.reportLoss(hookId, "tab customized query not resolved (${ctx.symbols.summary()})")
            return
        }
        ctx.hooks.install(hookId, apply, requireVoid = true) { chain ->
            val fromResponse = chain.args.getOrNull(1) as? Boolean ?: false
            if (fromResponse && isCustomized(customizedQuery, chain.thisObject)) {
                ctx.log.info("kept edited home tabs: ignored server tab update")
                return@install null
            }
            chain.proceed()
        }
    }

    /** 宿主自己的「用户是否自定义过顶部栏目」判断（`c1() || F0()`）；异常时 fail-open。 */
    private fun isCustomized(query: Method, target: Any?): Boolean {
        if (target == null) return false
        return try {
            query.invoke(target) == true
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * `s0.b(List, boolean)`：自定义过且筛出了 custom 栏目 → 返回空列表，交给宿主自己的
     * defer_to_full_config 分支（后续落盘由 [installApplyGuard] 拦住）。
     */
    private fun installResponseFilter(ctx: FeatureContext) {
        val hookId = HOOK_ID_FILTER
        val filter = ctx.symbols.tabCustomTabsFilterMethod?.resolve(ctx.resolver)
        if (filter == null) {
            ctx.hooks.reportLoss(
                hookId,
                "tab custom-tabs filter not resolved (${ctx.symbols.summary()})"
            )
            return
        }
        ctx.hooks.install(hookId, filter) { chain ->
            val customized = chain.args.getOrNull(1) as? Boolean ?: false
            if (!customized) return@install chain.proceed()
            val result = chain.proceed()
            val picked = (result as? Collection<*>)?.size ?: 0
            if (picked == 0) return@install result
            ctx.log.info("kept edited home tabs: skipped $picked server custom tab(s)")
            // 与宿主"响应没有 custom 栏目"时返回的 ArrayList 等价：空、可变、无副作用。
            ArrayList<Any?>()
        }
    }

    private companion object {
        const val HOOK_ID_FILTER = "home.tabCustomGuard"
        const val HOOK_ID_APPLY = "home.tabCustomGuard.apply"
        const val TAB_MANAGER_CLASS = "com.kugou.android.app.tabting.x.manager.TingTabManager"
    }
}
