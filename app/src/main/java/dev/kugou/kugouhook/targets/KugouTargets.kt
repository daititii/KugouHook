package dev.kugou.kugouhook.targets

/**
 * 酷狗宿主稳定符号锚点契约。
 *
 * 核心 Feature 仅持有跨版本不混淆的稳定类名/包名/协议常量，所有随宿主版本漂移的
 * 混淆类、方法、字段及 `0x7f0a...` 资源 ID 均已迁入 [DexKitScanner] 语义发现或
 * 运行期动态判定（探针专用的历史参考位保留在 [Probes] 与 [AdSlots]）。
 */
object KugouTargets {
    const val TARGET_PACKAGE = "com.kugou.android"

    /*
     * 这里**没有**版本号表，以前有过 —— 每次宿主升级都要回来加一行，加了也不改变任何行为，
     * 只是让日志里多打一个版本名。删掉之后新版本直接跑：符号一律由 DexKit 按语义锚点定位，
     * 「某个 hook 点是不是这个版本才有」由运行期基线（HostBaseline）自学习，不需要人预先知道。
     */

    object FeedAd {
        const val COW_LIST = "java.util.concurrent.CopyOnWriteArrayList"
        const val FEED_BEAN_PACKAGE = "com.kugou.android.app.newtingtab.bean."
        const val TING_REC_AD_BEAN = "com.kugou.android.app.newtingtab.bean.TingRecAdBean"
        const val AD_MODULE_MARK = "_ad"
        const val AD_CLASS_MARK = "AdBean"
        const val MODULE_FIELD = "module"

        const val BINDER_PACKAGE = "com.kugou.android.app.newtingtab.binder"
        const val LOAD_GDT_AD_CALLBACK =
            "com.kugou.android.app.tabting.x.manager.TingTabAdBannerManager\$LoadGdtAdCallback"
        const val LOAD_TME_AD_CALLBACK =
            "com.kugou.android.app.tabting.x.manager.TingTabAdBannerManager\$LoadTmeAdCallback"
        const val LOAD_TME_AUTO_AD_CALLBACK =
            "com.kugou.android.app.tabting.x.manager.TingTabAdBannerManager\$LoadTmeAutoAdCallback"
        const val LOAD_MULTI_BANNER_AD_CALLBACK =
            "com.kugou.android.app.tabting.x.manager.TingTabAdBannerManager\$LoadMultiBannerAdCallback"
        const val INNER_AD_LOAD_FINISH_CALLBACK =
            "com.kugou.android.app.tabting.x.recall.helper.KG11InnerAdCardManager\$InnerAdLoadFinishCallback"
        const val ONESHOT_VIEW_HOLDER =
            "com.kugou.android.app.newtingtab.holder.OneshotViewHolder"
    }

    object MineBanner {
        const val DELEGATE = "com.kugou.android.ads.mine.dynamicbannerad.MineAdBannerMainDelegate"
        const val AD_ENTITY = "com.kugou.android.ads.entity.MineTopBannerEntity\$Data\$Ad"
    }

    object Splash {
        const val LISTENER =
            "com.tencentmusic.ad.integration.operationsplash.operationSplash.controller.TMEOperSplashAdListener"
        const val BASE_SPLASH_UNIT_AGENT = "com.kugou.android.app.splash.ark.BaseSplashUnitAgent"
        const val NAME_SPLASH_LISTENER = "com.kugou.android.app.boot.gdt.NameTMEOperSplashListener"
        const val KG_INNER_SPLASH_ANCHOR = "kgInnerSplash"

        const val AD_ERROR = "com.tencentmusic.ad.integration.error.AdError"
        const val ON_NO_AD_METHOD = "onNoAD"
        const val NO_AD_CODE = 204
        val FETCH_CALLBACKS = mapOf(
            "onADFetch" to
                "com.tencentmusic.ad.integration.operationsplash.operationSplash.TMEOperSplashAdAsset",
            "onADFetchWithResult" to "com.qq.e.tg.splash.SplashOrder",
        )

