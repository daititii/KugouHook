# LSPosed 真机验收

> 这份文件按**功能批次**记录，每个批次带一个 `installed=N` 数字。数字随批次增长是正常的
> （4 → 6 → 12 → 14 → 22），因为它们不是同一个构建：每段都对应当时新增了规则的版本。
> 对比时先看段落标题，不要跨段比较数字。

## 2026-11-22：酷狗 20.6.4

- 宿主：`com.kugou.android` 20.6.4（versionCode 20649）；Android 16；LSPosed v2.2.1（7912，API 102）。
- 验收对象：本地 Debug APK 和 v0.1.1 本地 R8 构建，只勾选酷狗音乐作用域；未清除宿主数据。本地 R8 构建沿用调试签名，与 GitHub Release 产物的签名不同。

| 项目 | 结果 | 证据 |
|---|---|---|
| LSPosed 加载 | 通过 | 修复前两次冷启动均为 `hooks installed=4 skipped=2`，两条开屏规则报 `Cannot hook abstract methods`。改挂具体分发类后，连续三次均为 `hooks installed=6 skipped=0`。 |
| 开屏运营推广 | 通过实际回调验证 | 同一次冷启动出现 `blocked splash onADFetchWithResult (onNoAD returned)` 与 `blocked splash onADFetch (onNoAD returned)`，随后可正常使用首页。本轮不判断广告网络请求是否发生。 |
| 「我的」页顶部运营 banner | 通过关闭／开启对照 | 关闭模块时能读取「免费领酷狗会员」和「关闭广告」；开启后这两个控件消失，「会员中心」和「最近播放」仍可见。同轮出现 `blocked mine banner data (i -> null)` 与 `dropped mine banner write (i0)`。 |
| 推荐流 | 通过 | `ad.add.filter` 和 `ad.addAll.filter` 都已安装。实际刷新推荐流时记录到 `blocked ad bean:` 命中，广告卡不再出现，列表由正常内容自然接续，无空白卡。初轮未命中是因为当次下发内容里没有广告位，不是规则失效——这一点后来专门复验过。 |

## 会员标与促销提示复验

同一台设备与宿主版本的更新包冷启动记录为 `hooks installed=12 skipped=0`（此时新增了会员标
与促销卡规则，所以从上一段的 6 条涨到 12 条）。

- 推荐页：界面层级中原有的音乐会员标 `s69` 与听书会员标 `s68` 消失；播放按钮及底部导航仍可见。日志出现 `hidden home VIP badge` 与 `hidden audiobook VIP badge`。
- 「我的」页：切页后头像旁音乐会员标 `qtc` 和听书会员标 `s68` 都不在界面层级中，会员中心卡片及最近播放仍在。日志出现 `hidden mine VIP badge`。
- 短时提示：推荐页促销卡和迷你播放栏试听横条规则已安装。本轮没有 `suppressed home VIP promo card preparation` 或 `hidden mini-player VIP prompt`，也没有再次看到「运营商领会员」，暂不能确认该文案具体出自哪个控件。

## 「我的」页卡片与金币中心下拉入口

同一设备更新后冷启动记录为 `hooks installed=14 skipped=0`（新增「我的」页卡片规则）。

- 会员中心卡片 `hxb1` 和金币中心卡片 `hnm0` 均不在界面层级中，对应两条 `hidden mine … center card` 日志已命中。最近播放、歌单和迷你播放栏播放按钮保留。
- 更新前，在「我的」页顶部向下拉会打开金币中心覆盖页（`mp6`）；更新后同一手势命中 `suppressed mine pull-to-open coin center`，回弹后仍留在「我的」页。规则不拦截其他页面入口或改变金币数据。

## 「我的」页下拉的金币引导横幅（PAG 动画）

上一节只拦了「松手后跳转」这一步，**下拉过程中横幅照样滑出来**——黄色一块，
写着「一大波金币等你领取 / 下拉进入金币中心 ⌄」。用户反馈"还是很丑"，要求不要让它出现。

**它不是 Web、也不是静态图，是 PAG 动画。** 实机 `dumpsys activity top` 抓到层级：

```
com.kugou.android.app.tabting.x.mine.PAGRefreshHeaderView{ V.E...... 0,-784-1440,0}
  org.libpag.PAGView{ V.ED..... 0,0-126,126}
```

`PAGRefreshHeaderView` 实现 `ILoadingLayout`，**它就是这个列表的下拉刷新头**，
只是被换成了金币广告皮肤：

```
构造        this.g = getConfigMineRefreshPagUrl()      ← 素材地址
#g()        new PAGView(this); addView(pagView)
#j()        setComposition(pag); setProgress(0); play()
#l(float)   下拉时逐帧 setTranslationY + play()
```

**做法**：让 `getConfigMineRefreshPagUrl()` 返回空串。配置读不到时它会回退到写死的
默认地址，所以改配置不管用，只能在这里拦。返回空后 `j()` 的
`isNotEmpty(f) && exists(f)` 不成立 → 不播放。刷新头、下拉手势、刷新功能全部保留。

同时挂了 `getConfigMineRefreshImgUrl()`（webp 静图兜底），实测未命中，留作冗余。

**验证结果**：Release 包，`hooks installed=32 skipped=0`，进「我的」页下拉即命中：

```
hook hit[1]: vip.ui.mineRefreshArtwork.getConfigMineRefreshPagUrl
disabled mine pull-down coin artwork (getConfigMineRefreshPagUrl -> empty)
```

界面确认：下拉时顶部不再是黄色横幅，只有深色背景；下拉刷新功能正常。

> 排查过程中走过的错路，避免重蹈：
> 1. **别用 `findrefs string` 找这个文案** —— 文案画在 PAG 动画帧里，DEX 和资源表都没有。
>    UI dump 也抓不到，因为它不是 TextView。
> 2. **`x#createLoadingLayout` 不是刷新头工厂。** 拦它让走 `super`：一次下拉被调用
>    上千次，画面没变、调用量还放大了。`hook hit` 上千次/秒本身就是"拦错入口"的信号。
> 3. 第一版只保留了横幅替换、把原来的 `mineCoinPull` 跳转拦截删了，结果手势能真的
>    进金币中心。**两条规则性质不同，必须同时存在。**

## 搜索首页、运营商推广与播放提示

同一设备安装最终 Debug 构建后冷启动：`hooks installed=22 skipped=0`（搜索首页、运营商推广、
队列横幅和试听提示四条加入后）。随后安装 `v0.1.1` 本地 Release 构建（R8，沿用本机调试签名），
再次确认 `hooks installed=22 skipped=0`。

- 搜索首页：回归版曾误将历史和快捷入口所在的共享容器 `uo_` 隐藏。修订后只跳过广告素材绑定，不修改容器可见性。真机同一轮出现 `blocked search home banner material`，历史搜索和热搜榜都在，视频广告不在，输入关键词也能返回歌曲结果。
- 运营商推广：冷启动曾出现「运营商积分兑会员」；修订后命中 `hidden carrier exchange operation`。
- 推荐页运营位文案变更：服务端把该槽位的文案从「运营商积分兑会员」换成了「免费领会员」，
  旧判定靠词表（要求出现「运营商」或「移动/联通/电信积分」），新文案两个都不含，于是漏过。
  `UiProbeHooks` 之外的观测手段：在 `y7` 里直接打印槽位文案，一次就抓到
  `home operation slot text=[免费领会员] tag=HomeUserInfoAdBean`，确认它和原来的运营商兑换
  是**同一个槽位**（`id=HOME_OPERATION_AD`，同一个 bean）。
  修法不扩词表，而是认定该槽位本身就是运营推广位：只要 tag 是这个 bean 且文案非空就隐藏。
  三次冷启动各命中一次（`suppressed home operation promo text=[免费领会员]`），规则 `skipped=0`。
- 购买弹窗和试听提示：搜索周杰伦并点《晴天》，旧版打开购买页，修订版命中 `suppressed automatic playback purchase prompt` 和 `hidden mini-player VIP prompt`，仍进入原有试听流程。未验证所有试听文案、时长或播放入口。

## 点击 VIP 歌曲弹出的付费推广层

界面文本是「会员专属歌曲，付费享上亿曲库」，形态是**底部弹层**，内含领取 1 天卡、
豪华 VIP 月/季/年卡和微信/支付宝支付。

**它不是原生页面。** 整包搜不到这句文案的原因：它是 SSR H5 页面，地址写死在
`FeeFrontInterceptDialogUtils` 里的兜底值 `https://gateway.kugou.com/ssr_vippopup/intercept`，
文案由服务端下发。因此先前按 `aapt2 dump strings` 和 `res/a/*.xml` 反查全部落空是正常的，
不是查错了。

**旧规则为什么没拦住。** `FeeFrontInterceptDialogUtils$a#run()` 里首行就分流：

```java
if (!this.d.equals("...FeeInterceptWebActivity")) {
    e.putExtra("clazz", d); e.setAction("com.kugou.android.start_vip"); f.sendBroadcast(e);
} else { ... kh5.s1.X(...) }
```

旧规则只在 `d == FeeInterceptWebActivity` 时短路，**还额外要求请求对象出现在
`r0.v0` 的调用栈里**——那个约束本意是"只拦自动弹窗"。手动点 VIP 歌曲时调用栈里没有
`r0.v0`，条件恒为 false。

诊断依据不是猜的：日志里 `vip.ui.playbackPurchasePrompt.origin` 与
`vip.ui.playbackPurchasePrompt` **成对命中，却从未出现 `suppressed`**。
"钩子命中了但没生效"直接指向条件判断，而不是 hook 点选错。

**现在的做法**：`run()` 无条件返回，两条分支一起拦。实测日志：

```
suppressed playback purchase prompt (via=activity, target=...FeeInterceptWebActivity)
```

界面确认：点 VIP 歌曲不再弹出购买页。这只影响展示，不改会员状态、不影响试听，
用户仍可从会员中心自行开通。

- 播放队列：旧版出现「含14首会员歌曲，看广告可免费听」和「立即观看」；最终版两者同时消失，来源栏和歌曲列表仍在，命中 `hidden queue VIP banner`。只隐藏专用促销控件，不隐藏队列外层。其他共享歌单横幅的开会员文案未单独在真机复现。

## 运营开屏广告（「运营推广」全屏卡片）

同一设备、同一宿主版本，`hooks installed=27 skipped=0`。

这一位和 TME 运营开屏是**两条独立链路**，之前只拦了后者，所以画面上一直还有一张带「运营推广」角标的全屏卡片。

排查方式：打开 `ui.probe=1` 后，探针记录了卡片构建时的调用栈：

```
com.kugou.android.app.boot.SplashCard.A0(...)
  → SlideInteractiveView / SlideGuideAnimatorView
  → AnimatorView (SurfaceView，content-desc=SplashDrawer)
```

界面层级也印证了这点：`SplashCard`（content-desc）下是一个 `SurfaceView` 自绘区，加「运营推广」「跳过」和 `miitRootLayout` 合规区。**广告图由 SurfaceView 直接绘制，不经过任何回调**，所以回调层的拦截全部无效。

失败过的拦截点：

| 拦截点 | 结果 |
|---|---|
| `ce.f#onADFetch` / `onADFetchWithResult` | 命中，画面依旧 |
| `SplashCard$u#onADFetch` / `onADPresent` | 装上但零命中 |
| `xk0.b#a()`（按比例抽样） | 装上但零命中 |
| `SplashCard#A0` 等广告形态方法 | 命中，只去掉了「向上滑动」手势层 |

最终方案：`yk0.g#e(SplashV4)` 恒返回 false。装配入口 `BaseSplashUnitAgent#e0` 里的 `z16` 因此为 false，跳过全部广告图层装配，而 `SplashCard` 仍照常创建并 `setContentView`。

连续三次冷启动：每次 `splash.gate.content` 命中 3 次，1.5 秒内进入首页，无白屏、无卡启动。

## 推荐流内嵌推广卡

推荐流里出现过四种形态完全不同的推广卡：「红果免费短剧」「快手极速版」1 元秒杀、
「免费领酷狗音乐 VIP」酷狗×元宝联名、「42 天畅听卡」邀请好友。它们**共用同一套容器控件**，
UI dump 四次一致：

| 控件 | 资源 | 作用 |
|---|---|---|
| `giw0` | `0x7f0acb5a` | 标题栏 |
| `gj21` | `0x7f0acb67` | 标题文字 |
| `giz0` | `0x7f0acb60` | 关闭按钮 |
| `giw1` | `0x7f0acb5b` | 图片区 |

这组 ID **在整套 `com.kugou.android.app.newtingtab` 源码里搜不到**，也不在任何布局文件中
（按小端 uint32 扫过全部 20,363 个 `res/*.xml`），说明卡片由别的模块通过 binder 注册进来。
祖先链显示卡片是被直接塞进 `android:id/list`（RecyclerView）的，中间没有业务容器。

因此先前那条「按 bean 类名 / `module` 字段过滤」的规则拦不到它们：`ad.add.filter`
在一次启动里命中 1800 次，却一次 `blocked ad bean` 都没有。

**定位方式**：在 `LayoutInflater.inflate` 上挂探针，inflate 结束后检查结果树里有没有
上述标志控件。**两次抓到的是两个不同的 binder**：

```
mc.onCreateViewHolder → tv.e → binder.d.v → binder.d.h0    (layout 0x7f0d1101，会员推广)
mc.onCreateViewHolder → tv.e → binder.c.v → binder.c.h0    (layout 0x7f0d1100，GDT 竞品广告)
```

两者相邻、同构（都继承 `wz.k`），卡片布局 id 也相邻（`2131562753` / `2131562752`），
是同一批生成的兄弟类。**只拦 `d` 的时候 `c` 渲染的卡照样露出来——实测踩过一次。**

`c` 还有三个 inflate 分支（`b0`/`c0`/`a0`，分别对应 TME 多广告、任务中心、竞品卡），
按服务端下发的广告类型三选一，所以不能只拦某一个分支，要在 `h0` 这个总入口拦。

**做法**：`c` 和 `d` 各自的 `h0()`（造卡）与 `g0()`（绑定）都挂上。`h0` 里让宿主正常造出
真正的 holder（绕过去必然崩，它内部要 `findViewById` 绑定一堆控件），拿到后把 `itemView`
压成 0×0 且 `GONE`；`g0` 绑定时再压一次——`onCreateViewHolder` 只在首次创建时走，
`onBindViewHolder` 每次滚进可视区都走，只压一处的话宿主可能重设 LayoutParams 把卡片放回来。

**验证结果**：`hooks installed=28 skipped=0`，冷启动即命中：

```
hook hit[1]: ad.innerCard.create.d
hook hit[1]: ad.innerCard.bind.d
collapsed inner ad card (create/d)
```

界面确认卡片不再出现，推荐流正常滚动、无空白卡、无崩溃。

## 歌曲评论页信息流广告

评论页在正常评论之间插一条带「广告」角标的卡片（实测《鸣潮》下载推广，
`NativeUnifiedADData` / GDT 原生广告），广告位名是 `comment_flow`。

**链路**（`CommentADFragment`，20.6.4）：

```
hR() → postDelayed(Runnable) → HT() → ZT()          ← 私有、无参、void
  ZT(): if (!eU())                        → "initDatas: no show ad"
        else if (!j6.b.j())               → 宿主广告开关
          else if (!rd5.b.b())            → 会员免广告
            rx.Observable.v(new CommentADFragment$e(this))
              → h8.a#k(hash, albumId, mixId).execute()
              → http://ads.service.kugou.com/v3/comment_flow
              → CommentADFragment$c#c(bean)
              → cU(bean) / dU(bean, adData)  → CommentAdapter 固定位置
```

**为什么拦 `ZT()`**：它是唯一发起入口，跳过它宿主走的就是自己那条
"no show ad" 分支——请求根本不发，不产生空白占位，也不需要伪造返回值。
对比其他候选：拦 `h8.a#k` 会走请求失败分支；拦 `cU`/`dU` 时 GDT 已经跑完
`loadData`；`$e` 是内部类，名字随 R8 漂移。

**做法**：`comment.flow.gate` hook 私有 `ZT()`（按"名字 + 无参 + void"定位，
不写死签名）；`comment.flow.drop.cU` 作为第二道保险拦数据写入。

**验证结果**：`hooks installed=30 skipped=0`，进评论页即命中：

```
hook hit[1]: comment.flow.gate
blocked comment flow ad (ZT -> no request)
```

界面确认：评论页连续滚动 3 屏，UI dump 里 `text="广告"` 与「立即下载」均为 false，
评论列表、楼层回复、点赞数全部正常。

> 未做关闭模块的界面对照。判断依据是 hook 命中 + 界面无广告 + 宿主走
> "no show ad" 分支。

## 模块自报版本（`module:` 日志行）

每次冷启动的第一条业务日志会自报"跑起来的到底是哪份包"。0.1.4 及之前它一直是：

```
module: unknown (module APK path unavailable)
```

原因：`ModuleMeta.ownApkPath()` 用 `protectionDomain.codeSource` 反推模块 APK 路径。
这是普通 JVM 的通用做法，但 **LSPosed 把模块 dex 塞进宿主 ClassLoader，`CodeSource` 为 null**，
所以这条路在目标环境下从来没走通过——日志行存在，但永远填不出值。

改法是改用框架 API：`XposedModule#getModuleApplicationInfo()`（API 102 的
`XposedInterface` 上）拿 `ApplicationInfo.sourceDir`，再退回 `codeSource` 兜底。

**验证结果**：Release 包覆盖安装（同一发行签名，无需卸载），冷启动即得：

```
module: v0.1.4 (versionCode=5) apk=/data/app/~~Rn-cpAoW4-57anJ_1M3U_w==/io.github.daititii.kugouhook-rAmPdZhiW-opbw5hr2RyYw==/base.apk
install summary: hooks installed=32 skipped=0
```

APK 路径本身也有诊断价值：重装会重新分配 `/data/app/~~<随机>/` 前缀，
日志里的路径能区分"升级成功了"和"装的还是旧包"。

## 歌单详情页的两条运营条

歌单详情页（`SpecialDetailFragment`）上原本有两条付费推广，文案都由服务端下发，
所以按文案搜字符串池找不到，只能按容器 id 定位：

| 位置 | 文案 | 容器 id |
|---|---|---|
| 头部横向条 | 畅听全库，写歌也免费 / 前往聆听 | `b9s`(0x7f0a0123)，布局 `layout/eyx` |
| 歌曲列表上方 | 含 1 首会员歌曲，看广告可免费听 | `tm1`(0x7f0a634d)，文案控件 `tm5` |

定位方式是临时给 `UiProbeHooks` 加一个 `playlistPromo` 探针，
在 `LayoutInflater#inflate` 返回后检查视图树里有没有这两个 id，命中就打印调用栈。
一次冷启动就把两条的宿主类都抓了出来：

```
probe playlistPromo[1] layout=0x7f0d16ed root=...FeeStrengthenBarView
    at ...SpecialDetailFragment.onViewCreated
probe playlistPromo[2] layout=0x7f0d1c61 root=android.widget.FrameLayout
    at ...special.superior.ui.view.head.BannerADView.w
    at ...SpecialHeaderAdManager.i
```

**头部横向条**接的是 `SpecialHeaderAdManager#f()`——宿主自带的"今天已关闭过广告"开关。
`BannerADView#k()` 里 `if (!f()) { 发请求 } else { listener.onFinish() }`，
返回 `true` 走宿主自己的"不展示"分支：不发请求、不建占位、无统计副作用。
比事后隐藏 View 干净，因为占位条是先 inflate 再拉素材的，隐藏 View 会留下空白高度。

**会员歌曲提示条**接的是已有的 `vip.ui.feeBanner`。`FeeStrengthenBarDelegate#N(View)`
里 `this.d = (FeeStrengthenBarView) p5.findViewById(2131387213)`，
而 `2131387213` = `0x7f0a634d` = `tm1`，和专辑页用的是同一个容器，
所以歌单页传进来的 `g0` 也会落到同一个 `d` 字段上。原来的 `VIP_SONG_COUNT` 正则只认
「…，开通会员享全曲」，补上「…，看广告可免费听」这个后缀即可，不用新写 hook。

