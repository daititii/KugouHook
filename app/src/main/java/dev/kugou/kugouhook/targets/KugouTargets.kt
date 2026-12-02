package dev.kugou.kugouhook.targets

/**
 * 酷狗宿主符号与资源 ID 契约。
 *
 * 将所有随宿主版本漂移的混淆类名、方法名、字段名及 `0x7f0a...` 控件 ID 集中于此，
 * 与 `features/`、`probes/` 里的业务拦截逻辑隔离。未来若需接入跨版本 DexKit 兜底，
 * 只需替换或扩展此层即可。
 */
object KugouTargets {
    const val TARGET_PACKAGE = "com.kugou.android"

    /** 逆向分析对应的宿主版本（酷狗 20.6.4 / versionCode 20649）。 */
    const val AUDITED_VERSION_CODE = 20649L

    object FeedAd {
        const val COW_LIST = "java.util.concurrent.CopyOnWriteArrayList"
        const val FEED_BEAN_PACKAGE = "com.kugou.android.app.newtingtab.bean."
        const val AD_MODULE_MARK = "_ad"
        const val AD_CLASS_MARK = "AdBean"
        const val MODULE_FIELD = "module"

        const val BINDER_PACKAGE = "com.kugou.android.app.newtingtab.binder"
        const val LOAD_GDT_AD_CALLBACK =
            "com.kugou.android.app.tabting.x.manager.TingTabAdBannerManager\$LoadGdtAdCallback"
        const val INNER_AD_LOAD_FINISH_CALLBACK =
            "com.kugou.android.app.tabting.x.recall.helper.KG11InnerAdCardManager\$InnerAdLoadFinishCallback"

        val INNER_AD_BINDERS = listOf(
            "com.kugou.android.app.newtingtab.binder.c",
            "com.kugou.android.app.newtingtab.binder.d",
        )
        const val BINDER_CREATE_METHOD = "h0"
        const val BINDER_BIND_METHOD = "g0"
    }

    object MineBanner {
        const val DELEGATE = "com.kugou.android.ads.mine.dynamicbannerad.MineAdBannerMainDelegate"
        const val AD_ENTITY = "com.kugou.android.ads.entity.MineTopBannerEntity\$Data\$Ad"
        const val GET_AD_METHOD = "i"
        const val SET_AD_METHOD = "i0"
    }

    object Splash {
        const val LISTENER =
            "com.tencentmusic.ad.integration.operationsplash.operationSplash.controller.TMEOperSplashAdListener"
        const val BASE_SPLASH_UNIT_AGENT = "com.kugou.android.app.splash.ark.BaseSplashUnitAgent"
        const val NAME_SPLASH_LISTENER = "com.kugou.android.app.boot.gdt.NameTMEOperSplashListener"
        const val KG_INNER_SPLASH_ANCHOR = "kgInnerSplash"

        // 20.6.4 的具体分发器把成功素材回调和 onNoAD 分发给同一批监听器。
        const val DISPATCHER = "ce.f"
        const val AD_ERROR = "com.tencentmusic.ad.integration.error.AdError"
        const val ON_NO_AD_METHOD = "onNoAD"
        const val NO_AD_CODE = 204
        val FETCH_CALLBACKS = mapOf(
            "onADFetch" to
                "com.tencentmusic.ad.integration.operationsplash.operationSplash.TMEOperSplashAdAsset",
            "onADFetchWithResult" to "com.qq.e.tg.splash.SplashOrder",
        )

        /** BaseSplashUnitAgent#e0() 里判断这次开屏有没有运营内容的静态工具类。 */
        const val CONTENT_GATE_HELPER = "yk0.g"
        const val CONTENT_GATE_METHOD = "e"
        const val SPLASH_V4 = "com.kugou.android.splash.entity.v4.SplashV4"
    }

    object CommentAd {
        const val HOST = "com.kugou.android.app.player.comment.CommentADFragment"
        const val NO_SHOW_AD_ANCHOR = "initDatas: no show ad:"
        const val ENTRY_METHOD = "ZT"
        val WRITERS = listOf(
            "cU" to "com.kugou.android.ads.model.bean.a\$b",
            "dU" to "com.kugou.android.ads.model.bean.a\$e",
        )
    }

