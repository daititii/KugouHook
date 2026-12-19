package dev.kugou.kugouhook.features

import dev.kugou.kugouhook.runtime.Feature
import dev.kugou.kugouhook.runtime.FeatureContext

/**
 * 首页顶部栏目「用户删过的栏目又被服务端加回来」的防回写（`s0.b(List, boolean)`）。
 *
 * 实测链路（20.9.4 / 20949）：下拉刷新时首页 KingKong 聚合响应里的 `tingTabResponse` 带
 * `is_custom=1` 的栏目列表（推荐 / K歌 / 短剧），`TingTabManager.R1` 的 v20 分支把响应栏目
 * 和 `p2()`（用户是否自定义过栏目）交给 `s0.b(tabList, customized)`。宿主自己的语义是
 * 「已自定义且响应没有 custom 栏目 → 返回空 → defer_to_full_config 不落盘」，但只要响应
 * 带了 custom 栏目，`s0.b` 就无视 customized 直接把它返回，走 `response_custom` →
 * `c2` → `S1` → `Z1("full_config_save")` 覆盖本地 `user_ting_tag` 并写回 g/i，
 * 用户之前去掉的「短剧」就又被加回顶部。
 *
 * 只在宿主已判定「用户自定义过」（第二参为 true）且筛选结果非空时，把结果换成空列表：
 * 调用方随即落到它自己已有的 `defer_to_full_config` 分支，不写缓存、不改 g/i，本地选择保留。
 * - 没自定义过的用户（第二参 false）：原样 proceed，服务端默认栏目照旧下发；
 * - 响应本身没有 custom 栏目：结果本来就是空，原样返回；
 * - 用户自己在设置页的增删（f2/g2 → e2 → Z1）、栏目点击、播放等功能都不经过这里。
 *
 * 已知代价：这条响应分支提前 return 后，本轮的「全量栏目列表」`f` 不会随响应刷新
 * （宿主对已自定义用户走 defer 时也是这样），下次能落盘的时机再更新。
 */
class HomeTabCustomGuardFeature : Feature {

    override val id = "home-tab-custom-guard"

    override fun install(ctx: FeatureContext) {
        val hookId = HOOK_ID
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
        const val HOOK_ID = "home.tabCustomGuard"
    }
}