**验证结果**（Debug 包，冷启动）：

```
hook installed: vip.ui.feeBanner -> ...FeeStrengthenBarDelegate#n0
hook installed: vip.ui.specialHeaderAd -> ...SpecialHeaderAdManager#f
install summary: hooks installed=41 skipped=0
suppressed fee banner: VIP_SONG_COUNT
suppressed special page header ad (SpecialHeaderAdManager#f -> true)
```

界面上两条均已消失，歌单列表、封面、播放按钮、歌曲条目全部正常。

## 蓝牙耳机连接后的促销弹窗

用户截图里的弹窗：「已连接 NaN / 你的设备可以听录音棚同款音质 / ¥9.9 开通会员 畅听音质」。

**排查时踩过的坑**：一开始把 `NaN` 当成格式化 bug，去找 `%s 已连接` 的模板，整包搜不到。
实际上 `NaN` **就是耳机上报的设备名本身**，标题是拼接出来的：

```java
sb.append(deviceInfo.b());   // 设备名，服务端下发
sb.append("已连接");          // 本地常量
```

副标题和按钮文字则完全在服务端 H5 里。所以按文案搜字符串池这条路从一开始就不通。

**触发链**（源码级确认，`kugou-20649-asc` 有完整导出）：

```
A2DP CONNECTION_STATE_CHANGED (state=CONNECTED)
  └─ SoundEffectAndIotDialogAggregationMgr#p0(Context, Intent)
       └─ #B(BluetoothDevice)   majorDeviceClass==1024 且 iot 总开关开
            └─ #J(String deviceName)     ← 拦这里
                 └─ Rx 扇出到 IAggregationDialog#b(deviceName, scene=3)
                      └─ u22.e#A  ATE 弹窗中台（频控/禁投）
                           └─ qf5.c#show()  加载 H5
```

拦的是 `J(String)`，返回 void 直接早退。选它而不是 `x0#b(String,int)` 的理由：

- `x0#b` 是接口方法，同时服务「启动后弹」和「IoT 引导条」两种入口，要额外判 scene；
  且它内部会走 `n(scene)`，那里对 `ie5.k.U()` 有频控时间戳写入，提前返回会打乱状态。
- `J(String)` 只有蓝牙一个入口，scene 在里面硬编码为 3，`p0` 是唯一调用点；
  早退发生在 Rx 扇出**之前**，请求不发、频控不动、统计不写。

不碰 `a#b`（音效激活弹窗 D-2564）、不碰 `zd.k`（耳机**认证**弹窗 D-2267）、也不碰车载场景。
代价是 `uc/r` 那条播放页蓝牙引导条同源，也会一起不弹——同一个营销入口的另一种形态。

**验证结果**（Debug 包，耳机在冷启动时已连接）：

```
hook installed: vip.ui.bluetoothPromo -> ...SoundEffectAndIotDialogAggregationMgr#J
hook hit[1]: vip.ui.bluetoothPromo
suppressed bluetooth promotion dialog (Mgr#J -> return, device=[NaN])
```

命中的设备名 `NaN` 与截图里的标题完全一致，确认打进的就是那个弹窗的真实场景。

## 推荐页顶栏的「网赚 icon」广告（`home_mstc_icon`）

搜索框右边那个图标位（搜索 / **这里** / 信封 / 菜单）。

**现象**：原生是一枚素色 T 恤（`id/vjm`），但运营素材下发时会换成金色奖杯之类的广告图
（`id/crc1`）。两者是**同一块坐标上的两个不同 View**，宽度都不一样（原生 63px、广告 84px）——
点一下广告就回到原生，因为它本来就只是覆盖在原生入口上的素材。

这个位之前一直被漏掉：`q8.d` 的 19 个位里有 `home_mstc_icon`，但 ARCHITECTURE 里标的是"未验证"。

**定位过程**（这次没靠猜，全程用探针）：

1. uiautomator dump 发现两种态的 id 不同（`vjm` ↔ `crc1`），确认是两个 View 而不是换图。
2. 给 `UiProbeHooks` 临时加 `ImageView#setImageResource` / `setImageDrawable` 探针，
   只盯顶栏那 5 个 id，冷启动直接抓到调用栈：
   `XTingMainLayout.x` → `v3.h/i`（`v3` 只是原生图标的皮肤管理器，不是广告）。
3. `XTingMainLayout` 的方法表里有个决定性的回调：
   `onEventMainThread(com.kugou.android.ads.homeicon.a)`，注释串写的是
   `getHomeMstcIconInfo onEventMainThread()` —— 广告位名字直接出来了。
4. 顺着 `HomeMstcIconHelper` 找到 `l(int)`，日志串是 `"发起网赚icon请求"`。

**拦点**：`com.kugou.android.ads.homeicon.HomeMstcIconHelper#l(int)`，返回 void 直接早退。

它是这个广告位**唯一的请求入口**，10 个调用方分别对应冷启动、切 tab、回前台、点刷新等时机，
所以一处早退就能覆盖全部刷新路径。请求不发 → 素材不加载 → `crc1` 不会被填内容 → 保持原生 T 恤。
曝光统计 `n()` / `o()` 也不会被走到，不会产生"曝光了但没显示"的脏数据。

**验证结果**：

```
hook installed: vip.ui.homeMstcIcon -> ...HomeMstcIconHelper#l
install summary: hooks installed=38 skipped=0
hook hit[1]: vip.ui.homeMstcIcon
suppressed home MSTC icon ad (HomeMstcIconHelper#l -> return)
hook hit[2]: vip.ui.homeMstcIcon
hook hit[3]: vip.ui.homeMstcIcon
```

冷启动 1 秒内连续命中 3 次（正常刷新节奏都被拦下），顶栏保持原生 T 恤图标。

> 记录一个判断失误：初期误以为这个图标是模块某条规则"藏掉原生、露出广告"造成的。
> 实际是宿主自己下发的运营素材，与模块无关 —— 用户确认"之前就有"。教训是
> **看到可疑 UI 先关模块做对照，再下结论**，不要先假设是自己改坏的。

## 免费听「按需补时长」（2026-11-29）

这套逻辑不隐藏任何界面，它替用户去领时长。由 `cache/kugouhook.flags` 里的
`reward.autoClaim=1` 打开，默认关闭。

**验收的是"不该动手时确实没动手"**，因为当前账号剩余时长远高于阈值：

```
flags: defaults=[ui.probe=0, reward.probe=0, reward.skipBrowse5s=0, reward.skipBrowseClick=0, reward.autoClaim=0]
       file=[reward.probe=1, reward.autoClaim=1, reward.probeCeiling=0]
auto claim enabled (need-based): top up 10800s when remaining < 1800s, bypassing ad playback
auto claim: qualification left=52847s used=8/10 canShow=1 task=Surprisetask
```

剩余 52847s（约 14.7 小时），远高于 1800s 阈值。连续两轮 60s 看门狗 tick 都**没有**
发起提交，只留下上面那一行资格快照。线程存活确认：

```
$ adb shell su -c 'ps -T -p 48220' | grep Kugou
u0_a318  48220 48469 ... futex_wait_queue 0 S KugouAutoClaimW
```

线程名被内核截断成 15 字符（`KugouAutoClaimWatch` → `KugouAutoClaimW`），
状态 `futex_wait` 说明在正常 sleep，不是卡死。

**未验收的部分**：阈值触发后的实际补发。要验它得等到剩余 < 0.5h，或者临时把阈值调高 ——
两者这次都没做，所以「触发 → 提交 → 到账」这一段仍然只有 21:22 那次手动实测
（`granted=36000s detail=dynamic task, 1800,36000,s_seconds < c_seconds`）作为依据。

**验证过程中修掉的两个真问题**：

1. 剩余时长原本读 `RewardAdFreeListenTimeManager#g()`，但它的 `a` 字段只在 `o()` 里赋值，
   领取后不重算。补完会立刻又判定"该补"，反复烧额度。改用资格响应的 `authLeftSeconds`。
2. `tasks_id` 原本复用 `we5.i#n` 的原始 `JSONArray`，但 `we5.i#e(p4, true)` 会**原地**
   `put` 14 个 id（`we5\i.java:14-29`），数组会越刷越长。改成快照 `List<String>` 后每次重建。

## 架构重构与并发/热重载修复回归（2026-11-29）

重构后（`runtime/` + `targets/` + `features/` + `probes/` 分层、并发与热路径优化、`module.prop` 单一版本源）在 `1b862d7c`（小米 `23117RK66C`）安装 `app-debug.apk` 冷启动回归验证（酷狗 `20.6.4` / `versionCode=20649`，LSPosed `v2.2.1` API 102，`cache/kugouhook.audit` 开启，`flags` 为 `reward.probe=1, reward.autoClaim=1`）：

- **启动与加载**：`pid=3835`，冷启动 `TotalTime=1733ms` 正常进入 `MediaActivity`；子进程 `com.kugou.android.support`（`pid=4134`）按门禁跳过未注入；`AndroidRuntime:E` 无错误。
- **构建身份与装配摘要**：
  - `module: v0.1.4 (versionCode=5) apk=/data/app/~~1q1t4u0QXZbqZcRPMZSmZA==/io.github.daititii.kugouhook-abtUGay4X8M-U_sCJ1zgHQ==/base.apk`
  - `host versionCode=20649 matches the audited build`
  - `install summary: hooks installed=53 skipped=0`（全部 12 组核心 Feature + `reward-probe` + `browse-probe` 零跳过挂载；`ui-probe` 按默认关闭跳过）。
- **冷启动首屏实测命中**（来自 `logcat` 与 `cache/kugouhook.log`）：
  - `splash.block.onADFetch`：`blocked splash onADFetch (onNoAD returned)`
  - `splash.gate.content`（命中 3 次）：`blocked operation splash (content gate -> false)`
  - `vip.ui.homeMstcIcon`：`suppressed home MSTC icon ad (HomeMstcIconHelper#l -> return)`
  - `vip.ui.audiobookBadge`：`hidden audiobook VIP badge`
  - `vip.ui.homeBadge`：`hidden home VIP badge`
  - `vip.ui.carrierOperation`：`suppressed home operation promo text=[1分钱领超级会员]` / `hidden home operation promo`
  - `ad.add.filter` / `ad.addAll.filter` / `vip.ui.keepBadgeHidden` / `reward.autoClaim.qualification`（`left=51297s used=8/10 canShow=1 task=Surprisetask`）均正常触发且无 `WARN`/`ERROR`。
- **本轮未覆盖项**：本次仅执行冷启动冒烟（未手工切换至「我的」页、评论区、播放页、搜索页逐一触发页面级规则，也未触发 LSPosed 原地热重载验证 `onHotReloading`）。

## 免费听补时长：跨天重置与连领验证（2026-11-30）

上一节只验证了「不该动手时确实没动手」，这一节补上了真正触发的路径，并顺带确认了几个悬着的问题。

### 跨天重置：已确认

```
11-29 23:46:40  usedTimes=8  authLeftSeconds=45119
11-30 21:15:05  usedTimes=0  authLeftSeconds=0
```

`usedTimes` 归零、`number` 仍是 10。所以「次数每天刷新吗」这个一直悬着的问题答案是**会重置**。

同时暴露了一个反直觉事实：**时长耗尽后 `authExpiredTime` 也是 0**。
上一版拿它是否为真实时间戳来判「有没有开通免费听」，结果恰好把「时长空了、正需要补」
这一种情况排除掉了，日志里全是 `free listen not provisioned (expiredAt=0), skip`。
该判断已删除，现在只判 `authLeftSeconds`。

### 实际补发（两次连领，各自独立进程）

```
21:20:39  remaining -43s < 1800s -> topping up 10800s via RecommendationFreeDialog
21:20:40  granted=10800s detail=dynamic task, 1800,10800,s_seconds < c_seconds
21:20:40  qualification left=10799s used=1/10

21:32:09  remaining 20911s < 36000s -> topping up 10800s via Surprisetask
21:32:09  granted=10800s detail=dynamic task, 1800,10800,s_seconds < c_seconds
21:32:09  qualification left=31710s used=3/10
```

`usedTimes` 1 → 2 → 3 依次递增，两次都在新的进程里成功，说明**每次都能领**，
没有被任务表的 `total_number` 卡住。

> 第二次的阈值是临时改成 36000s 做触发的，测完已改回 1800s 并重新构建装机；
> 仓库里没有留下测试值。

### 一个必须记下的失误

这轮我在同一个坑里摔了两次：先按 `task_type == 3` 过滤任务，再按
`total_number > used_times` 过滤，两次都导致「挑不出任务」。用户两次直接指出
「不可能，我这里显示还有浏览任务」「浏览任务每天都有」。

根因是拿**任务卡片的显示状态**去卡**领取权限**。实测那天 52 个任务里可领的 7 个
全是 `task_type == 1`；而 `task_type` 在 `p34` 非空分支里只写进请求体做统计，
代码根本不按它分支。

还有一个放大这个错误的因素：探针原先只打印任务表前 20 条，而可领的任务排在第 34/48/49/50/51 位，
**日志里根本看不见**。探针已改成「可领的任务无论排多后都打出来」。

教训有两条，都写进了 ARCHITECTURE：判断能不能领只认服务端频控字段；
截断的日志不能用来下「没有」的结论。

### 未做的一项（已评估后放弃）

UI 倒计时 `RewardAdFreeListenTimeManager#g()` 可以改，但改了只影响显示 ——
播放鉴权走 `ye5.f.b()`，比的是服务端下发的 `openTime` 和手机本地时钟，不经过 `g()`。
让 `ye5.f.b()` 恒真才是真能放行，但那会替换授权判定本身、并跳过限流上报，故不做。
分析过程见 [ARCHITECTURE.md](ARCHITECTURE.md) 的「倒计时不能卡」一节。

## 0.1.5 四条新规则（2026-11-30）

设备与宿主同前（小米 23117RK66C / Android 16 / 酷狗 20.6.4 versionCode 20649）。
这一轮四条规则都是**先复现、再定位、再验证**，定位手段是运行期探针打宿主调用栈，
不是靠猜类名。

### 「我的」页顶栏装扮位的运营素材（`vip.ui.dressBanner`）

复现：顶栏第二个图标位原生是「装扮中心」（`id/crc1`，点击进入 H5），
某天被一张**KPL 奖杯**图顶替。

定位：探针 hook `ImageView#setImageResource` / `setImageDrawable`，按 `id/crc1`
过滤，打印到 `WebpDrawable` 的回调栈——但那条是 Glide 异步完成栈，看不到发起方。
改从代码侧追：`yn0.o`（`MineDressExpireDelegate`）的 `l(View,int)` 里
`this.c = findViewById(2131403520)` 正是 `crc1`，`z()` 里
`Glide.C(ctx).load(url)`，`url` 来自 `musicfees.dress.j#t()`（`DressExpirePrefs` 里
存的服务端下发地址）。

做法：拦读取端 `t()` 返回空串。`z()` 因此走 `u()` → `restoreDefaultImage()`，
由宿主自己恢复原生图标。

验证：冷启动进「我的」页，KPL 图不再出现，原生图标正常；点击仍能进装扮中心。
日志 `suppressed mine dress banner artwork (DressExpireManager#t -> empty)`。

### 迷你播放栏上方的免费听引导条（`vip.ui.listenPromptBar`）

复现：mini player 上方一条「免费听歌权益剩余时长 470:55 / 赚更多时间」。

定位：探针 hook `TextView#setText` 按控件 ID 过滤（`ubq` 文案 / `ubo` 按钮），
拿到栈：`PlayingBar#h2` → `PlayerListenPanel#setPromptText`
→ `ListenPromptBarDelegate#Z0(ne5.d)` → `O0` 里写 `setText`。

第一版只拦 `Z0`，结果用户反馈「文案变了」——界面换成了
「会员专属歌曲30秒试听中，开通畅享完整版 / 开通会员」。这条 bar 是复用的，
两种形态都是付费引导。

做法：不碰文案，改在 `m0(View)`（绑定）与 `w1()`（唯一显示入口）之后把
**根容器** `c`（`id/ubt`）压成 GONE。

验证：UI dump 里 `ubt` / `ubq` / `ubo` 全部消失，只剩外层空壳 `ubl`；
界面确认整条不再出现。日志 `suppressed listen prompt bar (root id=0x7f0a672c -> GONE)`。

### 播放页右侧的免费听悬浮挂件（`vip.ui.playerPendant`）

复现：播放页右侧一个蓝色圆形挂件，显示「免费听 / 剩余时长」，可拖动、有 × 可关。

定位：`aidj.s0` / `k3` 都是 AI 伴听那条线，不是它。最终从类名反查命中
`PlayerFreeModeContentViewX`——它的 `S(View)` 把外层容器 contentDescription
写成「免费听 + 剩余分钟 + 分钟」，与界面完全对上；外层宿主是
`PlayerPendantWidgetX`。

这一条**迭代了三次才成**，每次都记下来避免以后再踩：

1. 隐藏整个 `PlayerPendantWidgetX`（拦 `setVisibility`）→ 球没了，但**播放页封面
   跟着消失**，褪成默认的蓝色 KUGOU MUSIC 底图。外壳同时是封面容器，不能整体藏。
2. 只在外壳 `S(View)` 里隐藏内层字段 → 球**完整出现**。因为内层 View 在 `S` 之后
   才由 `i(boolean)` new 出来，那时字段还是 null。
3. 改为对内层 `PlayerFreeModeContentViewX#setVisibility(int)` 下钩 → 球消失、封面在，
   但**剩一个 × 和可拖动**。× 是外壳字段 `x`（`id/ds_0`），拖动是 `x0()` 装的
   `OnTouchListener`。

最终四条 hook：

| hook | 作用 |
|---|---|
| `PlayerPendantWidgetX#S(View)` | 隐藏外壳内的 `H`/`I` 倒计时文案、`J` 展开布局、`x` 关闭按钮 |
| `PlayerFreeModeContentViewX#setVisibility` | 内层蓝球的唯一显示闸门，压成 GONE（`ThreadLocal` 防重入） |
| `PlayerPendantWidgetX#x0()` | 之后清掉 `OnTouchListener` / `OnClickListener`，`isClickable=false` |
| `PlayerPendantWidgetX#onInterceptTouchEvent` | 兜底，直接返回 false |

验证：球、×、拖动、点击全部消失，封面与其余播放控件正常。
日志 `hidden free-mode pendant view (setVisibility -> GONE)`。

另一个错误也记一下：第一版尝试"不调 `chain.proceed()`"来阻止显示，结果 View 停留在
默认的 `VISIBLE`，球反而完整出现了。要改可见性必须**让原方法执行完再覆盖**。

### 播放页「更多」菜单顶部的提示条（`vip.ui.menuListenPrompt`）

复现：点开播放页右下「更多」，菜单顶部一条「免费听歌权益剩余时长 444:22 / 赚更多时间」。

定位：`oo2/c` 只服务搜索页，与这里无关。改用文案前缀过滤的探针拿到栈：
`PlayerFragment#sX` → `PlayerMenuHandler#e4` → `PlayerScrollMenu#setSongVIPInfo`
→ `a1(KGMusicWrapper, boolean)`，其中 `this.I.setText(v11.f())`
（`he5.i#f()` = `FeePromptTextInfo.promptText`）。

这一条同样迭代三次：

| 版本 | 隐藏字段 | 结果 |
|---|---|---|
| v1 | `I` | 文字消失，右侧「赚更多时间」按钮还在 |
| v2 | `P,I,Q` | 整条消失，但**菜单顶部的封面 / 歌名 / 艺人整块也没了** |
| v3 | `T,I,Q` | 图标、文字、按钮都消失，头部完整保留 |

`P`（`id/cbq0`）名字像是"提示行容器"，实际同时包住封面那块头部，不能动。
提示行真正的三个叶子控件是 `T`（`id/d400` 左侧蓝图标）、`I`（`id/hbd0` 文案）、
`Q`（`id/cyi` 按钮）。