    object PlayerAd {
        const val RESULT = "com.kugou.android.ads.model.bean.PlayerIpAdResult"
        const val PLAY_CARD = "com.kugou.android.ads.model.bean.PlayerIpAdResult\$PlayerCard"
        const val PLAY_CARD_GET_ADS = "getAds"
        const val TOP_BUBBLE_GETTER = "getPlay_top_bubble"
        const val CONTROLLER = "com.kugou.android.app.player.domain.ad.PlayerADController"
        const val AD_BEAN_V3 = "com.kugou.android.app.player.domain.ad.entity.PlayerAdEntity\$ADBeanV3"
        const val LIVE_CONTROLLER = "com.kugou.android.app.player.domain.ad.PlayerADController\$i"
        const val LIVE_CALLBACK_METHOD = "b"
        const val VOID_CLASS_NAME = "java.lang.Void"
    }

    object UpdatePrompt {
        const val MANAGER = "com.kugou.version.upgrade.b"
        const val SHOW_DIALOG_METHOD = "k"
        const val FORCE_UPDATE_METHOD = "o"
        const val ALERT_MODE_METHOD = "b"
    }

    object HomePromo {
        const val HOME_QUICK_HOLDER =
            "com.kugou.android.app.newtingtab.binder.QuickItemViewBinder\$QuickItemViewHolder"
        const val TING_REC_QUICK_BEAN = "com.kugou.android.app.newtingtab.bean.TingRecQuickBean"
        const val HOME_BADGE_BIND_METHOD = "S6"
        const val HOME_VIP_BADGE_ID = 0x7f0a5b87 // id/s69

        const val CARRIER_BUBBLE_METHOD = "S7"
        const val CARRIER_DATA_FIELD = "k1"
        const val CARRIER_REC_TEXT_FIELD = "rec_text"

        const val OPERATION_SLOT_FIELD = "N0"
        const val OPERATION_BIND_METHOD = "y7"
        const val HOME_OPERATION_AD_ID = 0x7f0ad85a
        const val OPERATION_BEAN_SIMPLE_NAME = "HomeUserInfoAdBean"
        const val OPERATION_ICON_TEXT_GETTER = "getIcon_text"

        const val HOME_PROMO_PREPARE_CLASS = "pc5.j"
        const val HOME_PROMO_PREPARE_METHOD = "J"

        const val HOME_MSTC_HELPER = "com.kugou.android.ads.homeicon.HomeMstcIconHelper"
        const val HOME_MSTC_REQUEST_METHOD = "l"
        const val MSTC_REQUEST_ANCHOR = "发起网赚icon请求"
    }

    object MinePromo {
        const val MINE_BADGE_DELEGATE = "us.td"
        const val USER_INFO_HELPER = "com.kugou.android.app.navigation.UserInfoHelper"
        const val LIFECYCLE_PARAM = "ge1.a"
        const val MINE_BADGE_METHOD = "l"
        const val MINE_VIP_BADGE_ID = 0x7f0a5451 // id/qtc
        const val MINE_VIP_CONTAINER_ID = 0x7f0a5452 // id/qtd

        const val AUDIOBOOK_HOLDER = "hs.d"
        const val AUDIOBOOK_MODEL = "hs.c"
        const val AUDIOBOOK_BIND_METHOD = "n"
        const val AUDIOBOOK_SLOT_FIELD = "h"
        const val BOOK_VIP_CONTAINER_ID = 0x7f0ad87a // id/hnv1
        const val BOOK_VIP_BADGE_ID = 0x7f0a5b86 // id/s68

        const val MINE_CARDS_DELEGATE = "us.dd"
        const val MINE_CARDS_ON_CREATE_VIEW = "R"
        const val MINE_CARDS_ROOT_FIELD = "C"
        const val MINE_VIP_CARD_ID = 0x7f0adb36 // id/hxb1
        const val MINE_COIN_CARD_ID = 0x7f0ad867 // id/hnm0

        /** 「我的」页下拉刷新头，内嵌 PAG 动画 / webp 静图作为金币广告皮肤。 */
        const val PAG_REFRESH_HEADER = "com.kugou.android.app.tabting.x.mine.PAGRefreshHeaderView"
        val MINE_REFRESH_ARTWORK_GETTERS = listOf(
            "getConfigMineRefreshPagUrl",
            "getConfigMineRefreshImgUrl",
        )