        const val SPLASH_V4 = "com.kugou.android.splash.entity.v4.SplashV4"
    }

    object CommentAd {
        const val HOST = "com.kugou.android.app.player.comment.CommentADFragment"
        const val NO_SHOW_AD_ANCHOR = "initDatas: no show ad:"
    }

    object PlayerAd {
        const val RESULT = "com.kugou.android.ads.model.bean.PlayerIpAdResult"
        const val PLAY_CARD = "com.kugou.android.ads.model.bean.PlayerIpAdResult\$PlayerCard"
        const val PLAY_CARD_GET_ADS = "getAds"
        const val TOP_BUBBLE_GETTER = "getPlay_top_bubble"
        const val CONTROLLER = "com.kugou.android.app.player.domain.ad.PlayerADController"
        const val AD_BEAN_V3 = "com.kugou.android.app.player.domain.ad.entity.PlayerAdEntity\$ADBeanV3"
        const val VOID_CLASS_NAME = "java.lang.Void"
    }

    object HomePromo {
        const val HOME_QUICK_HOLDER =
            "com.kugou.android.app.newtingtab.binder.QuickItemViewBinder\$QuickItemViewHolder"
        const val OPERATION_BEAN_SIMPLE_NAME = "HomeUserInfoAdBean"
        const val OPERATION_ICON_TEXT_GETTER = "getIcon_text"

        const val HOME_MSTC_HELPER = "com.kugou.android.ads.homeicon.HomeMstcIconHelper"
        const val MSTC_REQUEST_ANCHOR = "发起网赚icon请求"
    }

    object MinePromo {
        const val USER_INFO_HELPER = "com.kugou.android.app.navigation.UserInfoHelper"

        /** 「我的」页下拉刷新头，内嵌 PAG 动画 / webp 静图作为金币广告皮肤。 */
        const val PAG_REFRESH_HEADER = "com.kugou.android.app.tabting.x.mine.PAGRefreshHeaderView"
        val MINE_REFRESH_ARTWORK_GETTERS = listOf(
            "getConfigMineRefreshPagUrl",
            "getConfigMineRefreshImgUrl",
        )

        /** 「我的」页顶栏装扮图标的运营素材存储 prefs（由 DexKit 按 `op_image_url` 定位）。 */
        const val DRESS_EXPIRE_PREFS = "com.kugou.framework.musicfees.dress.DressExpirePrefs"
        const val DRESS_OP_IMAGE_KEY = "op_image_url"

        /** 首页「听书·电台」推荐卡标题右侧的开通入口判定方法（签名跨版本稳定）。 */
        const val LBOOK_CARD_BEAN = "com.kugou.android.app.newtingtab.bean.ProgramBean"
        const val LBOOK_VIP_ENTRANCE_GATE = "canShowLBookVipEntrance"
    }

    /** 广告位登记表（供 [SlotProbeFeature] 对照使用）。 */
    object AdSlots {
        /**
         * 登记表类名的历史候选，按"新 → 旧"排列，探针逐个试到能解析为止。
         *
         * 类名是混淆的、逐版本变，但这是**探针专用**：试不出来只是这个探针不出数。
         * 之所以不按版本号选，是因为按版本号选意味着每来一个新宿主版本都要回来改一次代码——
         * 而那正是这个项目想摆脱的维护方式。真到了需要加候选的那天，加一行就够。
         */
        val REGISTRY_CANDIDATES: List<String> = listOf("s7.d", "u8.d", "ba.d", "q8.d")
    }

    /** 歌手页顶部轮播推广数据结构。 */
    object SingerDetail {
        const val PAGE_BANNER =
            "com.kugou.android.netmusic.bills.singer.detail.data.SingerPageBannerResult"
        const val PAGE_BANNER_DATA =
            "com.kugou.android.netmusic.bills.singer.detail.data.SingerPageBannerResult\$DataBean"
    }

