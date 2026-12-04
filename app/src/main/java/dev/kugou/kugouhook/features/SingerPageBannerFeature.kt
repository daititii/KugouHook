package dev.kugou.kugouhook.features

import dev.kugou.kugouhook.runtime.Feature
import dev.kugou.kugouhook.runtime.FeatureContext
import dev.kugou.kugouhook.targets.KugouTargets
import java.lang.reflect.Field
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 歌手页顶部轮播里的 `singer_page_banner` 推广页。
 *
 * 那个「你已收听 TA 的歌曲 N%」区域是个自动左右轮播（`AutoHorizontalRecyclerView`）：
 * 第一页是听歌统计（`SingerMemoryResult`），后面几页是服务端下发的推广
 * （`SingerPageBannerResult#data.ads`，广告位名 `singer_page_banner`）。
 *
 * 绑定逻辑在 `...singer.detail.ui.view.c#S(gl2.b)`：先遍历 `p18.f.data.ads` 拼推广页，
 * 再依次拼听歌记录、直播、演唱会、回忆等，最后 `adapter.setData(...)`。
 *
 * **做法是把 `ads` 清空，而不是隐藏控件、也不是整块轮播置空。**
 * 清空后 `S` 里那段 `bf5.f.c(ads)` 判定为 false，宿主自己就不加推广页；
 * 听歌记录那一页、直播、演唱会等都与 `ads` 无关，照常显示。
 * 轮播只剩一页时宿主自己会停止自动切换（`C()` 里 `getItemCount() <= 1` → `f.p()`）。
 *
 * 字段都按**类型**查找（`gl2.b` 里类型为 `SingerPageBannerResult` 的那个、其 `data`、
 * `DataBean` 里的 `java.util.List`），不写死混淆名；三个类名本身在两版上都未混淆。
 */
class SingerPageBannerFeature : Feature {

    override val id = "singer-page-banner"

    private val logged = AtomicBoolean()

    override fun install(ctx: FeatureContext) {
        val hookId = "ad.singerPageBanner"
        val view = ctx.symbols.singerDetailViewClass?.let { ctx.resolver.findClass(it) }
        val banner = ctx.resolver.findClass(KugouTargets.SingerDetail.PAGE_BANNER)
        val bannerData = ctx.resolver.findClass(KugouTargets.SingerDetail.PAGE_BANNER_DATA)
        if (view == null || banner == null || bannerData == null) {
            ctx.hooks.reportLoss(hookId, "singer detail banner classes not resolved (${ctx.symbols.summary()})")
            return
        }

        // 绑定方法：只有一个参数，且该参数类型上有 SingerPageBannerResult 字段
        val bind = view.declaredMethods.firstOrNull { method ->
            !Modifier.isStatic(method.modifiers) &&
                method.returnType == java.lang.Void.TYPE &&
                method.parameterCount == 1 &&
                fieldOfType(method.parameterTypes[0], banner) != null
        }
        if (bind == null) {
            ctx.hooks.reportLoss(hookId, "singer banner bind method not found")
            return
        }
        bind.isAccessible = true

        val bannerField = fieldOfType(bind.parameterTypes[0], banner)
        val dataField = fieldOfType(banner, bannerData)
        val adsField = fieldOfType(bannerData, List::class.java)
        if (bannerField == null || dataField == null || adsField == null) {
            ctx.hooks.reportLoss(hookId, "singer banner field chain not found")
            return
        }

        ctx.hooks.install(hookId, bind, requireVoid = true) { chain ->
            val container = chain.args.getOrNull(0)
            if (container != null) {
                runCatching {
                    val bannerObj = bannerField.get(container) ?: return@runCatching
                    val dataObj = dataField.get(bannerObj) ?: return@runCatching
                    val ads = adsField.get(dataObj) as? MutableList<*> ?: return@runCatching
                    val removed = ads.size
                    if (removed > 0) {
                        ads.clear()
                        if (logged.compareAndSet(false, true)) {
                            ctx.log.info(
                                "cleared singer page banner ads " +
                                    "(${view.name}#${bind.name}, $removed ad page(s))"
                            )
                        }
                    }
                }
            }
            chain.proceed()
        }
    }

    /** 在 [type] 及其父类里找声明类型为 [target] 的字段，找到后置为可访问。 */
    private fun fieldOfType(type: Class<*>, target: Class<*>): Field? {
        var current: Class<*>? = type
        while (current != null && current != Any::class.java) {
            for (field in current.declaredFields) {
                if (field.type != target) continue
                field.isAccessible = true
                return field
            }
            current = current.superclass
        }
        return null
    }
}