        /** 下拉到底、回弹进入金币中心的回调。 */
        const val MINE_COIN_ENTER = "com.kugou.android.app.tabting.x.mine.i\$e"
        const val MINE_COIN_ENTER_METHOD = "run"

        /**
         * 「我的」页顶栏装扮图标的运营素材位。
         *
         * 链路：`DressExpireManager#p()` 拉运营图 → `E(url,pic)` 存进 `DressExpirePrefs`
         * → `yn0.o.z()` 读 `t()` 拿 URL → `Glide.load(url)` 写进 `id/crc1`。
         * KPL 奖杯那类素材就是这么盖掉原生装扮中心图标的。
         */
        const val DRESS_EXPIRE_MANAGER = "com.kugou.framework.musicfees.dress.j"
        const val DRESS_OP_IMAGE_GETTER = "t"
        const val DRESS_EXPIRE_PREFS = "com.kugou.framework.musicfees.dress.DressExpirePrefs"
        const val DRESS_OP_IMAGE_KEY = "op_image_url"

        /**
         * 首页「听书·电台」推荐卡标题右侧的开通入口（「超值开通即享畅听」，
         * `LBookRecCardVipLayout`）。
         *
         * 这一条**不在** `q8.d`/`ba.d` 的广告位登记表里，是运营位；文案由服务端下发
         * （`LBookVipEntranceData#getOpenButtonText`），`{vip_price}` 还会被拆成三段
         * 分别写进 `ext1`/`ext1+1`/`ext1+2`，所以整包搜文案一无所获。
         *
         * 方法签名在 20.6.4 与 20.8.8 上完全一致（方法名未混淆、返回 boolean、
         * 唯一入参就是自己的类型），属跨版本稳定锚点。宿主 `ProgramViewHolder#q4`
         * 里已有"不展示"分支：判定为 false → `setLBookVipViewGone()` + `setShowEntranceType(-1)`，
         * 因此只需让判定返回 false，不必自己隐藏控件（`h1w0` 是整个卡片头部，
         * 标题/播放全部/倒计时都在里面，不能整体 GONE）。
         */
        const val LBOOK_CARD_BEAN = "com.kugou.android.app.newtingtab.bean.ProgramBean"
        const val LBOOK_VIP_ENTRANCE_GATE = "canShowLBookVipEntrance"
        const val LBOOK_VIP_ENTRANCE_PAY_GATE = "canShowLBookPayEntrance"
    }

    /**
     * 广告位登记表与它的曝光/点击上报口。
     *
     * 所有位的曝光/点击最终都走登记表的静态 3 参上报方法（`q8.d#m` / `ba.d#n(slot, id, entity)`，
     * `mobile_bottom_tab` 例外，它走 `t7.a` 的 `AdSysUnionEntity`），`SlotProbeFeature` 按签名匹配。
     * 因此用它做"实际出没哪些位"的统计口径，比读静态登记表可靠。
     */
    object AdSlots {
        const val REGISTRY_V20649 = "q8.d"
        const val REGISTRY_V20889 = "ba.d"
    }

    /**
     * 歌手页顶部那个自动左右轮播（`AutoHorizontalRecyclerView`）里的推广页。
     *
     * 轮播的第一页是「你已收听 TA 的歌曲 N%」这类统计（`SingerMemoryResult`），
     * 后面的页由 `SingerPageBannerResult$DataBean#ads` 生成的 `singer_page_banner` 广告。
     * 绑定入口是 `...singer.detail.ui.view.c#S(gl2.b)`：先遍历 `p18.f.data.ads` 拼推广页，
     * 再拼听歌记录 / 直播 / 演唱会等，最后 `adapter.setData(list)`。
     *
     * 三个类名在两版上都**未被混淆**，且结构一致：
     * `gl2.b.f` → `SingerPageBannerResult.data` → `DataBean.ads`（`java.util.List`）。
     * 因此不用按版本写常量，按"参数类型里有 SingerPageBannerResult 字段"来找绑定方法即可。
     */
    object SingerDetail {
        const val VIEW = "com.kugou.android.netmusic.bills.singer.detail.ui.view.c"
        const val PAGE_BANNER =
            "com.kugou.android.netmusic.bills.singer.detail.data.SingerPageBannerResult"
        const val PAGE_BANNER_DATA =
            "com.kugou.android.netmusic.bills.singer.detail.data.SingerPageBannerResult\$DataBean"
    }