    /** 歌单详情页头部「歌单品味不错，用AI工具投稿赚赏金」推广条控制类（20.6.4 / 20.8.8 / 20.9.2 未混淆）。 */
    object PlaylistPromo {
        const val BANNER_REWARD_VIEW =
            "com.kugou.android.mymusic.playlist.view.head.BannerRewardView"
        const val BANNER_REWARD_LISTENER =
            "com.kugou.android.mymusic.playlist.view.head.BannerRewardView\$RewardActionListener"
    }

    object PlayerPromo {
        const val FEE_STRENGTHEN_DELEGATE =
            "com.kugou.framework.musicfees.feestrengthen.FeeStrengthenBarDelegate"
        const val FEE_STRENGTHEN_BAR_VIEW =
            "com.kugou.framework.musicfees.feestrengthen.FeeStrengthenBarView"
        const val MARQUEE_TEXT_VIEW = "com.kugou.common.widget.MarqueeTextView"

        const val SPECIAL_HEADER_MANAGER =
            "com.kugou.android.netmusic.bills.special.superior.manager.SpecialHeaderAdManager"
        const val SPECIAL_HEADER_CLOSE_KEY = "key_special_ad_close"

        /** 蓝牙 A2DP 连接后统一聚合弹窗的管理者。 */
        const val BT_AGGREGATION_MGR =
            "com.kugou.android.app.eq.userattraction.SoundEffectAndIotDialogAggregationMgr"
        const val BT_REQUEST_ANCHOR = "requestDialogFromBluetooth deviceName="

        const val QUEUE_LAYOUT = "com.kugou.android.app.player.domain.queue.QueueListSlidingLayout"

        /** 播放页右侧悬浮挂件（外壳 `PlayerPendantWidgetX` + 内层 `PlayerFreeModeContentViewX`）。 */
        const val PLAYER_PENDANT = "com.kugou.android.app.player.ads.PlayerPendantWidgetX"
        const val PLAYER_PENDANT_INNER = "com.kugou.android.app.player.view.PlayerFreeModeContentViewX"

        /** 迷你播放栏上方引导条代理类（根字段与方法均由 DexKit 语义定位）。 */
        const val LISTEN_PROMPT_DELEGATE =
            "com.kugou.android.app.player.musicpkg.ListenPromptBarDelegate"

        const val FEE_FRONT_PACKAGE = "com.kugou.framework.musicfees.feefront"
        const val FEE_FRONT_UTILS =
            "com.kugou.framework.musicfees.feefront.FeeFrontInterceptDialogUtils"
        const val FEE_FRONT_START_VIP_ACTION = "com.kugou.android.start_vip"
        const val SHOPPING_CART = "com.kugou.common.musicfees.framework.IShoppingCart"
        const val FEE_FRONT_ENTITY =
            "com.kugou.framework.musicfees.feefront.FeeFrontInterceptDialogEntity"
        const val FEE_FRONT_OPTIONS =
            "com.kugou.framework.musicfees.feefront.FeeFrontTingThreeEntity"
        const val FEE_INTERCEPT_ACTIVITY =
            "com.kugou.framework.musicfees.ui.feeintercept.FeeInterceptWebActivity"
    }

    object SearchAd {
        const val SEARCH_MAIN_FRAGMENT = "com.kugou.android.netmusic.search.SearchMainFragment"
        const val BANNER_AD_PACKAGE_PREFIX = "com.kugou.android.netmusic.search.bannerad."
    }

    /** 昵称右侧「靓号」引导徽标稳定控件类。 */
    object VanityGuide {
        const val VIEW = "com.kugou.common.useraccount.widget.VanityNumberGuideAnimationView"
    }