验证：菜单顶部歌曲信息完整，提示条三件套全部不出现。
日志 `hidden player menu listen prompt (T,I,Q -> GONE)`。

### 这一轮的 install summary

```
hook installed: vip.ui.dressBanner -> com.kugou.framework.musicfees.dress.j#t
hook installed: vip.ui.listenPromptBar.bind -> ...ListenPromptBarDelegate#m0
hook installed: vip.ui.listenPromptBar.show -> ...ListenPromptBarDelegate#w1
hook installed: vip.ui.playerPendant -> ...PlayerPendantWidgetX#S
hook installed: vip.ui.playerPendant.touch -> ...PlayerPendantWidgetX#x0
hook installed: vip.ui.playerPendant.intercept -> ...PlayerPendantWidgetX#onInterceptTouchEvent
hook installed: vip.ui.freeModePendant -> ...PlayerFreeModeContentViewX#setVisibility
hook installed: vip.ui.menuListenPrompt -> ...PlayerScrollMenu#a1
install summary: hooks installed=61 skipped=0
```

### 一个需要记住的判断失误

这轮我三次把「隐藏显示」和「改变状态」混为一谈，都被用户直接纠正：

1. 认为 mini player 那条提示是「播放状态」不该拦——实际它只有两种形态，
   都是付费引导。
2. 认为「不能截断试听计时、不能改变播放状态」也约束 UI 隐藏——实际那条约束
   约束的是**逻辑**（计时器、鉴权、播放状态），不是渲染。隐藏一个 View
   不会影响 `RewardAdFreeListenTimeManager` 的计数。
3. 把免费听挂件剩余一半时显示的「试听」误认成另一页广告。

教训：**判断一个 UI 元素该不该拦，看的是它展示什么内容、服务于什么目的，
不是它长什么样或者叫什么名字**。控件名（`P` 叫得像个容器）、
形状（我把 KPL 奖杯读成 T 恤、又读成红包）都会误导。

## 复验方法

1. 安装调试包，在 LSPosed 只勾选酷狗音乐。关闭作用域可以做界面对照，切换前后都需冷启动，不必清除宿主数据。
2. `adb shell am force-stop com.kugou.android`，再打开酷狗。查看 `adb logcat -d -s KugouHook:V`，按 `KugouHook start (pid=...)` 找到本次主进程的起始位置。检查具体规则的 `hook installed:` 行及 `install summary`，不要把不同启动的日志混在一起。
3. 开屏收到素材后，等待 `blocked splash … (onNoAD returned)`，确认能进入首页；只看到 `hook installed:` 说明本次仅验收了安装。进「我的」前后核对运营位和正常控件，区分顶部运营 banner 与其他会员推广。
4. 推荐流下拉刷新并向下滚动，等待实际业务拦截日志。`hook hit` 只证明列表方法被调用，不能证明广告被过滤；批量过滤日志也不能区分 `InnerAdBean` 与 `CompeteAdBean`。

开屏安装失败只能在 LSPosed 的真实加载流程中复现，本次以同设备、同宿主版本的冷启动作为安装回归验证，未添加会跳过框架的 JVM 模拟测试。

## 20.8.8 跨版本适配（2026-12-01）

宿主 20.8.8 / versionCode `20889`（真机安装包 180,348,929 字节，与 `kugou-2088-latest.apk` 一致），
模块 v0.1.5（versionCode 6，Release）。设备未做多用户/双开，也没有回退 20.6.4：
20.6.4 的备份保持原样（`/data/local/tmp/kg20649_bak/`、`/sdcard/Android/data/com.kugou.android.bak20649`）。

### 做了什么

把原先被 `isAuditedVersion` 整块挡掉的 Tier 4 规则补成「非审计版本走结构解析」，
20.6.4 的审计分支一行未改：

- `DexKitScanner` 新增 4 条**全 DEX 唯一字符串**查询：
  `"NameplateContainer updateView"`（`QuickItemViewHolder#B8`）、
  `"prepareShow cardview"`（`ei5.j#J`）、
  `"renderOperationAd"`（`#b9`）、`"show type:"`（`ListenPromptBarDelegate#Q1`）。
- `KugouTargets.V20889` 只放**天生逐版本漂移**的资源 id 和已确认改名的类/方法
  （`playbar.f1#y`、`ListenPromptBarDelegate#w0`、`lv.eg`、`yu.d#C`、`QueueListSlidingLayout#K0`、`PlayerScrollMenu#t2`）。
- `MinePromoFeature`：徽章与两张卡合并成一条结构 hook（`void(View, UserInfoHelper, *)` 唯一匹配），
  用 `args[0]` 当头部根视图；`id/qzh`（会员自己的铭牌）不在隐藏名单里。
- `HomePromoFeature`：角标按 `B8` 绑定 + 版本 id 定位；促销卡按 `J()` 预备入口拦截。
- `PlayerPromoFeature`：迷你条提示条按 `Q1`/`w0`，播放条 `f1#y`，挂件 `canShow→false` + `setVisibility` 兜底，
  队列 `K0`，菜单提示条改为 `TextView#setText` 按文案前缀识别后压父行。
- `ViewVisibilityGuard` 增加 `registerBadgeId()`，让逐版本漂移的资源 id 也能获得「异步重显时继续隐藏」的保护。

### 实测结果

```
symbols: source=dexkit resolved=14/14 scanMs=1334
install summary: hooks installed=52 skipped=3
lost=[probe.reward.qualification, probe.reward.submit, probe.browse.landingPageCallback]
```

`skipped` 的 3 条全是 `reward.probe=1` 打开的调试探针（`we5.i` 在 20.8.8 已改名），
Tier 1/2/3 核心规则 0 跳过。命中日志：

```
hidden home VIP badge
hidden audiobook VIP badge
suppressed listen prompt bar (root id=0x7f0a6979 -> GONE)
hidden mine VIP badge
hidden mine VIP center card
hidden mine coin center card
hidden free-mode pendant view (setVisibility -> GONE)
hidden player menu listen prompt row
```

界面逐项确认：我的页「¥1开通VIP/¥8开通SVIP」角标、会员中心卡、金币中心入口消失，
会员铭牌与勋章仍在；首页头像旁角标与迷你条上方提示消失；播放页右侧挂件（含 ×）与底部
「剩余免费听歌时长…续时长」消失；「更多」菜单顶部提示行消失；搜索首页 banner 仍然被拦。

截图：`_artifacts/shots/r1_mine.png`、`r1_home.png`、`r1_player.png`。

### 未验 / 待办

- **队列 VIP 横幅**（`QueueListSlidingLayout#K0`）：已安装并在真机上验证——
  队列里放入会员歌曲后，播放页队列不再弹出会员推广横幅（用户 2026-12-01 实测）。
- **20.6.4 真机回归**：设备未回退，本轮只保证审计分支代码未改动（新增逻辑全在 `else` 分支）。
  下次回到 20.6.4 时需要跑一次 `install summary` 对比（基线：53~61 条，视 flags 而定）。
- **菜单提示条用的是全局 `TextView#setText`**：过滤条件只是一次 `contains`，但严格说偏离了
  「不对高频全局方法下 hook」的纪律；后续应换成该 panel 的专用绑定入口（本轮未找到，`t2` 与 `id/hwl1` 都不成立）。

---

## 免费听补时长在 20.8.8 上恢复（2026-12-02）

宿主升到 20.8.8 后自动领取整个失效，日志第一行就写着原因：

```
12-02 15:52:50.786 [INFO] skip auto-claim: unsupported host version 20889
12-02 15:52:50.813 [WARN] skip hook probe.reward.qualification: method not found
12-02 15:52:50.813 [WARN] skip hook probe.reward.submit: method not found
```

`AutoClaimFeature.requiresAuditedVersion = true` 把功能整体挡在版本号外面，
而实际需要改的只有类名/方法名/参数个数三处漂移。

### 修复后的装载证据

```
12-02 16:08:11.292 [INFO] host versionCode=20889 matches supported profile (20.8.8)
12-02 16:08:12.941 [INFO] symbols: source=dexkit resolved=16/16 scanMs=1556
12-02 16:08:13.008 [INFO] auto claim enabled (need-based): ...
12-02 16:08:13.008 [INFO] auto claim targets [V20889]: qualification=pk5.i#l submit=pk5.i#m(16)
12-02 16:08:13.087 [INFO] install summary: hooks installed=54 skipped=3
```

`resolved=16/16` 说明新接入的两条 URL 锚点（`task_video/qualification`、`task_video/reward`）
在 20.8.8 上各唯一命中。

### 三次真实发奖（同一天、同一账号）

| 任务 | `task_type` | level | 请求 | **实发** | `issued_detail` |
|---|---|---|---|---|---|
| `HomePageIconRedDot` | 1 | 1 | 10800 | 1800 | `c_seconds > max_seconds` |
| `ImportPlaylist` | 1 | 1 | 86400 | **86400** | `s_seconds == c_seconds` |
| `pushtips` | 5 | 4 | 7200 | **7200** | `stepped_duration cal res 7200, times: 3, ams_count: 4` |

余额逐次核对（`authLeftSeconds`）：

```
1077  → 87476   (+86400, used 1→2)
87445 → 94645   (+7200,  used 2→3)
103387 → 189786 (+86400, used 8→9)   ← ImportPlaylist 第二次，仍是 86400
```

第三次与第一次是同一个任务、同一天，实发量完全一致，说明**大额任务可重复领取**。

### 这一轮踩的坑（都记下来，避免重犯）

1. **`area_id` 留空被拒**。服务端原文 `{"status":0,"error_code":30028,"data":{"message":"area_id illegal"}}`，
   而这个错误码在客户端代码里搜不到，只能靠打印响应原文（`c#b()`）定位。
2. **参数按下标逐位写死**。20.8.8 在中间插入 `int savedTime`，导致 `sourceId`(long) 被填成 `"02"`，
   报 `argument 14 has type long, got java.lang.String`。改为前 9 位写死 + 尾部 6 位从末尾锚定。
3. **`forceClaim` 自激**。补完触发 `refreshQualification` → `captureQualification` → `wakeUp`，
   连续提交把次数打光。已加「每进程一次」闸门。
4. **把 `forceTask` 兜底造成的假象当成服务端行为**。曾记录「阶梯任务领满后退化成单值」，
   实际 `pushtips` 的 `task_type` 全程为 5、`total_number=0`（不限次数），用户 UI 上一直显示可领。
   假象来源是查不到 id 时兜底成 `TaskCandidate(forced, 1, 0)`。**已删除该兜底。**
5. **候选池跟着宿主请求缩水**。宿主切到详情页那套 id 数组后，刷新只问那 10 个 id，
   `ImportPlaylist` 就从候选池消失，看起来像「服务端下架」。已改为累积并集。

### 日志降噪

实测一次会话 350 行里 165 行（47%）来自两个探针，其中 `RewardAdFreeListenRecordManager#L0`
一个方法占 99 行。改动：`stepDuration` 只在值变化时打印；任务表只打大额任务（`seconds > 3600`）
与一行汇总；`ModuleLog.debug()` 默认不落文件（曾攒到 2.9 MB）。

### 未验

- **跨天重置后的完整自然流程**：本轮 `used=9/10`、剩余约 52h，没法在不烧额度的前提下验证
  「剩余 < 900s 自动补」的完整触发。次日 `usedTimes` 归零后需跑一次真实场景。
- **20.6.4 回归**：设备未回退，本轮改动全在 20.8.8 上验证。

---

## 首页听书卡的「超值开通即享畅听」（2026-12-02）

首页「听书·电台」分组里，推荐卡标题右侧有一条「超值开通即享畅听 ›」。它**不在**
`q8.d`/`ba.d` 的广告位登记表里，是运营位，所以从广告位总表出发永远找不到它。

### 定位过程（Frida → rust_ASC → 回写）

1. `dump_views.js -a text=超值` 命中 0 条——因为文案是服务端下发的，
   `LBookVipEntranceData#getOpenButtonText()` 写进来，整包搜不到这几个字。
2. 改用控件 id（ASCII，不会被控制台编码破坏）：`dump_views.js -a id=0x7f0abaf8`
   拿到完整祖先链：

   ```
   KGUITextView(ext1, 0x7f0abaf8)
    → LBookRecCardVipLayout(h201, 0x7f0ad194, 子节点 5)
      → TingRecCardHeaderLayout(h1w0, 0x7f0ad18b)
        → TingRecCardLayoutV2 → TingRecRecyclerView(list) → KG11TingMainPageNested...
   ```

3. `rust_ASC getclass` 读 `LBookRecCardVipLayout`：`init()` 把三个 TextView 存进
   `d`/`e`/`f`，`ext1` 是 `d`；`setTextParams()` 在文案含 `{vip_price}` 时会拆成三段
   分别写 `d`/`e`/`f` —— 这解释了为什么搜字符串一无所获。
4. `findrefs` 上溯唯一调用点 `ProgramBinder$ProgramViewHolder#q4`，看到宿主**自带**
   "不展示"分支：

   ```java
   if (!bean.canShowLBookVipEntrance(bean)) {
       header.setLBookVipViewGone();     // 宿主自己隐藏
       bean.setShowEntranceType(-1);
   } else {
       vipLayout.setVipEntranceData(...);  // 才是展示
   }
   ```

5. `findrefs method setLBookVipViewGone` 只有这一个调用点，说明改判不会波及其它入口。

### 为什么拦判定而不是隐藏控件

`h1w0`（`TingRecCardHeaderLayout`）是**整个卡片头部**，标题、播放全部、倒计时都在里面，
整体 `GONE` 会把卡片本身搞坏——这正是 AGENTS.md 里「共享容器不要整体 GONE」那条。
`LBookRecCardVipLayout` 虽然是专用容器，但宿主已经有现成的隐藏分支，让它自己走即可。

### 实测结果

```
hook installed: vip.ui.lbookCardVipEntrance -> ProgramBean#canShowLBookVipEntrance
install summary: hooks installed=57 skipped=1 lost=[probe.browse.landingPageCallback]
hook hit[1]: vip.ui.lbookCardVipEntrance
suppressed audiobook card VIP entrance (ProgramBean#canShowLBookVipEntrance -> false)
```

界面复核（`uiautomator dump` 导出的 XML 直接按字节查）：

```
id/ext1 存在: False
h201    存在: False
```

卡片标题、「全部播放」与其它运营位均不受影响。

**未做对照实验**（用户确认 `hook hit` 已足够）。**20.6.4 未上机**：该方法在两版上签名
完全一致（`canShowLBookVipEntrance(ProgramBean)Z`，20.6.4 的 `getclass` 已核对），
但设备未回退，因此只在 20.8.8 上验证过。


## 昵称右侧的「靓」徽标（2026-12-02）

首页与「我的」页昵称右边各有一个六边形小图，里面一个「靓」字，无文字、无 desc 可用。
20.6.4 没有它。

### 定位过程

1. `dump_views.js -a res=fancy` 命中 0 —— 说明控件 id 里没有 `fancy`。
   内部代号其实是 **`VanityNumber`**，礼物/铭牌那套 `com.kugou.fanxing.fancyaccount`
   是另一套东西，搜 `fancy` / `lianghao` 都找不到这个图标。
2. 首页昵称行（`cl01` / `QuickUserInfoBarLayout`）子树：头像 `sdf`、昵称 `i0q1`、
   50px 宽的 `i_m0`、标签行 `cl20`。`i_m0` 里三个兄弟：
   `VanityNumberNameplateView(i_o0, GONE)`、`VanityNumberGuideAnimationView(i_m1, VISIBLE)`、
   `VanityNumberRenewalGuideAnimationView(i_n1, GONE)`。可见的那个就是它。
3. `findrefs method I0 class VanityNumberGuideAnimationView` → 唯一调用点 `ot0.p#z`；
   `findrefs method D0` → `ot0.p#D`。两条分别对应动态图与静态图。
4. `ot0.g$a#a(View,long)` 按 id 找到视图后建 `ot0.g` 容器，调用方只有两处：
   首页 `QuickItemViewBinder$QuickItemViewHolder#E6`、「我的」页 `lv.eg#M`。
   确认两页共用同一视图类，因此一条规则覆盖两处。

### 为什么拦加载而不是拦可见性

这个视图的可见性从不被宿主直接设：只有图片加载成功后的回调才 `setVisibility(0)`
并 `E0(1)` 上报"已展示"。若在 `setVisibility` 上拦，`E0(1)` 仍会执行，宿主会以为引导在位，
进而跳过 VIP 铭牌首帧（日志 `skip vip nameplate first frame, vanity guide is showing`）。
拦在加载这一步，视图永远停在构造时的 `GONE`，状态回调也不会触发，铭牌与其它徽标不受影响。

### 实测结果（20.8.8 / 20889）

```
hook installed: vanity.ui.guideIcon.static -> VanityNumberGuideAnimationView#D0
hook installed: vanity.ui.guideIcon.dynamic -> VanityNumberGuideAnimationView#I0
install summary: hooks installed=59 skipped=1 lost=[probe.browse.landingPageCallback]
hook hit[1]: vanity.ui.guideIcon.static
suppressed vanity-number guide icon (VanityNumberGuideAnimationView#D0 skipped)
```

**只命中静态路径 `D0`，动态 `I0` 一次未走**（这台账号上服务端只下发单张静态图）。
动态那条作为兜底保留，签名 `(String,String,String,RequestManager,Function0,Function0,Function1)`，
静态是 `(String,RequestManager,Function0,Function1)`，两者都按形状匹配、不写死混淆后的 `I0`/`D0`。

界面复核：首页与「我的」页昵称右侧的「靓」均已消失，昵称与头像位置正常，未留空白占位。

**20.6.4 未上机**：该类在 20.6.4 的 233,727 个类里不存在（`listclass` 空结果），
规则在那一档主动跳过，不计入 `lost`。

## 「我的」页免费听卡（2026-12-02）

「我的」页昵称下方那张 `免费听 / 剩余 N 分钟 / 分段进度 / 查看详情` 的卡。

### 定位过程

1. `dump_views` 按 `res=czy0` 展开子树，确认它是 `KGUIConstraintLayout`，内容只有
   `免费听`(`d000`)、`剩余N分钟`(`czz1`)、`AllDayBannerProgressView`(`d001`) 与
   `查看详情`(`czz0`)，块内没有第三方广告控件。
2. `trace_ui.js -a mode=vis -a id=0x7f0aa62e` 现场盯 `setVisibility`，切走再切回「我的」
   后拿到调用栈：`onFragmentResume → h#.ha → h#.ia → h#.Na → h#.Sa`。
   `Sa(h$e)` 就是绑定这张卡的方法，末尾 `G1.setVisibility(0)` 把卡片（`czy0`）显示出来。
3. `h#ia(boolean,String)` 按 `MyPageInfo#canShowAllDayBanner()==1` 在
   `Ra → Sa`（全天免费听卡）与老流程 `Na`（免费模式入口广告卡）之间二选一。
   **拦这个判定只会换成另一张老卡**，所以不动它。
4. 外层 `mm5`（`0x7f0a3e97`）在页面另两处也被复用（一次探测命中 3 个不同位置的同一个 id），
   属于共享容器，不能整体隐藏。

### 拦法

hook `h#Sa(h$e)`：先 `proceed()` 保留宿主全部绑定与 `Da/Ha/Ca/g8` 刷新逻辑，
再把卡片根 `id/czy0` 置 `GONE`。字段名 `G1` 是 R8 产物，不写死；按
「字段类型是 View 且 `id == 0x7f0aa62e`」查找并缓存字段。

### 实测结果（20.8.8 / 20889）

```
hook installed: vip.ui.mineFreeListenCard -> com.kugou.android.app.mine.tile.h#Sa
install summary: hooks installed=60 skipped=1 lost=[probe.browse.landingPageCallback]
hook hit[1..3]: vip.ui.mineFreeListenCard
hid mine free-listen card (com.kugou.android.app.mine.tile.h#Sa -> view 0x7f0aa62e)
```