    /**
     * 歌单详情页头部的「歌单品味不错，用AI工具投稿赚赏金」投稿引导条。
     *
     * 这一行是**独立布局** `res/a/f10.xml`（`layout/f10` = `0x7f0d1cf9`），
     * 里面写死了文案与图标；被 inflate 后插进歌单页头部。
     * 文案在布局属性里，所以 `findrefs string` 搜不到（既不是代码常量，也不是服务端下发）。
     *
     * 页面外壳是 `com.kugou.framework.uiframe.FragmentViewPlaylistLocal` /
     * `FragmentViewPlaylistNet`（本地歌单 / 网络歌单两种），行根是 `FrameLayout id/v9z`。
     */
    object PlaylistPromo {
        const val PAGE_VIEW_LOCAL = "com.kugou.framework.uiframe.FragmentViewPlaylistLocal"
        const val PAGE_VIEW_NET = "com.kugou.framework.uiframe.FragmentViewPlaylistNet"
        const val PAGE_FRAGMENT = "com.kugou.page.core.KGFrameworkFragment"
        const val AI_SUBMIT_ROW_ID = 0x7f0a6cd0 // id/v9z，layout/f10 的根
    }

    object PlayerPromo {
        const val MINI_PLAYER_RENDERER = "uc.l0"
        const val MINI_PLAYER_CONTACT = "com.kugou.framework.musicfees.vip.contact.e"
        const val MINI_PLAYER_PARAMS = "uc.r0"
        const val MINI_PLAYER_TEXT = "com.kugou.framework.musicfees.vip.contact.d"
        const val KOTLIN_REF_BOOLEAN = "kotlin.jvm.internal.z"
        const val MINI_PLAYER_RENDER_METHOD = "r"
        const val MINI_PLAYER_VIP_PROMPT_ID = 0x7f0a6d0f // id/vfi

        const val FEE_STRENGTHEN_DELEGATE =
            "com.kugou.framework.musicfees.feestrengthen.FeeStrengthenBarDelegate"
        const val FEE_STRENGTHEN_BAR_VIEW =
            "com.kugou.framework.musicfees.feestrengthen.FeeStrengthenBarView"
        const val MARQUEE_TEXT_VIEW = "com.kugou.common.widget.MarqueeTextView"
        const val FEE_STRENGTHEN_MODEL = "fe5.a"
        const val FEE_STRENGTHEN_BIND_METHOD = "n0"
        const val FEE_STRENGTHEN_SLOT_FIELD = "d"
        const val FEE_BANNER_ID = 0x7f0a634d // id/tm1
        const val FEE_BANNER_COPY_ID = 0x7f0a6351 // id/tm5

        const val SPECIAL_HEADER_MANAGER =
            "com.kugou.android.netmusic.bills.special.superior.manager.SpecialHeaderAdManager"
        const val SPECIAL_HEADER_CLOSE_FLAG = "f"
        const val SPECIAL_HEADER_CLOSE_KEY = "key_special_ad_close"

        /** 蓝牙 A2DP 连接后统一聚合弹窗的管理者。 */
        const val BT_AGGREGATION_MGR =
            "com.kugou.android.app.eq.userattraction.SoundEffectAndIotDialogAggregationMgr"
        const val BT_PROMO_METHOD = "J"
        const val BT_REQUEST_ANCHOR = "requestDialogFromBluetooth deviceName="

        const val QUEUE_LAYOUT = "com.kugou.android.app.player.domain.queue.QueueListSlidingLayout"
        const val QUEUE_BANNER_FIELD = "e0"
        const val QUEUE_UPDATE_METHOD = "I0"
        const val QUEUE_VIP_BANNER_ID = 0x7f0aafe3 // QueueListSlidingLayout.e0

