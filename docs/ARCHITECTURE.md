# 模块架构

这份文档讲**代码怎么组织、为什么这么组织**。逆向得到的宿主事实（类名、调用链、实测数据）
在 [REVERSE-NOTES.md](REVERSE-NOTES.md)，那份是原始实验记录，不随代码改动；独立的曲中无缝循环子系统见 [SEAMLESS-LOOP.md](SEAMLESS-LOOP.md)。

## 目录

```
app/src/main/java/dev/kugou/kugouhook/
├── KugouModule.kt               薄入口：进程门禁、运行环境装配、只读符号缓存 + 后台扫描与自动重启、委托 FeatureRegistry
├── runtime/
│   ├── Feature.kt               Feature / FeatureContext / FeatureCategory 契约
│   ├── FeatureRegistry.kt       声明式装配中心：版本策略门禁 + 逐条计时与隔离
│   ├── HookManager.kt           线程安全安装入口：站点所有权防重、Activation 失活保护、onTeardown 清理、命中审计
│   ├── ClassResolver.kt         并发安全纯反射查找器（ConcurrentHashMap + Missing 哨兵双缓存）
│   ├── ModuleLog.kt             线程安全三通道日志（DateTimeFormatter + 锁保护缓冲流）
│   ├── ModuleMeta.kt            通过 BuildConfig + moduleApplicationInfo 自报构建身份
│   ├── Flags.kt                 运行期开关（cache/kugouhook.flags）
│   └── ApkVersion.kt            从 APK 二进制 manifest 读 versionCode
├── targets/
│   ├── KugouTargets.kt          稳定宿主类名/包名/协议常量契约（核心功能零混淆名与零 0x7f0a... ID）
│   ├── ResolvedSymbols.kt       DexKit 43 项语义发现结果（MethodRef / FieldRef）与缓存自检载体
│   ├── DexKitLoader.kt          四级 libdexkit.so 加载回退链（支持 arm64-v8a / armeabi-v7a 进程自适配）
│   ├── DexKitScanner.kt         单会话 43 项窄范围语义扫描（接口/日志串/字段类型/调用拓扑，要求唯一命中）
│   └── SymbolResolver.kt        Split-APK 指纹缓存（cache/kugouhook.symbols.json）：启动只读缓存，扫描走后台线程
├── features/
│   ├── ViewVisibilityGuard.kt   共享 View.setVisibility 守卫（整型 ID 快速路径 + 动态学习 feeBannerId）
│   ├── FeedAdFeature.kt         推荐流广告：CopyOnWriteArrayList 过滤 + 广告 binder 压扁 0×0 + ItemDecoration 对 GONE 卡片清零间距
│   ├── MineBannerFeature.kt     「我的」页动态 banner：纯反射唯一类型签名匹配
│   ├── SplashAdFeature.kt       TME 开屏素材成功回调改走 onNoAD（DexKit 接口发现分发器）
│   ├── SplashGateFeature.kt     全屏运营推广开屏内容判定门控（DexKit 调用拓扑发现）
│   ├── CommentAdFeature.kt      评论流广告：日志字符串锚点定位请求门控
│   ├── PlayerAdFeature.kt       播放页三个广告位（play_card / play_top_bubble / mobile_live 纯反射适配）
│   ├── UpdatePromptFeature.kt   自动升级弹窗拦截（唯一签名 + toString 解析，保留强更与手动检查）
│   ├── AutoClaimFeature.kt      「免费听」按需补时长（版本限定 + onTeardown 安全退出）
│   ├── HomePromoFeature.kt      推荐页网赚 icon 跨版本 + 其余角标/运营槽位（版本限定）
│   ├── MinePromoFeature.kt      「我的」页下拉动画与装扮运营图跨版本 + 其余角标/卡片（版本限定）
│   ├── PlayerPromoFeature.kt    播放页/歌单页/蓝牙弹窗/付费拦截层/悬浮球核心跨版本 + 其余布局规则（版本限定）
│   ├── SearchAdFeature.kt       搜索首页 banner 广告（纯反射唯一签名跨版本）
│   ├── LBookCardPromoFeature.kt 首页听书卡标题右侧开通入口（唯一签名跨版本）
│   ├── VanityNumberGuideFeature.kt 昵称右侧「靓」号引导徽标（20.8.8 新增，按图片加载方法签名适配）
│   ├── MineFreeListenCardFeature.kt 「我的」页全天免费听卡（20.8.8 新增，proceed 后藏专用容器 czy0）
│   ├── SidebarWebPromoFeature.kt 播放页「听歌回忆」侧栏 H5 推广清理（hook PlayerLeftSlideWebFragment 注入 CSS/JS）
│   ├── SingerPageBannerFeature.kt 歌手页轮播 singer_page_banner 推广页（按字段类型清空 ads）
│   ├── PlaylistAiSubmitPromoFeature.kt 歌单详情页「AI工具投稿赚赏金」引导条（`BannerRewardView#a` 前置传 count=0 走隐藏分支，零动画）
│   ├── PlaylistAiRecommendFeature.kt 歌单详情页「AI智能推荐相似歌曲 / 去听听」横条（`AiRecUtil#n(boolean)` 返回 false）
│   ├── FavBannerCarouselFeature.kt 「我喜欢」「最近播放」顶部 ViewFlipper 轮播横幅（VIP 空框 / AIK / 红心雷达 / 蓝宠唤醒）
│   ├── HomeFreeListenButtonFeature.kt 推荐卡标题栏「▶ 免费听」按钮（按文本藏 `flPlayallViewGroup`，复用为「查看歌单」时恢复）
│   ├── HomeRefreshTipFeature.kt 首页下拉刷新「推荐内容免费听」提示条拦截并即时收起刷新头
│   ├── MiniBarContactFeature.kt   迷你播放栏顶部全套 ContactContainer 推广条（`vip.contact.a` 统一判定放行/拦截）
│   ├── PlayerCtrlTextEntryFeature.kt 播放页进度条下方引导槽位 `CtrlTextEntryHostView` 永久隐藏
│   ├── PlayerExtraSlotsFeature.kt 播放页补充广告位（`play_banner` / `playpage_link` getter 返回 null）
│   ├── PopupAndPendantAdFeature.kt 全屏弹窗与全套悬浮/播放栏宠物挂件（`mobile_window` / `multi_page_pendant*`）
│   ├── HomeExtraAdSlotsFeature.kt 首页补充广告位与底部栏（`home_kingkong` / `home_op_list` / `mobile_bottom_tab`）
│   ├── MineExtraAdSlotsFeature.kt 「我的」页补充广告位（`task_center_entrance` / `mine_link`）
│   ├── InAppNotificationPromoFeature.kt 顶部悬浮运营通知条（`FxNotificationMsgPresenter#tryShow` 前置按 `adType` 过滤推广推送）
│   └── PerformanceGuideBannerFeature.kt 首页「听歌性能模式」引导条（`PerformanceModeHomeController#y` 前置返回，容器不留空隙）
└── probes/
    ├── UiProbeFeature.kt        UI 弹窗与推广容器观测探针（ui.probe / ui.probe.text / ui.probe.id）
    ├── RewardProbeFeature.kt    激励视频发奖链路观测探针（reward.probe）
    ├── BrowseProbeFeature.kt    「点击浏览 N 秒」链路观测探针（reward.probe）
    └── SlotProbeFeature.kt      广告位实际出没统计探针（ad.probe.slots，按签名挂登记表上报口）