界面复核：「免费听」整块消失，其下方「乐签」一行直接接四个入口（我喜欢/本地·云盘/听书/已购/全部），
没有留下空白占位或错位。

**20.6.4 未上机**：该版本 `com.kugou.android.app.mine.tile` 包仍是语义类名
（`FreeModeBaseCardTile` / `LocalEntryViewTile` / `RecentPlayTile`），没有 `h`，也没有这张全天卡，
规则在那一档只打一行 info、不计入 `lost`。

## 播放页「听歌回忆」侧栏 H5 的两块推广（2026-12-02）

播放页右滑出来的「听歌回忆」页里有两块要清掉：
「歌曲权益推荐」（蝰蛇母带 2.0 音质 / 纯净人声音效 / 下载歌曲，各带「使用」「下载」）
和今日听歌卡片里的「1.5 倍加速」黄色药丸。

### 为什么不是视图 hook

1. `uiautomator dump` 只导出底层播放页（3 个文本节点），回忆页一个都没抓到。
2. `dump_views -a text=歌曲权益推荐` → `matched:0`；而同一探针查 `水月陵` 命中 14、
   查 `HesitationSnow` 命中 19，说明**探针与中文参数都正常**，是这些文案真的不在 View 树里。
3. 窗口只有一个 kugou 活动窗口，里面唯一的铺满左半屏的控件是
   `com.kugou.common.widget.BaseWebView`（`id/ip41`，x 0–1335）。
4. 这个 WebView 是 X5/TBS：`com.tencent.smtt.sdk.WebView`，**不是** `android.webkit.WebView`
   的子类，按 `android.webkit.WebView` 扫只能扫到一个空的内部类 `WebView$a`（url/历史全空）。
   它的方法还必须在主线程调用，直接读会抛
   `A WebView method was called on thread 'Thread-95'`。

### 拿到内容与结构

用「主线程 post + 结果存 globalThis + 分两次取」的方式在页面里执行 JS：

```
url: https://activity.kugou.com/sidebar/v-bf7d3bed/index.html?text_color=000000&layer_color=000000&mixsongid=28500139&singerid=201209
hasBenefit=true  hasSpeed=true
```

卡片子节点（`SongMemoryCard_card`）：`[0] svg` `[1] 歌曲回忆` `[2] 首次收听/累计播放`
`[3] h3 歌曲权益推荐` `[4] data-module=sound_quality_effect`。
所以只藏 `[3]`、`[4]`；「1.5 倍加速」是 `UserListenCard_levelRow` 里
`role=button` 的 `svipPill`。

### 实现与实测（20.8.8 / 20889）

`SidebarWebPromoFeature`：拦 `WebView#loadUrl`，地址含 `activity.kugou.com/sidebar/` 时
延迟 1.2s 注入隐藏脚本（按文案定位，类名带打包哈希不可用；`MutationObserver` 兜重渲染）。

```
hook installed: web.sidebarPromo.loadUrl -> com.tencent.smtt.sdk.WebView#loadUrl
hook installed: web.sidebarPromo.loadUrl -> com.kugou.common.widget.BaseWebView#loadUrl
install summary: hooks installed=64 skipped=1 lost=[probe.browse.landingPageCallback]
hook hit[1..3]: web.sidebarPromo.loadUrl
sidebar web promo hide armed (https://activity.kugou.com/sidebar/v-bf7d3bed/index.html?...)
```

界面复核：「歌曲权益推荐」三行整块消失、「1.5 倍加速」药丸消失；
「今日听歌 0.4 小时 / Lv.8 / 再听2.4w分钟，可升级」、「歌曲回忆」（首次收听 隆冬的下午、
累计播放 70 次 278 分钟）与「我和水月陵的听歌回忆」全部保留，无空白占位。

**20.6.4 未上机**：X5 类与侧栏页在两版都在，但设备未回退，只在 20.8.8 上验证过。

## 歌手页轮播里的 singer_page_banner（2026-12-02）

歌手页顶部「你已收听 TA 的歌曲 N%」那块是个自动左右轮播，翻到下一屏就是推广。

### 定位

1. `findrefs string singer_page_banner` → 曝光上报在
   `com.kugou.android.netmusic.bills.singer.detail.ui.view.c#P(int)`，点击上报在 `#O(View, AdsBean)`，
   数据请求走 `nl2.d#m`（`https://gateway.kugou.com/adp/ad/v1/singer_page_banner`）。
2. 反编译 `c` 后看绑定方法 `S(gl2.b)`：先遍历 `p18.f.data.ads`
   （`SingerPageBannerResult$DataBean#ads`）拼推广页，再拼听歌记录（`p18.a`）、
   直播（`p18.e`）、演唱会、回忆等，最后 `this.g.setData(列表)` + `notifyDataSetChanged()`。
3. `gl2.b` 的字段：`a`=SingerMemoryResult（听歌记录）、`e`=SingerLiveResult、
   `f`=**SingerPageBannerResult**（推广）、`c`=ConcertResult、`g`=GroupOnline。

### 拦法

hook `c#S(gl2.b)`，进方法前把 `gl2.b#f → data → ads` 这个 `List` 清空。
宿主里那段判定 `bf5.f.c(ads)` 随即为 false，自己跳过推广页；
听歌记录/直播/演唱会等与 `ads` 无关，照常拼接。只剩一页时 `C()` 里
`getItemCount() <= 1 → f.p()`，宿主自己停止自动轮播，不需要额外动作。

字段按**类型**找（`gl2.b` 中类型为 `SingerPageBannerResult` 的字段、其 `data`、
`DataBean` 中的 `java.util.List`），不写死混淆名；绑定方法按
「唯一参数的类型上有 `SingerPageBannerResult` 字段」识别。
三个类名在两版上都未混淆，`listclass` 已核对 20.6.4 完全一致。

### 实测结果（20.8.8 / 20889）

```
hook installed: ad.singerPageBanner -> com.kugou.android.netmusic.bills.singer.detail.ui.view.c#S
install summary: hooks installed=65 skipped=1 lost=[probe.browse.landingPageCallback]
hook hit[1]: ad.singerPageBanner
cleared singer page banner ads (com.kugou.android.netmusic.bills.singer.detail.ui.view.c#S, 1 ad page(s))
```

界面复核：轮播只剩「你已收听 TA 的歌曲 11%」一页；间隔 5 秒连拍三张，
轮播区域像素完全一致（三次 md5 相同），确认不再自动切换到推广页。
播放全部/关注、听众数、四个 tab 与歌曲列表均不受影响。

**20.6.4 未上机**：三个类名与结构在两版一致，但设备未回退，只在 20.8.8 上验证过。

### 补充：侧栏 H5 的变体与残留（同日第二次迭代）

第一版规则上线后真机暴露三个问题，逐个修掉：

1. **权益块整块又回来了。** 原因不是选择器错，而是注入脚本的
   `MutationObserver` 写了"跑满 60 次就断开"——React 初始挂载产生的 mutation
   就把这 60 次烧穿了，歌曲数据到达后重渲染出来的区块没有观察者在管。
   改成：观察者常驻 + 120ms 合并触发 + 前 60 秒每秒兜底轮询 + `pagehide` 时释放。
2. **标题在另一个变体里换成了 `div`。** 有「歌曲回忆」统计时标题是
   `h3.SongMemoryCard_sectionLabel`；没有统计时整卡退回 `SongMemoryCard_noMemory`，
   标题变成 `div.SongMemoryCard_heroTitle`。改成两个组件名前缀一起选，再用文本确认。
   （CSS module 只哈希后缀，`SongMemoryCard_*` 前缀稳定。）
3. **清完还剩一条 18px 的空壳。** `[data-module="song_memory"]` 容器仍在：
   卡片子节点都被 `display:none` 了，只剩内边距。改为量整卡高度，≤24px 就连容器一起收。

同期还清了两处：

- **用户名旁的 VIP 徽标**：它是图片，DOM 里没有文字（`document.body.innerText` 里搜不到
  "VIP"），实体是 `div.UserListenCard_vipIconWrap[role=button] > img[alt="VIP"]`。
- **「单曲购买 · 购买单曲，永久拥有 / 去购买」**：在 `SingerMemoryCard_wrap` 里的一个
  `section.sectionShared_section`，藏它所在的 `section`。

页面自己的开关（`window._REJECT_DATA_.switchConfig`，共 21 项）与本组规则相关的四项：

```
showSongBenefits / showUserSpeedBtn / showUserVip / showSongMemoryBlock
```

开关为 false 时对应 DOM 根本不存在，隐藏函数空转——这点在 `heroTitle` 变体上实测到了：
该变体里 `[class*="SongMemoryCard_sectionLabel"]` 命中 0，脚本不报错也不误伤别的内容。

最终界面：今日听歌卡（用户名 / 今日听歌 0.4 小时 / Lv.8 / 再听2.4w分钟，可升级）、
「我和ゆずソフト」卡（听歌总数 1 首 / 听歌时长 0 分钟 / TA的勋章）保留，
权益块、1.5 倍加速、VIP 徽标、单曲购买全部消失，无空壳残留。

## 歌单详情页的「投稿赚赏金」引导条（2026-12-02）

文案是「歌单品味不错，用AI工具投稿赚赏金」，在歌单头部「播放全部 / 暂无收藏」按钮下面。

### 定位

1. `dump_views` 按文案命中控件 `KGUITextView id/f3i0`，父级是
   `KGUILinearLayout id/f3b1`，再上是一层 `FrameLayout id/v9z`；宿主是
   `com.kugou.framework.uiframe.FragmentViewPlaylistLocal`。
2. `findrefs string` 搜文案与「投稿赚赏金」都为空 —— 说明它不是代码常量、也不是服务端下发。
3. 按小端 uint32 在 APK 的 `res/**.xml` 里扫 `id/f3b1`，命中唯一一个文件
   `res/a/f10.xml`，`aapt2 dump xmltree` 确认：这就是**一个独立布局**，根 `FrameLayout id/v9z`，
   里面写死了图标、文案（`android:text`）和箭头。`aapt2 dump resources` 给出它叫 `layout/f10`（`0x7f0d1cf9`）。
4. 两次现场探针（`setVisibility` by id / `setText` by 文案）都是 0 命中 —— 该行是布局默认可见，
   且 MediaActivity 会缓存页面，重进不重新写文案。

### 拦法

hook `FragmentViewPlaylistLocal#c(KGFrameworkFragment, boolean)` 与
`FragmentViewPlaylistNet#c(...)`（本地歌单 / 网络歌单两种外壳，切换歌单时复用同一视图），
回调后按 `id/v9z` 找行并在 200/800/2000ms 各扫一次（兜住内容异步 attach），置 `GONE`。

不 hook `LayoutInflater`：那会给全App 的 inflate 加钩子，为一行推广不值。

### 实测结果（20.8.8 / 20889）

```
hook installed: vip.ui.playlistAiSubmitPromo -> com.kugou.framework.uiframe.FragmentViewPlaylistLocal#c
hook installed: vip.ui.playlistAiSubmitPromo -> com.kugou.framework.uiframe.FragmentViewPlaylistNet#c
install summary: hooks installed=68 skipped=1 lost=[probe.browse.landingPageCallback]
hook hit[1]: vip.ui.playlistAiSubmitPromo
hid playlist AI-submit promo row (FragmentViewPlaylistLocal#c -> 0x7f0a6cd0)
```

界面复核：该行消失，「播放全部 / 暂无收藏」下面直接是「32首歌曲」，无空档。
同页的「AI智能推荐相似歌曲 / 去听听」见后续 `PlaylistAiRecommendFeature` 记录（已解决）。

## 推荐卡「▶ 免费听」、迷你播放栏推广、进度条下方引导与全部剩余 `ba.d` 广告位（2026-12-04）

- 宿主：`com.kugou.android` 20.8.8（`versionCode 20889`），Android 16 真机（`1b862d7c`）；20.6.4（`20649`）同步按 `rust_ASC` 核对签名，未降级真机验证。
- DexKit 缓存模式：`SCHEMA_VERSION = 4`，扫描项 16 → **20**，实机冷启动 `symbols: source=cache resolved=20/20`；带 `ad.probe.slots=1` 探针时 `install summary: hooks installed=72 skipped=0`，关闭临时探针、保留 `reward.autoClaim=1` 并安装本地 Release 包（R8）后为 `install summary: hooks installed=71 skipped=0`。

### 第一批：三处实机 UI 残留

1. **首页推荐卡标题栏右侧「▶ 免费听」**（`HomeFreeListenButtonFeature`，hook ID `ad.ui.homeFreeListenButton`）
   - `TingRecCardHeaderLayout#F()`（DexKit 锚点 `"免费听"`）与 `c0()`（`ViewVisibilityGuard` 条件守护）联合判断：当按钮文案为 `"免费听"` 时隐藏 `flPlayallViewGroup`（`View.GONE`），视图复用写入 `"查看歌单"` / `linkDesc` 时通过 `TextWatcher` 与动态谓词自动恢复可见。
   - 实测命中：`hidden home card header '▶ 免费听' button`；界面确认推荐卡标题右侧仅保留 `"••"`，下方普通歌单卡跳转按钮不受影响。
2. **迷你播放栏上方全套推广/VIP 引导条**（`MiniBarContactFeature`，hook ID `vip.ui.miniBarContact`）
   - 拦截 `com.kugou.framework.musicfees.vip.contact.a`（DexKit 锚点 `"showContact must in main thread!"`，20.8.8 `#O`，20.6.4 `#K`）；扫描并按类缓存实例的声明字符串字段，识别 `VipPlayBarContactContainer` 与 `VipDiscoveryPlayPageBarContactContainer` 时直接返回 `false`。
   - 实测多次命中（`hook hit[1..3]: vip.ui.miniBarContact`），迷你播放条紧贴音乐内容，上方「高品质音频 ¥9.9 升级听感」等推广条不再出现。
3. **播放页进度条下方引导槽位**（`PlayerCtrlTextEntryFeature`，hook ID `vip.ui.playerCtrlTextEntry`）
   - 拦截 `CtrlTextEntryHostView`（仅 20.8.8 存在）的 `(Any, Function0, Function0) -> void` 方法（`#a` 与 `#g`），跳过展示逻辑并强制置 `View.GONE`（覆盖「开启静噪强音，让蓝牙设备减少噪音干扰」及同类 VIP/音效入口）。
   - 实测切歌与蓝牙连接状态均干净（无引导条，进度条、时间与播放控制键正常）。

### 第二批：全部剩余 10 个 `ba.d` 广告位兜底与「我的」页崩溃排查

一次性覆盖 `ba.d`（20.8.8 共 20 位）中此前未实现的全部 10 位：`play_banner` / `playpage_link`（`PlayerExtraSlotsFeature`）、`mobile_window` / `multi_page_pendant` / `multi_page_pendant_playbar_pet`（`PopupAndPendantAdFeature`）、`home_kingkong` / `home_op_list` / `mobile_bottom_tab`（`HomeExtraAdSlotsFeature`）、`task_center_entrance` / `mine_link`（`MineExtraAdSlotsFeature`）。

- **真机捕获并修复的崩溃**：首版将 `MusicalNoteEntranceTextManager#f(TaskCenterEntranceADResult, String, boolean)` 统一直接返回 `null`；切到「我的」页时 `MusicalNoteEntranceTextManager#e(result, type)` 内部以 `withBackup=true` 调 `#f`，调用方 `musicalnote.entrance.a#l()` 默认其非空并直接调 `getMainHeading()`，触发 `NullPointerException` 并被 `FrameworkContentView#onMeasure()` 吞掉导致 `IllegalStateException: View with id -1: FrameworkContentView#onMeasure() did not set the measured dimension by calling setMeasuredDimension()`。
- **修复**：改为传入 `chain.proceed(arrayOf(null, args[1], args[2]))`——当 `withBackup=false`（富文本/材质渲染）时宿主返回 `null` 清空广告，当 `withBackup=true`（标题/兜底查询）时由宿主自行构造并返回清洁的 `DeaultText` 默认对象（`id=0`、`mainHeading=null`、`url=null`），两版源码（20.8.8 `#f` / 20.6.4 `#e`）行为一致。
- **修复后整轮实测（PID `26837`，零崩溃、`logcat -b crash -d` 为空）**：
  - 首页：`cleared home_kingkong ad data before render`、`blocked home_op_list (e#b -> empty)`、`blocked mobile_bottom_tab config entry`、`hidden home card header '▶ 免费听' button`、`vip.ui.miniBarContact`。
  - 「我的」页：`blocked task_center_entrance (MusicalNoteEntranceTextManager#f -> empty fallback)`、`blocked mine_link request (n9.a#g)`、`hidden mine free-listen card`、`hidden mine VIP badge / center card / coin center card`、`blocked mine banner data (j -> null)`，页面稳定展示「最近播放」与「歌单」。
  - 播放页与评论/搜索：`blocked player slot play_banner (getPlay_banner -> null)`、`blocked player slot playpage_link (getPlaypage_link -> null)`、`hidden free-mode pendant view`、`blocked comment flow ad (CU -> no request)`、`blocked search home banner material (Ud)`。
  - `ad.probe.slots=1` 本轮仅观测到已处理的 `home_userinfo_bar` 上报 1 次（当即被 `vip.ui.carrierOperation` 拦截隐藏），其余位零曝光。

### 补充轮次：播放页勋章星环弹窗与打开时底栏上移动作（同日 Release R8 实测）

- **问题现象**：1）播放页切歌或触发歌手勋章时，`音效 / 伴唱 / 视频` 与铃铛按钮上方会弹出 3D 星环 Lottie 旋转动画；2）打开播放页时底部虽然广告文案已清，但播放栏附近仍可见上移动作。
- **定位与处理**：
  - 勋章弹窗：定位到 `he0.a`（20.6.4 为 `ib0.a`），`P()` → `N()` 加载 `"https://androidbizstaticbssdl.kugou.com/ef1735d5783cc72c558ee7296f397dc2.json"` 覆盖在 `PlayerButtonMusicMedalView` 上方。通过 DexKit（`SCHEMA_VERSION = 5`，21 项扫描）以全 DEX 唯一字符串 `"isShow 未打开播放页，不显示"` 定位 `#K()`，注册 `vip.ui.playerMedalPopup` 使其返回 `false`，走宿主 `H()` 清理分支，原铃铛按钮不变。
  - 底栏上移动作：Frida 实机追踪捕获打开播放页时 `PlayerFragment#d70` 仍会调用 `PlayerListenPanel#setPanelStatus(true, true, true, false, false, null)`，触发 400ms `"Radio"` `ObjectAnimator` 并派发 `qb0.a(48/49)` 上移底栏。在 `PlayerPromoFeature#installListenPromptBar` 新增 `vip.ui.listenPromptBar.panelStatus` 拦截 6 参 `setPanelStatus(...)`：当 `canVisible == true` 时强制维持 `View.GONE` 并直接返回。
- **Release（R8）装机实测（PID `40588`，`1b862d7c`）**：
  - `symbols: source=dexkit resolved=21/21 scanMs=1837`
  - `install summary: hooks installed=73 skipped=0`（`reward.autoClaim=1`，无临时探针）
  - 实机开屏、切换播放页/切歌与进入「我的」页零崩溃；日志命中 `suppressed PlayerListenPanel slide-up animation (setPanelStatus(true) -> GONE)` 与 `blocked player medal popup (he0.a#K -> false)`，界面截图确认星环弹窗不再出现、底栏打开无上移。
- **补充：首页隐藏广告卡后的推荐流残余间隙消除（`ad.innerCard.itemDecor`，Release R8 PID `45263`）**：
  - 实测隐藏后的 `TaskCenterCompeteAdViewHolder` 虽已被压成 0×0 + `View.GONE`，但首页 `RecyclerView` 的间距装饰 `t4#getItemOffsets`（20.6.4 为 `k4#getItemOffsets`）仍会为其追加 `52px`（15dp）底部偏移，导致相邻卡片间出现 `35px + 52px = 87px` 的明显黑边间隙。
  - 通过 DexKit（`SCHEMA_VERSION = 6`，22 项扫描，`resolved=22/22`）以 `"TingRecMainMultiAdapter"` + 方法名 `getItemOffsets` 精准定位；对 `view.visibility == View.GONE` 直接 `outRect.setEmpty()` 跳过原偏移计算，并在折叠时视需要触发 `invalidateItemDecorations()`。
  - Release（R8）真机冷启动 `install summary: hooks installed=74 skipped=0`，命中 `cleared home feed ItemDecoration gap for collapsed GONE card (t4)`，实机测量相邻卡片间隙由 `87px` 恢复为标准的 `35px`。