        const val PLAYBAR_OWNER = "com.kugou.android.app.playbar.e1"
        const val PLAYBAR_TRIAL_METHOD = "v"
        const val PLAYBAR_TRIAL_FIELD = "j"
        const val PLAYBAR_TRIAL_LABEL_ID = 0x7f0acb8e

        /**
         * 播放页右侧悬浮挂件（`vip.ui.playerPendant`）。
         *
         * `PlayerPendantWidgetX` 是**外壳**，不能整体隐藏——实测那样会把播放页封面的
         * 容器一起设成 GONE，封面褪成默认蓝色底图。
         *
         * 推广分两处：
         * - 外壳自己的 `H`/`I` 倒计时文案与 `J` 线性布局，`l(int)` 的展开动画写成
         *   「{time}后看广告 奖励{reward}分钟」；`x` 是右下角那个关闭按钮。
         *   这些在 `S(View)` 绑定后就存在，绑定完成即可压掉。
         * - 内层 `PlayerFreeModeContentViewX`（[PLAYER_PENDANT_INNER]）——那圈蓝球、
         *   「免费听 剩余时长」、剩余一半时的「试听」。它**在 `S` 之后才被 new 出来**，
         *   所以只能拦它自己的 `setVisibility`。
         *
         * `x0()` 给外壳装 `OnTouchListener`（挂件可拖动），绑定后清掉，
         * 并拦 `onInterceptTouchEvent` 兜底，避免"看不见但能点"。
         *
         * 全部只动渲染层，`RewardAdFreeListenTimeManager` 的计时与额度不受影响。
         */
        const val PLAYER_PENDANT = "com.kugou.android.app.player.ads.PlayerPendantWidgetX"
        const val PLAYER_PENDANT_BIND_METHOD = "S"
        const val PLAYER_PENDANT_TOUCH_METHOD = "x0"

        /**
         * 外壳内的推广 View 字段名：
         * - `H`/`I` 倒计时文案、`J` 展开后的线性布局
         * - `x` 右下角那个「×」关闭按钮（`id/ds_0`），`w0()` 里给它挂的点击
         */
        val PLAYER_PENDANT_PROMO_FIELDS = listOf("H", "I", "J", "x")

        /** 内层免费听页；它的 `setVisibility(int)` 是唯一能让球出现的闸门。 */
        const val PLAYER_PENDANT_INNER = "com.kugou.android.app.player.view.PlayerFreeModeContentViewX"

        /**
         * 播放页「更多」菜单顶部那条「免费听歌权益剩余时长 / 赚更多时间」。
         *
         * 实测链路：`PlayerFragment.sX` → `PlayerMenuHandler.e4`
         * → `PlayerScrollMenu#setSongVIPInfo` → `a1(KGMusicWrapper, boolean)`，
         * 在 `a1` 里把 `he5.i#f()`（`FeePromptTextInfo.promptText`）写进字段 `I`
         * 并 `setVisibility(0)`。
         *
         * 这条提示只应出现在菜单里，隐藏 `I` 不影响菜单其它项。
         */
        const val PLAYER_SCROLL_MENU = "com.kugou.android.app.player.domain.menu.PlayerScrollMenu"
        const val PLAYER_SCROLL_MENU_VIP_INFO = "a1"

        /**
         * 菜单顶部那条提示的组成部分，`a1` 里依次写：
         * - `T` 左侧蓝色小图标（`id/d400`）
         * - `I` 文案（`id/hbd0`，写 `he5.i#f()` = promptText）
         * - `Q` 「赚更多时间」按钮（`id/cyi`，写 `he5.i#a()` = btnText）
         *
         * **不要动 `P`（`id/cbq0`）**：名字像是"提示行容器"，但它同时包住
         * 封面/歌名/艺人那一整块头部，藏了它菜单顶部会整片空掉。
         * 只压这三个叶子控件，头部其它内容照常渲染。
         */
        val PLAYER_SCROLL_MENU_PROMPT_FIELDS = listOf("T", "I", "Q")
        const val KG_MUSIC_WRAPPER = "com.kugou.framework.service.entity.KGMusicWrapper"

