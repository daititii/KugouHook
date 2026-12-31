package dev.kugou.kugouhook.targets

import dev.kugou.kugouhook.runtime.ClassResolver
import org.json.JSONArray
import org.json.JSONObject
import java.lang.reflect.Field
import java.lang.reflect.Method

/**
 * 精确字段引用，按 `(className, fieldName)` 唯一标识并缓存。
 */
data class FieldRef(
    val className: String,
    val fieldName: String
) {
    fun resolve(resolver: ClassResolver): Field? =
        resolver.findClass(className)?.let { resolver.findDeclaredField(it, fieldName) }

    fun toJson(): JSONObject = JSONObject().apply {
        put("className", className)
        put("fieldName", fieldName)
    }

    override fun toString(): String = "$className.$fieldName"

    companion object {
        fun fromJson(obj: JSONObject?): FieldRef? {
            if (obj == null) return null
            val cls = obj.optString("className", "").trim()
            val name = obj.optString("fieldName", "").trim()
            if (cls.isEmpty() || name.isEmpty()) return null
            return FieldRef(cls, name)
        }
    }
}

/**
 * 精确方法引用，按 `(className, methodName, paramTypes)` 唯一标识并缓存，
 * 防止宿主升级后方法名撞到其他重载。
 */
data class MethodRef(
    val className: String,
    val methodName: String,
    val paramTypes: List<String> = emptyList()
) {
    fun resolve(resolver: ClassResolver): Method? =
        resolver.findMethodExactTypes(className, methodName, paramTypes)

    fun toJson(): JSONObject = JSONObject().apply {
        put("className", className)
        put("methodName", methodName)
        put("paramTypes", JSONArray(paramTypes))
    }

    override fun toString(): String = "$className#$methodName(${paramTypes.joinToString(",")})"

    companion object {
        fun fromJson(obj: JSONObject?): MethodRef? {
            if (obj == null) return null
            val cls = obj.optString("className", "").trim()
            val name = obj.optString("methodName", "").trim()
            if (cls.isEmpty() || name.isEmpty()) return null
            val paramsArr = obj.optJSONArray("paramTypes") ?: JSONArray()
            val params = ArrayList<String>(paramsArr.length())
            for (i in 0 until paramsArr.length()) {
                paramsArr.optString(i, "").takeIf { it.isNotEmpty() }?.let { params += it }
            }
            return MethodRef(cls, name, params)
        }
    }
}

/**
 * Tier 3 跨版本语义发现结果及版本指纹缓存载体。
 */