- **补充：「我喜欢 / 最近播放」顶部轮播横幅及空白占位框消除（`FavBannerCarouselFeature`，Release R8 PID `59825`）**：
  - 实机进入「我喜欢」页后，`KGRecyclerView$ExtraAreaHolder` 内存在 `ViewFlipper`（`1440x157`）在两张子视图间轮播：`FrameLayout` 包裹已被 `vip.ui.feeBanner` 置为 `GONE`（0×0）的 `FeeStrengthenBarView`（`VIP_SONG_COUNT`），导致轮播到这一页时出现 157px 空白框；轮播到另一页则是 `pe2.d` 生成的蓝宠唤醒广告条（「把收藏夹里的歌叫醒 / 听听收藏夹里…的歌   一键播放 >」）。
  - 反编译确认 `pe2.d1`（`FavAudioBannerDelegate` `pe2.j` 与 `RecentAgentBanner` `pe2.r2` 共用）管理 `VIP` / `AIK` / `RADAR` / `AGENT` 四类 `FavBannerEntry`（`pe2.f1`），由 `pe2.d1#t(List)`（唯一字符串锚点 `"desiredEntries"`）注入 `ViewFlipper`，蓝宠请求开关在 `pe2.i2#a()`（唯一锚点 `"TMEAB0Myfavorite0agentban"`）。20.6.4 无 `pe2.d1` / `Agent`，对应回调为 `w92.f#a(FeeStrengthenBarView, boolean)`（已通过 `rust_ASC` 核对签名，未降级真机）。
  - 新增 `FavBannerCarouselFeature`（DexKit `SCHEMA_VERSION = 7`，25 项扫描，`resolved=25/25 scanMs=1848`）：在 20.8.8 上给 `pe2.d1#t` 传入空列表并让 `pe2.i2#a()` 返回 `false`；在 20.6.4 上跳过 `w92.f#a`。
  - Release（R8）真机冷启动 `install summary: hooks installed=76 skipped=0`（`reward.autoClaim=1`），零崩溃（`logcat -b crash -d` 为空）；日志命中 `disabled fav/recent agent carousel AB (i2#a -> false)` 与 `cleared fav/recent banner carousel (d1#t 1 -> 0)`，`uiautomator` 实测首曲目 `Luster piece` 行首坐标由 `y=1059` 上移 157px 至 `y=902`（整行 `[0,862][1440,1093]` 紧贴工具栏 `[0,722][1440,862]`），等待 4 秒截图复核无空白占位且无蓝宠唤醒横幅。

## 首启扫描把开屏钉死：改为「只读缓存 + 后台扫描 + 自动重启」（2026-12-04）

- 宿主：20.8.8（`20889`），Android 16 真机（`1b862d7c`）。本轮改动与宿主版本无关（不涉及符号锚点），未在 20.6.4 上降级实测。

### 现场证据（改之前）

- 用户报告：首次进入应用触发 DexKit 扫描后**一直卡在开屏**，不进入也不自动重启，需要手动重启。
- 抓 `am start -W`：`Status: ok / LaunchState: COLD / Activity: com.kugou.android/.app.MediaActivity / TotalTime: 4385`，但随后连续 6 次采样 `topResumedActivity` **全部停在 `SplashActivity`**，`screencap` 画面就是「就是歌多」开屏（截图 `scan_t1..t6.png`），`mCurrentFocus=null`。
- 模块日志（pid `31776`）：`21:09:17.993 dexkit loaded via System.loadLibrary` → 下一条 `install summary` 直到 **`21:18:09.273`** 才出现，中间 `21:09:20.281` 之后主线程没有任何日志；也就是说安装流程整整停在扫描返回后的第一批 hook 之前。
- 线程态（pid `35832`，第二次复现，日志同样停在 `dexkit loaded`）：`/proc/<pid>/wchan` 与**全部 33 条线程**的 `wchan` 都是 `do_freezer_trap`，`state=S`。
- **两条需要如实记录的干扰因素**：① 第二次复现前我执行过 `input swipe`，把宿主切到了后台，因此"被冻结"这一步是我自己触发的；② 我曾对 pid `31776` 跑 `debuggerd -j`（ptrace），那之后的 8 分钟停顿不能全部归因于原缺陷。
- 但两者共同指向同一个结构性问题：**40 项扫描内联在 `onPackageReady`（主线程、开屏未画完）里**，`scanMs` 实测 `2062 / 2188 / 3806` 毫秒全部压在开屏上；一旦这期间宿主被判后台冻结，主线程上的 native 扫描跟着冻住，停顿时长变成无上界——解冻后又能自己跑完，正是"卡住但不用杀进程，重启就好"的观感。

### 改后实测（Debug 包，删掉 `kugouhook.symbols.json` 与 `kugouhook.scan` 模拟首启）

1. `21:40:04` 冷启动：`Status: ok / TotalTime: 4470`（开屏不再被扫描钉住）。
2. pid `41588`：`symbols: source=pending resolved=0/40` → `install summary: hooks installed=39 skipped=0 deferred=31 (symbol scan pending)`。**`skipped=0`**：31 条依赖符号的规则记入 `deferred` 而不是 `lost`。
3. `21:40:17.789 symbol scan finished: source=dexkit resolved=40/40 scanMs=3806; restarting host once` —— 扫描在 `kugouhook-symbol-scan` 守护线程跑完，主线程全程未被占用。
4. `21:40:20.229` 新 pid `42134` 自动起来：`symbols: source=cache resolved=40/40` → `install summary: hooks installed=77 skipped=0`。**自动重启由 `getLaunchIntentForPackage` + `killProcess` 完成，日志无 `relaunch intent failed` / `self restart failed` / `cache not reusable` 任何一条回退警告。**
5. 首轮与次轮已装 id 做集合差：次轮 77 条为首轮 20 条的**严格超集**（`comm -23` 为空），即 deferred 的 31 条 + 其余在重启后全部装上，无遗漏、无重复安装。

### Release（R8）洁净冷启动（删除 `kugouhook.audit` 后）

- `21:44` 装 Release 包 → `am force-stop` → 冷启动 `Status: ok / TotalTime: 4385 / WaitTime: 4389`。
- pid `44909`：`symbols: source=cache resolved=40/40 scanMs=3806`、`install summary: hooks installed=77 skipped=0`，无 `defer hook`、无 `hit audit enabled`（临时标记已清）。
- `logcat -b crash -d` 输出 **0 行**。
- 界面与功能复核由用户在真机确认：全部功能正常。
- 设备侧清理：删除 `kugouhook.audit`、`kugouhook.symbols.json.bak`、`kugouhook.flags.bak`、`kugouhook.flags.bak2`、`/data/local/tmp/probe_threads.sh`；`cache/` 仅剩 `kugouhook.flags`（`reward.autoClaim=1`）、`kugouhook.log`、`kugouhook.scan`（本轮新增的扫描冷却标记）、`kugouhook.symbols.json`。

## 20.9.2 适配与歌单页「N 首歌曲」下的空带（2026-12-04）

宿主升到 20.9.2（`versionCode=20929`）。这一轮做了两件事：把符号解析从 `37/40` 修回
`40/40`，以及清掉歌单详情页那条由我们自己留下的 30dp 空带。

### 20.9.2 的三个失配符号

首轮 `resolved=37/40`、`skipped=2`，缺 `homeFeedItemDecorMethod`、
`listenPromptRootField`、`listenPromptBindMethod`。逐条用 `rust_ASC` 核对后：

| 符号 | 20.6.4 | 20.9.2 | 原因 |
|---|---|---|---|
| `homeFeedItemDecorMethod` | `k4`（只有 `getItemOffsets`） | `q5` | `TingRecMainMultiAdapter` 在 20.9.2 已不是类，只剩日志字符串与强转，字符串锚点失效 |
| `listenPromptRootField` | `View` | `ViewGroup` | 字段类型从 `View` 变 `ViewGroup`，精确类型过滤把候选集清空了 |
| `listenPromptBindMethod` | — | `y0` | bind 方法由 20.8.8 的 `w0` 改名（show 由 `Q1` 改 `U1`，两者都有 `"show type:"`） |

改法是：`homeFeedItemDecorMethod` 改走**结构规则**（`searchPackages("com.kugou.android.app.newtingtab")`
+ 同时声明 `getItemOffsets` 与 `onDrawOver` 的类），并保留 `TingRecMainMultiAdapter`
字符串锚点作为兜底；`listenPromptRootField` 放宽到 `{View, ViewGroup}`。

**兜底必须留的证据**：结构规则在 20.6.4 上会失败——`listmethod` 确认 20.6.4 的 `k4`
**只有 `getItemOffsets`、没有 `onDrawOver`**，三条规则里只有字符串锚点能命中它。
所以改成"结构优先、字符串兜底"，而不是把旧锚点删掉。

修后实测（Debug，冷启动）：

```
symbols: source=cache resolved=40/40 scanMs=3926
install summary: hooks installed=77 skipped=0
hooks land: q5#getItemOffsets / ListenPromptBarDelegate#y0(bind) / #U1(show) / PlayerListenPanel#setPanelStatus
logcat -b crash -d → 0 行
```

### 歌单页「118 首歌曲」与第一首之间的空带

现象：歌单详情页 `N 首歌曲` 标题行和第一首歌之间，固定空出 185px；条里没有任何控件。

定位（Frida 现场 + `rust_ASC` 对读）：

1. `dump_subtree` 逐层向上：标题 `hr01` → `dze` → `e2i` → `ge41` → `ge50` → `qkw`（`[0,1423,1440,1598]`），
   再往下是 `CoverSwipeGestureView#egu` → `TabListView#list`。
2. 列表的第 0 个 child 是一个 `LinearLayout`（`[0,1598,1440,1703]`，105px），里面只有一个
   `FeeStrengthenBarView#tzv`，而它的两个内容容器 `imx0` / `d3v` 全是 `GONE`。
3. `listinfo` 读出：`listPaddingTop=175`、`holderHeight=holderMeasured=105`、`headerCount=1`，
   即这 105px 就是 ListView 表头；`AbsListView$LayoutParams` 说明它是 `addHeaderView` 加的。
4. `rust_ASC getclass special.superior.ui.a` 看到 `W0()`：`addHeaderView(f0)` 后
   `f0.addView(g0, LP(-1, 30dp))` —— 30dp 在 560dpi 上正好 105px，高度是写死的。
5. `bar_content.js` 把 `imx0` / `d3v` 强设为 `VISIBLE`，**读回来仍是 8**，说明有钩子在拦。
   命中点就是本模块的 `vip.ui.menuListenPrompt`：全局 `TextView#setText` 按
   「免费听歌权益 / 剩余免费听歌时长 / 赚更多时间」认人，而这条的跑马灯文案是
   「免费听歌权益剩余时长1466:47 … 赚更多时间 >」，于是它把**条里的内容容器**登记成
   badge 并永久 `GONE`，整条只剩空壳。

修法两条（见 `docs/ARCHITECTURE.md` 同名小节）：

- `installMenuListenPrompt` 命中后向上看 5 层，落在 `FeeStrengthenBarView` 里就放过；
- `vip.ui.feeBanner` 的 `collapseBarSlot()` 在表头槽位上把条置 `GONE` 的同时把 LP 高度归零，
  并且必须在表头第一次测量之前生效。

**为什么"只置 GONE"不够**（同一次会话里逐项试过，都无效）：

| 尝试 | `holderMeasured` |
|---|---|
| 条置 `GONE` + `list.requestLayout()` | 105 |
| 表头 LP `height=0` + `requestLayout()` | 105 |
| 再加 `holder.forceLayout()` + `list.forceLayout()` + `invalidateViews()` | 105 |
| 滚动离开表头再滚回（强制复用/重测） | 105 |

### 改后实测（20.9.2 / 20929）

Debug：

```
install summary: hooks installed=77 skipped=0
suppressed fee banner: LIMIT_TIME
hidden player menu listen prompt row      ← 播放页「更多」菜单那条仍然正常拦
```

界面像素（1440×3200，`screencap` + PIL 逐行统计）：

| 指标 | 修复前 | 修复后 |
|---|---|---|
| 标题行文字 | 1481–1534 | 1481–1534 |
| 空带 | 1535–1719（185px） | 无（1535–1614 为正常行距） |
| 第一首歌起点 | y=1720 | **y=1615**（上移 105px） |
| 表头 `holderMeasured` | 105px | **0px** |

Release（R8）：`symbols: source=cache resolved=40/40 scanMs=3926` →
`install summary: hooks installed=77 skipped=0`，`logcat -b crash -d` **0 行**，
冷启动 `TotalTime: 3579`。

### 本轮需要如实记录的一次闪退（由我的调试脚本引起）

`22:26:12` 宿主进程 `SIGABRT`：`dumpsys activity exit-info` 给出
`reason=2 (SIGNALED) status=6`、`pss=0.97GB rss=1.2GB`，落点正好是我那个**重版**
Frida 树遍历脚本（`find_band.js` 第一版，对每个相交节点再递归统计子树）的 10.67s 运行窗口；
`/data/tombstones` 与 `/data/system/dropbox` 都没有对应条目，模块日志在崩溃前无任何异常行。
判定为**调试脚本自身**（Frida 侧对整棵树反复 `Java.cast` / `Rect.$new`）导致的对象/内存压力，
不是模块缺陷；随后改用"按 id 单点探测 + 只读少量属性"的轻量脚本，未再复现。
记下来是因为：**调试手段本身也会把宿主搞崩，事后必须区分清楚，不能算成模块的问题。**

## 免费听自动补时长在 20.9.2 上的复核（2026-12-04）

宿主升到 **20.9.2 / versionCode 20929**（设备上升级时间 21:54，安装包
`kugou-20929-base.apk` 182,972,802 字节）。零硬编码重构之后没有加任何版本映射，
符号全部由 DexKit 按 URL 锚点重新定位，本轮只需确认「发奖协议还能不能跑通」。

### 环境与启动

```
module: v0.1.7 (versionCode=8)
host versionCode=20929 matches supported profile (20.9.2)
flags: defaults=[...], file=[reward.autoClaim=1]
symbols: source=cache resolved=40/40 scanMs=3926
install summary: hooks installed=77 skipped=0
cold start TotalTime: 3419 ms（冷启动到 MediaActivity）
```

`resolved=40/40`、`installed=77 skipped=0`：锚点在新版上全部命中，没有一条掉队。

### 第一轮：提交路径（`reward.forceTask=ImportPlaylist` + `reward.forceClaim=1`）

```
22:47:16.344 auto claim: qualification left=87580s used=0/10 canShow=1 area=02
                          steps=[1800, 1200, 1800, 1200, 1800, 1200, 1800, 1200, 1800, 1200]
                          candidates=50 top=ImportPlaylist(1/86400s),pushtips(5/6000s),playPagePendant(5/6000s)
22:47:16.346 auto claim: remaining 87580s < 900s -> trying 1 candidates (stepped=0) forced=ImportPlaylist
22:47:16.348 auto claim: submit ImportPlaylist type=1 level=1 asked=86400s
22:47:16.794 auto claim: granted=86400s detail=, 86400,86400,s_seconds == c_seconds
22:47:16.812 auto claim: topped up via ImportPlaylist (total 1 this process)
22:47:16.828 [WARN] auto claim: refresh qualification failed:
                     IllegalArgumentException: Wrong number of arguments; expected 4, got 3   ← 缺陷
22:47:30.001 auto claim: qualification left=173967s used=1/10                              ← 宿主自己请求，顺带纠正
```

余额核对：`87580 → 173967`（+86387，差额是两次日志之间真实流逝的秒数），`used 0 → 1/10`。

**发奖协议本身没变**，16 参的布局也没变；出问题的是我们自己那次「领完刷新资格」。

### 缺陷与修复

20.9.2 把资格查询挪到 `xj5.i#s(JSONArray, String, boolean, boolean)`，
3 参的 `l()` 只是委托 `s(ids, ext, withDefaults, true)`。URL 锚点在 `s` 里，
所以反射拿到的是 4 参方法，`m.invoke(null, arr, "", false)` 直接炸。

影响是**隐性**的：奖领到了，但缓存停在领取前的数值，界面上的剩余时长要等宿主
下一次自己请求 qualification 才会更新。

修法是按参数类型装配实参（`JSONArray` → id 数组，`String` → 空串，
`boolean` 末位 true、其余 false），不再写死实参个数。细节见
[REVERSE-NOTES.md](REVERSE-NOTES.md) 15.2。

### 第二轮：修复后复测（同样的强制开关）

```
22:49:31.001 auto claim targets [V20929]: qualification=xj5.i#s submit=xj5.i#m(16)
22:49:33.830 auto claim: granted=86400s detail=, 86400,86400,s_seconds == c_seconds
22:49:33.831 auto claim: topped up via ImportPlaylist (total 1 this process)
22:49:34.012 auto claim: qualification left=260243s used=2/10 ... candidates=50
```

领完 **185 ms** 后就由模块自己刷新成功，**没有任何宿主请求介入**
（宿主的请求在 22:49:51 才到，且带的是 19 个 id 的详情页套）。
余额 `173843 → 260243`（+86400），`used 1 → 2/10`。

### 第三轮：正常态（去掉强制开关）

```
22:50:03.526 auto claim targets [V20929]: qualification=xj5.i#s submit=xj5.i#m(16)
22:50:06.220 auto claim: qualification left=260211s used=2/10 canShow=1 area=02
                          candidates=50 top=ImportPlaylist(1/86400s),pushtips(5/6000s),playPagePendant(5/6000s)
```

剩余 260211s 远高于 900s 阈值，**没有提交、没有自激**，符合预期。

### 这一轮记下的两件事

1. **`stepDuration` 换了**：20.8.8 那天是 `[2400, 1800×9]`，20.9.2 是
   `[1800, 1200]` 重复五遍，`pushtips` 的 level=4 估算从 7200s 掉到 6000s。
   排序仍然按实发量，`ImportPlaylist(86400)` 依旧第一，所以策略不用改。
2. **`task_type` 在新版上没退化**：`pushtips` 领完后仍然是 `task_type=5`，
   与 14.6 的结论一致。

### 未验

- 20.6.4 / 20.8.8 回归未跑（设备已升级，手上只有 20.9.2）。
- 「剩余掉到 900s 以下时自然触发」仍未验证：当日 10 次里已用 2 次，
  剩余额度 260243s ≈ 72 小时，短期内掉不下来。
- `ad.probe.slots` 用的登记表类名 `ba.d` 未在 20.9.2 上复核（只影响探针，不影响拦截）。

## 歌单页「AI智能推荐相似歌曲 / 去听听」横条清除（2026-12-05，Release R8）

- **定位与机制（Frida 实机 + `rust_ASC` 20.6.4/20.8.8 核对）**：
  - Frida 现场抓取 `MyCloudSongListFragment`（`FragmentViewPlaylistLocal` 内 `KGPullListView` 头部容器 `Y0`）下存在 `RelativeLayout id/fd50`（`0x7f0abfad`，`1440×126`），含左侧 `SkinCommonIconText id/bcj`（「AI智能推荐相似歌曲」）与右侧 `KGUITextView id/bcl`（「去听听」）。
  - 现场用 Frida 置 `GONE` 后验证：`Y0` 与外层 `FrameLayout` 立即收拢为 `1440×0`，首曲 `Traveler's tale` `top` 由 `126` 变为 `0`（无残余间隙）。
  - `MyCloudSongListFragment#eY()`（20.6.4 `OX()`）调用 `AiRecUtil.n(boolean)` 控制 `this.O3`；返回 `false` 时 `OU()`（20.6.4 `yU()`）直接走 `!this.O3` 分支不插入（或移除隐藏）该视图并跳过 `LU()` 曝光上报。