        /**
         * 迷你播放栏上方那条引导条（`vip.ui.listenPromptBar`）。
         *
         * 它有多种形态，但**每一种都是付费引导**，没有中性信息：
         * - `免费听歌权益剩余时长475:40` + `赚更多时间`（看广告引流）
         * - `会员专属歌曲30秒试听中，开通畅享完整版` + `开通会员`（会员推销）
         *
         * 只堵文本入口 `Z0(ne5.d)` 不够——实测宿主会从别的路径把文案写回来。
         * 因此改为在 `m0(View)` 绑定完成后钉死根容器 `c`（`id/ubt`），
         * 并在 `w1()`（唯一显示入口）之后再次强制隐藏。
         */
        const val LISTEN_PROMPT_DELEGATE =
            "com.kugou.android.app.player.musicpkg.ListenPromptBarDelegate"
        const val LISTEN_PROMPT_BIND_METHOD = "m0"
        const val LISTEN_PROMPT_SHOW_METHOD = "w1"
        const val LISTEN_PROMPT_ROOT_FIELD = "c"

        const val FEE_FRONT_PACKAGE = "com.kugou.framework.musicfees.feefront"
        const val FEE_FRONT_UTILS =
            "com.kugou.framework.musicfees.feefront.FeeFrontInterceptDialogUtils"
        const val FEE_FRONT_RUNNER = "$FEE_FRONT_UTILS\$a"
        const val FEE_FRONT_TARGET_FIELD = "d"
        const val FEE_FRONT_ORIGIN_METHOD = "V"
        const val FEE_FRONT_START_VIP_ACTION = "com.kugou.android.start_vip"
        const val SHOPPING_CART = "com.kugou.common.musicfees.framework.IShoppingCart"
        const val FEE_FRONT_POLICY = "qg3.i"
        const val FEE_FRONT_ENTITY =
            "com.kugou.framework.musicfees.feefront.FeeFrontInterceptDialogEntity"
        const val FEE_FRONT_OPTIONS =
            "com.kugou.framework.musicfees.feefront.FeeFrontTingThreeEntity"
        const val FEE_INTERCEPT_ACTIVITY =
            "com.kugou.framework.musicfees.ui.feeintercept.FeeInterceptWebActivity"
    }

    object SearchAd {
        const val SEARCH_MAIN_FRAGMENT = "com.kugou.android.netmusic.search.SearchMainFragment"
        const val SEARCH_BANNER_AD =
            "com.kugou.android.netmusic.search.bannerad.BannerAdPresenter\$s"
        const val SEARCH_SLOT_FIELD = "q0"
        const val SEARCH_BIND_METHOD = "Td"
        const val SEARCH_HOME_CONTENT_ID = 0x7f0a68fa // id/uo_
    }

    /**
     * 免费听激励发奖协议（`ads.gateway/v5` 下的 `task_video` 接口族）。
     *
     * 类名与方法名逐版本漂移：20.6.4 是 `we5.i#n` / `#k`，20.8.8 变成 `pk5.i#l` / `#m`。
     * 因此正常路径走 [QUALIFICATION_ANCHOR] / [SUBMIT_REWARD_ANCHOR] 两条**请求 URL 字面量**
     * 做 DexKit 语义定位（两个版本各唯一命中一次），下面的具体名字只在扫描不可用时兜底。
     *
     * 注意发奖方法的**参数个数本身也会变**：20.8.8 在下标 9 插了一个 `int savedTime`
     * （15 参 → 16 参）。所以不能按固定位置传参，见 `AutoClaimFeature#buildSubmitArgs`。
     */
    object AutoClaim {
        const val REWARD_API_CLASS = "we5.i"
        const val QUALIFICATION_METHOD = "n"
        const val SUBMIT_REWARD_METHOD = "k"

        const val QUALIFICATION_ANCHOR =
            "https://gateway.kugou.com/ads.gateway/v5/task_video/qualification"
        const val SUBMIT_REWARD_ANCHOR =
            "https://gateway.kugou.com/ads.gateway/v5/task_video/reward"

        const val QUALIFICATION_ENTITY =
            "com.kugou.framework.musicfees.freelisten.rewardad.entity.RewardQualificationEntity"

        /** 发奖返回 `entity.c`，`c()` 才是真正的 `RewardAdEntity`。 */
        const val SUBMIT_RESULT_ENTITY =
            "com.kugou.framework.musicfees.freelisten.rewardad.entity.c"
    }