    /** 播放页右滑「听歌回忆」侧栏 H5 专用宿主及 X5 WebView API。 */
    object SidebarWeb {
        const val FRAGMENT =
            "com.kugou.android.app.player.musicpage.slide.PlayerLeftSlideWebFragment"
        const val PAGE_FINISHED = "onPageFinishedSendApm"
        const val PAGE_SELECTED = "onPageSelectedAfterAnimation"
        const val GET_WEBVIEW = "getWebView"
        const val X5_WEBVIEW = "com.tencent.smtt.sdk.WebView"
        const val X5_VALUE_CALLBACK = "com.tencent.smtt.sdk.ValueCallback"
    }

    /**
     * 免费听激励发奖协议（`ads.gateway/v5` 下的 `task_video` 接口族）。
     * 核心功能通过 URL 锚点做 DexKit 语义定位；下面具体名字仅保留给探针。
     */
    object AutoClaim {
        const val REWARD_API_CLASS = "we5.i"
        const val QUALIFICATION_METHOD = "n"
        const val SUBMIT_REWARD_METHOD = "k"

        const val QUALIFICATION_ANCHOR =
            "https://gateway.kugou.com/ads.gateway/v5/task_video/qualification"
        const val SUBMIT_REWARD_ANCHOR =
            "https://gateway.kugou.com/ads.gateway/v5/task_video/reward"
    }

    /**
     * 福利页「看视频必领1天会员」任务（Hippy 卡片 taskid=2238）的宿主内部协议。
     *
     * 与上面的 [AutoClaim]（免费听时长）是两套完全独立的链路：
     * - 提交：`v72.a#g(long, JSONObject)`（22029 为 `l32.a#g`），POST `musicsymbol/v1/task/submit`；
     * - 兑换：`x20.a`（22029 为 `z00.a`），POST `gift/excharge`，请求体 `gift_id` + `coins`。
     *
     * 类名逐版本漂移，全部由 DexKit 用方法体内的唯一字符串锚点定位，代码里不写死任何混淆名。
     */
    object VideoVipCard {
        const val TASK_ID = 2238

        /** 提交方法体内 `support_more_count` 的字符串锚点（全 DEX 唯一，22009/22029 都是）。 */
        const val SUBMIT_ANCHOR = "support_more_count"

        /** 兑换协议里的完整 URL（22009/22029 都只被兑换协议类的 `c()` 引用）。 */
        const val EXCHANGE_URL_ANCHOR =
            "https://gateway.kugou.com/mstc/musicsymbol/v1/gift/excharge"

        /** 登录辅助类（承载 uid 的对象）跨版本稳定。 */
        const val LOGIN_HELPER = "com.kugou.common.userinfo.helper.LoginHelper"
    }

    object Probes {
        const val REWARD_ORCHESTRATOR =
            "com.kugou.framework.musicfees.utils.StrenDialogPlayAdVideoManager"
        const val REWARD_ORCHESTRATOR_METHOD = "G"
        const val REWARD_ENTITY = "com.kugou.framework.musicfees.freelisten.rewardad.entity.e"
        const val REWARD_RECORD_MANAGER =
            "com.kugou.framework.musicfees.freelisten.rewardad.RewardAdFreeListenRecordManager"
        const val STEP_DURATION_METHOD = "L0"
        const val RECORD_COUNT_METHOD = "K0"

        const val BRIDGE =
            "com.kugou.android.app.flexowebview.jsbridge.webcallhandlers.pagejump.BusinessJumpBridgeHandler"
        const val BRIDGE_MANAGER = "com.kugou.android.app.flexowebview.jsbridge.WebBridgeManager"
        const val BRIDGE_DISPATCH_METHOD = "h"
        const val BRIDGE_REQUEST_TYPE = "wo.a"
        const val JS_EXTERNAL =
            "com.kugou.android.app.flexowebview.AbsBaseFlexoWebFragment\$JavaWebExternal"
        const val TANGRAM_PARAMS = "com.qq.e.tg.tangram.action.TangramAdActionParams"
        const val GDT_LP_LISTENER = "com.qq.e.comm.plugin.base.ad.c.c"
        const val WEB_CALLBACK = "com.kugou.common.web.IKugouBaseWebCallback"
    }
}