- **实现**：新增 [PlaylistAiRecommendFeature.kt](app/src/main/java/dev/kugou/kugouhook/features/PlaylistAiRecommendFeature.kt)（hook ID `vip.ui.playlistAiRecommend`），通过未混淆类 `com.kugou.android.mymusic.playlist.airec.AiRecUtil` 上唯一的 `static boolean (boolean)` 签名直接拦截并返回 `false`。
- **真机验收（PID `23396`）**：
  - 冷启动 `symbols: source=cache resolved=40/40 scanMs=4226`、`hook installed: vip.ui.playlistAiRecommend -> com.kugou.android.mymusic.playlist.airec.AiRecUtil#n`、`install summary: hooks installed=78 skipped=0`。
  - 进歌单页日志命中 `disabled playlist AI recommend row (AiRecUtil#n -> false)`，`uiautomator` 确认「32首歌曲」`[53,1423][276,1561]` 与首曲 `Traveler's tale` `[291,1601][617,1671]` 之间无该横条，且 `logcat -b crash -d` 为空。

## 歌单页「歌单品味不错，用AI工具投稿赚赏金」改为前置拦截去动画（2026-12-05，Release R8）

- **复现与根因**：原 `PlaylistAiSubmitPromoFeature` 挂在 `FragmentViewPlaylist*#c` 并在 200/800/2000ms 后扫树隐藏，真机打开歌单时仍能看到该行先弹出再收起的动画。Frida 现场定位 `onClick` 所属类 `com.kugou.android.mymusic.playlist.view.head.BannerRewardView`（20.6.4 / 20.8.8 / 20.9.2 未混淆且签名一致）：`BannerRewardView#a(View, Playlist, int count, RewardActionListener)` 在 `count >= 15` 时才 inflate 布局并调用 `RewardActionListener#onShow(46dp)` 展开高度，在 `count < 15` 时直接置 `GONE` 并回调 `onHide()`（槽位 2 高度归 0，无曝光上报、无展开动画）。
- **改动**：重写 [PlaylistAiSubmitPromoFeature.kt](app/src/main/java/dev/kugou/kugouhook/features/PlaylistAiSubmitPromoFeature.kt)（[KugouTargets.PlaylistPromo](app/src/main/java/dev/kugou/kugouhook/targets/KugouTargets.kt)），通过 Tier 2 唯一签名拦截 `BannerRewardView#a` 并前置改传 `count = 0`。
- **真机验收（PID `28226`）**：
  - `hook installed: vip.ui.playlistAiSubmitPromo -> com.kugou.android.mymusic.playlist.view.head.BannerRewardView#a`，`install summary: hooks installed=77 skipped=0`。
  - 打开「非纯音乐」歌单命中 `suppressed playlist AI-submit reward banner before show (BannerRewardView#a count=111 -> 0)`，界面与用户实测均无弹出/收缩动画，且 `logcat -b crash -d` 为空。

## 首页下拉刷新「推荐内容免费听」提示条清除（2026-12-05，Release R8）

- **定位（Frida 调用栈 + `rust_ASC` 20.6.4/20.8.8 核对）**：
  - 首页推荐 tab 下拉刷新松手后，由 `KGUIPullToRefreshBase#onRefreshComplete()` 触发 `TingRecMainFragment` 私有静态 `onDelayCompleting` 回调（20.6.4 `JR` / 20.8.8 `VU` / 20.9.2 `QV`），经 `TingRecMainFragment#GU()`（20.6.4 `XS()`）取出 `"推荐内容免费听"` 并调用 `KG11RefreshingLoadingView#showMessageTip(String, boolean, long)`（及 `TingRecPullToLoadView#c(String, boolean)`）；另有切页 `onlytips` 自动提示路径 `TingRecPullToRefreshRecyclerView#R(String)`（20.6.4 `f(String)`）。
- **实现**：新增 [HomeRefreshTipFeature.kt](app/src/main/java/dev/kugou/kugouhook/features/HomeRefreshTipFeature.kt)，精准匹配 `"推荐内容免费听"` 阻断以上三条提示入口（保留「网络不佳，首页更新失败」等状态提示），并通过 `ThreadLocal` 让同线程 `onDelayCompleting` 返回 `0L`，使刷新头立即回弹而不滞留 1000ms。
- **真机验收（PID `36027`）**：
  - 四条子钩（`ad.home.refreshTip.onlyTips` / `loadView` / `messageTip` / `delayComplete`）全部安装，`install summary: hooks installed=81 skipped=0`。
  - 下拉刷新首页后命中 `suppressed home pull-to-refresh promo tip (KG11RefreshingLoadingView#showMessageTip -> '推荐内容免费听')`，界面无弹出横幅，刷新回弹干脆，`logcat -b crash -d` 为空。

## 免费听「能申请超大」的根源定位（2026-12-05，20.9.2 / 20929）

起因是一个疑问：20.6.4 上能申请一个很大的值（实测 36000s 原样通过），换版本后不行了。
本轮把它定位到底，结论是**与宿主版本无关**。

### 当天状态

```
14:22:53  auto claim: qualification left=204243s used=0/10 canShow=1 area=02
          steps=[1800, 1200, 1800, 1200, 1800, 1200, 1800, 1200, 1800, 1200]
          candidates=50 top=ImportPlaylist(1/86400s),pushtips(5/6000s),playPagePendant(5/6000s)
14:22:53  probe reward.task count=58 notable=ImportPlaylist=86400s
```

任务表 58 条，`task_type` 分布：`1` 共 31 条、`5` 共 26 条、**`3` 仅 1 条**
（`RecommendationFreeDialog`，`total_number=1, used_times=0`）。

### 实验一：h5_task 用 1800 领了一次

```
14:24:46  submit RecommendationFreeDialog type=3 level=1 asked=1800s
14:24:46  granted=1800s detail=dynamic task, 1800,1800,s_seconds == c_seconds
```

`issued_detail` 首段 `dynamic task` —— 与 20.6.4 那两次成功记录的格式完全一致。

### 实验二：同一个 h5_task 再报 10800

```
14:25:31  [WARN] forceTask=RecommendationFreeDialog forceSeconds=10800 (overriding task card 1800s)
14:25:31  submit RecommendationFreeDialog type=1 level=1 asked=10800s
14:25:32  [WARN] status=0 error=30031
          raw={"status":0,"error_code":30031,"data":{"message":"user h5_task privileges limit exceeded"}}
```

次数用完，服务端直接拒。

### 实验三：对照组 —— 普通任务报同样的 10800

```
14:25:59  submit freemodebanner type=1 level=1 asked=10800s
14:25:59  [WARN] granted 1800s (asked 10800s, server capped) detail=, 1800,10800,c_seconds > max_seconds
```

`freemodebanner` 的 `total_number` 同样是 1，但**不是** h5_task，照样按卡片 1800 截断。
这说明 `total_number == 1` 不是判据，`task_type == 3` 才是。

### 实验四：确认消耗

```
14:26:42  probe reward.task[22] ... task_id="RecommendationFreeDialog", task_type=3,
          total_number=1, used_times=1
```

### 机制

| 任务类别 | 客户端行为 | 服务端行为 | `issued_detail` 首段 |
|---|---|---|---|
| `task_type` 1 / 5 | 单值 / 阶梯算秒数 | 按 `max_seconds`（= 卡片 `seconds`）截断 | 空 |
| `task_type == 3`（h5_task） | 照卡片 | **不封顶**，客户端报多少发多少 | `dynamic task` |

所以 20.6.4 的 36000 来自 h5_task；后来失效是因为模块改成「按预期实发量排序候选」，
h5_task 卡片只有 1800 秒，排在 `ImportPlaylist`(86400) 与阶梯任务(6000) 之后，从未被选中。

### 本轮消耗

`used` 0 → 2/10（一次 h5_task 1800s、一次普通任务 1800s），`left` 204243 → 207614。
为了定位花掉两次，其中 h5_task 那次本可以报更大值，属于测试设计失误，记在这里。

### 未探到

h5_task 的秒数上限。20.6.4 试到 36000 都通过，今天该任务已用满，需次日重置后
用 `reward.forceTask=RecommendationFreeDialog` + `reward.forceSeconds=<n>` 继续往上探。

## 拆除版本门禁 + 宿主基线自学习（2026-12-05，20.9.2 / 20929）

动机：前三次宿主升级（20649 → 20889 → 20929）每次都要回来改 `AUDITED_VERSION_CODE`、
往 `SUPPORTED_HOSTS` 加一行、再判断"某个功能是不是这个版本才有"。这些改动**不改变任何
安装行为**，只影响日志打哪一行，却是每次升级的固定开销。这一轮把它整套删掉，换成运行期
自学习的宿主基线。

代码改动：删除 `KugouTargets.AUDITED_VERSION_CODE` / `VERSION_20889` / `VERSION_20929` /
`SUPPORTED_HOSTS`、`runtime.HostProfile` 枚举、`FeatureContext.profile` / `profileLabel` /
`isAuditedVersion`、`Feature.requiresAuditedVersion` 门禁，以及 7 个 Feature 里的
`if (ctx.profile == HostProfile.V20649)` 分支。新增 `runtime/HostBaseline.kt`。

设备与宿主同前（`1b862d7c` / 小米 23117RK66C / Android 16 / 酷狗 20.9.2 `20929`），
模块 v0.1.7 Debug，flags `reward.autoClaim=1`，`dexkit.scan=1`，`ui.probe` / `reward.probe` /
`ad.probe.slots` 全为默认 0。

### 正常路径

首次启动（基线文件不存在）：

```
host versionCode=20929 (no version gating: targets resolve per launch)
host baseline=empty (first run)
host baseline updated (baseline=20929 28 features): features=28/28 enabled (disabled=4)
install summary: hooks installed=81 skipped=0
```

冷启动前 `rm` 掉 `kugouhook.log`，第二次启动（基线已落盘）：

```
host baseline=20929 28 features
host baseline updated (baseline=20929 28 features): features=28/28 enabled (disabled=4)
install summary: hooks installed=81 skipped=0
```

没有任何 `REGRESSION`、`skip hook`、`lost`，`logcat -b crash` 为空。
`disabled=4` 是四个探针（`ui.probe` / `reward.probe` / `browse-probe` / `slot-probe`）按
默认关闭，不计入基线。

### 强制回归：把目标类名改成不存在的

把 `KugouTargets.SidebarWeb.FRAGMENT` 临时改成
`com.kugou.android.app.player.musicpage.slide.__AbsentProbe__`，重编安装后连续冷启动两次，
两次输出一致：

```
host baseline=20929 28 features
skip hook web.sidebarPromo: com.kugou.android.app.player.musicpage.slide.__AbsentProbe__ not found
feature sidebar-web-promo: no hooks on host 20929
REGRESSION: feature sidebar-web-promo installed no hooks on host 20929 (it worked before on this build)
host baseline updated (baseline=20929 28 features): features=27/28 enabled (disabled=4)
install summary: hooks installed=79 skipped=1 lost=[web.sidebarPromo]
```

**第二次仍然报**，这是刻意的：同一个 versionCode 就是同一份 APK，能装变不能装就是回归，
不能报一次就从基线里抹掉。中间版本曾把失败项从基线里删掉，导致只在首轮告警一次，已改回
只增不减。

### 静默路径：把 feature 从基线里拿掉

手工把 `sidebar-web-promo` 从基线文件里删掉再启动，同一条丢失降级成 INFO：

```
host baseline=20929 27 features
skip hook web.sidebarPromo: ... not found (feature sidebar-web-promo absent on this host)
feature sidebar-web-promo: no hooks on host 20929
（无 REGRESSION）
install summary: hooks installed=79 skipped=1 lost=[web.sidebarPromo]
```

即外部用户停在老宿主版本上时，看到的是 INFO 而不是一屏 WARN。

### 恢复原始目标后的干净启动

撤回 `SidebarWeb.FRAGMENT`、重编安装：

```
host baseline=20929 28 features
host baseline updated (baseline=20929 28 features): features=28/28 enabled (disabled=4)
install summary: hooks installed=81 skipped=0
```

### 顺带确认：符号缓存是自校验的

测试过程中把 `kugouhook.symbols.json` 里 `homeKingKongUpdateMethod.methodName` 改成
`zzBROKENzz`，期望制造一次丢失，实际观察到缓存被拒：

```
[WARN] symbol cache validation failed, rescan required
install summary: hooks installed=43 skipped=0 deferred=30 (symbol scan pending)
symbol scan finished: source=dexkit resolved=40/40 scanMs=3806; restarting host once
（自动重启后）symbols: source=cache resolved=40/40 scanMs=3806
install summary: hooks installed=81 skipped=0
```

`ResolvedSymbols.validateCache` 会逐个方法重新解析，改坏单个符号不会半信半疑地复用缓存，
而是重新扫描并自动重启补装。所以"改坏缓存"这条路造不出丢失，改用改源码的方式做上面的回归测试。

### 免费听功能未受影响

同一次启动的日志里：

```
auto claim enabled (need-based): top up when remaining < 900s (cooldown 180s), amount = task's own quota
auto claim targets [host 20929]: qualification=xj5.i#s submit=xj5.i#m(16)
hook installed: reward.autoClaim.qualification -> xj5.i#s
auto claim: qualification left=206923s used=2/10 canShow=1 area=02 steps=[1800, 1200, ...] candidates=50 top=ImportPlaylist(1/86400s),pushtips(5/6000s),playPagePendant(5/6000s)
```

### 与升级相关的剩余维护面

拆除上面这套之后，**每升一个宿主版本还需要做的事**只剩两类，都可以用日志定位：

1. 符号锚点失效——`symbols resolved=N/40` 掉下来，或 `symbols: ... errors=[...]`，
   需要按语义锚点去新 APK 上重找。
2. 协议签名漂移——`reward.autoClaim.qualification` / `submit` 解析不到，或调用时抛
   `Wrong number of arguments`。参数一律按**类型**填（`buildQualificationArgs` / 后 6 位
   端点锚定），所以"中间插一个参数"这种漂移不会断，只有类型整体变化才会。

剩下的位置化谓词（`parameterCount == N` + `parameterTypes[i] == X`，约 20 处）仍是脆弱点：
宿主插一个参数就会全部匹配失败。这类谓词在 `findUniqueMethod` 里要求唯一命中，改宽了会
误命中，所以没有一刀切地放宽，留待按需处理。
### 未覆盖

设备上只有 20.9.2 一份宿主，20.6.4 / 20.8.8 未回退复测。这两版上原本走 `HostProfile.V20649`
分支的 5 个 Feature（`vanity-number-guide`、`mine-free-listen-card`、`sidebar-web-promo`、
`home-extra-ad-slots`、`popup-and-pendant-ads` 的播放器挂件部分）在那两版上本来就装不上，
现在会先按 WARN 报一次、落基线后转 INFO —— 逻辑上是"老版本第一次启动会多几条 WARN"，
不影响功能。真回到老版本时确认一下这一行即可：

```
host baseline=empty (first run)
REGRESSION: feature ... installed no hooks on host <老版本号>
```

## 首页/全局顶部悬浮「现金红包」运营通知条清除（2026-12-12，Release R8）

- **定位与复现（`kugoumessage.db` + `rust_ASC` 三版本核对 + Frida 实机回放）**：
  - 该卡片并不在 `TingRecRootLayout` 内部，而是宿主收到 `tag="notifikation_bar"` 的推送消息后，在 `MediaReceiver` 解析为 `FxShowBean`（`k8.b` / `v9.b`）并调用 `FxNotificationMsgPresenter#u(FxShowBean, RequestManager, long)`（20.6.4/20.9.2 `j8.e#u`，20.8.8 `u9.e#u`），再由 `FxNotificationViewManager` 向 `android.R.id.content` 顶部注入 `FxNotificationViewV2`（`res/a/dt0.xml`）。
  - 在设备 `kugoumessage.db` 中定位到实机下发原包：`ad_type=14`、`aid=453881`、`title="hi～你来啦，把现金红包领一下"`、`desc="会员卡、现金红包都有"`、`extra_info.btn_jump_text="去领取"`（并在 `extra_info` 中伪装 `roomId=1` / `kugouId=1` 绕过直播通知开关）；回放 `MsgEntity` 后实机顶栏完整复现出与截图一致的悬浮卡片。
  - `"tryShow,  but beyondShowTimes"` 字符串在 20.6.4（`j8.e#u`）、20.8.8（`u9.e#u`）、20.9.2（`j8.e#u`）三个版本上均唯一命中 `FxNotificationMsgPresenter` 入口方法。
- **实现**：
  - `DexKitScanner` + `ResolvedSymbols`（`SCHEMA_VERSION = 9`，41 项）新增 `fxNotificationShowMethod`；
  - 新增 [InAppNotificationPromoFeature.kt](app/src/main/java/dev/kugou/kugouhook/features/InAppNotificationPromoFeature.kt)（hook ID `ad.notification.inAppPromo`），在 `tryShow` 入口解析 `FxShowBean#toString()` 中的 `adType`：放行合法用户功能通知（`4`=私聊、`5`=导入歌单完成、`10`=AIK 创作发行通知），拦截其余推广类型（含 `14`=现金红包 H5 活动、`1`/`2`/`11`=直播与 K 歌导流、`6`/`15`=音效/VIP 试用），解析失败时 fail-open 放行。
- **真机验收（PID `24494`）**：
  - 单元测试 + 构建：`.\gradlew.bat --offline :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease --no-daemon` 通过（`BUILD SUCCESSFUL in 1m 20s`）。
  - 冷启动 `symbols: source=cache resolved=41/41 scanMs=4095`、`hook installed: ad.notification.inAppPromo -> j8.e#u`、`host baseline updated (baseline=20929 29 features): features=29/29 enabled (disabled=4)`、`install summary: hooks installed=82 skipped=0`。
  - 实机回放同款 `ad_type=14` 负载：日志命中 `blocked in-app top notification promo (e#u adType=14 aid=453881 title='hi～你来啦，把现金红包领一下')`，顶栏零弹窗、`FxNotificationViewV2` 未实例化、`j8.u.a().d()` 保持 `false`、`logcat -b crash -d` 为空；对照回放 `ad_type=10`（AIK 发行通知）正常弹出 `FxNotificationViewV2`。

## 酷狗 20.9.4（20949）宿主升级复核（2026-12-12，Release R8）

宿主由 20.9.2 / `20929` 升到 20.9.4 / `versionCode=20949`（`lastUpdateTime=2026-12-12 19:50:32`）。代码与模块**未做任何版本判断或改动**，仅靠缓存指纹失效后的运行期重扫跟进。

- **首次启动（指纹失效 → 后台重扫）**：
  - `host versionCode=20949 (no version gating: targets resolve per launch)`、`host baseline=20949 29 features`
  - `install summary: hooks installed=43 skipped=0 deferred=30 (symbol scan pending)`，日志里 30 条 `defer hook ...: symbol scan pending`
  - `symbol scan finished: source=dexkit resolved=41/41 scanMs=4417; restarting host once`
- **自动重启后（走缓存）**：
  - `symbols: source=cache resolved=41/41 scanMs=4417` → `install summary: hooks installed=82 skipped=0`
  - `host baseline updated (baseline=20949 29 features): features=29/29 enabled (disabled=4)`
  - 全日志无 `REGRESSION:`，无残留 `defer hook`
- **混淆名漂移后被运行期解析自动跟上**（同一份代码，0 改动）：
  - `ad.notification.inAppPromo -> g8.e#u`（20929 上是 `j8.e#u`）
  - `ad.mine.link -> z7.a#g`（20929 上是 `c8.a#g`）
  - 其余目标照常解析，如 `ad.home.kingkong -> com.kugou.android.app.newtingtab.helper.j0#q0`