    /**
     * 20.8.8（versionCode 20889）的逐版本常量。
     *
     * 只放**天生逐版本漂移**的东西：资源 id，以及已用 rust_ASC 实测确认改名的方法/类。
     * hook 点本身优先走 DexKit 语义锚点（字符串/结构），这里只做兜底与 id 取值；
     * 下一版如果这些名字又变，只需再补一个同形状的 object，不必改动 Feature 逻辑。
     */
    object V20889 {
        const val VERSION_CODE = 20889L

        /** 播放页底部「免 … 续时长」标签（20.6.4: `playbar.e1` / `v(JJJ)Z` / id 0x7f0acb8e）。 */
        const val PLAYBAR_OWNER = "com.kugou.android.app.playbar.f1"
        const val PLAYBAR_TRIAL_METHOD = "y"
        const val PLAYBAR_TRIAL_LABEL_ID = 0x7f0ad1ca // id/h2q1

        /** 播放队列的会员推广横幅（20.6.4 更新入口 `I0(Z)`，20.8.8 语义换到 `K0(Z)`）。 */
        const val QUEUE_UPDATE_METHOD = "K0"
        const val QUEUE_VIP_BANNER_ID = 0x7f0ab42e // id/eac0

        /** 迷你条上方提示条（20.6.4: 绑定 `m0(View)`、显示 `w1()`；20.8.8 变成 `w0` / `Q1`）。 */
        const val LISTEN_PROMPT_BIND_METHOD = "w0"
        const val LISTEN_PROMPT_SHOW_METHOD = "Q1"

        /** 推荐页快捷入口 VIP 角标（20.6.4 id/s69；20.8.8 id/sds，铭牌槽位里的第一张 PlateImageView）。 */
        const val HOME_VIP_BADGE_ID = 0x7f0a5d76

        /** 推荐页快捷入口下方运营推广槽位（id/i9d0）。 */
        const val HOME_OPERATION_AD_ID = 0x7f0adf67

        /**
         * 昵称右侧的「靓号」引导徽标（六边形小图，无文字）。
         *
         * 内部代号是 `VanityNumber`，和礼物/铭牌那套 `com.kugou.fanxing.fancyaccount`
         * 是两套东西，搜 "fancy"/"lianghao" 都找不到它。20.6.4 整个
         * `com.kugou.common.useraccount.widget.VanityNumber*` 包都不存在，是 20.8.8 新增的。
         *
         * 宿主把它写进昵称行的布局（首页 `QuickUserInfoBarLayout` 的 `id/i_m1`、
         * 「我的」页头部同款），再由 `ot0.g`（`VanityNumberGuideContact`）按服务端
         * VIP 价格配置里的 `fancy_number_*` 字段决定加载哪张图。图片只有两个入口：
         * 动态图 `(String,String,String,RequestManager,Function0,Function0,Function1)`
         * 和静态图 `(String,RequestManager,Function0,Function1)`，都是 void。
         */
        const val VANITY_GUIDE_VIEW = "com.kugou.common.useraccount.widget.VanityNumberGuideAnimationView"

        /**
         * 「我的」页头部徽章代理（20.6.4 是 `us.td`）。
         * 绑定方法的签名结构两版一致：`void(View root, UserInfoHelper, <lifecycle>)`。
         */
        const val MINE_BADGE_DELEGATE = "lv.eg"

        /** 「我的」页头部控件 id（同批资源 id 被新旧两套 tile 布局共用）。 */
        const val MINE_VIP_BADGE_ID = 0x7f0a55f7 // id/qzx
        const val MINE_VIP_CONTAINER_ID = 0x7f0a55f8 // id/qzy
        const val MINE_VIP_CARD_ID = 0x7f0ae263 // id/iip0
        const val MINE_COIN_CARD_ID = 0x7f0adf77 // id/i9l0

        /** 听书页角标（20.6.4 是 `hs.d` / `hs.c`）。 */
        const val AUDIOBOOK_HOLDER = "yu.d"
        const val AUDIOBOOK_MODEL = "yu.c"
        const val AUDIOBOOK_BIND_METHOD = "C"
        const val BOOK_VIP_CONTAINER_ID = 0x7f0adf8a // id/i9u1