```

分层职责：`KugouModule` 负责**什么时候**装，`targets/KugouTargets` 负责**目标在哪里**，`features/*` 与 `probes/*` 负责**改什么/看什么**，`runtime/*` 负责**装得上、退得掉、装不上都说得清楚**。

## 入口：KugouModule

`onPackageReady` 里按顺序做五件事，任何一步失败都不阻止下一步：

1. **进程门禁**。酷狗有多个进程（`com.kugou.android`、`.support`、`.message`），
   只有主进程名等于包名时才继续。往子进程里注 hook 除了白耗内存没有任何收益。
2. **开日志**。先于任何可能失败的判断打开 `cache/kugouhook.log` —— 否则后面出问题时，
   连"为什么没生效"都查不到。
3. **读版本号**。读出来只写进日志、以及基线文件的键，**不参与任何安装判断**，见「没有版本门禁」。
4. **只读符号缓存**（不扫描）。缓存未命中时把依赖符号的规则记为 `deferred`，
   扫描交给后台线程，扫完自动重启一次，见「扫描不在启动路径上」。
5. **委托 `FeatureRegistry.installAll`**。按注册顺序创建每轮会话的 `Feature` 实例并逐条隔离安装；
   装完用 `HostBaseline` 对账（见「宿主基线」），最后打一行 `install summary`。

在 `onHotReloading` 中，`hookManager?.unhookAll()` 会先按逆序执行所有已注册的 `onTeardown` 清理（如停止 `AutoClaimFeature` 看门狗线程、清空 `ViewVisibilityGuard`），再将每个句柄的 `Activation` 标记置为失效并调用框架 `unhook()`，最后 `log.close()` 刷盘关闭文件流。

### 没有版本门禁，也没有版本表

这个项目**刻意不知道"自己支持哪些宿主版本"**。早先有过 `AUDITED_VERSION_CODE` /
`SUPPORTED_HOSTS` / `HostProfile` 三件套：每来一个新版本，得回来加一行数字、加一个枚举值，
再回各 Feature 里补"这个功能是新版才有的"判断。那是纯维护负担 —— 加行不改变任何行为，
判断写错了还会把真回归静音。

现在：

- 目标符号一律运行期解析（DexKit 语义锚点 + 结构兜底），代码里没有任何按版本号的分支；
- fail-open + 逐条降级：装上一条算一条，装不上的进 `lost` 列表；
- "某个 hook 点在这个宿主上本来就该没有"由**宿主基线**自学习，不需要人事先知道。

代价仍是"新版本上可能部分生效"的模糊状态，用 `install summary` 与 `REGRESSION:` 两行兜住。

### 宿主基线：自学习的"这个版本本来就该有什么"

文件 `cache/kugouhook.host-baseline.json`，形如 `{"20929":["feed-ad","splash-ad",...],"20949":["feed-ad",...]}`，
每个 versionCode 一档，最多留 4 档（旧档被挤掉时退回"首次见到"的处理方式，不会误报）。

| 情况 | 判定 |
|---|---|
| 基线里有、本轮一条 hook 都没装上 | `WARN REGRESSION: feature X installed no hooks on host N`，**每轮都报** |
| 基线里没有 | `INFO skip hook ... (feature X absent on this host)`，不吵 |
| 首次见到该 versionCode | 用最近一个已知版本的基线当预测（可能多报一条），下一轮自动收敛 |

三条规则撑起它：

1. **只增不减**。同一个 versionCode 就是同一份 APK：以前装得上、现在装不上就是回归，
   不能报一次就从基线里抹掉、下一轮装作没事。
2. **新 versionCode 从零起算**。宿主真把某个功能删了，会伴随一次版本号变化；
   新档从本轮实际结果重建，所以只报一次。
3. **符号未就绪的那一轮不落盘**。首启全体装不上，这时候写基线会把"暂时没装上"记成
   "本来就该没有"，之后真破了反而静音。

它**只影响日志严重级别**：`HookManager` 拿到的 `expectedFeatures` 只决定某条 `skip hook`
打 INFO 还是 WARN，不参与任何安装判断。

### 审计开关

`cache/kugouhook.audit` 文件存在时，每条 hook 真实命中会写 `hook hit[n]: <id>`。
这不是调试残留，是排查"到底是我没拦住，还是这条链路根本没走这个入口"的唯一手段：
有 hit 说明宿主拿到 false 却仍然展示了广告（要换 hook 点），没有 hit 说明入口找错了
（要重新找）。两种情况的修法完全相反，靠猜是猜不出来的。

## HookManager：把"失败"和生命周期变成一等公民

`HookManager` 存在的全部理由是**不让失败静默、不让并发与热重载残留隐患**。

| 机制 | 解决的问题 |
|---|---|
| 逐条 `try/catch` + 线程安全锁 | 一条 hook 抛异常不会中断后面的安装，跨线程写入会计账目不竞态 |
| `HookSite` 所有权 + `Activation` 失活保护 | 防止同一站点重复安装；`unhookAll()` 先置 `active=false` 再调框架退钩，即使框架退钩失败也不触发旧回调 |
| `onTeardown` 资源清理注册表 | 随 `unhookAll()` 逆序关闭守护线程（`AutoClaimFeature`）与共享视图缓存 |
| `skipped` 记账 | 目标解析不到或安装抛异常的站点逐条记下，由 `summary()` 汇总成 `lost=[...]` |
| `deferred` 记账 | 首启无符号缓存时，依赖符号的站点单独记，不计入 `lost`；`summary()` 打成 `deferred=N (symbol scan pending)` |
| `expectedFeatures` 分级 | 由宿主基线提供；不在基线里的 feature 解析不到目标时打 INFO 而不是 WARN，免得老版本用户看到一屏"丢了" |
| `summary()` 一行摘要 | 宿主升级后不用重新静态审计整个目标集，看这一行就知道退化在哪 |
| `auditHit()` | 证明 hook 真的在链路上被调用了 |
| `requireVoid` 守卫 | no-op 型 hook 靠"不 proceed"实现拦截；若目标非 void，框架会把 null 当返回值塞回宿主，表现为 NPE / ClassCastException |
| `deoptimize` 开关 | ART 会把小方法内联进调用方，内联副本不经过 hook —— 需要时强制反内联 |
| `ExceptionMode.PROTECTIVE` | hook 体内抛异常时不让宿主进程崩 |

安装失败也会进 `skipped`：目标解析成功但 `module.hook()` 抛了，这是**真丢失**，
不能因为"找到方法了"就报 `skipped=0`。

## ClassResolver 与单轨混合跨版本解析

为了同时兼顾**跨版本可用性**与**宿主反调试 (`libFireEye-rqd.so`) 隔离**，核心功能按三层解析，不保留版本专属 ID 或混淆名表：

1. **Tier 1（天然稳定）**：不依赖混淆符号（`CopyOnWriteArrayList`、`PAGRefreshHeaderView`、`PlayerFreeModeContentViewX`、`PlayerCard#getAds`）。
2. **Tier 2（纯反射签名/布局语义唯一匹配）**：`ClassResolver#findUniqueMethod` / `findUniqueFieldByType` 在稳定宿主类或内部类上按参数/返回/字段类型**唯一匹配**，局部动态布局（如 `PlaylistAiSubmitPromoFeature`）在宿主局部 ViewTree 按固定文案匹配，零 native 依赖。
3. **Tier 3（DexKit 语义发现 + 指纹缓存 + 自检）**：`SymbolResolver` 纳入 `base.apk` 与全部 `splitSourceDirs` 的大小与修改时间戳以及模块版本号作为缓存指纹（`cache/kugouhook.symbols.json`）。仅在宿主/模块首次升级或自检失败（`validateCache`）时加载一次 `libdexkit.so` 跑 43 项窄范围语义查询（定位类、`MethodRef` 与 `FieldRef`），后续冷启动直接走缓存、零 native 加载。所有动态隐藏出的控件 ID 均在首次命中后实时向 `ViewVisibilityGuard` 登记，彻底移除 `0x7f0a...` 资源 ID 与混淆名硬编码。

### 扫描不在启动路径上：`loadCached` / `scanAndCache` 两段式

`onPackageReady` 跑在**主线程、开屏还没画完**的时刻，所以这里**只读缓存，绝不同步扫描**。

这条规矩是被实测事故逼出来的：把 43 项扫描内联在 `onPackageReady` 里时，
真机冷启动 `am start -W` 的 `TotalTime` 从 4.4 秒涨到"不返回"，日志停在
`dexkit loaded via System.loadLibrary` 之后不动。抓 `/proc/<pid>/wchan` 看到
**全部线程都是 `do_freezer_trap`** —— 扫描期间宿主被判后台冻结，主线程上的
native 扫描跟着冻住，直到进程解冻才继续（那次 `install summary` 在 8 分 49 秒后才落盘）。
用户侧看到的就是"卡在开屏，只能手动重启"。

现在的流程（对齐 `ForbidAd4TieBa` 的 `loadCachedIfUsable` / `manualRescanAsync`）：

| 阶段 | 行为 |
|---|---|
| 启动 | `SymbolResolver.loadCached` 校验指纹 + `validateCache`，命中即还原，**不加载 `libdexkit.so`** |
| 未命中 | 符号集记为 `source=pending`，依赖符号的 hook 走 `HookManager` 的 `deferred` 记账（**不计入 `lost`**），`install summary` 打成 `installed=44 skipped=0 deferred=32 (symbol scan pending)` |
| 后台 | `kugouhook-symbol-scan` 守护线程（`MIN_PRIORITY`）跑 `scanAndCache`，实测 `scanMs=4790` |
| 收尾 | **回读缓存确认可复用**后写日志、`log.close()` 落盘，然后发 `getLaunchIntentForPackage` 重启宿主；下一轮直接 `source=cache resolved=43/43` |

两处防回退设计：

- **回读校验**：扫完不直接重启，先用 `loadCached` 确认缓存真能命中，否则跳过重启。
  少了这一步，写盘失败就会变成"每次启动都扫一遍再重启"的死循环。
- **60 秒冷却**：`cache/kugouhook.scan` 记录上次尝试时间，兜住"扫描失败 + 宿主被反复拉起"的扫描风暴。

`dexkit.rescan=1` 现在等价于"故意当作未命中"：本轮不读缓存，走后台扫描 + 重启，
用来在**不重装 APK** 的前提下重跑符号解析。

`ClassResolver` 使用 `ConcurrentHashMap` + `Missing` 哨兵做正负双缓存；`findMethodExactTypes` 用于还原 DexKit 扫描到的精确重载，避免按名字模糊匹配落到错误重载上。

## 目标契约与版本号单一数据源

- `targets/KugouTargets.kt` 统一承载不混淆的宿主稳定锚点常量（以及供 `probes/` 使用的参考常量），core `features/*` 已实现零 `0x7f0a...` ID 与零混淆名分支。
- 模块版本号以 `app/src/main/resources/META-INF/xposed/module.prop` 为唯一源头，`app/build.gradle.kts` 在配置期读取并注入 `defaultConfig` 与 `BuildConfig`，避免两处版本漂移。

## features/：核心主线与判据

前三组（`FeedAdFeature` / `MineBannerFeature` / `SplashAdFeature`）处理广告素材本身，
第四组拆分后的 UI 促销功能（`HomePromoFeature` / `MinePromoFeature` / `PlayerPromoFeature` / `SearchAdFeature`，共用 `ViewVisibilityGuard`）处理"不让你听/不让你用"的会员促销界面。两者的判据相同：
**只切断界面呈现，不动任何业务状态。**

### FeedAdFeature

只 hook `CopyOnWriteArrayList.add(E)`（**单参数**重载）和 `addAll(Collection)`。

为什么只做数据层，见 [REVERSE-NOTES.md 第一节](REVERSE-NOTES.md)。要点：
`getItemCount()` 直接读这个列表，所以在 `add()` 丢弃广告 bean 后，列表长度、
`getDatas()`、绑定下标三者天然自洽，不需要同步任何计数。

**必须只 hook 单参数重载** —— 这是本项目最致命的一个 bug，详见
[REVERSE-NOTES.md 第二节](REVERSE-NOTES.md)。简单说：`add(int, E)` 用单参实现去 hook，
会丢掉 element 并插入 null；而 EventBus 2.x 的订阅表恰好也是 `CopyOnWriteArrayList`，
于是 `Subscription.subscriberMethod` 立刻 NPE，表现为"启动崩、切页崩、滚动崩"三个假暗桩。

广告判定是**双判据**，任一命中即算：

- 类简单名含 `AdBean`（`InnerAdBean`、`CompeteAdBean`）
- 字段 `module` 的字符串含 `_ad`（`module_inner_ad`、`module_ad_banner`）

两条并存是因为它们失效的方式不同：类名随混淆变化，`module` 是服务端下发、跨版本稳定，
但服务端也可能改命名。单用哪一条都会在某次更新后失效。

再加一条保守约束：bean 的包名必须属于 `com.kugou.android.app.newtingtab.bean.`。
这条是为了不误伤宿主其它 `CopyOnWriteArrayList`（首当其冲就是 EventBus 的订阅表）。

`addAll` 单独处理，因为它不经过 `add`：逐条加、跳过广告、返回 true。这里有意写了
`runCatching` 保护 —— 重入自己的 `add` 时如果类型不匹配，宁可退回原逻辑也不能崩。

### MineBannerFeature

`MineAdBannerMainDelegate` 的两个方法：取广告对象的返回 null，接收广告对象的 no-op。
不 proceed 是关键：一旦让原逻辑跑下去，后面就会真的去渲染。

这个类是通过在 `CopyOnWriteArrayList.add` 上观察 `MineAdBannerMainDelegate$c` 反查出来的，
不是靠猜类名 —— 早期把 `MineIndexHeadTopView` 当成目标，那是"最近播放/最近玩过"的 tab，
和广告无关。

### SplashAdFeature

`TMEOperSplashAdListener` 声明的是抽象方法，LSPosed 不能直接 hook。酷狗 20.6.4 的具体分发类是 `ce.f`，它把两个素材成功回调及 `onNoAD` 分发给同一批监听器。

模块按精确参数类型拦截具体类的 `onADFetch` 和 `onADFetchWithResult`。安装前确认 `onNoAD(AdError)` 与 `AdError(int, String)` 都存在。运行时回调 `onNoAD(AdError(204, "no ad"))`，只有回调正常返回才跳过原成功回调；替代回调失败则放行原逻辑，避免静默卡在启动等待。

拦截发生在素材成功回调阶段，**不保证广告网络请求未发出**。

### HomePromoFeature / MinePromoFeature / PlayerPromoFeature / SearchAdFeature

这组由原 `VipPromptHooks` 按页面与业务域拆分而来，和上面三组的性质不同：**它不拦广告，它拦"卖东西"的界面。**

覆盖推荐页顶部运营推广位、会员中心/金币中心卡片、昵称旁会员标、播放队列推广横幅、
自动购买弹窗、迷你播放栏试听提示，以及搜索首页的视频广告位（其中涉及 `View.setVisibility` 守护的规则共用 `ViewVisibilityGuard`）。

推荐页那个槽位（`id=HOME_OPERATION_AD`）值得单独说一句：**它不按文案判断。** 宿主一开始
下发的是「运营商积分兑会员」，后来服务端换成「免费领会员」，词表匹配就漏了。这个槽位本身
就是运营推广位，宿主往里下发什么都是推广，所以只要 tag 是 `HomeUserInfoAdBean` 且文案非空
就隐藏——文案再改也不用跟着改代码。

三条约束决定了它的写法：

1. **跨版本靠结构，不靠控件 ID。** 全部规则统一走「唯一签名 / 全 DEX 唯一字符串 / 稳定字段类型」
   解析，代码里没有按版本号分叉的两套目标。实测（22.0.0）：`resolved=43/43`、
   `installed=86 skipped=0`。
2. **拦的是"呈现"，不是"能力"。** 自动购买弹窗只在它即将弹出时短路，
   试听计时、播放状态、会员权限一律不碰。用户仍然只能按原有权限听歌。
3. **共享容器不能整体隐藏。** 搜索历史那次事故就是教训：`uo_` 同时承载历史、
   快捷入口和广告位，隐藏容器等于删掉用户的历史。现在只跳过广告素材的绑定，
   容器可见性不动。

队列横幅同理：`dyt0` 是队列内容容器，隐藏它会连歌曲列表一起消失；
真正要隐藏的是专用的 `e0`，通过 `QueueListSlidingLayout#I0(boolean)` 定位。

#### 付费强化条：别只藏内容，也别让全局 `setText` 钩子碰它

`FeeStrengthenBarView`（`vip.ui.feeBanner`）在歌单页是 `special.superior.ui.a#W0()`
加进 `ListView` 的**表头**：

```java
LinearLayout f0 = new LinearLayout(ctx);          // 表头容器
list.addHeaderView(f0, null, false);
FeeStrengthenBarView g0 = inflate(R.layout.fee_bar);
f0.addView(g0, new LinearLayout.LayoutParams(-1, SystemUtils.j0(ctx, 30f)));  // 30dp 写死
```

宿主自己的隐藏走 `v1.o0([bar])`，只置 `GONE`。这里有两处必须同时处理，否则界面会留下空带：

1. **全局 `setText` 钩子会误伤条内部容器。** `vip.ui.menuListenPrompt` 挂在
   `TextView#setText` 上，按「免费听歌权益 / 剩余免费听歌时长 / 赚更多时间」认人；
   而歌单这条的跑马灯文案正是「免费听歌权益剩余时长1466:47 … 赚更多时间 >」，
   于是命中的是**条内部的两个内容容器**（`imx0` / `d3v`），被 `registerBadgeId` +
   `hideBadge` 永久钉成 `GONE`，整条只剩 30dp 空壳。现在该钩子命中后先向上看 5 层，
   落在 `FeeStrengthenBarView` 里就直接放过——这个条由 `vip.ui.feeBanner` 整条处理。
2. **`AbsListView` 的表头测量过一次就不再收缩。** 真机实测：把条置 `GONE`、把表头
   `LayoutParams.height` 改成 0，再 `forceLayout()` / `invalidateViews()` /
   `requestLayout()`，`holderMeasured` 仍然是 105px，空带原样留着。
   所以收起动作必须发生在**第一次测量之前**，并且要连 LP 高度一起归零；
   `collapseBarSlot()` 只在父容器 LP 是 `AbsListView.LayoutParams`（即表头/列表项）时
   改高度，避免影响播放页侧栏等非表头场景。

### AutoClaimFeature

这一组和上面所有组都不同：**它不隐藏任何东西，它替用户去领时长。**

「免费听模式」里有个「点击浏览 N 秒领时长」的日任务。正常流程是点进广告 → 等 5 秒 →
SDK 回调 → 宿主发奖。这条链路上的 5 秒门槛全在 H5 的 JS 里，Java 侧一个 hook 点都没有
（详见 [REVERSE-NOTES.md](REVERSE-NOTES.md) 的「免费听领时长」一节）。

但**发奖那一刻的调用是纯 Java 的**：`we5.i#k`，一个 15 参数的静态方法，在整个宿主里
只有一个调用方（`StrenDialogPlayAdVideoManager$n:49`）。所以做法不是"跳过广告"，
而是**根本不进广告**，直接调宿主自己的发奖方法：

```kotlin
we5.i#k("", "", taskId, 0, 1, 0, extJson, "", 0L, uuid, "02", 0L, 36L, false, null)
```

关键点在 `p34`（第 7 个参数 `extJson`）。`we5\i.java:424-433`：

```java
if (TextUtils.isEmpty(p34)) {
    // ...走正常算法，最后算出 v1_7，并写 auth_sign
    v12_3.put("auth_sign", MD5(kugouid + v1_7 + <宿主内置盐值>));
} else {
    JSONObject v1_9 = new JSONObject(p34);
    v5_1 = v1_9.optInt("seconds");          // ← seconds 由调用方给
    // 把所有 key 原样 put 进请求体
    v1_7 = v5_1;
}
```

也就是说 `extJson` 非空时，`seconds` 直接取我们给的值，**`auth_sign` 这个分支根本不写**。
服务端只做 `s_seconds < c_seconds` 的上限校验，不管我们是不是真的浏览了 5 秒。

`p31`（`extraSeconds`）必须给 0。`we5\i.java:265-309` 里 `(p31 & 1/2/4)` 会分别追加
ClickIncentive / DownloadIncentive / LandingPageIncentive 的加成，那是"真的点了广告"
才该拿的，这里不该伪造。

**策略是按需补，不是能领就领。** 唯一的硬约束是次数（服务端 `usedTimes` vs `number=10`），
每次请求固定消耗 1 次，与报多少秒无关。所以"能领就领"等于一开机就把当天额度烧光。
现在的逻辑是：

- 剩余时长 **< 900s（15min）** 才动手，补多少由候选任务自己决定（见下）；
- 一个枯水期只补一次，补完剩余变正，阈值自然不再触发；
- 失败冷却 3 分钟；`canShow != 1` 或 `usedTimes >= number` 直接停手。

#### 阈值和冷却的取值是互相约束的

这两个常量不能各自拍脑袋，必须同时满足两条：

1. **阈值 > 冷却**。任务全被拒时进冷却，若阈值 <= 冷却时长，冷却跑完剩余时长
   已经归零，一次重试窗口都没有。曾经是 600s 阈值配 600s 冷却，正好踩中。
2. **阈值 < 最小可发放量 1800s**。阈值若 >= 1800，刚补完就又低于阈值，
   会每轮触发、每轮消耗一次当日次数。

现在取 900s 阈值 / 180s 冷却，落在 `(180, 1800)` 区间内，两头都留了余量。
补得早不浪费次数：上限 10 × 1800s = 18000s = 5h 就是天花板，阈值只影响何时用完。

#### 申请多少秒：跟着候选任务走，没有全局常量

`max_seconds` **不是全局常量，就是该任务卡自己的 `seconds`**。实测：

| 任务 | 卡片 `seconds` | 报多少 | 实得 | `issued_detail` |
|---|---|---|---|---|
| `HomePageIconRedDot` | 1800 | 10800 | 1800 | `c_seconds > max_seconds` |
| `ImportPlaylist` | 86400 | 86400 | 86400 | `s_seconds == c_seconds` |
| `pushtips`（`task_type=5`, `level=4`） | 1800 | 7200 | 7200 | `stepped_duration cal res 7200` |

所以报得比卡片标称更多纯属无效。早先那个 `CLAIM_SECONDS = 10800` 常量已经删掉，
现在 `asked` 由 `expectedSeconds()` 按候选任务算出：单值任务取卡片 `seconds`，
阶梯任务按 `stepDuration` 累加 `STEPPED_LEVEL` 步，`task_type == 3`（h5_task）按
`DYNAMIC_ASK_SECONDS`(86400) 报——**这张表里"不超过卡片"的规律对 h5_task 不成立**，
它的卡片 `seconds` 只是显示值，服务端不封顶（见下）。

**剩余时长不能用 `RewardAdFreeListenTimeManager#g()`。** 它的 `a` 字段只在 `o()` 里赋值，
领取之后不会重算，会一直停在旧值上，导致"刚补完又立刻判定该补"。这里改用发奖资格响应里的
`authLeftSeconds`（服务端算好的剩余秒数），缓存后按 `SystemClock.elapsedRealtime()`
自然衰减，不依赖服务器与手机的时钟对齐。

**`tasks_id` 数组必须每次重建。** `we5.i#e(p4, p5)` 在 `p5` 为 true 时会**原地**
`put` 14 个额外 id（`we5\i.java:14-29`），复用同一个 `JSONArray` 会让它每次刷新都变长。
代码里只快照 `List<String>`，每次 new 一个新的数组。

驱动方式是独立的 daemon 线程，不用 `Handler` / `Timer` —— 宿主会抢主 Looper
（`com.kugou.snow.LooperThreadThief.snowLoop`），任何依赖主线程时序的设计都不稳。
线程通过 `HookManager.onTeardown` 绑定生命周期，在 `onHotReloading` 时立即置位停止并中断退出，避免热重载残留后台线程。

#### 任务选择：不要用任务表字段卡领取流程

这里连着栽了两次，都是同一个毛病 —— **拿任务卡片自己的显示状态去卡整个领取流程**：

1. 先按 `task_type == 3` 挑。11-30 那天能领的 7 个任务全是 `task_type == 1`，一个都挑不出来。
2. 改成按 `total_number > used_times` 挑。当天那批任务 `total_number` 全是 0，照样挑不出来。

回查才看清楚：

- `task_type` 在 `p34` 非空分支里**只被写进请求体做统计**（`we5\i.java:219-232`），
  代码根本不按它分支，秒数完全由调用方传入；
- `total_number` 管的是"那张任务卡片还能不能点"，和能不能调发奖 API 是两件事；
- 真正决定能不能领的只有服务端的 `canShow` 与 `usedTimes`/`number`，这两个
  `evaluate()` 本来就在判。

所以第一版改成了「不做任何可用性判断，给一个像样的 id 就行」。

#### 20.8.8 推翻了「`task_type` 不参与分支」

上面那个结论在 20.6.4 成立，**20.8.8 起不成立**。`pk5\i.java:246-290`：

```java
if (v0_15 != 5) { v7_15 = ...recordManager.d1(p32); }   // 单值：卡片自己的 seconds
else           { v7_15 = qk5.r.b(p34); ... }            // 阶梯：stepDuration 累加
```

于是「不用 `task_type`」导致排到 `task_type=1` 的任务、走单值分支、只发 1800，
而阶梯任务 `level=4` 能发 7200。排序依据因此从「任务表顺序」改成**预期实发量**。

这不是回到"用显示字段卡流程"：`task_type` 是客户端真正会分支的字段，
和 `entrance_id`（卡片入口）、`total_number`（卡片可点性）性质不同。
判断"能不能领"仍然只认 `canShow` 与 `usedTimes`/`number`。

#### 仍然不要用 `entrance_id` 排序

中间还插过一次 `sortedByDescending { entrance_id != 0 }`，本意是"优先真入口任务"。
20.8.8 上它把 `VIPSongNumTask`（`entrance_id=60`）顶到第一位，而服务端不认这个 id。
`entrance_id` 描述的是卡片从哪进来，和能不能领无关。

#### `task_type == 3` 报 86400，并作为 `ImportPlaylist` 的下位

h5_task（`task_type == 3`）是唯一一条服务端不按卡片封顶的任务：卡片写 1800，报 86400
就发 86400（2026-12-12 实测，`issued_detail` 首段 `dynamic task`）。它稀缺——`total_number=1`，
用完回 `30031`。

因此 `expectedSeconds()` 把它算成 86400，与 `ImportPlaylist` 并列；并列时用
`thenBy { if (it.taskType == TASK_TYPE_DYNAMIC) 1 else 0 }` 把稀缺的压到后面：

```
top=ImportPlaylist(1/86400s),RecommendationFreeDialog(3/86400s),pushtips(5/6000s)
```

日常一天只需要一次 24 h（`ImportPlaylist` 一次就够），动态任务真正的价值是**下位**：
歌单页那套 19 条任务表里没有 `ImportPlaylist`，`ImportPlaylist` 被拒（`30028`）时也需要替身。
这里是排序，不是"用显示字段卡流程"——`expectedSeconds` 只决定尝试顺序，
能不能领仍然由 `canShow` 与 `usedTimes`/`number` 判。

#### 候选池必须累积，不能跟着宿主的请求缩水

宿主不同入口请求 qualification 时带的 id 数组不同：

```
首页那套：... "Playicon","ImportPlaylist","ScorepageTask" ...    → 58 条，含 ImportPlaylist(86400s)
详情页套：["DetailPageViewtask","Surprisetask","Limitedtask", ...] → 19 条，不含
```

早期实现把「最近一次宿主请求的 id 数组」当作刷新入参。宿主切到详情页那套之后，
刷新也只问那 10 个 id，`ImportPlaylist` 就从候选池消失 —— 看起来像服务端下架，
实际是自己把候选集缩掉了。现在用 `seenTaskIds` 做**只增不减的并集**。

#### 调试开关

| flag | 作用 |
|---|---|
| `reward.forceClaim=1` | 忽略剩余时长阈值，立刻补一次。**每次进程只放行一次** |
| `reward.forceTask=<id>` | 只试指定 taskId；查不到就跳过并报警，不伪造类型 |

`forceClaim` 的一次性闸门是必须的：补完会 `refreshQualification`，进而
`captureQualification` 触发 `wakeUp` 叫醒下一轮，没有闸门就会自己喂自己、
连续提交把当天次数打光（实测连发过两次）。

`forceTask` 早期在查不到 id 时兜底成 `TaskCandidate(forced, 1, 0)`，把指定任务
伪造成单值任务提交。这条兜底制造过「阶梯任务退化成 1800」的假象，已删除。

#### 剩余时长为 0 不等于"没开通"

时长耗尽后服务端下发的是 `authExpiredTime=0, authLeftSeconds=0`。早期版本拿
`authExpiredTime` 是否为真实时间戳来判断"用户有没有开通免费听"，结果**恰好把
"时长空了、正需要补"这一种情况排除掉了**，比不判还糟。免费听是每次领来的临时额度，
用完天然归零，所以现在只判 `authLeftSeconds`。

#### 倒计时不能卡（已评估，不做）

UI 上的倒计时是 `RewardAdFreeListenTimeManager#g()`：

```java
long now = SystemUtils.e0() / 1000;
return this.a <= 0 ? 0 : (this.a - now);
```

三处调用方全都只做展示：`ye5.k#F0`（埋点，`g() <= 0` 记 `"0"`）、
`RewardAdFreeListenTimeManager$h`（刷新文本）、`PlayerFreeModeContentViewX#p0/i0`（绘制）。

**播放鉴权不经过它**，走的是另一条链：

```
k0#o1(KGMusicWrapper)
  └─ ye5.f.a(openTime)  →  ye5.f.b(openTime, ye5.g.a)
        return (now >= openTime - ye5.g.a) ? 0 : 1;   // 0 = 过期
  └─ FeeLimitedUtils.r(music, false)                  // 按 mixId 的播放次数限流
```

`openTime` 来自服务端下发的 `userAuthorization` 字符串，比较用的是**手机本地时钟**。

所以卡住 `g()` 只会让屏幕上的数字不动，权限一秒都不会延长 —— 这是一条无效的路。
真正能放行的是让 `ye5.f.b()` 恒真，但那是**替换授权判定本身**：它不仅影响领时长，
还会让 `k0#o1` 的 `checkClearAuth` 分支跳过 `FeeLimitedUtils.s(p9)` 的限流上报，
造成客户端行为与服务端账目不一致。**不做。**

正确的做法仍是补时长：每一秒都是服务端真发的额度，服务端侧的账是平的。

### VideoVipCardFeature（福利页「看视频必领1天会员」, taskid=2238）

与免费听时长无关，是宿主的「音乐符号」任务体系，由福利 Tab 的 Hippy 卡片（bundle 281）驱动：
卡片状态来自 `musicsymbol/v1/system/profile` 的 `states`，但 22.0.2 起该列表里不再包含 2238，
仅任务表 `task[]` 里保留定义（`name` 字段 + 跳 miniapp 的 `audio_popup_link?taskid=2238`），
所以**不能靠列表判断 2238 今天是否已完成**（实测 12-30 用户已领过，profile 里仍无 2238 状态）。

| 步骤 | 宿主调用 | 说明 |
|---|---|---|
| 提交进度 | `v72.a#g(long uid, JSONObject)` → 22.0.2 `l32.a#g` | 与 Hippy `CmdModule.callCmd(1079)` 最终调的是同一方法；宿主自己补 `user_label` 与按秒的 `ticket`，POST `musicsymbol/v1/task/submit` |
| 兑换到账 | `x20.a` → 22.0.2 `z00.a`，经 `s(req)` 得 rx.Observable | 反射构造 `a$c`（int=gift_id、long=coins、String from="client"），POST `gift/excharge`；请求体只有 `gift_id` + `coins` |

- **符号**：提交方法按字符串 `support_more_count` 定位（全 DEX 唯一，22009/22029 都是）；
  兑换协议类按 URL `gateway.kugou.com/mstc/musicsymbol/v1/gift/excharge` 定位（只被协议类的 `c()` 引用）。
  两者在 `ResolvedSymbols`（`videoVipSubmitMethod` / `videoVipExchangeClass`，SCHEMA_VERSION=16）。
- **流程**（`VideoVipCardFeature`，与免费听时长共用 `reward.autoClaim` 总开关，默认关）：守护线程 `KugouVideoVipWatch`
  每 10 分钟 tick 一次（首个 tick 20s 后）。每 tick：取 uid（`LoginHelper.h().o()` 的 long 字段）→
  直调提交流程直到 `data.state.done_count` 到 5/5（每次间隔 1.2s 以跨过整秒换 ticket；实测同一秒
  重复提交 ticket 相同会被静默忽略、status=1 但无 data）→ 从 `data.awards.detail.extra_gift`
  取 `gift_id`/`coins` → 反射调兑换协议 → 订阅 rx，等到 `isSuccess()==true` 且内层 int 字段==1。
- **失败语义**：提交返回 50003「已到达领取上限」= 当日 5 次额度已满/不可再做 → 标记今日完成不再重试；
  兑换返回 61016「兑换个数限制」→ 同样标记今日完成。两者都只在本地去重（进程内日期串）。
- **依赖**：rx 类（`rx.Observable` / `rx.functions.Action1`）与宿主协议类均为运行期反射，编译期不引依赖。
- **诊断开关** `reward.videoVip.exchange=3518:5000`：跳过提交、直接调一次兑换协议，用于单独验证兑换通路（不消耗当日提交次数；验完记得删掉该行）。

### 首页顶部栏目：用户已自定义时不被服务端推送覆盖

`HomeTabCustomGuardFeature`（`id=home-tab-custom-guard`）用两道闸拦住服务端对首页顶部栏目的写入。

**一、纯筛选函数 `s0.b(List, boolean)`（hook `home.tabCustomGuard`，DexKit 第 43 个符号 `tabCustomTabsFilterMethod`）**

`TingTabManager.R1(TingTabResponse)` 的 v20 分支把响应栏目 `v0_4` 和 `p2()`（`c1() || F0()`：用户改过栏目
或迁移过自定义标记）交给 `s0.b(tabList, customized)`。宿主自己的语义是「已自定义且响应没有 custom 栏目 →
返回空」，但只要响应带了 `is_custom=1` 的栏目，`s0.b` 就无视 customized 直接返回它，走
`response_custom` → `c2` → `S1` → `w1` → `Z1("full_config_save")` 覆盖 `user_ting_tag` 并写回 g/i。
20.9.4 实测：在设置里隐藏过的「短剧」（id 981，`is_custom=1`）在下拉刷新后被首页 KingKong 聚合响应里的
`tingTabResponse` 列表 `[推荐 703, K歌 989, 短剧 981]` 重新写回 `user_ting_tag`
（`getFilesDir()/tag_file_v20_v2/-1996000067`）。

hook 只在第二参 `customized=true` 且原函数结果非空时返回空 `ArrayList`，让 R1 不走 `response_custom` 而落到
它自己的 `defer_to_full_config`。`customized=false` 的用户原样 proceed；响应本身没有 custom 栏目时结果本来就是空。

**二、合并落盘入口 `c2(List, boolean, List, boolean)`（hook `home.tabCustomGuard.apply`，纯反射）**

22.0.0 实测 `defer_to_full_config` 并不等于不落盘：R1 随后仍走
`d2(a, fullList, false, null, 0, 2, null)`（默认参数 2 → `c2(fullList, true, null, false)`）→ `S1` →
`w1(fullList, Q(), n0(), p2())` → `Z1("full_config_save")`。`w1` 的已自定义分支虽然以本地 `i` 为底，
还会把 `p9` 中 `status==1`、既不在 `p10=Q()`（本地全量缓存 f）、也不在结果里的栏目按 `sort-1` 插回。
启动时服务端新推的栏目（如「年报」518003、更早的「福利」1001）不在前一天持久化的全量缓存里，于是被插回
`i` 并经 `Z1` 写进 `user_ting_tag`；同一进程里 `f` 已被这轮响应更新后，再刷新就看不到它「再次被加」了。
22.0.0 日志（`skipped 3`@12-20 15:02 与 `skipped 4`@12-22 20:33）说明第一道闸当时已生效，g/i 仍是被这条
合并路径改写的。

第二道闸按「`com.kugou.android.app.tabting.x.manager.TingTabManager` 类内唯一的实例方法，
`void (List, boolean, List, boolean)`」反射定位 `c2`（不看宿主版本号、不写混淆方法名），并反射取
`p2()Z`。hook 只在「第二参 `fromResponse=true`（R1 经默认参数的应用路径）且 `p2()` 为真（用户已自定义）」
时短路返回、不调用原方法；`customized=false` 的新用户原样收到服务端默认栏目；「恢复默认」`Q1()` 经 `d2`
传的第二参是 `false`，照常走原逻辑；用户自己在设置页的增删走 `f2/g2 → e2 → Z1`，不经过 `c2`。
这道闸是纯反射，不依赖 DexKit 符号：宿主升级后首启 `symbols: source=pending` 的符号扫描期间也已安装，
不受服务端推送时机（启动阶段、时间不确定）影响。找不到 `c2`/`p2` 时按普通丢失记账并 fail-open。

符号定位：第 43 个 DexKit 符号 `tabCustomTabsFilterMethod` 按「`...tabting.x.manager` 包内唯一
`(List, boolean) → List` 的静态方法」匹配（全 APK 同签名 26 个，包内 1 个；20.9.2 / 20.9.4 / 22.0.0
都是 `s0#b`，全 DEX 只有 `TingTabManager.R1` 调用它）。20.6.4 / 20.8.8 的 TingTab 结构不同、没有这个方法，
解析不到就不装，其余项照常。`SCHEMA_VERSION = 13`，符号清单 44 项（`c2` 闸门不进 DexKit 清单；新增第 44 项 `vipOverdueDialogShowMethod`）。
22.0.0 实测 `hooks installed=86 skipped=0`。已知代价：自定义用户的这条响应不再刷新本地全量列表 `f`。

## 观测探针

`UiProbeFeature` / `RewardProbeFeature` / `BrowseProbeFeature` 只打印不动作，
由 `cache/kugouhook.flags` 里的 `ui.probe` / `ui.probe.text` / `ui.probe.id` / `reward.probe` 控制。
它们的存在是为了"先在日志里看清真实调用，再决定拦哪一处"，而不是靠反编译猜类名：

- 其中 `ui.probe.text=关键词,...` 与 `ui.probe.id=0x...,0x...` 支持**不重编译 APK** 就在运行期动态盯住任意文案写入（`TextView#setText`）、布局展开（`LayoutInflater#inflate`）与显隐切换（`View#setVisibility`）。
- 对于已打开页面的实时 UI 树排查与副作用试错（`uiautomator dump` 在播放页动效下常失败），配合仓库外 `G:\hook_test\frida` 的 `attach` 态脚本（`dump_views.js` / `trace_ui.js` / `try_hide.js`）做现场定位，再用 `rust_ASC` 提炼跨版本唯一锚点落入 Kotlin，而 `UiProbeFeature` 负责冷启动早期链路和无 Frida 环境的兜底观测。

原 `BrowseTaskHooks` 是一条**已验证失效**的路（hook TME SDK 的 `com.qq.e.comm.plugin.util.bu#b(long)`，
而实际 5 秒门槛在 H5/GDT 侧，实机命中数恒为 0）。该无效代码已从运行时移除，结论留档于此，
避免以后有人再走一遍。

**探针自身的截断会骗人。** `RewardProbeFeature` 原先只打印任务表的前 20 条
（`MAX_TASKS`），而 11-30 那天真实任务有 **52** 条、可领的有 7 条且都排在 20 之后。
只看日志会得出"今天没有可领任务"的错误结论 —— 这个误判直接导致了上文的 `task_type` 事故。
写探针时要记住，**截断的输出不能用来下"没有"的结论**。

### 探针默认输出量

探针全量输出会淹掉日志：实测一次会话 350 行里有 165 行（47%）来自两个探针，
其中 `RewardAdFreeListenRecordManager#L0` 一个方法就占 99 行（播放页刷新时每秒调几十次），
一次 qualification 打整张 58 条任务表占 66 行。现在的默认行为：

| 探针 | 默认 | 全量开关 |
|---|---|---|
| `reward.stepDuration` | 只在返回值**变化**时打一行 | — |
| `reward.task` | 只打大额任务（`seconds > 3600`）与一行汇总 | `reward.probeFull=1` |

汇总行形如 `probe reward.task count=58 notable=ImportPlaylist=86400s`。

### DEBUG 默认不落文件

`ModuleLog.debug()` 每条都 `flush()` 落盘，而 DEBUG 里有大量每轮触发的内容
（feature 计时等），全量落文件会让日志无上限增长 —— 实测一次会话到 2.9 MB。
现在 `debug()` 只进框架日志与 logcat，需要留档时设 `log.debug=1`。

## 广告位总表：19 / 20 个位置名

这些字符串来自宿主自己登记的广告位清单，是"还有哪些位置"最可靠的参照，比翻代码猜要准确。
定位方式是读登记类的私有构造函数里的 `this.g("...")` 序列。

**登记表本身会漂移，两个版本的位数不同：**

| 宿主版本 | 登记类 | 位数 |
|---|---|---|
| 20.6.4 / `20649` | `q8.d`（`com.kugou.android.ads.ownads` 下） | 19 |
| 20.8.8 / `20889` | `ba.d` | **20** |
| 22.0.0 / `22009` | `u8.d` | 登记表候选（`REGISTRY_CANDIDATES`） |

- 20.8.8 新增 `home_kingkong`、`mine_link`
- 20.8.8 **移除** `mine_page_under_tab_banner`（20.6.4 有、20.8.8 没有）

所以拿旧版本的位表去当前宿主上对照会漏项。下面这张表以 20.8.8 为基线，20.6.4 特有的
`mine_page_under_tab_banner` 单列在最后并标注。

类名是混淆的、逐版本变，但 `SlotProbeFeature` **不按版本号挑类**：它按
`KugouTargets.AdSlots.REGISTRY_CANDIDATES`（新→旧）逐个 `findClass`，试到能解析为止。
这是探针专用路径，试不出来只是这个探针不出数；真要加候选也只是加一行字符串，
不用再回代码里写版本判断。

### 覆盖状态

| 位置名 | 中文含义 | 模块状态 |
|---|---|---|
| `home_card` | 首页推荐流卡片 | ✅ `FeedAdFeature` 数据层过滤 |
| `mine_page_top_banner` | 「我的」页顶部 banner | ✅ `MineBannerFeature` |
| `home_userinfo_bar` | 推荐页运营推广位 | ✅ `HomePromoFeature`（按槽位判断） |
| `search_banner` | 搜索首页 banner | ✅ `SearchAdFeature` |
| `mobile_live` | 播放页 live 卡片 | ✅ `PlayerAdFeature` |
| `home_mstc_icon` | 首页动态图标 | ✅ `HomePromoFeature` |
| `home_kingkong` | 首页金刚区广告（仅 20.8.8 登记） | ✅ `HomeExtraAdSlotsFeature`（清空 `home_kingkong` 数据列表） |
| `mine_link` | 「我的」页运营链接（仅 20.8.8 登记） | ✅ `MineExtraAdSlotsFeature`（跳过请求并回调 `onLoadFailed()`） |
| `home_op_list` | 首页歌单位 | ✅ `HomeExtraAdSlotsFeature`（`SpecialRecProtocol$e#b` 返回空列表） |
| `task_center_entrance` | 任务中心入口 | ✅ `MineExtraAdSlotsFeature`（传入 `null` 结果走默认空态 `DeaultText` 兜底，防 NPE） |
| `multi_page_pendant` | 多页挂件 | ✅ `PopupAndPendantAdFeature`（阻断 `HomePendantManager` 请求与展示） |
| `multi_page_pendant_playbar_pet` | 播放栏宠物挂件 | ✅ `PopupAndPendantAdFeature`（拦宠物分发、`TaskCenterPetView#B` 及播放页挂件加载） |
| `play_banner` | 播放页横幅 | ✅ `PlayerExtraSlotsFeature`（`getPlay_banner()` 返回 null） |
| `playpage_link` | 播放页链接卡 | ✅ `PlayerExtraSlotsFeature`（`getPlaypage_link()` 返回 null） |
| `play_card` | 播放页卡片 | ✅ `PlayerAdFeature` |
| `play_top_bubble` | 播放页顶部气泡 | ✅ `PlayerAdFeature` |
| `comment_flow` | 评论流广告 | ✅ `CommentAdFeature` |
| `singer_page_banner` | 歌手页 banner | ✅ `SingerPageBannerFeature`（清空 `ads`，保留听歌记录页） |
| `mobile_window` | 全屏弹窗广告 | ✅ `PopupAndPendantAdFeature`（`MobileWindowResult#getAds()` 返回空列表） |
| `mobile_bottom_tab` | 底部 tab 广告 | ✅ `HomeExtraAdSlotsFeature`（关闭 `isCanShowTab` 并置空网赚/VIP tab 配置） |
| `mine_page_under_tab_banner` | 「我的」页 tab 下 banner | 仅 20.6.4 登记，20.8.8 已移除；未处理 |

### 不在登记表里的运营位

登记表只收广告位，**运营位不在里面**，从这张表出发永远找不到它们。已处理四条：

| 界面 | 锚点 | 模块状态 |
|---|---|---|
| 首页听书卡标题右侧「超值开通即享畅听」 | `ProgramBean#canShowLBookVipEntrance(ProgramBean)` | ✅ `LBookCardPromoFeature` |
| 首页 / 我的 昵称右侧「靓」徽标 | `VanityNumberGuideAnimationView` 的两个图片加载方法 | ✅ `VanityNumberGuideFeature` |
| 「我的」页免费听卡（免费听 / 剩余分钟 / 进度 / 查看详情） | `mine.tile.h#Sa(h$e)` → 卡片根 `id/czy0` | ✅ `MineFreeListenCardFeature` |
| 歌单详情页「歌单品味不错，用AI工具投稿赚赏金」 | 未混淆类 `BannerRewardView#a(View, Playlist, int, RewardActionListener)` 前置改传 `count = 0` | ✅ `PlaylistAiSubmitPromoFeature` |
| 首页推荐卡标题右侧「▶ 免费听」 | `TingRecCardHeaderLayout#F()` + `ViewVisibilityGuard` 文本条件守护 | ✅ `HomeFreeListenButtonFeature` |
| 迷你播放栏顶部全套推广条 | `vip.contact.a` 类字符串字段识别 `VipPlayBarContactContainer` / `VipDiscoveryPlayPageBarContactContainer` | ✅ `MiniBarContactFeature` |
| 播放页进度条下方引导槽位 | `CtrlTextEntryHostView` `(Any, Function0, Function0) -> void`（`a`/`g`）置 `GONE` | ✅ `PlayerCtrlTextEntryFeature` |
| 播放页底部 `PlayerListenPanel` 开屏上移动作 | `PlayerListenPanel#setPanelStatus(...)` 拦展示态、置 `GONE` 并跳过动画 | ✅ `PlayerPromoFeature` |
| 播放页歌手/歌曲勋章星环弹窗 | `he0.a#K()` / `ib0.a#K()`（锚点 `"isShow 未打开播放页，不显示"`）返回 `false` | ✅ `PlayerPromoFeature` |
| 「我喜欢」「最近播放」顶部轮播条（VIP 空框 / AIK / 红心雷达 / 蓝宠唤醒） | 20.8.8 `pe2.d1#t(List)` 传入空列表 + `pe2.i2#a()` 关 AB；20.6.4 `w92.f#a` 跳过挂载 | ✅ `FavBannerCarouselFeature` |
| 歌单详情页「AI智能推荐相似歌曲 / 去听听」横条 | 未混淆类 `AiRecUtil#n(boolean)` 唯一 `(boolean) -> boolean` 签名返回 `false` | ✅ `PlaylistAiRecommendFeature` |
| 首页下拉刷新「推荐内容免费听」提示条 | `KG11RefreshingLoadingView#showMessageTip` / `TingRecPullToLoadView#c` / `TingRecPullToRefreshRecyclerView` 按文案拦截并使 `onDelayCompleting` 返回 `0L` | ✅ `HomeRefreshTipFeature` |
| 听书播放页左上角「限时会员优惠」胶囊 | `PlayerLBookVipOverdueTopGuideButtonView#setVisibility(int)` 强制改写为 `GONE` | ✅ `PlayerPromoFeature` |
| 听书播放页中部「体验全新听书音效」引导条 | `PlayerTopViewDelegate` 唯一 `(boolean, String, boolean) -> void`（`#H`）按文案跳过，保留正常音效标签 | ✅ `PlayerPromoFeature` |
| 听书播放页右侧「仅需￥1」黄皮 VIP 按钮 | 全 APK 唯一使用的 `GlowImageView#onAttachedToWindow()` 向上 3 层定位外层 `LinearLayout` 并交由 `ViewVisibilityGuard` 固定为 `GONE` | ✅ `PlayerPromoFeature` |
| 本地歌曲 / 下载管理 / 已下载 / 失效歌曲 5 页 VIP 到期与续费提醒条 | 未混淆类 `EncryptSongBarDelegate#C()`（`20.6.4`–`22.0.0` 同名）返回 `false`，走宿主 `J(false)` 隐藏分支 | ✅ `PlayerPromoFeature` |
| 歌曲「…」更多操作弹窗 VIP 促销条（如「老用户专享，3个月VIP仅18元 / 前往开通」） | `ListMoreDialog` 唯一 `() -> LinearLayout`（`f0`）在 `show()` 前后登记至 `ViewVisibilityGuard` 置 `GONE` | ✅ `PlayerPromoFeature` |
| 「正在下载」页 VIP 下载加速提醒/到期条（11 种文案） | 未混淆类 `DownLoadingVipBar#c()`（`20.6.4`–`22.0.0` 同名）直接置 `GONE` 并交由 `ViewVisibilityGuard` 守护 | ✅ `PlayerPromoFeature` |
| 全局 VIP 到期/即将到期/续费弹窗（含「TOP1歌曲 / 豪华VIP剩1天 / 今日专享优惠」`n83.d`、H5 `D-9` 等） | 锚点 `"showOverdueDialog navigationH5ShowStatus show"` 定位 `useraccount.g0#T(Context, q0)`（`h0#Q`）跳过展示 | ✅ `PopupAndPendantAdFeature` |

「首页听书卡开通入口」的文案由服务端下发（`{vip_price}` 还会被拆成三段写进 `ext1`/`ext1+1`/`ext1+2`），
整包搜文案一无所获，只能从控件 id 反查祖先链再上溯唯一调用点；`ProgramBean#canShowLBookVipEntrance`
签名在 20.6.4 与 20.8.8 上完全一致，返回 false 即走宿主自带隐藏分支。

「靓号引导徽标」的代码名叫 `VanityNumber`（不是 `fancy`/`lianghao`），20.6.4 里整个
`com.kugou.common.useraccount.widget.VanityNumber*` 包都不存在，是 20.8.8 新增的。
首页 `QuickItemViewBinder$QuickItemViewHolder#E6` 与「我的」页 `lv.eg#M` 各自调
`ot0.g$a#a(View,long)` 建同一个 `ot0.g`（`VanityNumberGuideContact`）容器，
容器里放的就是布局预置的 `id/i_m1` 那个视图，所以拦视图自己一处覆盖两页。详见
[DEVICE-VERIFICATION.md](DEVICE-VERIFICATION.md)。

### 第三类载体：H5 侧栏（视图树里根本没有这些控件）

`activity.kugou.com/sidebar/v-<build>/index.html` 是播放页右滑出来的「听歌回忆」页，
整页是一个 React 打包的 H5，装在 **X5/TBS** 的 `com.kugou.common.widget.BaseWebView` 里。
判别特征很硬：`dump_views` 按文案全文匹配命中 **0**，`uiautomator` 也只抓到底层播放页；
而 `BaseWebView` 继承的是 `com.tencent.smtt.sdk.WebView`——**不是** `android.webkit.WebView`
的子类（FrameLayout 体系），且 `getWebView()` / `evaluateJavascript()` 必须在主线程调用。

已处理：`SidebarWebPromoFeature`。不再对全局 `WebView#loadUrl` 盲等 1200ms，而是直接挂在专用宿主
`PlayerLeftSlideWebFragment`（20.6.4 无此类）的两个生命周期入口：
- `onPageFinishedSendApm()`：H5 文档加载就绪时由 `@JavascriptInterface JavaWebExternal#processHTML` 线程触发，切回主线程注入；
- `onPageSelectedAfterAnimation(MenuCard, int, int)`：侧栏滑开（`arg2 == 0`）时幂等补注，兜住弱网延迟就绪与切歌后重刷。

注入内容采用「声明式 `<style>` 优先 + 合并 `MutationObserver` 按文案兜底」，按**文案与组件名前缀**
（不写死带打包哈希的完整类名，如 `SongMemoryCard_card__2TZmJ`）隐藏：

| 界面 | 隐藏范围 |
|---|---|
| 「歌曲权益推荐」标题 | 两个变体各一个类名前缀：`SongMemoryCard_sectionLabel`（有回忆统计时）/ `SongMemoryCard_heroTitle`（只剩权益时），再用文本确认 |
| 权益三行 | `<style>` 声明 `[data-module="sound_quality_effect"]` 首帧隐藏（不依赖行数与顺序） |
| 权益块空壳 | 不用 `getBoundingClientRect()`（避免强制回流与慢网下误藏），仅在确认卡片内清除了推广块且其余子节点无可见文本时可逆折叠 `[data-module="song_memory"]` |
| 「N 倍加速」药丸 | `<style>` 声明 `[class*="UserListenCard_svipPill"]` 首帧隐藏，动态文案兜底正则 `/^\d+(?:\.\d+)?倍加速$/` → 最近的 `role="button"` |
| 用户名旁 VIP 徽标 | 图片无文字：`<style>` 隐藏 `[class*="UserListenCard_vipIconWrap"]` 与 `img[alt="VIP"]` 并向上藏外层 `role="button"` |
| 「单曲购买 / 去购买」 | 藏它所在的 `section`（`SingerMemoryCard` 内） |

注入脚本通过 `window.__kgSidebarPromo` 去重，观察者按 `{ childList: true, subtree: true, characterData: true }`
以 120ms 合并触发（不再使用 60 秒 `setInterval` 轮询），并在 `pagehide` 时断开释放。

页面由服务端 `switchConfig` 的 21 个开关驱动，与本组规则直接相关的四个：
`showSongBenefits`（权益块）、`showUserSpeedBtn`（加速药丸）、`showUserVip`（VIP 徽标）、
`showSongMemoryBlock`（决定标题是 sectionLabel 还是 heroTitle 变体）。
开关为 false 时对应 DOM 不存在，隐藏函数空转，不会误伤。

**这类位置不能用 hook 解决**，也不能靠 `try_hide.js` 试验父节点——DOM 不在 View 树里。
判断"是不是 H5"的办法：`dump_views -a text=<页面上的独有文案>` 命中 0，
同时窗口里能找到一个 `BaseWebView` 铺满该区域。

### 请求侧：不要在这些地方拦

排查时评估过两条"一处拦全部"的思路，**都不成立**，记在这里避免以后重走：

1. **`h8.a`（广告请求构造器）** —— 30 个方法各返回一个 `retrofit2.Call`。在这里返回
   失败或 null，宿主拿到的是"请求失败"而不是"没有广告"，界面会留空白占位甚至崩，
   与 `FeedAdFeature` 头注释里那次"布局中途改列表"属于同类错误。
2. **`q8.d.i(posName)`（`own_ads` 字段）** —— 一开始误以为它声明"我要哪些广告位"，
   读 `q8.e#b`/`c` 才发现它是**上报曝光/点击/关闭次数**的统计结构
   （`count` / `total_count` / `click` / `close`）。清空它只会让服务端认为这些位从未
   曝光过，可能触发更频繁的推送。**效果与预期相反。**
3. **广告 SDK 初始化层**（`TMEAds#init` / `GDTADManager#initWith`）—— 见下节。

结论：20.6.4 没有统一的广告拦截点。每个位的 bean 类型、绑定时机、生命周期都不同，
只能逐条处理。新增一位时，先用 `UiProbeFeature` 观测它由谁触发，再决定拦在数据层还是呈现层。

### 为什么不能拦广告 SDK 初始化

调研结论：**三套 SDK 互相独立，而且各自带"按广告对象自愈式重初始化"，初始化层不是一个可拦的汇聚点。**

| 平台 | 初始化入口 | 宿主调用点 |
|---|---|---|
| TME / Uni（Mars 2.37.1） | `com.tencentmusic.ad.TMEAds#init(Context, String, InitParams)` | `i9.c#c()`（唯一主路径） |
| GDT / 优量汇 | `com.qq.e.comm.managers.GDTADManager#initWith(Context, String)` | `xk0.j#a()`，**另有 5 处** |
| AMS | `com.tencentmusic.ad.a1.a#c(String)` | 自定义开屏 / playable |

各平台跳过初始化后的实际行为（都反编译核对过）：

- **TME**：不崩。`i1.m#call()` 有明确的 `PosConfig is null` 分支，回调
  `onAdError(10002)`，业务侧走正常失败路径（`BannerCompeteAdProtocol$i` → `onNext(0)`）。
  代价是**每条失败路径都会 `c1.f.a(...)` 重拉一次 posConfig**，广告位越多网络放大越明显；
  另外 `i9.c#l` 会因为 `TMEAds.getAdPurchaseInfo` 拿不到数据而每 1 秒重试一次，空转堆积。
- **GDT**：**会崩或卡死**。`TangramAdManager#buildAdLoader` 在未初始化时抛
  `IllegalArgumentException`，而唯一调用方 `GdtTangramAdLoader#c` 只 catch 了 JSON 解析，
  异常会冒到 `@WebCallCmd 1414` 的 JS bridge；`TGSplashAD` 在 `this.a == null` 时
  `fetchAdOnly` / `fetchAndShowIn` 都是裸 `return`，**不发任何回调**，开屏卡到超时。

还有三个结构性原因让这个方向本身就不成立：

1. **GDT 会自愈重初始化。** `com.qq.e.tg.AbstractAD$1#run` 在每个广告对象构造时兜底再调
   一次 `initWith`，`AMSSplashAdapter#createTgSplash` 也会自己 `initWith`。拦一处没有意义。
2. **初始化被非广告功能复用。** `GdtPreloadAdManager`（免费听激励领时长）会判
   `isInitialized()`，初始化失败直接 `onError(3)`，把**领时长流程堵死**——这是功能性误伤，
   不是单纯去广告。`com.tencent.ams.fusion.widget.apng.APNGDrawable` 还被
   `com.kugou.common.utils.k5#l` 当通用 APNG 播放器用（是否有纯 UI 用途未验证）。
3. **TME 原生/激励确实有汇聚点，但位置更低。** `TMENativeAD#loadAd` → `i1.m` →
   拦截器链 → `i1.e/i.r/i.p`。这属于 SDK 内部请求分发，不是初始化层，而且
   **覆盖不到开屏、GDT Tangram、酷狗自有 `home_card`**。

**判断标准：初始化层是"让所有广告一起死"，代价是非广告功能跟着死；
广告位数据层是"让某一条广告不成立"，代价是逐条维护。后者才符合本模块"只改界面"的定位。**

### 备选：SDK 请求层兜底（未实现，留档）

初始化层不行，**但请求层可以**——这是两回事，别混。查 `TMENativeAD#loadAd` 的引用方
（`rust_ASC findrefs method loadAd --class …TMENativeAD`）得到下面这张表，
20.6.4 上它是 TME 原生广告的**唯一发请求方法**：

| 宿主调用方 | 槽位 ID | 用户看到的位 |
|---|---|---|
| `HomeTabContractAdProtocol` | `10030102` `10030202` `10030502` | 首页卡片（`home_card`） |
| `BannerCompeteAdProtocol` | 由参数传入 | 竞品 banner |
| `BannerAdPresenter` | `10080102` | 搜索 banner（`search_banner`） |
| `AdDataControllerImpl` | `1416334873` `10020302` | 我的页 banner |
| `FreeModeTipsHelper` | `10065301` | 免流提示 |
| `PlayerEasterEggUtil` | `10011101` | 播放页彩蛋 |
| `g10.w` / `v20.g` / `g7.b$a` / `FXCommonFreeModeDialog` | `10065501` `10063301` … | 其他 |

**13 个宿主类 → 1 个方法。** 做法是拦截 `loadAd(int, LoadAdParams)`，反射取
`listener` 字段后在主线程回调 `onAdError(AdError(-101, "…"))`，业务侧本来就有这个分支。

GDT 侧对应的是 `NativeUnifiedAD#loadData(int, LoadAdParams)`，但**回调是构造时以参数
传入的私有字段**，`loadData` 自己不带 listener，反射取字段的稳定性明显低于 TME 侧
（`NativeUnifiedAD` 是混淆过的 SDK 内部类）。评估结论：可行但脆弱。

#### 为什么没有直接做

1. **两个维度不能互相替代。** `q8.d` 登记的是 19 个**产品维度**的位（用户看得见的位置），
   SDK 层是**技术维度**（数据从哪来）。同一个位可能同时走 TME 和 GDT——搜索 banner
   在两边都有引用。按槽位 ID 拦，日志里只有 `10080102`，看不出对应哪个广告位，
   "19 个里覆盖了几个"要逐个反推。
2. **会误伤激励功能。** `g7.b$a` 和 `FXCommonFreeModeDialog` 用 TME 原生广告做的是
   **免费听领时长**，不是广告位。统一拦 `loadAd` 会把这个功能一起打掉。
3. **会降低已完成的 6 位的精确性。** 现在这些位是按数据存在性判断的，精确、有独立日志、
   可单独验证。换成 SDK 层统一拦，反而变粗。

#### 如果以后要做，建议形态

加一条 `ad.sdk.tme` 规则，**默认关闭**，由 `kugouhook.flags` 打开：

- 日常仍按 19 个位逐个精确处理，保持可验证性
- 宿主大版本突然冒出一批 TME 广告时，临时打开这个开关一次性止血，不用等逐位适配
- 不改默认行为，不影响已验证的部分

GDT 侧先不做。

### 为什么 `comment_flow` 能整条掐掉

上面说"不能拦请求"，`comment_flow` 是个例外，区别在于**拦的位置不同**：

- ❌ `h8.a#k(...)` 返回 null —— 这里已经是"发出请求"本身，拦了宿主拿到失败。
- ✅ `CommentADFragment#ZT()` 直接 return —— 这里是"**要不要发请求**"的判断函数，
  跳过它宿主走的是自己那条 `if (!eU()) log("no show ad")` 的既有分支，
  请求根本不发，没有任何失败态需要处理。

判断标准：**方法里如果已经有"不展示"的合法分支，就在分流之前拦；否则不要拦请求层。**

## ApkVersion：为什么手写 AXML 解析

`onPackageReady` 阶段 Application 对象还不存在，拿不到 Context，而且
`ApplicationInfo` 上**没有** `versionCode` / `longVersionCode` 字段（那是 `PackageInfo` 的）。
实测两条反射路线都不通：

- `PackageManager.getPackageArchiveInfo` → 需要 Context，拿不到
- `ActivityThread.currentApplication()` → `IllegalStateException: currentApplication returned null`

两者都会把版本号塌成 -1，让门禁静默失效。所以直接解析 APK 的二进制 manifest：
只用公开稳定的 ZIP + AXML chunk 布局，不碰 hidden API，也不需要 Context。
移植自 FanqieHook 的 `ApkVersion`。

因为版本门禁本身只是建议性的，这里解析失败（返回 -1）也不会影响功能，只是日志里版本号显示 -1。

## 日志：ModuleLog

三个通道同时写，因为三个读者在不同位置：

| 通道 | 读者 |
|---|---|
| 框架日志（`log()`） | LSPosed 管理器里直接看 |
| logcat | 连着 adb 调试时 |
| `cache/kugouhook.log` | 手机上没有 logcat 时，`adb shell su -c cat` 一条命令拿到 |

日志写在宿主自己的 `cache/` 目录下，不需要额外存储权限。

## 与 FanqieHook 的差异

抄了架构，没抄全部内容。有意不同的地方：

| 项 | FanqieHook | 本项目 | 原因 |
|---|---|---|---|
| 目标数量 | 69 条 hook | 61 条规则（冷启动实测 `install summary: hooks installed=61`） | 酷狗已确认的 L1 汇聚点就这些，先做对再做多 |
| DexKit | 依赖 | 不依赖 | 类名来自实机 dump，不需要运行时扫 dex |
| 覆盖策略 | 被动广告位统一返回"无广告" | 逐条找 L1 汇聚点 | 酷狗各广告位数据源确实不同，没有统一闸门 |
| 版本门禁 | 建议性 | 建议性 | 相同，理由见上 |