- **基线文件只追加、不覆盖**：`cache/kugouhook.host-baseline.json` 在同一份文件里同时存 `"20929"` 与 `"20949"` 两档，各 29 条 feature 名单。
- **界面巡检（`adb exec-out screencap`，1440×3200）**：
  - 首页：无「免费听」按钮、无运营条（`suppressed home operation promo text=[话费积分兑会员]`）、无 VIP 徽章；
  - 「我的」：无 banner、无任务中心入口、无免费听卡、无装扮过期横幅；
  - 播放页：无试听提示条、无悬浮挂件、无勋章弹出，进度/收藏/评论/更多均正常。
- **稳定性**：`logcat -b crash -d` 为空，宿主进程 `33960` 全程未重启。

## 免费听 h5_task 上限实测 + 探针「可领任务被下标截断」回归修复（2026-12-12，20.9.4 / 20949）

### 探针漏报（已修，`a8df408`）

`RewardProbeFeature` 的打印条件是 `claimable && i < MAX_TASKS`，而 `claimable` 又写成
`total_number > 0 && used_times < total_number`——两处同时错：

- `total_number == 0` 表示**不限次数**（`pushtips` 等 49 条全天如此），被这条判成"不可领"；
- 排在 `#20` 之后、秒数不超过 3600 的可领任务**一律不打印**。

真机证据（`reward.probe=1`，58 条任务）：

```
probe reward.task count=58 open=58 unlimited=49 notable=ImportPlaylist=86400s
probe reward.open[22] id=RecommendationFreeDialog type=3 seconds=1800s total=1 used=0
```

按旧条件，**38 条可领任务在日志里根本不存在**，包括 `#22` 那个 h5_task——用旧探针查
会得出"没有可领任务"的相反结论。现在可领任务无条件打紧凑行，汇总行补 `count= open= unlimited=`。
这是同一个坑第三次复发（前两次记录见本文「免费听补时长」与「能申请超大」两节），
所以结论写进了代码注释：[RewardProbeFeature.kt](../app/src/main/java/dev/kugou/kugouhook/features/RewardProbeFeature.kt) 的过滤条件里不再允许出现任何下标上限。

### h5_task 申请 86400 → 实发 86400

`reward.forceTask=RecommendationFreeDialog` + `reward.forceSeconds=86400` + `reward.forceClaim=1`
（当天 `used_times=0`，只有一次机会）：

```
auto claim: submit RecommendationFreeDialog type=1 level=1 asked=86400s
probe reward.submit result=... data=DataBean{status=1, seconds=86400,
    issued_detail='dynamic task, 1800,86400,s_seconds < c_seconds', ...}
auto claim: qualification left=8821s → 95220s  used=1/10
```

24 h 一次给满，**没有被服务端截断**。`issued_detail` 里的 `s_seconds < c_seconds` 是拿申请量
跟卡片自带的 1800 比，不是跟实发量比——20.6.4 申请 36000 也是这条 `<` 却照发 36000，
所以它只能当分类标记（首段 `dynamic task` = 不封顶）。更详细的机理见
[REVERSE-NOTES.md](REVERSE-NOTES.md) §16.6 / §16.8。

### 降为 `ImportPlaylist` 的下位（排序改动）

`expectedSeconds` 对 `task_type == 3` 返回 `DYNAMIC_ASK_SECONDS`(86400)，与 `ImportPlaylist`
并列；并列时把稀缺的动态任务压到后面（`total_number=1`，用完回 `30031`），
所以"先花不稀缺的"。

冷启动一次的 qualification 捕获（Debug 包，20.9.4 / `20949`）：

```
symbols: source=cache resolved=41/41 scanMs=4417
install summary: hooks installed=82 skipped=0
auto claim: qualification left=94239s used=1/10 canShow=1 area=02
  candidates=50 top=ImportPlaylist(1/86400s),RecommendationFreeDialog(3/86400s),pushtips(5/6000s)
```

改之前第二位是 `pushtips(5/6000s)`——动态任务卡片只有 1800，排在所有阶梯任务之后，
永远不会被选中。`left=94239s` 远高于 `THRESHOLD_SECONDS=900`，本次没有任何提交，
`used` 保持 `1/10`。

## 首页「听歌性能模式」引导条清除（2026-12-12，宿主 20.9.4 / 20949）

- **定位**（`rust_ASC`，20.9.4 base.apk）：
  - `findrefs string "手机电量低，开启省电模式延长听歌时间"` → `com.kugou.android.app.performance.d#q(d0$b)`；
  - `findrefs method q --class ...performance.d` → 唯一调用方 `PerformanceModeHomeController#y`；
  - `findrefs type ...PerformanceModeHomeController` → 唯一构造点 `TingRecMainFragment#KV(LinearLayout)`，容器 id `0x7f0ab21e`（`onViewCreated` 里 `findViewById` 后传入）。
  - 该模块只在 20.9.2 / 20.9.4 存在：`listclass --prefix com.kugou.android.app.performance.PerformanceMode` 在 20.6.4、20.8.8 上无结果。
- **实现**：`PerformanceGuideBannerFeature`（hook ID `home.performanceGuide`）在 `y(d0$b, boolean)` 入口前置返回。
  - 该方法是这条引导唯一的渲染入口，内部才做 `removeAllViews` / `setVisibility(0)` / 塞 TextView+按钮+关闭图标；
  - 容器只服务这条引导，宿主 `TingRecMainFragment#FZ` 按它的 `getVisibility()==0` 算吸顶偏移，保持 GONE 后不留空隙、不影响列表滚动位置；
  - 省电/守护/弱网模式状态机与 `PerformanceModeSettingFragment`（另由「设置」「音质选择弹窗」独立进入）都不动。
- **锚点踩坑（实测）**：`"关闭提示"` 同时是若干埋点长串的子串，`usingStrings` 默认按子串匹配，第一次扫描结果为
  `dexkit query 'perfModeGuideRender' unresolved`、`resolved=41/42`；改为 `StringMatchType.Equals` + `returnType("void")` + `paramCount(2)` 后：
  - `symbol scan finished: source=dexkit resolved=42/42 scanMs=3656`
  - `hook installed: home.performanceGuide -> com.kugou.android.app.performance.PerformanceModeHomeController#y`
  - `host baseline updated (baseline=20949 32 features): features=30/30 enabled (disabled=4)`
  - `install summary: hooks installed=83 skipped=0`
- **验证边界（如实记录）**：该条的触发条件是电量/温度/网络阈值，本机不满足，**没有做真机视觉复现**。已确认的是
  符号解析、hook 安装、冷启动无 `REGRESSION` / 无 `defer hook` 残留，以及该入口是唯一渲染点；用户实机确认界面无异常。

## 首页顶部栏目被服务端重新加回：定位与防回写（2026-12-19，20.9.4 / 20949）

### 现场定位（Frida attach + rust_ASC）

- 首页冷启动后顶部显示「推荐」「短剧」两个栏目。`TingTabManager.g` = 推荐 703、短剧 981；
  `i` = 推荐 703 / K歌 989 / 短剧 981；`f` = 32 条。
- 下拉刷新（`input swipe 720 900 720 2200 400`）后抓到 `TingTabManager.R1(TingTabResponse)` ← `jr0.i.V` ← rx；
  R1 的响应 `data.d()` 32 条（其中 `is_custom=1` 的为 703 / 989 / 981）→
  `c2(p10=true, p12=false, p9=32条, p11=[推荐 703, K歌 989, 短剧 981])` →
  `Z1(src="full_config_save", p11=TRUE, p12=null, list=[推荐 703, K歌 989, 短剧 981])`，随后 `user_ting_tag` 被重写。
- 静态（`rust_ASC getclass`）：`R1` 的 v20 分支 `v3_3 = p2()`（`p2() = c1() || F0()`；Frida 实测 `p2()=true`、`F0()=true`）
  → `v10_9 = s0.b(v0_4, v3_3)` → 结果非空且含 `isCustom∈{1,2}` → `response_custom` → `d2` → `c2` → `S1` → `w1` → `Z1("full_config_save")`。
  `s0.b` 的语义：isCustom 1/2 的列表非空时无视 preserve 直接返回它；空时 `preserve ? emptyList : status==1 列表`。
- 响应来自首页 KingKong 聚合的 `tingTabResponse`：`jr0.i.U(int, TingTabResponse)` 把 p5 走 rx（`jr0.i.V`）→ `R1`；
  不是用户主动操作，也不是模块触发的。`full_config_save` 是 `TingTabManager.S1` 里的唯一字面量（`findrefs string` 全 DEX 唯一命中），
  `s0.b` 全 DEX 只有 `TingTabManager.R1` 调用。
- 另一条 `merge_save`：21:49:27 冷启动抓到 `Z1(src="merge_save", p11=null, p12=null)` ← `a2` ← `v2` ← `u2` ←
  `KG11TingMainFragment.onEventMainThread` ← EventBus ← `qj5.l0.g` ← `RewardAdFreeListenRecordManager$s0.a`，
  代码里 p11 为 null 时走 keep-local（`w1(v4_21, v6_14, p11=n0(), p2()=true)`），保留的是本地 `i` 列表；
  `R1 → c2 → S1 → Z1("full_config_save")` 那条才会被服务端响应改写，两者不是同一条。

### 实现

- 新增 `HomeTabCustomGuardFeature`（`id=home-tab-custom-guard`，hook `home.tabCustomGuard`）；
  DexKit 第 43 个符号 `tabCustomTabsFilterMethod`：`com.kugou.android.app.tabting.x.manager` 包内唯一
  `(List, boolean) → List` 的静态方法（20.9.2 / 20.9.4 都是 `s0#b`；全 APK 同签名 26 个，包内 1 个）。
  `SCHEMA_VERSION` 10→11，符号清单 42→43，单测计数同步改 43。
- hook 只在 `customized=true`（第二参）且原函数结果非空时返回空 `ArrayList`：R1 落到自己的
  `defer_to_full_config` 分支，不调用 c2/S1/Z1，不写 `user_ting_tag`，不改 g/i。
  `customized=false` 或原结果本为空时原样 `proceed`；设置页自己的增删走 `f2/g2 → e2 → Z1`，不经过该函数。
- 已知代价：该响应分支提前 return 后本轮全量列表 `f` 不随响应刷新（与宿主自己 defer 时一致）。

### 真机验收（Debug → Release）

- 装 Debug 后冷启动（PID `33006` → 自动重启为 `33784`）：
  - `symbols: source=pending resolved=0/43` → `install summary: hooks installed=44 skipped=0 deferred=32 (symbol scan pending)`
  - `symbol scan finished: source=dexkit resolved=43/43 scanMs=4790; restarting host once`
  - `symbols: source=cache resolved=43/43 scanMs=4790` → `hook installed: home.tabCustomGuard -> com.kugou.android.app.tabting.x.manager.s0#b`
  - `host baseline updated (baseline=20949 34 features): features=32/32 enabled (disabled=4)`、
    `install summary: hooks installed=85 skipped=0`；无 `REGRESSION`、无 `lost`。
- 启动后实测命中：`kept edited home tabs: skipped 3 server custom tab(s)`（22:13:32.680、22:13:33.858）。
- 复现验收（Frida 调 `TingTabManager.f2(去掉 shortmovie 的列表, "frida_verify_hide")`，与设置页保存同一个方法）：
  - `k0()` 由 `recommend,shortmovie` 变为 `recommend`；随后 `g=[recommend]`（1 条）、`i=[recommend, ksongnew]`（2 条）。
  - 再做同样下拉刷新：日志 `kept edited home tabs: skipped 2 server custom tab(s)`（22:15:31.638）；
    `g` 仍为 `[recommend]`、`i` 仍为 `[recommend, ksongnew]`，`shortmovie` 没有回到 `g/i`；`f` 仍为 32 条（只是顺序变了）。
  - 截图（1440×3200）顶部只剩「推荐」一个栏目，没有「短剧」。Debug 会话期间进程 PID `33784` 未变，
    `logcat -b crash` 无 21:00 之后的条目。
- 装最终 Release（`lastUpdateTime=2026-12-19 22:17:01`，versionCode 11）后冷启动（PID `36170`）：
  - `flags: ... file=[reward.autoClaim=1]`（设备 `cache/kugouhook.flags` 只有这一项，无 `kugouhook.audit`）
  - `symbols: source=cache resolved=43/43 scanMs=4790` → `hook installed: home.tabCustomGuard -> ...s0#b`
  - `host baseline updated (baseline=20949 34 features): features=32/32 enabled (disabled=4)`、
    `install summary: hooks installed=85 skipped=0`，随后 `kept edited home tabs: skipped 2 server custom tab(s)`
    两次（22:17:04.920、22:17:05.641）。
  - 冷启动后 `g=[recommend]`、`i=[recommend, ksongnew]`，被隐藏的「短剧」保持隐藏。

## 酷狗 22.0.0（`22009`）适配与「我的」页会员中心入口清除（2026-12-20）

### 22.0.0 兼容性修复

- **`DexKitScanner` / `ResolvedSymbols`（`SCHEMA_VERSION = 12`，符号清单 43 项）**：
  - `favBannerCarousel`：参数匹配由固定 `1` 个放宽为 `1..2` 且首参为 `java.util.List`；`FavBannerCarouselFeature` 改为复制原参数数组并仅将 `args[0]` 置为空列表后 `proceed`（22.0.0 解析为 `com.kugou.android.mymusic.fav.FavBannerCarouselController#D`）。
  - 歌手页轮播定位：`KGUIRelativeLayout` 调用方法同时匹配 `setCorner` 与 `setCornerRadius`。
  - `KugouTargets.AdSlots.REGISTRY_CANDIDATES`：在最前新增 `u8.d`（`listOf("u8.d", "ba.d", "q8.d")`）。
- **符号扫描实测（`22009`）**：
  - `symbol scan finished: source=dexkit resolved=43/43 scanMs=4308; restarting host once`
  - `symbols: source=cache resolved=43/43 scanMs=4308`
  - `cleared fav/recent banner carousel (FavBannerCarouselController#D 1 -> 0)`

### 「我的」页会员中心入口（`MineBenefitVipCenterLayout`）

- **定位（`rust_ASC` 跨版本核对 + Frida 现场视图树）**：
  - 22.0.0 在 `res/a/dau.xml` 中启用 `com.kugou.android.app.mine.widget.MineBenefitVipCenterLayout`（继承自 `NavigationVipCenterLayout`，显示「会员中心 / 会员尊享多项特权」），并由 `NavigationVIPAdLinkController` 驱动；对比 20.9.4 基包中该类存在但 `findrefs type` 为空（未接入）。
  - `MinePromoFeature` 原先按精确类名匹配 `NavigationVipCenterLayout`，因此漏掉该子类。
  - 现场视图树确认 `MineBenefitVipCenterLayout`（`0x7f0ae461`）与 `MineBenefitGoldCenterLayout`（`0x7f0ae16a`）、竖分割线（`0x7f0aa72d`）、底部分割线与免费听/时光礼 `FrameLayout`（`0x7f0aa72a`）共同包在独立的 `MineCardBackgroundLayout`（`0x7f0a573e`）中；顶部资料卡是另一处独立的 `MineCardBackgroundLayout`（`0x7f0aa7a9`）。
- **实现（`MinePromoFeature`）**：
  - 新增 `MineBenefitVipCenterLayout` 匹配并登记到 `ViewVisibilityGuard` 隐藏（保留 `NavigationVipCenterLayout` 规则兼容旧版）。
  - 新增 `findAncestorByClassName`，命中 `MineBenefitVipCenterLayout` 后向上最多 3 层定位其所属 `MineCardBackgroundLayout` 并一并登记隐藏，消除空圆角白卡与多余分割线；因按实例和 ID 精确登记，不影响顶部资料卡。
- **构建、单测与 Release 真机验收（`1b862d7c`，酷狗 `22.0.0 / 22009`，`app-release.apk`）**：
  - `.\gradlew.bat --offline :app:testDebugUnitTest :app:assembleRelease --no-daemon` → `BUILD SUCCESSFUL in 1m 9s`。
  - 冷启动日志：
    - `symbols: source=cache resolved=43/43 scanMs=4308`
    - `host baseline updated (baseline=22009 32 features): features=32/32 enabled (disabled=4)`
    - `install summary: hooks installed=85 skipped=0`
    - `hidden mine VIP badge`
    - `hidden mine VIP center card`
    - `hidden mine benefit card container`
    - `hidden mine coin center card`
    - `hid mine free-listen card (com.kugou.android.app.mine.tile.h#tb -> GONE)`
  - `logcat -b crash -d` 为空；截图确认「会员中心」卡片、空框及分割线全部消失，顶部资料卡与下方「我喜欢 / 本地/云盘 / 听书 / 已购 / 全部」间距正常。

## 侧栏 H5「2 倍加速」与听书播放页 3 处推广清理（2026-12-22，宿主 22.0.0 / 22009）

### 1. 右滑侧栏 H5「2 倍加速」药丸

- **原因**：`SidebarWebPromoFeature` 原先仅按严格文本 `'1.5倍加速'` 匹配，宿主/账号显示为 `2倍加速`（节点仍为 `div.UserListenCard_svipPill__3ZLj-[role="button"] > span.UserListenCard_svipText__5chpo`）时漏拦。
- **改动**：声明式 `<style>` 增加 `[class*="UserListenCard_svipPill"]`（首帧隐藏、不依赖倍数文案），动态文案兜底改为正则 `/^\d+(?:\.\d+)?倍加速$/`。

### 2. 听书播放页 3 处入口（`PlayerPromoFeature`）

- **左上角「限时会员优惠」胶囊**（`vip.ui.lbookTopVipGuide`）：
  - 控件为专用促销视图 `com.kugou.android.app.player.domain.func.title.PlayerLBookVipOverdueTopGuideButtonView`（`20.8.8` / `20.9.4` / `22.0.0` 存在，`20.6.4` 无此类）。
  - 拦截 `setVisibility(int)`，非 `GONE` 时改传 `View.GONE` 执行原方法，保留宿主自身状态回调。
- **中部「体验全新听书音效」引导条**（`vip.ui.playerTopSoundEffectGuide`）：
  - 复用 `PlayerTopEQView` 的正常音效标签（不可整体隐藏视图）；`findrefs string "体验全新听书音效"` 在 `20.6.4` / `20.8.8` / `20.9.4` / `22.0.0` 均全 DEX 唯一命中（`20.8.8+` 为 `PlayerTopViewDelegate#G` → `H(boolean, String, boolean)`）。
  - 按 `PlayerTopViewDelegate` 唯一签名 `(Z, String, Z)V` 定位 `#H`，仅在 `args[1]` 含 `"体验全新听书音效"` 时跳过，正常「音效」标签保留。
- **右侧「仅需￥1」黄皮 VIP 按钮**（`vip.ui.lbookRightVipEntry`）：
  - 经 `LBMoreStoryLayout` 内的 `0x7f0ab24a`（`ege1`）由 `p80.e#F1` 绑定（`20.6.4` `s60.d#B1`、`20.8.8` `o90.e#F1`、`20.9.4` `g80.e#F1`）；`com.kugou.android.audiobook.novel.widget.GlowImageView` 在四版 APK 中均仅用于这一处按钮。
  - 在 `GlowImageView#onAttachedToWindow()` 后向上 3 层定位外层 `LinearLayout`（`FrameLayout` → `LinearLayout` → `LinearLayout`，`childCount >= 2`）并交由 `ViewVisibilityGuard` 登记隐藏为 `GONE`，不依赖混淆类名或写死资源 ID。

### 构建、单测与 Release 真机验收（`1b862d7c`，`app-release.apk`）