        /**
         * 「我的」页的免费听卡片（`免费听 / 剩余 N 分钟 / 进度 / 查看详情`）。
         *
         * 宿主把它做成一块固定 ViewStub 展开的 tile：根是 `id/czy0`
         * （`KGUIConstraintLayout`），里面是 `AllDayBannerProgressView` 那条分段进度条。
         * 显示路径是 `h#Sa(h$e)`：写「免费听」标题、填剩余时长、把 `czy0` 置 VISIBLE。
         *
         * 上游 `ia(boolean,String)` 按 `MyPageInfo#canShowAllDayBanner()==1` 在
         * `Ra → Sa`（全天免费听卡）和老流程 `Na`（免费模式入口广告卡）之间二选一，
         * **所以不能拦 `canShowAllDayBanner`**——那只会换成另一张老卡片。
         *
         * 20.6.4 的 `com.kugou.android.app.mine.tile` 包还是语义类名
         * （`FreeModeBaseCardTile` / `LocalEntryViewTile` / `RecentPlayTile`），
         * 没有 `h`，也没有这一个全天卡片，所以本规则只在 20.8.8 生效。
         */
        const val MINE_FREE_MODE_TILE = "com.kugou.android.app.mine.tile.h"
        const val MINE_FREE_MODE_TILE_PARAM = "com.kugou.android.app.mine.tile.h\$e"
        const val MINE_FREE_MODE_BIND_METHOD = "Sa"
        const val MINE_FREE_LISTEN_CARD_ID = 0x7f0aa62e // id/czy0

        /**
         * 播放页右滑出来的「听歌回忆」侧栏，是一整个 H5：
         * `https://activity.kugou.com/sidebar/v-<build>/index.html?…&mixsongid=&singerid=`。
         *
         * 页里的「歌曲权益推荐」（三行：蝰蛇母带音质 / 纯净人声音效 / 下载歌曲）和
         * 「1.5 倍加速」都是在 React 里渲染的 DOM，**视图树里没有对应控件**
         * （`dump_views` 按文案全文匹配命中 0），只能注入 JS 按文案去掉。
         *
         * 专用宿主是 [SIDEBAR_FRAGMENT]（`PlayerLeftSlideWebFragment`，20.6.4 无此类）：
         * - [SIDEBAR_PAGE_FINISHED]（`onPageFinishedSendApm()`）在页面加载完成、设置 `pageReady`
         *   并刷新待执行脚本时调用（由 `@JavascriptInterface JavaWebExternal#processHTML` 线程触发）；
         * - [SIDEBAR_PAGE_SELECTED]（`onPageSelectedAfterAnimation(MenuCard, int, int)`）在侧栏滑开
         *   （`arg2 == 0`）时触发，用作切歌或重现时的幂等兜底。
         *
         * 容器用的 `WebView` 是 X5/TBS `com.tencent.smtt.sdk.WebView`——**不是** `android.webkit.WebView`
         * 的子类（FrameLayout 体系），且 `getWebView()` / `evaluateJavascript()` 必须在主线程调用。
         */
        const val SIDEBAR_FRAGMENT =
            "com.kugou.android.app.player.musicpage.slide.PlayerLeftSlideWebFragment"
        const val SIDEBAR_PAGE_FINISHED = "onPageFinishedSendApm"
        const val SIDEBAR_PAGE_SELECTED = "onPageSelectedAfterAnimation"
        const val SIDEBAR_GET_WEBVIEW = "getWebView"
        const val X5_WEBVIEW = "com.tencent.smtt.sdk.WebView"
        const val X5_VALUE_CALLBACK = "com.tencent.smtt.sdk.ValueCallback"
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

        val AD_CARD_MARKERS = intArrayOf(
            0x7f0acb5a, // giw0 标题栏
            0x7f0acb5b, // giw1 图片区
            0x7f0acb60, // giz0 关闭按钮
        )
        val PLAYLIST_PROMO_MARKERS = intArrayOf(
            0x7f0a0123, // b9s 歌单头部推广条
            0x7f0a634d, // tm1 会员歌曲提示条
        )
    }
}