data class ResolvedSymbols(
    val schemaVersion: Int = SCHEMA_VERSION,
    val fingerprint: String = "",
    val source: String = SOURCE_NONE,
    val scanMs: Long = 0L,
    val scanError: String? = null,
    val splashDispatcherClass: String? = null,
    val splashGateMethod: MethodRef? = null,
    val innerAdBinderClasses: List<String> = emptyList(),
    val commentAdEntryMethod: MethodRef? = null,
    val homeMstcRequestMethod: MethodRef? = null,
    val specialHeaderCloseMethod: MethodRef? = null,
    val bluetoothPromoMethod: MethodRef? = null,
    val dressOpImageGetter: MethodRef? = null,
    val feeFrontRunnerClass: String? = null,
    val pendantTouchMethod: MethodRef? = null,
    /** 迷你条上方提示条的显示入口（20.6.4 `ListenPromptBarDelegate#w1()`，20.8.8 `#Q1()`）。 */
    val listenPromptShowMethod: MethodRef? = null,
    /** 推荐页快捷入口 VIP 角标绑定（20.6.4 `QuickItemViewHolder#S6`，20.8.8 `#B8`）。 */
    val homeBadgeBindMethod: MethodRef? = null,
    /** 推荐页「广告 VIP 自动起播卡」预备（20.6.4 `pc5.j#J`，20.8.8 `ei5.j#J`）。 */
    val homePromoCardPrepareMethod: MethodRef? = null,
    /** 推荐页快捷入口下方运营推广条渲染（20.6.4 `#y7`，20.8.8 `#b9`）。 */
    val homeOperationRenderMethod: MethodRef? = null,
    /** 免费听资格查询（20.6.4 `we5.i#n`，20.8.8 `pk5.i#l`），按 `task_video/qualification` URL 定位。 */
    val rewardQualificationMethod: MethodRef? = null,
    /** 免费听发奖提交（20.6.4 `we5.i#k`，20.8.8 `pk5.i#m`），按 `task_video/reward` URL 定位。 */
    val rewardSubmitMethod: MethodRef? = null,
    /** 推荐页卡片头部添加「▶ 免费听」文案视图方法（`TingRecCardHeaderLayout#F()`）。 */
    val homeFreeListenAddMethod: MethodRef? = null,
    /** VIP 触达框架展示入口（20.6.4 `vip.contact.a#K`，20.8.8 `#O`），按 `"showContact must in main thread!"` 定位。 */
    val vipContactShowMethod: MethodRef? = null,
    /** 推荐页金刚位「猜你喜欢」广告更新入口（20.8.8 `i0#m0`，按 `"updateHomeKingKongGuessYouLikeAd step2"` 定位）。 */
    val homeKingKongUpdateMethod: MethodRef? = null,
    /** 「我的」页 `mine_link` 广告加载入口（20.6.4 `d8.a#g`，20.8.8 `n9.a#g`，按 `"load start force:"` 定位）。 */
    val mineLinkLoadMethod: MethodRef? = null,
    /** 播放页歌曲/歌手勋章弹窗判定（20.6.4 `ib0.a#K`，20.8.8 `he0.a#K`，按 `"isShow 未打开播放页，不显示"` 定位）。 */
    val playerMedalShowMethod: MethodRef? = null,
    /** 首页推荐流间距装饰（20.6.4 `k4#getItemOffsets`，20.8.8 `t4#getItemOffsets`，按 `"TingRecMainMultiAdapter"` 定位）。 */
    val homeFeedItemDecorMethod: MethodRef? = null,
    /** 我喜欢 / 最近播放顶部轮播广告条渲染入口（20.8.8 `pe2.d1#t(List)`，按 `"desiredEntries"` 定位）。 */
    val favBannerCarouselMethod: MethodRef? = null,
    /** 我喜欢 / 最近播放顶部 PuppyPet/Agent 广告条 AB 开关（20.8.8 `pe2.i2#a()`，按 `"TMEAB0Myfavorite0agentban"` 定位）。 */
    val favAgentAbMethod: MethodRef? = null,
    /** 我喜欢顶部推广条回调兜底（20.6.4 `w92.f#a(FeeStrengthenBarView, boolean)` / 20.8.8 `pe2.j#a`，按红心雷达提示定位宿主类）。 */
    val favBannerSetupMethod: MethodRef? = null,
    /** 推荐页快捷入口 VIP 角标 getter（`QuickItemViewHolder#f7()` / `#L5()`）。 */
    val homeBadgeGetterMethod: MethodRef? = null,
    /** 推荐页快捷入口下方运营推广槽位字段（`QuickItemViewHolder.h1` / `N0`）。 */
    val homeOperationSlotField: FieldRef? = null,
    /** 「我的」页头部徽章绑定入口（`lv.eg#z` / `us.td#l`）。 */
    val mineHeaderBindMethod: MethodRef? = null,
    /** 「我的」页头部 VIP 角标字段（`lv.eg.g` / `us.td.g`）。 */
    val mineBadgeField: FieldRef? = null,
    /** 听书页角标绑定入口（`yu.d#C` / `hs.d#n`）。 */
    val audiobookBindMethod: MethodRef? = null,
    /** 「我的」页全天免费听卡片绑定入口（`mine.tile.h#Sa`）。 */
    val mineFreeListenBindMethod: MethodRef? = null,
    /** 「我的」页全天免费听卡片初始化入口（`mine.tile.h#I7(View)`）。 */
    val mineFreeListenInitMethod: MethodRef? = null,
    /** 播放队列会员推广横幅更新入口（`QueueListSlidingLayout#K0` / `#I0`）。 */
    val queueBannerUpdateMethod: MethodRef? = null,
    /** 播放队列会员推广横幅字段（`QueueListSlidingLayout.e0`）。 */
    val queueBannerField: FieldRef? = null,
    /** 播放条免费听试听标签更新入口（`playbar.f1#y` / `e1#v`）。 */
    val playbarTrialMethod: MethodRef? = null,
    /** 播放条免费听试听标签字段（`playbar.f1.j` / `e1.j`）。 */
    val playbarTrialField: FieldRef? = null,
    /** 迷你条上方引导条根容器字段（`ListenPromptBarDelegate.c`）。 */
    val listenPromptRootField: FieldRef? = null,
    /** 迷你条上方引导条绑定入口（`ListenPromptBarDelegate#w0` / `#m0`）。 */
    val listenPromptBindMethod: MethodRef? = null,
    /** 版本升级弹窗管理器类名（`com.kugou.version.upgrade.b`）。 */
    val updateManagerClass: String? = null,
    /** 歌手页轮播详情视图类名（`...singer.detail.ui.view.c`）。 */
    val singerDetailViewClass: String? = null,
    /** 全局顶部浮层通知入口（`FxNotificationMsgPresenter#u(FxShowBean, RequestManager, long)`）。 */
    val fxNotificationShowMethod: MethodRef? = null,
    /** 首页「听歌性能模式」引导条渲染入口（`PerformanceModeHomeController#y(d0$b, boolean)`，按 `"关闭提示"` 定位）。 */
    val perfModeGuideRenderMethod: MethodRef? = null,
    /** 首页顶部栏目响应筛选函数（`...tabting.x.manager.s0#b(List, boolean)`，`TingTabManager.R1` 据此决定是否采用服务端 is_custom 列表）。 */
    val tabCustomTabsFilterMethod: MethodRef? = null,
    /** 首页顶部栏目「用户是否已自定义」判定方法（`TingTabManager#p2()` / `#w2()`，按 `KEY_IS_CUSTOMER` 调用关系定位）。 */
    val tabCustomizedQueryMethod: MethodRef? = null,
    /** VIP 到期/续费全量弹窗总分发入口（`com.kugou.android.useraccount.g0#T(Context, q0)` / `h0#Q`）。 */
    val vipOverdueDialogShowMethod: MethodRef? = null,
    /**
     * 福利页「看视频必领1天会员」(taskid=2238) 的发奖提交方法。
     * 22009 为 `v72.a#g(long, JSONObject)`，22029 为 `l32.a#g(long, JSONObject)`，
     * 按方法体内 `support_more_count` 字符串锚点定位。
     */
    val videoVipSubmitMethod: MethodRef? = null,
    /**
     * 同上的兑换协议类（22009 `x20.a` / 22029 `z00.a`）。
     * 按兑换 URL 字面量定位；内部反射构造请求、
     * 取 uid 并订阅 rx 回调，不直接发起任意外部 HTTP 请求。
     */
    val videoVipExchangeClass: String? = null,
    /** 播放页自动音质 VIP 推广弹层总入口（`je5.h0#e0` / `dm5.h0#e0`，如「当前歌曲支持蝰蛇超清音质」）。 */
    val vipQualityGuideShowMethod: MethodRef? = null
) {
    /** 单一符号清单：汇总与完整度统计均由这份清单派生。 */
    private fun catalogValues(): List<Any?> = listOf(
        splashDispatcherClass?.takeIf { it.isNotEmpty() },
        splashGateMethod,
        innerAdBinderClasses.takeIf { it.isNotEmpty() },
        commentAdEntryMethod,
        homeMstcRequestMethod,
        specialHeaderCloseMethod,
        bluetoothPromoMethod,
        dressOpImageGetter,
        feeFrontRunnerClass?.takeIf { it.isNotEmpty() },
        pendantTouchMethod,
        listenPromptShowMethod,
        homeBadgeBindMethod,
        homePromoCardPrepareMethod,
        homeOperationRenderMethod,
        rewardQualificationMethod,
        rewardSubmitMethod,
        homeFreeListenAddMethod,
        vipContactShowMethod,
        homeKingKongUpdateMethod,
        mineLinkLoadMethod,
        playerMedalShowMethod,
        homeFeedItemDecorMethod,
        favBannerCarouselMethod,
        favAgentAbMethod,
        favBannerSetupMethod,
        homeBadgeGetterMethod,
        homeOperationSlotField,
        mineHeaderBindMethod,
        mineBadgeField,
        audiobookBindMethod,
        mineFreeListenBindMethod,
        mineFreeListenInitMethod,
        queueBannerUpdateMethod,
        queueBannerField,
        playbarTrialMethod,
        playbarTrialField,
        listenPromptRootField,
        listenPromptBindMethod,
        updateManagerClass?.takeIf { it.isNotEmpty() },
        singerDetailViewClass?.takeIf { it.isNotEmpty() },
        fxNotificationShowMethod,
        perfModeGuideRenderMethod,
        tabCustomTabsFilterMethod,
        tabCustomizedQueryMethod,
        vipOverdueDialogShowMethod,
        videoVipSubmitMethod,
        videoVipExchangeClass?.takeIf { it.isNotEmpty() },
        vipQualityGuideShowMethod
    )

    fun resolvedCount(): Int = catalogValues().count { it != null }

    fun totalCount(): Int = catalogValues().size

    fun validateCache(resolver: ClassResolver): Boolean {
        val classesOk = listOfNotNull(
            splashDispatcherClass,
            feeFrontRunnerClass,
            updateManagerClass,
            singerDetailViewClass
        ).all { resolver.findClass(it) != null }
        if (!classesOk || !innerAdBinderClasses.all { resolver.findClass(it) != null }) {
            return false
        }

        val methodsOk = listOfNotNull(
            splashGateMethod,
            commentAdEntryMethod,
            homeMstcRequestMethod,
            specialHeaderCloseMethod,
            bluetoothPromoMethod,
            dressOpImageGetter,
            pendantTouchMethod,
            listenPromptShowMethod,
            homeBadgeBindMethod,
            homePromoCardPrepareMethod,
            homeOperationRenderMethod,
            rewardQualificationMethod,
            rewardSubmitMethod,
            homeFreeListenAddMethod,
            vipContactShowMethod,
            homeKingKongUpdateMethod,
            mineLinkLoadMethod,
            playerMedalShowMethod,
            homeFeedItemDecorMethod,
            favBannerCarouselMethod,
            favAgentAbMethod,
            favBannerSetupMethod,
            homeBadgeGetterMethod,
            mineHeaderBindMethod,
            audiobookBindMethod,
            mineFreeListenBindMethod,
            mineFreeListenInitMethod,
            queueBannerUpdateMethod,
            playbarTrialMethod,
            listenPromptBindMethod,
            fxNotificationShowMethod,
            perfModeGuideRenderMethod,
            tabCustomTabsFilterMethod,
            tabCustomizedQueryMethod,
            vipOverdueDialogShowMethod,
            videoVipSubmitMethod,
            vipQualityGuideShowMethod
        ).all { it.resolve(resolver) != null }
        if (!methodsOk) return false

        val fieldsOk = listOfNotNull(
            homeOperationSlotField,
            mineBadgeField,
            queueBannerField,
            playbarTrialField,
            listenPromptRootField
        ).all { it.resolve(resolver) != null }
        if (!fieldsOk) return false
        return listOfNotNull(videoVipExchangeClass).all { resolver.findClass(it) != null }
    }

    fun summary(): String = buildString {
        append("source=$source resolved=${resolvedCount()}/${totalCount()}")
        if (scanMs > 0L) append(" scanMs=$scanMs")
        if (!scanError.isNullOrEmpty()) append(" error=$scanError")
    }

    fun toJson(): String = JSONObject().apply {
        put("schemaVersion", schemaVersion)
        put("fingerprint", fingerprint)
        put("source", source)
        put("scanMs", scanMs)
        if (scanError != null) put("scanError", scanError)
        if (splashDispatcherClass != null) put("splashDispatcherClass", splashDispatcherClass)
        if (splashGateMethod != null) put("splashGateMethod", splashGateMethod.toJson())
        if (innerAdBinderClasses.isNotEmpty()) put("innerAdBinderClasses", JSONArray(innerAdBinderClasses))
        if (commentAdEntryMethod != null) put("commentAdEntryMethod", commentAdEntryMethod.toJson())
        if (homeMstcRequestMethod != null) put("homeMstcRequestMethod", homeMstcRequestMethod.toJson())
        if (specialHeaderCloseMethod != null) put("specialHeaderCloseMethod", specialHeaderCloseMethod.toJson())
        if (bluetoothPromoMethod != null) put("bluetoothPromoMethod", bluetoothPromoMethod.toJson())
        if (dressOpImageGetter != null) put("dressOpImageGetter", dressOpImageGetter.toJson())
        if (feeFrontRunnerClass != null) put("feeFrontRunnerClass", feeFrontRunnerClass)
        if (pendantTouchMethod != null) put("pendantTouchMethod", pendantTouchMethod.toJson())
        if (listenPromptShowMethod != null) put("listenPromptShowMethod", listenPromptShowMethod.toJson())
        if (homeBadgeBindMethod != null) put("homeBadgeBindMethod", homeBadgeBindMethod.toJson())
        if (homePromoCardPrepareMethod != null) put("homePromoCardPrepareMethod", homePromoCardPrepareMethod.toJson())
        if (homeOperationRenderMethod != null) put("homeOperationRenderMethod", homeOperationRenderMethod.toJson())
        if (rewardQualificationMethod != null) put("rewardQualificationMethod", rewardQualificationMethod.toJson())
        if (rewardSubmitMethod != null) put("rewardSubmitMethod", rewardSubmitMethod.toJson())
        if (homeFreeListenAddMethod != null) put("homeFreeListenAddMethod", homeFreeListenAddMethod.toJson())
        if (vipContactShowMethod != null) put("vipContactShowMethod", vipContactShowMethod.toJson())
        if (homeKingKongUpdateMethod != null) put("homeKingKongUpdateMethod", homeKingKongUpdateMethod.toJson())
        if (mineLinkLoadMethod != null) put("mineLinkLoadMethod", mineLinkLoadMethod.toJson())
        if (playerMedalShowMethod != null) put("playerMedalShowMethod", playerMedalShowMethod.toJson())
        if (homeFeedItemDecorMethod != null) put("homeFeedItemDecorMethod", homeFeedItemDecorMethod.toJson())
        if (favBannerCarouselMethod != null) put("favBannerCarouselMethod", favBannerCarouselMethod.toJson())
        if (favAgentAbMethod != null) put("favAgentAbMethod", favAgentAbMethod.toJson())
        if (favBannerSetupMethod != null) put("favBannerSetupMethod", favBannerSetupMethod.toJson())
        if (homeBadgeGetterMethod != null) put("homeBadgeGetterMethod", homeBadgeGetterMethod.toJson())
        if (homeOperationSlotField != null) put("homeOperationSlotField", homeOperationSlotField.toJson())
        if (mineHeaderBindMethod != null) put("mineHeaderBindMethod", mineHeaderBindMethod.toJson())
        if (mineBadgeField != null) put("mineBadgeField", mineBadgeField.toJson())
        if (audiobookBindMethod != null) put("audiobookBindMethod", audiobookBindMethod.toJson())
        if (mineFreeListenBindMethod != null) put("mineFreeListenBindMethod", mineFreeListenBindMethod.toJson())
        if (mineFreeListenInitMethod != null) put("mineFreeListenInitMethod", mineFreeListenInitMethod.toJson())
        if (queueBannerUpdateMethod != null) put("queueBannerUpdateMethod", queueBannerUpdateMethod.toJson())
        if (queueBannerField != null) put("queueBannerField", queueBannerField.toJson())
        if (playbarTrialMethod != null) put("playbarTrialMethod", playbarTrialMethod.toJson())
        if (playbarTrialField != null) put("playbarTrialField", playbarTrialField.toJson())
        if (listenPromptRootField != null) put("listenPromptRootField", listenPromptRootField.toJson())
        if (listenPromptBindMethod != null) put("listenPromptBindMethod", listenPromptBindMethod.toJson())
        if (updateManagerClass != null) put("updateManagerClass", updateManagerClass)
        if (singerDetailViewClass != null) put("singerDetailViewClass", singerDetailViewClass)
        if (fxNotificationShowMethod != null) put("fxNotificationShowMethod", fxNotificationShowMethod.toJson())
        if (perfModeGuideRenderMethod != null) put("perfModeGuideRenderMethod", perfModeGuideRenderMethod.toJson())
        if (tabCustomTabsFilterMethod != null) put("tabCustomTabsFilterMethod", tabCustomTabsFilterMethod.toJson())
        if (tabCustomizedQueryMethod != null) put("tabCustomizedQueryMethod", tabCustomizedQueryMethod.toJson())
        if (vipOverdueDialogShowMethod != null) put("vipOverdueDialogShowMethod", vipOverdueDialogShowMethod.toJson())
        if (videoVipSubmitMethod != null) put("videoVipSubmitMethod", videoVipSubmitMethod.toJson())
        if (videoVipExchangeClass != null) put("videoVipExchangeClass", videoVipExchangeClass)
        if (vipQualityGuideShowMethod != null) put("vipQualityGuideShowMethod", vipQualityGuideShowMethod.toJson())
    }.toString(2)

    companion object {
        const val SCHEMA_VERSION = 17
        const val SOURCE_NONE = "none"
        const val SOURCE_CACHE = "cache"
        const val SOURCE_DEXKIT = "dexkit"
        const val SOURCE_DISABLED = "disabled"
        const val SOURCE_ERROR = "error"

        /** 缓存未命中：本轮不装依赖符号的规则，扫描已排进后台线程，扫完重启后生效。 */
        const val SOURCE_PENDING = "pending"

        fun empty(fingerprint: String = "", source: String = SOURCE_NONE, error: String? = null) =
            ResolvedSymbols(fingerprint = fingerprint, source = source, scanError = error)

        fun fromJson(raw: String?): ResolvedSymbols? {
            if (raw.isNullOrBlank()) return null
            return runCatching {
                val obj = JSONObject(raw)
                val schema = obj.optInt("schemaVersion", -1)
                if (schema != SCHEMA_VERSION) return@runCatching null
                val bindersArr = obj.optJSONArray("innerAdBinderClasses")
                val binders = if (bindersArr != null) {
                    (0 until bindersArr.length())
                        .mapNotNull { bindersArr.optString(it, "").takeIf { s -> s.isNotEmpty() } }
                } else {
                    emptyList()
                }
                ResolvedSymbols(
                    schemaVersion = schema,
                    fingerprint = obj.optString("fingerprint", ""),
                    source = obj.optString("source", SOURCE_CACHE),
                    scanMs = obj.optLong("scanMs", 0L),
                    scanError = obj.optString("scanError", "").takeIf { it.isNotEmpty() },
                    splashDispatcherClass = obj.optString("splashDispatcherClass", "").takeIf { it.isNotEmpty() },
                    splashGateMethod = MethodRef.fromJson(obj.optJSONObject("splashGateMethod")),
                    innerAdBinderClasses = binders,
                    commentAdEntryMethod = MethodRef.fromJson(obj.optJSONObject("commentAdEntryMethod")),
                    homeMstcRequestMethod = MethodRef.fromJson(obj.optJSONObject("homeMstcRequestMethod")),
                    specialHeaderCloseMethod = MethodRef.fromJson(obj.optJSONObject("specialHeaderCloseMethod")),
                    bluetoothPromoMethod = MethodRef.fromJson(obj.optJSONObject("bluetoothPromoMethod")),
                    dressOpImageGetter = MethodRef.fromJson(obj.optJSONObject("dressOpImageGetter")),
                    feeFrontRunnerClass = obj.optString("feeFrontRunnerClass", "").takeIf { it.isNotEmpty() },
                    pendantTouchMethod = MethodRef.fromJson(obj.optJSONObject("pendantTouchMethod")),
                    listenPromptShowMethod = MethodRef.fromJson(obj.optJSONObject("listenPromptShowMethod")),
                    homeBadgeBindMethod = MethodRef.fromJson(obj.optJSONObject("homeBadgeBindMethod")),
                    homePromoCardPrepareMethod = MethodRef.fromJson(obj.optJSONObject("homePromoCardPrepareMethod")),
                    homeOperationRenderMethod = MethodRef.fromJson(obj.optJSONObject("homeOperationRenderMethod")),
                    rewardQualificationMethod = MethodRef.fromJson(obj.optJSONObject("rewardQualificationMethod")),
                    rewardSubmitMethod = MethodRef.fromJson(obj.optJSONObject("rewardSubmitMethod")),
                    homeFreeListenAddMethod = MethodRef.fromJson(obj.optJSONObject("homeFreeListenAddMethod")),
                    vipContactShowMethod = MethodRef.fromJson(obj.optJSONObject("vipContactShowMethod")),
                    homeKingKongUpdateMethod = MethodRef.fromJson(obj.optJSONObject("homeKingKongUpdateMethod")),
                    mineLinkLoadMethod = MethodRef.fromJson(obj.optJSONObject("mineLinkLoadMethod")),
                    playerMedalShowMethod = MethodRef.fromJson(obj.optJSONObject("playerMedalShowMethod")),
                    homeFeedItemDecorMethod = MethodRef.fromJson(obj.optJSONObject("homeFeedItemDecorMethod")),
                    favBannerCarouselMethod = MethodRef.fromJson(obj.optJSONObject("favBannerCarouselMethod")),
                    favAgentAbMethod = MethodRef.fromJson(obj.optJSONObject("favAgentAbMethod")),
                    favBannerSetupMethod = MethodRef.fromJson(obj.optJSONObject("favBannerSetupMethod")),
                    homeBadgeGetterMethod = MethodRef.fromJson(obj.optJSONObject("homeBadgeGetterMethod")),
                    homeOperationSlotField = FieldRef.fromJson(obj.optJSONObject("homeOperationSlotField")),
                    mineHeaderBindMethod = MethodRef.fromJson(obj.optJSONObject("mineHeaderBindMethod")),
                    mineBadgeField = FieldRef.fromJson(obj.optJSONObject("mineBadgeField")),
                    audiobookBindMethod = MethodRef.fromJson(obj.optJSONObject("audiobookBindMethod")),
                    mineFreeListenBindMethod = MethodRef.fromJson(obj.optJSONObject("mineFreeListenBindMethod")),
                    mineFreeListenInitMethod = MethodRef.fromJson(obj.optJSONObject("mineFreeListenInitMethod")),
                    queueBannerUpdateMethod = MethodRef.fromJson(obj.optJSONObject("queueBannerUpdateMethod")),
                    queueBannerField = FieldRef.fromJson(obj.optJSONObject("queueBannerField")),
                    playbarTrialMethod = MethodRef.fromJson(obj.optJSONObject("playbarTrialMethod")),
                    playbarTrialField = FieldRef.fromJson(obj.optJSONObject("playbarTrialField")),
                    listenPromptRootField = FieldRef.fromJson(obj.optJSONObject("listenPromptRootField")),
                    listenPromptBindMethod = MethodRef.fromJson(obj.optJSONObject("listenPromptBindMethod")),
                    updateManagerClass = obj.optString("updateManagerClass", "").takeIf { it.isNotEmpty() },
                    singerDetailViewClass = obj.optString("singerDetailViewClass", "").takeIf { it.isNotEmpty() },
                    fxNotificationShowMethod = MethodRef.fromJson(obj.optJSONObject("fxNotificationShowMethod")),
                    perfModeGuideRenderMethod = MethodRef.fromJson(obj.optJSONObject("perfModeGuideRenderMethod")),
                    tabCustomTabsFilterMethod = MethodRef.fromJson(obj.optJSONObject("tabCustomTabsFilterMethod")),
                    tabCustomizedQueryMethod = MethodRef.fromJson(obj.optJSONObject("tabCustomizedQueryMethod")),
                    vipOverdueDialogShowMethod = MethodRef.fromJson(obj.optJSONObject("vipOverdueDialogShowMethod")),
                    videoVipSubmitMethod = MethodRef.fromJson(obj.optJSONObject("videoVipSubmitMethod")),
                    videoVipExchangeClass = obj.optString("videoVipExchangeClass", "").takeIf { it.isNotEmpty() },
                    vipQualityGuideShowMethod = MethodRef.fromJson(obj.optJSONObject("vipQualityGuideShowMethod")),
                )
            }.getOrNull()
        }
    }
}