- `.\gradlew.bat --offline :app:testDebugUnitTest :app:assembleRelease --no-daemon` → `BUILD SUCCESSFUL in 51s`（无失败用例）。
- 冷启动与实机日志：
  - `hook installed: vip.ui.lbookTopVipGuide -> com.kugou.android.app.player.domain.func.title.PlayerLBookVipOverdueTopGuideButtonView#setVisibility`
  - `hook installed: vip.ui.playerTopSoundEffectGuide -> com.kugou.android.app.player.domain.func.view.PlayerTopViewDelegate#H`
  - `hook installed: vip.ui.lbookRightVipEntry -> com.kugou.android.audiobook.novel.widget.GlowImageView#onAttachedToWindow`
  - `host baseline updated (baseline=22009 32 features): features=32/32 enabled (disabled=4)`
  - `install summary: hooks installed=89 skipped=0`
  - `suppressed audiobook sound effect guide (PlayerTopViewDelegate#H)`
  - `suppressed audiobook player top VIP guide (PlayerLBookVipOverdueTopGuideButtonView -> GONE)`
  - `sidebar web promo hide injected (PlayerLeftSlideWebFragment)`
- 截图与用户复核：`logcat -b crash -d` 为空；听书播放页左上角「限时会员优惠」、中部「体验全新听书音效」（正常「音效」标签保留）、右侧「仅需￥1」（挂载时容器初始为 `GONE`，由 `ViewVisibilityGuard#hideBadge` 静默登记拦截，未打印首次 `hidden` 日志）均已消失，右滑侧栏 H5「2 倍加速」黄色药丸已消失。

## 22.0.0 首页顶部栏目被启动推送加回「年报」：定位与第二道闸门（2026-12-22，22.0.0 / 22009）

### 现场

- 用户反馈升级 22.0.0 后首页顶部栏目出现「年报」，并补充「这个 tab 是在启动时服务器推的，推送时间也不确定」以及可以切换标准/简洁模式。
- 21:09 Frida attach 读到的状态：`g=[推荐703, 福利1001, 年报518003]`、`i=[推荐703, K歌989, 福利1001, 年报518003]`、`f=34`；
  `files/tag_file_v20_v2/-1996000067`（`user_ting_tag`）4 条均为 `is_custom=1`。
  21:12 切到标准模式后顶部显示 `[推荐, K歌, 福利, 年报]`，20:56 的 `kugouhook.log` 在 20:33 / 20:56 两次启动都显示
  `kept edited home tabs: skipped 4 server custom tab(s)`——20.9.4 加的 `s0.b` 闸门一直在触发，新栏目还是进了 g/i。
- 历史日志：`12-20 15:02:29` 升级后首启 `defer hook home.tabCustomGuard: symbol scan pending`，`15:02:39.199` 符号扫描完成并装上
  `home.tabCustomGuard -> s0#b`，`15:02:40.019` 第一次 `kept edited home tabs: skipped 3 server custom tab(s)`；
  `12-21 20:12` 会话始终是 `skipped 3`；`12-22 20:33:42` 起变成 `skipped 4`，`20:56` 首启仍是 4。
  说明 `skipped 3→4` 不是 `s0.b` 闸门失效，而是仍有另一条写入路径。
- `rust_ASC`：`findrefs string "年报"` 在 22.0.0 APK 无命中（服务端下发）；`TingTabManager` 各方法与 20.9.4 同名同签名
  （仅 4 处 `kotlin.jvm.internal.d0→m0` 的参数类型差异）。
- 现场 trace（`frida/js/tmp_tab_trace22.js`，挂在已运行的 pid 65528 上，记录 R1/c2/S1/w1/Z1）：
  下拉刷新（`13:09:24Z`）→ `R1(34 条)` → `c2(p10=true, p11=null, p12=false)` → `S1(p21=null, p22=false)` →
  `w1(p12=true, p11=4 条[推荐,K歌,福利,年报], p10=Q()=34 条, result=4 条)` → `Z1(src="full_config_save", p11=null, list=4 条)`。
  我们让 `s0.b` 返回空之后，R1 仍走 `defer_to_full_config` → `d2` → `c2` → `S1` → `w1` → `Z1` 落盘。
- 反编译 22009 的 `w1`：`p12=true`（已自定义）时先以 `p11=n0()`（本地 `i` 的副本）映射进 `p9`（响应全量列表），
  再对 `p9` 中 `status==1` 且 `!p10.contains && !result.contains` 的实体按 `sort-1` 插回；
  这条 defer 路径的 `p10 = Q()`，即本地全量缓存 `f`（可能是前一天的持久化内容）。启动时服务端新推的「年报」不在旧 `f` 里，就会被插回；
  同一进程里 `f` 被这轮响应更新后，再刷新就看不到它「再次被加」——这与「启动时服务端推、时间不确定」的现象一致。
- **直接复现（Frida，不改代码）**：先用宿主自己的 `f2(list, "frida_verify_hide")`（与设置页保存同一个方法）去掉「年报」→
  `g=[推荐,福利]`、`i=[推荐,K歌,福利]`；再把内存静态字段 `f` 里的「年报」删掉（33 条，模拟启动时从磁盘加载的旧全量缓存）。
  - 不装新闸门时下拉刷新：`w1` 的 `result` 变为 `[推荐,K歌,福利,年报]`，`g=[推荐,福利,年报]`、`i=[推荐,K歌,福利,年报]`——年报被插回。
  - 同样（隐藏年报 + stale f）装上实验性 `c2` 闸门（`p10==true && p2()==true` 时不 proceed）再刷新：
    `g=[推荐,福利]`、`i=[推荐,K歌,福利]`、`f` 仍 33 条，年报没有被写回。

### 修复

- `HomeTabCustomGuardFeature` 保留原 `home.tabCustomGuard`（`s0.b`，DexKit 第 43 个符号 `tabCustomTabsFilterMethod`），
  新增 `installApplyGuard`（hook `home.tabCustomGuard.apply`）：
  - 按「`com.kugou.android.app.tabting.x.manager.TingTabManager` 内唯一的实例方法 `void (List, boolean, List, boolean)`」
    反射定位（22.0.0 实测为 `c2`），并反射取 `p2()Z`；不写混淆方法名、不看宿主版本号。
  - 仅当第二参 `fromResponse` 为 `true`（R1 经默认参数的应用路径）且 `p2()` 为真（用户已自定义）时不 proceed、直接返回（void），
    日志 `kept edited home tabs: ignored server tab update`；本轮不写 `f/g/i/user_ting_tag`。
  - `p2()==false`（没自定义过的新用户）原样 proceed；「恢复默认」`Q1()` 经 `d2` 传的第二参为 `false`，走原逻辑；
    设置页自己的增删走 `f2/g2 → e2 → Z1`，不经过 `c2`。
  - 纯反射、不依赖 DexKit 符号，因此宿主升级后首启 `symbols: source=pending` 的符号扫描期间也能立即安装，
    不受启动推送时机影响。找不到 `c2`/`p2` 时 `reportLoss` 并 fail-open。
- 构建：`.\gradlew.bat --offline :app:assembleDebug :app:assembleRelease :app:testDebugUnitTest` → `BUILD SUCCESSFUL in 56s`
  （98 tasks 23 executed）。产物 `app-debug.apk` 5628138B、`app-release.apk` 3613486B，两者 dex 内均确认含 `home.tabCustomGuard.apply`。

### 真机验收（Debug → Release）

- Debug（`lastUpdateTime=2026-12-22 21:26:33`，v0.2.2 / versionCode 11）冷启动 pid `13509`：
  - `host versionCode=22009`、`host baseline=22009 32 features`、`symbols: source=cache resolved=43/43 scanMs=4308`
  - `hook installed: home.tabCustomGuard.apply -> com.kugou.android.app.tabting.x.manager.TingTabManager#c2`
  - `hook installed: home.tabCustomGuard -> com.kugou.android.app.tabting.x.manager.s0#b`
  - `host baseline updated (baseline=22009 32 features): features=32/32 enabled (disabled=4)`、`install summary: hooks installed=86 skipped=0`
  - 启动响应 3 次成对命中（21:26:45.660 / 46.335 / 46.852）：每次 `kept edited home tabs: skipped 3 server custom tab(s)`
    紧接 `kept edited home tabs: ignored server tab update`。
  - 之后 Frida 读状态 `g=[推荐,福利]`、`i=[推荐,K歌,福利]`、`f=34`（全量里仍有「年报」，但没写进 `i/g`）；
    截图 `_artifacts/tabs22/after_debug_cold.png` 顶部只有「推荐 福利」。
  - 核心操作：点击「福利」→ 切回「推荐」→ 下拉刷新；21:28:11.395/396 再次成对命中，状态仍 `g=[推荐,福利]`、
    `i=[推荐,K歌,福利]`；截图 `_artifacts/tabs22/after_debug_refresh.png`。该 debug 会话日志（第 8962 行起）无 WARN/ERROR/REGRESSION。
- Release（`lastUpdateTime=2026-12-22 21:28:52`，v0.2.2 / versionCode 11）冷启动 pid `15961`：
  - `flags: ... file=[reward.autoClaim=1]`（设备 `cache/kugouhook.flags` 只有这一项；cache 下无 `kugouhook.audit`，`ls ... | grep -c audit` = 0）
  - `symbols: source=cache resolved=43/43 scanMs=4308` → 两条 `hook installed`（`...TingTabManager#c2`、`...s0#b`）→
    `install summary: hooks installed=86 skipped=0`、`features=32/32 enabled (disabled=4)`，无 REGRESSION / lost / WARN / ERROR。
  - 21:29:06.278/279 与 06.892/896 两次 `skipped 3 server custom tab(s)` + `ignored server tab update`。
  - 冷启动后状态 `g=[推荐,福利]`、`i=[推荐,K歌,福利]`、`f=34`；截图 `_artifacts/tabs22/final_release_home.png`
    顶部只有「推荐 福利」。`logcat -b crash -d` 在验证窗口内没有与酷狗相关的条目。

## VIP 到期与续费提醒 4 处清理（2026-12-27，宿主 22.0.0 / 22009）

> 均仅拦截界面展示，不伪造任何会员状态或剩余天数。

### 1. 本地歌曲等 5 页加密歌曲 VIP 到期提醒条（`vip.ui.encryptSongBar`）

- **定位**：`"会员1天后过期，续费畅享45首VIP歌曲 / 立即续费"` 由未混淆类 `com.kugou.android.common.delegate.EncryptSongBarDelegate` 控制（文本模板在 `el5.a#l` / `20.6.4` `jf5.a#l`），覆盖 `LocalMusicFragment`、`MyLocalMusicSortedListFragment`、`AbsInvalidMusicFragment`、`DownloadManagerFragment`、`DownloadedManagerFragment` 5 个页面及全部 6 种续费/到期/优惠券分支。
- **实现**：`PlayerPromoFeature` 拦 `EncryptSongBarDelegate#C()`（`20.6.4`–`22.0.0` 五版同名私有无参 `boolean` 闸门）返回 `false`，走宿主自身 `J(false)` / `callback.c(false)` 隐藏分支；底部「云盘备份」条不受影响。
- **实测**：`suppressed encrypt-song VIP bar (EncryptSongBarDelegate#C -> false)`，用户真机确认已去除。

### 2. 歌曲「…」更多操作弹窗 VIP 促销条（`vip.ui.listMorePromoBar`）

- **定位**：`com.kugou.common.dialog8.ListMoreDialog` 内标题下方的 `f0`（`id/h3_1`，显示「老用户专享，3个月VIP仅18元 / 前往开通」等）。五版均存在唯一的无参实例方法 `() -> LinearLayout`（`20.6.4` `u3`、`20.8.8` `s3`、`20.9.2` `v3`、`20.9.4` `x3`、`22.0.0` `w3`）。
- **实现**：`PlayerPromoFeature` 在 `ListMoreDialog#show()` 前后通过唯一 getter 取到 `f0` 并登记至 `ViewVisibilityGuard` 置 `GONE`，前置拦截避免弹出闪烁。
- **实测**：`hook installed: vip.ui.listMorePromoBar -> com.kugou.common.dialog8.ListMoreDialog#show`、`hidden song more-menu VIP promo bar`（17:17:01.535）。

### 3. 「正在下载」页 VIP 下载加速到期/续费条（`vip.ui.downloadingVipBar`）

- **定位**：独立控件 `com.kugou.android.download.downloading.DownLoadingVipBar`（「您的豪华VIP下载加速还有1天到期 / ¥1 续费 >」及 `xm5.a#i` 全部 11 种文案），`20.6.4`–`22.0.0` 五版同名存在且 `c()` 一致。
- **实现**：`PlayerPromoFeature` 拦 `DownLoadingVipBar#c()` 直接登记并置 `GONE`（跳过曝光上报与文案渲染），不影响下载任务本身。
- **实测**：`hook installed: vip.ui.downloadingVipBar -> com.kugou.android.download.downloading.DownLoadingVipBar#c`、`hidden downloading VIP speedup bar`（17:23:01.178）。

### 4. 全局 VIP 到期/续费弹窗总分发入口（`vip.ui.vipOverduePopup`）

- **定位**：`"showOverdueDialog navigationH5ShowStatus show"` 在 `20.6.4`–`22.0.0` 五版均全 DEX 唯一命中（`20.6.4` `useraccount.h0#Q`、`20.8.8` `g0#Q`、`20.9.2`–`22.0.0` `g0#T(Context, q0)`）。该入口统管原生到期弹层（含 `TOP1歌曲 / 豪华VIP剩1天 / 今日专享优惠 ¥1` 的 `n83.d` 及 `l83.*` / `m83.*` 全家族）、H5 到期弹层（`VipOverdueH5DialogUtils` / `D-9`）及听书/IoT 到期弹层。
- **实现**：`ResolvedSymbols` / `DexKitScanner` 新增第 44 个符号 `vipOverdueDialogShowMethod`（`SCHEMA_VERSION = 13`）；`PopupAndPendantAdFeature` 拦该入口直接返回。`SymbolCacheStoreTest` 同步更新为 `44/44`。

### 构建、单测与 Release 验收（`1b862d7c`，`app-release.apk`）

- `.\gradlew.bat --offline :app:testDebugUnitTest :app:assembleRelease --no-daemon` → `BUILD SUCCESSFUL in 58s`（无失败用例）。
- 首次冷启动自动扫描重启：
  - `symbols: source=pending resolved=0/44`
  - `symbol scan finished: source=dexkit resolved=44/44 scanMs=3988; restarting host once`
  - `symbols: source=cache resolved=44/44 scanMs=3988`
  - `hook installed: vip.ui.vipOverduePopup -> com.kugou.android.useraccount.g0#T`
  - `host baseline updated (baseline=22009 32 features): features=32/32 enabled (disabled=4)`
  - `install summary: hooks installed=93 skipped=0`
- `logcat -b crash -d` 为空。
- **验证边界**：`vip.ui.vipOverduePopup` 受宿主弹窗频控/时机影响，未做真机弹出瞬间视觉复现；已确认符号解析、hook 挂载、冷启动重启与静态唯一总入口无误。

## 蓝牙「为你推荐 3D 丽音」启动态弹窗补拦（2026-12-30，宿主 22.0.0 / 22009）

- **原因**：原先 `vip.ui.bluetoothPromo` 仅拦 `SoundEffectAndIotDialogAggregationMgr#J(String)`（实时连接蓝牙事件，历史日志 `12-15`/`12-19`/`12-20` 均正常命中），未拦同类的启动/登录入口 `c0(String, DialogRequestStrategy)` 与其他场景入口 `T(int, List, DialogRequestStrategy)`。蓝牙耳机已连接状态下冷启动/登录会走 `c0` 弹出「你已连接蓝牙设备 为你推荐3D丽音 / 免费开启3D丽音」（`SoundEffectActivationDialogManager`，全 APK 仅 2 个 `IAggregationDialog` 实现类，另一个为 `IotGuideSSVIPManagerLog`，均为纯推广弹窗）。
- **实现**：`PlayerPromoFeature#installBluetoothPromo` 基于 `bluetoothPromoMethod.declaringClass`，按唯一参数签名补挂 `vip.ui.bluetoothPromo.start`（`c0`）与 `vip.ui.bluetoothPromo.other`（`T`），在 `20.6.4`–`22.0.0` 四版均唯一命中且无需升 `SCHEMA_VERSION`。
- **构建、单测与 Release 真机验收（`1b862d7c`，`app-release.apk`）**：
  - `.\gradlew.bat --offline :app:testDebugUnitTest :app:assembleRelease --no-daemon` → `BUILD SUCCESSFUL in 1m 45s`（无失败用例）。
  - `hook installed: vip.ui.bluetoothPromo -> com.kugou.android.app.eq.userattraction.SoundEffectAndIotDialogAggregationMgr#J`
  - `hook installed: vip.ui.bluetoothPromo.start -> com.kugou.android.app.eq.userattraction.SoundEffectAndIotDialogAggregationMgr#c0`
  - `hook installed: vip.ui.bluetoothPromo.other -> com.kugou.android.app.eq.userattraction.SoundEffectAndIotDialogAggregationMgr#T`
  - `host baseline updated (baseline=22009 32 features): features=32/32 enabled (disabled=4)`
  - `install summary: hooks installed=95 skipped=0`
  - `suppressed bluetooth/3D startup promo dialog (Mgr#c0 -> return, source=[com.kugou.android.user_login_success])`（22:02:26.555）
  - `logcat -b crash -d` 为空。

## 福利页「看视频必领1天会员」(taskid=2238) 自动化：LSPosed 落地与 22.0.2 真机验证（2026-12-30）

- **背景**：此前的自动化（12-22/23/27/30 实测）都是脚本直调 `v72.a#g` 提交 5 次 + 打开福利 Hippy 页后进程内合成触摸点「我要领会员」兑换。本次改为完全无 UI：提交与兑换都在宿主进程内直接调用原生协议，不依赖福利页打开、不合成触摸。
- **22.0.2（versionCode 22029）实测到的漂移**：`v72.a#g` → `l32.a#g(long, JSONObject)`（提交），`x20.a` → `z00.a`（兑换）；`rx.Observable` 的子类桥方法在 22009 被混淆成 `l1`，22029 恢复为原名。DexKit 用 `support_more_count` / `gift/excharge` URL 两个锚点定位，不写死混淆名。
- **真机 grep（沙箱设备 1b862d7c，宿主 22.0.2 / 22029，Debug 包，flags 仅 `reward.autoClaim=1`（与免费听时长共用的总开关））**：
  - `symbols: source=cache resolved=47/47 scanMs=4083`
  - `video vip card: task=2238 submit=l32.a#g exchange=z00.a`
  - `install summary: hooks installed=107 skipped=0`
  - 首个 tick：`video vip card: run for uid=2229525296 today=2026-12-30 (knownDone=-1)` → `submit limit reached (errcode=50003 抱歉，您已到达领取上限), treating today's task as unavailable`（当天卡片已被用户手动领过，属预期）
  - `logcat -b crash -d` 为空。
- **无 UI 兑换单独验证**：`reward.videoVip.exchange=3518:5000` 诊断开关触发内置兑换协议 →
  `video vip card: forced exchange outcome=ok=false limit=true success=false code=61016 msg= inner=-1`。
  直接反射调用 `z00.a` 时，Frida 探针看到服务端回包 `{"status":0,"error":"兑换个数限制","errcode":61016}`；对照 22.0.2 宿主自己的 Frida 调用同样返回 61016，属当日该礼品已兑换/限额，而非协议不被接受。说明反射链（构造 `a` → `s(req)` → 订阅 rx → 解析 IServerResponse）在 22.0.2 上走通。
- **未验证边界**：`done_count` 1→5 的提交循环在 22.0.2 上因当日额度已满（50003）未再真正推进；本轮只验了「协议解析 + 50003 路径 + 兑换协议调用」，完整 5 次提交到到账要到明天重置后再观察一次（届时看 `video vip card: submit#N done=...` 与 `exchange outcome=ok=true`）。
## 附：福利页 2238 无 UI 自动化在 22.0.0（22009）上的同源反编译（2026-12-30）

- 22.0.0 的提交为 `v72.a#g(long, JSONObject)`，兑换为 `x20.a`；协议类同名 `a` 嵌套类（int=gift_id / long=coins / String from）。
- 22.0.0 上真机 Frida 直调 `x20.a.s(c)` + `subscribe(Action1, Action1)`（22009 里该方法名为 `l1`）同样走到网络层；22.0.2 上该调用返回 61016，与宿主路径一致。