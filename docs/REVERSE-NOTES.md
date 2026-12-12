# 酷狗音乐 (com.kugou.android v20.6.4) 去广告 Hook — 逆向实验记录

设备：小米 23117RK66C / Android 16 / arm64 / serial `1b862d7c`

> **这份文档是什么。** 它是逆向阶段的**原始记录**，按时间顺序写，保留了当时的错误判断和
> 推翻过程，不做润色 —— 因为"我一开始猜的是什么、后来怎么发现猜错了"这部分信息，
> 在读代码时是拿不到的。
>
> - 想直接用：看 [../README.md](../README.md)
> - 想读代码：看 [ARCHITECTURE.md](ARCHITECTURE.md)
> - 想复现实验：Frida 脚本**已移出本仓库**，放在工作区同级目录 `G:\hook_test\frida`。
>   下文所有 `frida/...` 路径都指那里，不进 git。
>
> 文中提到的部分探针脚本（如 `where.js`）属于一次性排查工具，已随整理移除；
> 结论都留在了正文里。

---

## 一、最终方案（已验证可用）

```powershell
# 一键启动：spawn + 延迟注入，前台常驻
python -u frida\kugou_adblock.py --delay 2500
```

**效果**：首页推荐流广告（`会员惊喜价`、短剧推广、游戏推广）全部消失，被正常内容自然接续，无空白卡、无卡顿、无崩溃。

### 核心原理：L1 数据层拦截

```
RecyclerView : com.kugou.android.app.newtingtab.widget.TingRecRecyclerView
Adapter      : com.kugou.android.app.newtingtab.mc
数据字段     : java.util.List r  (实际类型 java.util.concurrent.CopyOnWriteArrayList)
```

`getItemCount()` **直接读字段 `r`**，所以只要在 `r.add()` 那一刻丢弃广告 bean，
`size` / `getDatas()` / 绑定位置全部自洽，**不需要同步任何计数**。

### 广告判定（抗混淆）

| 广告类型 | Bean 类 | `module` 字段 |
|---|---|---|
| 推荐流内嵌卡 | `InnerAdBean` | `module_inner_ad` |
| 竞品/tab 广告 banner | `CompeteAdBean` | `module_ad_banner` |

```js
// 类名可能被混淆，但 module 是服务端下发的字符串，跨版本稳定
isAd = cls.contains('AdBean') || module.contains('_ad')
```

> 不要写死混淆后的类名 —— 这正是 [X-AdFree](https://github.com/Xposed-Modules-Repo/io.github.yylsping.xadfree)
> 强调的「不写死混淆类名」，写死的基本一周就废。

### 三个注入点（按优先级）

| 层级 | 位置 | 开销 | 状态 |
|---|---|---|---|
| **L1** ✅ | `CopyOnWriteArrayList.add(E)` | ≈0 | 广告 bean 直接不入列表，ViewHolder 从不创建，**最安全，已在用** |
| L1 兜底 ✅ | `notify*` 时清扫 | ≈0 | app 自己就要全量重排，此刻删安全 |
| L2 ⚠️ | `TMENativeAdListener.onAdLoaded` + 主动 `onAdError` | 0 | 机制已验证，但**当前版本 feed 路径不触发**，详见 §7.4 |
| L2 ⚠️ | `binder.c.e0()` | 0 | 能拦竞品广告卡，但会让下游拿到空值，**已弃用** |

---

## 二、最关键的一个坑：重载参数转发

**这一个 bug 导致了本项目全部崩溃。** 必须先看这个。

`CopyOnWriteArrayList` 有两个 `add` 重载：

```
add(E)              ← 1 个参数
add(int index, E)   ← 2 个参数
```

错误写法（我当时就是这么写的）：

```js
COW.add.overloads.forEach(function (o) {
  o.implementation = function (a) {        // ← 只取了一个参数
    ...
    return o.call(this, a);                // ← 2 参数重载时 element 被丢掉
  };
});
```

对 `add(int, E)` 来说，`a` 只是 index，`element` 被丢弃 → **往列表里插入 `null`**。

而 **EventBus 2.x 的订阅表正好是 `CopyOnWriteArrayList<Subscription>`**，于是立刻出现：

```
java.lang.NullPointerException: Attempt to read from field
  'de.greenrobot.event.SubscriberMethod Subscription.subscriberMethod'
  on a null object reference
    at de.greenrobot.event.EventBus.subscribe(SourceFile:87)
    at com.kugou.android.appwidget.x0.a
    at com.kugou.android.app.MainController.a1
```

同一个根因在三个地方爆出来，看起来像三个独立的「暗桩」，其实是同一个 bug：

- `EventBus.subscribe` → 启动期崩溃（`BootThread-4`）
- `EventBus.postToSubscription` → 切 Tab 崩溃（`KT-87-196`）
- `EventBus.unsubscribeByEventType` → 滚动崩溃（`ProgramViewHolder.onViewDetachedFromWindow`）

### 正确写法

```js
// 1) 只 hook 单参数重载
var ovs = COW.add.overloads;
for (var i = 0; i < ovs.length; i++) {
  if (ovs[i].argumentTypes.length !== 1) continue;   // add(int,E) 一律不碰
  ...
}

// 2) 原方法调用必须完整转发实参
function callOrig(ov, impl, self, args) {
  if (typeof ov.apply === 'function') return ov.apply(self, args);
  if (impl !== null && typeof impl.apply === 'function') return impl.apply(self, args);
  var a = [self];
  for (var i = 0; i < args.length; i++) a.push(args[i]);
  return ov.call.apply(ov, a);
}
```

### A/B 对照（同一台设备、同一版本、同为 spawn 立即注入）

| 版本 | 结果 |
|---|---|
| v10（有重载 bug） | 启动期崩：`EventBus.subscribe` NPE，进程死 |
| **v11（已修复）** | **不崩**，`add2Skipped: 1`（正确跳过 `add(int,E)`） |

`add2Skipped` 这个计数就是为了盯住这件事不再复发。

---

## 三、崩溃史与归因（诚实记录）

| 时间 | 现象 | 真实原因 |
|---|---|---|
| 15:41 | `SIGSEGV code 0 (SI_USER)`，Thread-17 | `libFireEye-rqd.so` 主动自杀（hook `Activity.onCreate`） |
| 16:29 | `SIGSEGV code 2`，主线程，栈溢出 | 在 `getItemCount()` 里做重活 + 原地删列表 → liblog 递归耗尽栈 |
| 16:39 | `EventBus.unregister` NPE | **我的对照测试**从活列表里删了 `ProgramBean`，ViewHolder 状态不一致 |
| 16:45 / 16:56 | `EventBus` 三处 NPE | **重载转发 bug**（见第二节） |

### 反面对照实验（重要）

杀光 Frida、`am force-stop` 冷启动，**只用 adb 滑动 60 次**：

```
round=1 pid=53307   round=2 pid=53307   round=3 pid=53307   ← 全程不崩
```

所以「应用自己就会崩」不成立，**崩溃是注入方式造成的**，可以修。

---

## 四、绝对不要做的四件事

1. **不要轮询遍历 View 树**
   实测 949 个节点 / 657ms 一次；1.5s 轮询 ≈ 每秒 8000 次 JNI 打在 UI 线程上 → 直接卡死。
   这也是我最初「极卡」的唯一原因。

2. **不要在布局过程中改列表**
   `getItemCount()` 内部 `remove()` → RecyclerView 在 `dispatchLayoutStep3` 里
   detach 视图 → `onViewDetachedFromWindow` → `EventBus.unregister` 崩。
   只能在 `notify*`（app 自己就要全量重排）里删。

3. **不要 hook 热方法**
   `getItemCount` 之类每帧调用，FireEye 的日志监测会跟着刷屏，最终 log 自递归爆栈。
   实测 v11 全程 `addCalls` 只有个位数到几十次。

4. **不要在 spawn 后立刻 `Java.use()`**
   此时 App 的 ClassLoader 还没就绪，会把启动流程卡死在「就是歌多」画面。
   必须 `--delay` 让 App 先起来（实测 6000ms 稳）。

5. **不要 hook `Activity.onCreate`**
   `libFireEye-rqd.so` 会 `raise(SIGSEGV)`。纯 attach、读取、`onResume` 都安全。

---

## 五、广告是从哪来的（调用链实测）

### InnerAdBean（推荐流内嵌卡）

```
InnerAdBean.<init>
 ← KG11InnerAdCardManager$e.c:23
 ← KG11InnerAdCardManager$e$a.onResourceReady      ← 等 Glide 图片下载完才建 bean
 ← com.bumptech.glide.request.GenericRequest
 ← android.os.Looper.loop
 ← com.kugou.snow.LooperThreadThief.snowLoop        ← 酷狗"偷 Looper"
```

> 注意 `LooperThreadThief` —— 酷狗自己把主线程 Looper 偷去做别的事，
> 所以任何依赖主线程时序的方案都会踩坑。

### CompeteAdBean（竞品/tab 广告）

```
CompeteAdBean.<init>
 ← binder.c$a.a:27 ← binder.c.e0:326
 ← TingTabAdBannerManager$b.c:96
 ← TingTabAdProtocol.u:50 ← ... ← rx (RxJava onNext)
```

`binder.c.e0()` 是**无参 void**，整段负责构建广告卡 —— 拦它确实能去掉广告，
但下游会拿到空值（实测崩溃），所以放弃，只用 L1。

### 相关 SDK 素材类型

- `com.tencentmusic.ad.integration.nativead.TMENativeAdAsset`
- `com.qq.e.tg.nativ.NativeUnifiedADData`（优量汇 GDT）

---

## 六、验证方法（可复现）

不做「看着像没了」的主观判断，用**确定性单测**：在**独立新建的列表**上验证，
完全不碰活列表。

```js
var t = COW.$new();                  // 与活列表隔离
t.add(normalBean);                   // → true, size 1   正常数据放行
t.add(InnerAdBean.$new('module_inner_ad', 'probe'));   // → false, size 1  广告拦截
t.add(CompeteAdBean.$new('module_ad_banner','probe')); // → false, size 1  广告拦截
liveSizeAfter === 5                  // 活列表未受影响
```

同时用属性反馈验证：

```
idle  → "听「水月陵」的人也在听"  ← 正常内容自然接续，无空白
表格 → "VIP歌曲专属推荐"         ← 压力测试后仍正常
```

---

## 七、性能数据（dumpsys 实测）

### 7.1 开销对比

| 指标 | 旧方案（L4 轮询） | v11（L1 数据层） |
|---|---|---|
| 单次开销 | 657 ms / 949 节点 | — |
| 调用频率 | 每 1.5s 全量遍历 | 仅 `add` 时 1 次判断 |
| 实测调用量 | ≈8000 JNI/秒 | `addCalls` 个位数～几十次（整个会话） |
| 主观体感 | 极卡 | 无感 |

`notify*` 清扫只在 app 自己刷新时触发，实测整个会话 `notifies` 仅 3 次。

### 7.2 滚动流畅度（`measure_jank.py`，滚动 40 秒）

```
                     帧数     Janky    p50   p90   p99
无 hook（热态）       2166     5.4%     25    109   850 ms
v11（热态）           5532     0.0%     14     46    69 ms
```

**结论：v11 不但没拖慢，反而更流畅。** 原因很实在 ——
广告卡片本身是重量级 View（视频封面 + 自动播放器），拦在数据层后
这些 View 根本不创建，渲染负担反而下降。所以帧数几乎翻倍、jank 归零。

> **采样口径提醒（别过度解读）**：两次采样的帧数差了一倍多（2166 vs 5532），
> 说明「无 hook」那一次滚动过程中掉帧严重、实际帧率只有约 54 fps，而 v11 那一次
> 跑满了屏幕刷新率。这恰恰是结论本身，但也意味着**两行的绝对值不宜直接横比**——
> 它们反映的是「有广告卡时滚不动 / 没广告卡时滚得动」两种不同负载，不是同一负载下的
> 纯 hook 开销。想看纯开销，看 7.3 的「只切换 hook 开关」对照组。
>
> 真正能拿来说"hook 不卡"的硬指标是：**v11 下 5532 帧里 janky 占比 0.0%，p99 69 ms**。
> 5532 帧里一帧超预算都没有，这排除了"hook 自己引入卡顿"的可能。

### 7.3 切页耗时（`measure_tabswitch.py`，首页 ⇄ 我的）

用 `gfxinfo framestats` 取逐帧 `IntendedVsync -> FrameCompleted`，
每次切页前 `reset`，窗口内的帧全部归属该次切页。

**先看一个和 hook 无关、但用户能明显感知的事实：**

| 方向 | 每次切页 >16.7ms 的帧 |
|---|---|
| 首页 → 我的 | 8 ~ 13 帧 |
| 我的 → 首页 | 4 ~ 5 帧 |

**「切到我的」比「回首页」重一倍**，这是酷狗自身的问题（无 hook 时同样如此），
不是 hook 造成的。

**hook 开销对照（同一进程、同一时段、只切换 hook 开关）：**

```
                     超预算帧占比    窗口 p90 均值
无 hook              16.2%          118.0 ms
v11                  17.1%           37.2 ms
```

差值 0.9 个百分点，**落在测量噪声内**；v11 的 p90 还低得多。

> **注意**：早先我还测到过一个 `6.4%` 的"基线"，那是更早时段、App 状态不同时的
> 数值，**不能用来和后面的数据对比** —— 切页测量存在明显的"越测越热"漂移
> （同条件下依次测到 26.4% → 17.1% → 16.2%）。
> 唯一可信的对比是**紧邻的 A/B**：16.2%（无 hook）对 17.1%（v11）。
所以 hook 对切页性能没有可测量的影响。

#### ⚠️ 这个测量方法踩过的两个坑（别重犯）

1. **不能用截图哈希判断"渲染完成"**
   底部有播放进度条和封面动画，像素永远在变，"画面稳定"根本等不到。
   实测 12 次切页只确认了 2 次，其余全是顶到 4~5 秒超时的假数据。
   → 改用 `gfxinfo framestats` 的逐帧时间戳。

2. **必须在进程完全热起来之后测**
   冷启动那次把 splash 的 2515ms 单帧也算了进来，得出 31.6% 的失真值；
   同一份代码热态重测只有 17.1%。

另外用一组数据验证测量口径是干净的：静置 1.3 秒窗口内只有 1~18 帧，
说明切页窗口里采到的帧几乎全部来自切页动作本身。

#### ⚠️ tab 坐标必须从 View 树取，不能靠截图估算

我一开始按截图比例估算，`y=1994` 实际点到了底部播放条，
导致两个 tab 从未真正切换、测出一堆 4.5 秒超时假值。
真实坐标由 `js/find_tabs.js` dump `getGlobalVisibleRect` 得到：

```
首页  (360, 3143)
我的  (1080, 3143)     ← y 与估算值差了 1100+ 像素
```

#### ⚠️ `dumpsys window | grep mCurrentFocus` 不可信

在首页明明已经显示出来时，它仍报 `SplashActivity`。
**判断当前页面一律以截图为准**，不要信这个读数，否则会得出
"应用没起来" 的错误结论。

### 7.4 L2（广告 SDK 入口 + onNoAd）探查结果 —— 未打通

**目标形态**（和 [红果净化](https://github.com/Xposed-Modules-Repo/io.github.bancheng97.hongguo) 同思路）：
让 `load*` 判失败，再**主动回调 onNoAd**，这样 UI 不会卡在 loading。

**已确认的事实**（都是实测 dump 出来的）：

```
com.tencentmusic.ad.integration.nativead.TMENativeAdListener   (interface)
    void onAdError(AdError)        ← onNoAd 等价物
    void onAdLoaded(List)
    void onAdEvent(int, Map)

com.tencentmusic.ad.integration.error.AdError   (Kotlin data class)
    AdError(int errorCode, String errorMsg)     ← 唯一构造器，可正常构造
    实测: AdError(204,'no ad') -> toString "AdError(errorCode=204, errorMsg='no ad')"

com.kugou.android.app.tabting.x.protocol.BannerCompeteAdProtocol$b
    a(List)              ← 加载成功
    b(LoadAdParams$Builder)
    c(AdError)           ← onNoAd 等价物
```

**为什么没跑通**：

我 hook 了 `TingTabAdBannerManager$LoadTmeAdCallback` /
`$LoadTmeAutoAdCallback` / `$LoadGdtAdCallback` 的加载成功回调，
但在首页 feed 路径上 **`loadedOk` 始终为 0** —— 切 tab、刷新都不触发。

原因是**路径判断错了**：这三个回调属于 `TingTabAdBannerManager`（tab 广告 banner），
而首页 feed 广告走的是 `KG11InnerAdCardManager`，两条完全独立的链路。
（前面 §五 的调用栈已经证明了这一点，我当时没把两件事对上。）

**另外两个坑**：

- `Load*AdCallback` 其实是**接口**（只含 `a()`），`c(AdError)` 并不在它们身上，
  而在 `BannerCompeteAdProtocol$b`。我一开始搞混了，导致回调调用静默失败
  （`C.c` 是 `undefined`）。
- `Java.enumerateLoadedClassesSync()` 在这个 23 万类的 APK 上要 **13 秒**，
  期间脚本会话被销毁（`InvalidOperationError: script has been destroyed`）。
  **必须用白名单，不能全量枚举类。**

**结论**：L2 的机制（构造 AdError + 主动回调）已验证可用，
但**要把 L2 接到 feed 路径上，需要继续挖 `KG11InnerAdCardManager` 的
加载入口**，这是独立的一块工作。当前版本**只靠 L1 就已经达到去广告效果**，
L2 属于"从源头阻断请求"的优化，不影响功能完整性。

---

## 八、广告体系与原生保护

### 广告包

| 包名 | 角色 |
|---|---|
| `com.kugou.android.ads.*` | 酷狗自有 |
| `com.tencentmusic.ad.*` | 腾讯音乐广告 SDK |
| `com.tencent.ams.fusion.service.splash.*` | 腾讯广告融合（开屏） |
| `com.qq.e.*` | 优量汇 GDT |
| `com.kugou.framework.musicfees.freelisten.rewardad.*` | 「免费听」激励广告 |

### 原生保护库

| 库 | 作用 |
|---|---|
| `libFireEye-rqd.so` (482 KB) | 主反调试/反 hook，触发时 `raise(SIGSEGV)` |
| `libfireeye-memory.so` | 内存扫描 |
| `libtmachine.so` / `libtmesec.so` / `libtmeshield.so` | 设备指纹与加固 |
| `libshadowhook.so` / `libbytehook.so` | 自家 inline hook，与 Frida 冲突 |
| `libxcrash.so` | 崩溃捕获 |

---

## 九、工具链

> 这些脚本不在本仓库里，位于 `G:\hook_test\frida`，仅为复现历史实验留存。

```
frida/kugou_adblock.py        一键启动（spawn + 延迟注入 + 统计落盘）
frida/frida_daemon.py         常驻 daemon（bridge 只注入一次，rpc.exports 反复调用）
frida/run.py                  daemon 客户端（0.2s/次）
frida/js/v11_fixed.js         ★ 最终 hook 脚本（数据层）
frida/js/l2_splash.js         开屏运营广告
frida/js/l2_mine_banner.js    「我的」页 banner
frida/measure_jank.py         dumpsys gfxinfo 掉帧测量
frida/measure_tabswitch.py    切页耗时测量
```

```powershell
# 正式使用
python -u frida\kugou_adblock.py --delay 2500

# 调试用（attach 方式，快但会错过启动期广告）
python -u frida\frida_daemon.py
python -u frida\run.py js\v11_fixed.js --java
```

### 早期踩的坑（已解决，供参考）

1. **`send` 是只读全局** —— 不能覆盖，用 `_cap()` 收集输出。
2. **Frida 17 `recv` 只触发一次** —— 必须用 `rpc.exports`，否则命令静默丢失（40s/次 → 0.2s/次）。
3. **控制台 GBK** —— 中文乱码/崩溃，`run.py` 已用 `backslashreplace` 兜底。
4. **`Java.isInstanceOf` 不存在** —— 此 bridge 版本无此方法。
5. **链式调用每层都要 `Java.cast`** —— 否则 `TypeError: not a function`。
6. **接口返回的 widget 没有 `getClass()`** —— 先 `Java.cast(x, java.lang.Object)`。
7. **`CopyOnWriteArrayList.hashCode()` 是按内容的** —— 不能用它做列表身份判断，必须 `System.identityHashCode`。
8. **`add` 重载见第二节** —— 最致命的一个。

---

## 十、仍未处理的广告位

| 位置 | 类 |
|---|---|
| 开屏（运营推广） | `com.kugou.android.app.splash.SplashActivity` |
| 播放页贴片 | `PlayerStickAdView` |
| 我的页遮罩 | `MineMaskAdView` |
| 播放页底部横幅 | `TMENativeAdContainer` |

这些走的是不同数据源，需要各自找对应的 L1 汇聚点，不能靠同一个 hook 通吃。

---

## 十一、免费听「浏览领时长」：5 秒门槛在哪，以及为什么最后没用它

这一段是 2026-11-29 的完整实验记录。结论先说：**5 秒门槛在 H5 的 JS 里，Java 侧无 hook 点；
但发奖调用本身是纯 Java 的，直接调它比跳过广告更彻底。**

### 11.1 走错的三条路（命中数全为 0）

目标是"跳过 5 秒浏览"，所以一开始全在找那个 5 秒倒计时。三条路全部失败：

| 尝试 | 目标 | 结果 |
|---|---|---|
| 1 | TME ClickReadMode：`r5.o#a(long)`、`r5.d#c(boolean)` | hit=0 |
| 2 | `BusinessJumpBridgeHandler` 的 `@WebCallCmd` 方法、`WebBridgeManager#h(wo.a)` | hit=0 |
| 3 | GDT 落地页倒计时 `com.qq.e.comm.plugin.util.bu#b(long)` | hit=0 |

**第 1 条错在**：这条 GDT Tangram 广告链路根本不进 TME SDK，它是 H5。
**第 2 条错在**：任务页不走 `@WebCallCmd` 反射分发。
**第 3 条错在**：`landingPageRewardLeftTime` 不在实测的 `setRewardParams` JSON 里，
所以那个内部类 `g$c` 从来没被构造过。

### 11.2 决定性证据：任务页是 WebView

`uiautomator dump` 拿到的节点里，`newSupriceGdtTask10` / `newSupriceGdtTask11` 看着像原生 id。
但：

1. 这两个节点之前有 **2 个 WebView**；
2. `aapt2 dump resources` 里**根本没有**这两个 id。

所以它们是 H5 的 DOM id，不是 Android 资源 id。5 秒倒计时是页面里的 JS `setTimeout`，
Java 层再怎么 hook 也碰不到。

> 教训：`uiautomator dump` 出来的 id 长得像资源 id，不代表它是。
> 用 `aapt2 dump resources` 反查一次就能证伪。

### 11.3 转折点：发奖调用是纯 Java 的

放弃"跳过 5 秒"之后，换个方向问：**发奖那一刻，宿主到底调了什么？**

用 `RewardProbeHooks` 挂 `we5.i#n`（领资格）和 `we5.i#k`（发奖），实机抓到真实调用：

```
we5.i#k(arg0="" arg1="" arg2="DetailPageProcessBar" arg3=0 arg4=1 arg5=0
        arg6={"seconds":10800,"receiveReason":8,"h5_source_id":13,
              "gdtPlacement":"10061901","gdt_type_svar1":2}
        arg7="" arg8=0 arg9="f6baa2d3-..." arg10="02" arg11=1795956518644
        arg12=36 arg13=false arg14=null)
 → status=1 seconds=10800
   issued_detail='dynamic task, 1800,10800,s_seconds < c_seconds'
```

`we5.i#k` 在整个宿主里**只有一个调用方**（`StrenDialogPlayAdVideoManager$n:49`，全树确认）。
也就是说，绕过广告播放直接调这个方法，等于让宿主自己走完发奖流程 ——
kugouid、`user_auth`、dfid、`q36`、`clienttoken`、`auth_sign` 全在方法内部生成，
外部一个密钥都不需要。

### 11.4 `seconds` 是调用方可控的（上限探测实测）

`we5\i.java:424-433` 是关键分支：

```java
if (TextUtils.isEmpty(p34)) {
    // ...正常算法算出 v1_7
    v12_3.put("auth_sign", MD5(kugouid + v1_7 + <宿主内置盐值>));
} else {
    JSONObject v1_9 = new JSONObject(p34);
    v5_1 = v1_9.optInt("seconds");     // seconds 取自 extJson
    // 所有 key 原样 put 进请求体
    v1_7 = v5_1;
}
```

`extJson` 非空时**连 `auth_sign` 都不写**。为了确认服务端到底放不放行，按递增值实测：

| 报 `seconds` | 实得 | `issued_detail` |
|---|---|---|
| 1800 | 1800 | `1800,1800,s_seconds == c_seconds` |
| 3600 | 3600 | `1800,3600,s_seconds < c_seconds` |
| 10800 | 10800 | `1800,10800,s_seconds < c_seconds` |
| 36000 | 36000 | `1800,36000,s_seconds < c_seconds` |

**四个值全部原样通过，从未出现 `s_seconds > c_seconds`**。说明服务端只做上限校验，
36000 也在上限内（`c_seconds` 的精确值没探到，但 `> 36000`）。

10 小时那次在服务端确实落账：`authExpiredTime` 从 `1795976319` 变成 `1796012319`
（正好 +36000），`authLeftSeconds` 从 `17793` 到 `53776`，界面刷新后显示约 14 小时。

> 一个判断失误：中途看到截图上的 `04:53:54`，误以为 10 小时没到账。实际是截到了
> 刷新过程中的旧帧，用户纠正"变了以后 14h"。**倒计时类的界面状态不能只看一帧就下结论。**

### 11.5 唯一的硬约束是次数

资格响应里 `usedTimes` 由**服务端维护**（实测 7 → 8），`number=10`。本地
`RewardAdFreeListenRecordManager#K0()` 读的是 `RewardRecordData` 里的本地镜像，不是权威值。

每次请求固定消耗 1 次，**与报多少秒无关**。所以"能领就领"策略会把当天额度一次烧光。
最终实现改成按需：剩余 < 0.5h 才补 3h。3h 这个值选的是已实测通过的量级，
不是探到的上限。

页面上的"完成 4 个任务可领取 +2 小时"是另一个机制（一次性礼包，要求
`total_number` 个任务全部完成），和这里的单次发奖不是一回事 ——
单次补 36000s 在量级上完全压过它。

**次数是否每日刷新 —— 2026-11-30 已确认会重置：**

```
11-29 23:46:40  usedTimes=8  authLeftSeconds=45119
11-30 21:15:05  usedTimes=0  authLeftSeconds=0
```

同一次观测还带出一个反直觉事实：**时长耗尽时 `authExpiredTime` 也是 0**，不是保留旧值。
我一度拿它当"有没有开通免费听"的标记，结果恰好把"时长空了正需要补"这一种情况排除掉了，
日志里刷的全是 `free listen not provisioned (expiredAt=0), skip`。免费听是每次领来的
临时额度，用完天然归零，只能认 `authLeftSeconds`。

### 11.6 任务表字段管的是界面，不是权限

选 taskId 时我连着错了两次，值得单独记一行：

1. 按 `task_type == 3` 挑 —— 11-30 那天可领的 7 个任务**全是 `task_type == 1`**；
2. 按 `total_number > used_times` 挑 —— 当天那批 `total_number` 全是 0。

查 `we5\i.java:219-232` 才知道 `task_type` 只是 `v12_3.put("task_type", ...)` 写进请求体
做统计，**`p34` 非空分支里没有任何 `if (task_type == ...)` 的分支**，秒数完全由调用方给。
`total_number` 管的是"那张卡片还能不能点"。

真正决定能不能领的只有 `canShow` 和 `usedTimes`/`number`。现在 `pickTask()` 不做任何
可用性判断，只负责给一个像样的 id。

> 顺带一个探针缺陷：`RewardProbeFeature` 原先只打印任务表前 20 条，而 11-30 可领的
> 任务在第 34/48/49/50/51 位，**日志里根本看不见**，我据此下了"今天没任务"的错误结论。
> 现在可领的任务无论排多后都会打出来。**截断的输出不能用来下「没有」的结论。**

### 11.7 倒计时能改，但改了没用

UI 上那个 `14:53:54` 是 `RewardAdFreeListenTimeManager#g()`：

```java
long now = SystemUtils.e0() / 1000;
return this.a <= 0 ? 0 : (this.a - now);
```

`this.a` 是 `o()` 从 `userAuthorization` 解析出来的本地缓存值。查它的全部调用方
（`rust_ASC findrefs method g --class ...`，12 处），**没有一处是用来做播放鉴权的**：
`ye5.k#F0` 只把 `g() <= 0` 记成埋点 `"0"`，其余是刷文本和绘制。

播放鉴权在另一条链上：

```
k0#o1(KGMusicWrapper)                                    // isLimitSongPreIntercept
  └─ ye5.f.a(openTime)  →  ye5.f.b(openTime, ye5.g.a)
        long now = SystemUtils.e0() / 1000;
        return (now >= (openTime - ye5.g.a)) ? 0 : 1;    // 0 = 过期
  └─ FeeLimitedUtils.r(music, false)                     // 按 mixId 的播放次数限流
```

`openTime` 来自服务端下发的 `userAuthorization` 字符串（`ye5.j.e()` 解析 `xxx:timestamp`），
比较用的是**手机本地时钟** —— 所以这是"服务端发时间戳 + 本地比时钟"，不是实时问服务端。

结论：卡住 `g()` 只是让数字不动，权限一秒都不延长。真能放行的是让 `ye5.f.b()` 恒真，
但那会替换授权判定本身，并让 `k0#o1` 的 `checkClearAuth` 分支跳过 `FeeLimitedUtils.s(p9)`
的限流上报，客户端行为和服务器账目就对不上了。**没做。**

---

## 十二、局限

- **运行时注入只对当前进程有效**，重启 app 需重新注入。
- **spawn 立即注入会卡死启动**，必须 `--delay`；这也意味着最开始的 1~2 秒内
  仍可能有广告请求发出（但 L1 在 `add` 层拦截，已经能覆盖绝大多数）。
- 长期生效需要 LSPatch/LSPosed 静态注入（在类加载前就 hook 好），但要处理签名校验与 FireEye。
- 静态分析不可用：JADX 在 23 万类上 4GB 堆直接 OOM，本记录全部结论来自动态分析。

## 十三、20.8.8（versionCode 20889）逆向事实（2026-12-01）

### 13.1 全 DEX 唯一的字符串锚点

改名后仍然稳定的锚点不是类名，而是宿主自己写死的日志串 / 固定文案。用
`rust_ASC findrefs <apk> string "<串>"` 实测**全 DEX 只有一个方法引用**：

| 字符串 | 20.6.4 命中 | 20.8.8 命中 | 用途 |
|---|---|---|---|
| `NameplateContainer updateView` | `QuickItemViewHolder#S6` | `#B8` | 推荐页快捷入口徽章绑定 |
| `prepareShow cardview` | `pc5.j#J` | `ei5.j#J` | 广告 VIP 自动起播卡预备 |
| `renderOperationAd` | `QuickItemViewHolder#y7` | `#b9` | 快捷入口下方运营推广条 |
| `show type:` | `ListenPromptBarDelegate#w1` | `#Q1` | 迷你条上方提示条显示入口 |

这四条直接接进 `DexKitScanner.scanUniqueStringMethod`，命中数必须恰好 1，否则放弃。

### 13.2 类/方法/字段改名表（已实测）

| 20.6.4 | 20.8.8 | 说明 |
|---|---|---|
| `us.td#l(View, UserInfoHelper, ge1.a)` | `lv.eg#z(View, UserInfoHelper, vi1.a)` | 「我的」页头部徽章代理；签名结构不变，只换类/方法/生命周期类 |
| `us.dd#R`（头部根字段 `C`） | 同一条 `lv.eg#z` 的 `args[0]` | 头部根视图由徽章代理第 1 参传入，徽章+两张卡一条 hook 搞定 |
| `hs.d` / `hs.c` | `yu.d` / `yu.c`，绑定入口 `C(yu.c)` | 听书页角标 |
| `uc.l0` / `pc5.j` | `ei5.j` 等 | 渲染/委托类普遍换包 |
| `com.kugou.android.app.playbar.e1#v(JJJ)` | `playbar.f1#y(JJJ)` | `e1` 在 20.8.8 只剩空 synthetic 壳，实类为 `f1`；子类 `n0` 覆写后调 `super.y`，钩基类即覆盖 |
| `ListenPromptBarDelegate#m0(View)` / `#w1()` | `#w0(View)` / `#Q1()`；新增 `#u0()` 隐藏 | 旧 `w1` 在 20.8.8 变成 int 字段 setter，按旧名挂会**静默失效** |
| `PlayerPendantWidgetX#S(View)` / `#x0()` | `#Z(View)` / `#R0()`；`S(Context)` 变成 inflate AI 气泡 | 外壳边界方法整体位移 |
| `QueueListSlidingLayout#I0(Z)` | `#K0(Z)`（`I0` 变无参且不含 banner） | 语义互换，按旧名挂等于没装 |
| `PlayerScrollMenu#a1(KGMusicWrapper, boolean)` | `#t2(KGMusicWrapper, boolean)` | 签名结构可唯一匹配，不必按名 |

### 13.3 资源 ID 全线换域

`0x7f0a...` 在两版之间**数值和名字都会变**，例如同一数值 `0x7f0a5b87` 在
20.6.4 是 `id/s69`、20.8.8 是 `id/s1e`（另一个布局里的无关 ImageView）。
已实测映射（20.8.8）：

| 含义 | 20.6.4 | 20.8.8 |
|---|---|---|
| 我的页 VIP 角标 / 容器 | `qtc` / `qtd` | `qzx`(0x7f0a55f7) / `qzy`(0x7f0a55f8) |
| 我的页会员中心卡 / 金币中心卡 | `hxb1` / `hnm0` | `iip0`(0x7f0ae263) / `i9l0`(0x7f0adf77) |
| 听书角标容器 / 角标 | `hnv1` / `s68` | `i9u1`(0x7f0adf8a) / `sdr`(0x7f0a5d75) |
| 首页快捷入口角标 | `s69` | `sds`(0x7f0a5d76) |
| 首页运营槽 | `hnf1` | `i9d0`(0x7f0adf67) |
| 播放条试听标 | `tm1`(0x7f0acb8e) | `h2q1`(0x7f0ad1ca) |
| 队列横幅 | `afe3` | `eac0`(0x7f0ab42e) |
| 菜单提示文案 / 按钮 | `d400`/`hbd0`/`cyi` | `hwl1`(0x7f0adbb6) / `cve`(0x7f0a0a74) |
| 迷你条提示条根 | `ubt` | 运行时 `0x7f0a6979`（实测日志） |

### 13.4 一个反直觉的坑：菜单提示行不在 PlayerScrollMenu 的窗口树里

「更多」面板顶部那条「免费听歌权益剩余时长…」在 20.8.8 上：

- `PlayerScrollMenu#t2` 会被**高频调用**（实测每秒多次，不像面板绑定入口），
  在 `rootView` 里按 `id/hwl1`(0x7f0adbb6) 找不到该控件；
- 也就是说这条提示行由另一个 panel 渲染，凭 `a1`/`t2` 和 id 都够不着。

最后用的是 `TextView#setText`：文案前缀命中（`免费听歌权益` / `剩余免费听歌时长` / `赚更多时间`）
就把它的父行压掉。代价是这是**全局高频 hook**，与「不对高频全局方法下钩」的纪律相悖，
后续应换成该 panel 的专用绑定入口。`id/hwl1` 本身是存在的（`res2028.txt` 可查），
只是不在那条窗口树里。

### 13.5 扫描开销

20.8.8 首启：`dexkit loaded via System.loadLibrary`，`symbols: source=dexkit resolved=14/14 scanMs=1334`；
二启 `source=cache`，无 native 加载。比 20.6.4 的 10 项查询多约 350ms，一次性成本。

---

## 十四、20.8.8 上的发奖协议（2026-12-02 实测）

20.8.8 把整套发奖协议换包改名，签名也变了。这一节全部是真机实测，不是推断。

### 14.1 类/方法改名与锚点

| 20.6.4 | 20.8.8 | 签名变化 |
|---|---|---|
| `we5.i#n(JSONArray,String,boolean)` | `pk5.i#l(...)` | 无 |
| `we5.i#k`（15 参） | `pk5.i#m`（**16 参**） | 下标 9 插入 `int savedTime` |

两版都可用**请求 URL 字面量**定位，全 DEX 唯一命中：

- `https://gateway.kugou.com/ads.gateway/v5/task_video/qualification`
- `https://gateway.kugou.com/ads.gateway/v5/task_video/reward`

因此 `AutoClaim` 已接入 `DexKitScanner` 的 `scanUniqueStringMethod`，不再依赖类名硬编码。
`resolved=16/16`，`qualification=pk5.i#l submit=pk5.i#m(16)`。

### 14.2 参数必须按位置分段填，不能逐位写死

20.8.8 是在中间**插入**参数，不是追加，所以按下标逐位写会整体错位：

| 下标 | 20.6.4 | 20.8.8 |
|---|---|---|
| 0–8 | adId / adType / taskId / extraSeconds / level / recovered / extJson / externJson / playDuration | 同左 |
| 9 | orderNum(String) | **savedTime(int)** ← 新增 |
| 10–14 | areaId / recoveredTime / sourceId / autoOpen / uniToken | 整体后移一位 |
| 15 | — | uniToken |

现在前 9 位按下标写死、尾部 6 位从末尾锚定、中间的标量按反射拿到的类型补零。
踩过的坑：把 `sourceId`（`long`）填成 `"02"`，报
`argument 14 has type long, got java.lang.String`。

### 14.3 `area_id` 必填，留空会被服务端直接拒

```
{"status":0,"error_code":30028,"data":{"message":"area_id illegal"}}
```

`area_id` 随 qualification 一起下发（实测 `"02"`），照抄即可。
这个错误码在客户端代码里**搜不到**，只能靠打印响应原文定位——
`pk5\i.java` 把原始报文放在返回对象 `c#b()` 里。

教训：排查服务端拒绝时，只看 `error_code` 会一直猜，必须把 `b()` 打出来。

### 14.4 `task_type` 真的会分支，而且决定发多少

`pk5\i.java:246-290`：

```java
int v0_15 = qk5.r.c(p32);           // task_type
if (TextUtils.isEmpty(p36)) {        // p36 = extJson
    if (v0_15 != 5) {
        v7_15 = ...recordManager.d1(p32);   // 单值：取该任务卡自己的 seconds
    } else {
        v7_15 = qk5.r.b(p34);               // 阶梯：按 stepDuration 累加
        v6_4.put("stepped_info", pk5.i.j(p34));
    }
}
```

这和 20.6.4 的结论（`task_type` 只写请求体做统计）**不同**，20.8.8 起它真的分支。

`qk5.r#b(level)` 从 `RewardAdFreeListenRecordManager#U0()`（已领次数）起，
连续累加 `level` 步 `stepDuration`，越界取最后一格。

### 14.5 `max_seconds` 不是全局常量，就是任务卡自己的 `seconds`

这是上一版记错的地方。实测三组：

| 任务 | 卡片 `seconds` | 报 `seconds` | 实得 | `issued_detail` |
|---|---|---|---|---|
| `HomePageIconRedDot` | 1800 | 10800 | 1800 | `c_seconds > max_seconds` |
| `ImportPlaylist` | **86400** | 86400 | **86400** | `s_seconds == c_seconds` |
| `pushtips`（`task_type=5`，`level=4`） | 1800 | 7200 | **7200** | `stepped_duration cal res 7200, times: 3, ams_count: 4` |

结论：**报得比卡片标称更多必然被截**，照卡片的来就行。
`ImportPlaylist` 一次给 24 小时，是同一天内可重复领取的（连领两次都是 86400）。

阶梯任务给 7200 的 `issued_detail` 原文：

```
stepped_duration cal res 7200, times: 3, ams_count: 4, stepped_duration: 1800|1800|1800|1800, 7200,7200,s_seconds == c_seconds
```

`stepDuration` 实测为 `[2400, 1800×9]`，所以 `usedTimes=0` 时 `level=4` 能拿
`2400+1800×3 = 7800`，之后起点靠后就是 `1800×4 = 7200`。

### 14.6 一个我自己制造的假象：`task_type` 不会「退化」

一度记录「阶梯任务领满后会退化成单值任务」，**这是错的**。证据：

```
16:39:31.406  task[1] pushtips task_type=5 total_number=0 used_times=0
16:39:32.203  task[1] pushtips task_type=5 total_number=0 used_times=1   ← 领完仍是 5
```

真因是 `forceTask` 的兜底代码：查不到指定 id 时伪造成 `TaskCandidate(forced, 1, 0)`，
于是走了单值分支、只发 1800。现在查不到直接跳过并报警，不提交。

**`total_number=0` 表示不限次数**，不是「不能领」。用户 UI 上一直显示可领取是对的。

### 14.7 候选池会缩水（`ImportPlaylist` 看起来「消失」的真因）

宿主不同入口请求 qualification 时带的 id 数组不一样：

```
首页那套：... ,"Playicon","ImportPlaylist","ScorepageTask", ...    → 返回 58 条，含 ImportPlaylist
详情页套：["DetailPageViewtask","Surprisetask","Limitedtask", ...] → 返回 19 条，不含
```

早期实现用「最近一次宿主请求的 id 数组」作为刷新入参，宿主切到详情页那套之后，
刷新也只问那 10 个 id，`ImportPlaylist` 就从候选池里消失——看起来像服务端下架。

现在改成**累积并集**（`seenTaskIds`，只增不减）。

### 14.8 排序依据：预期实发量

`task_type` 会随当次下发变化，不能当稳定属性。改为按估算的实发量排序：

- 单值任务 → 卡片 `seconds`
- 阶梯任务 → 从 `usedTimes` 起累加 `STEPPED_LEVEL` 步 `stepDuration`

实测排序结果：`ImportPlaylist(1/86400s) > pushtips(5/7200s) > ...`。

## 十五、20.9.2（versionCode 20929）发奖协议（2026-12-04）

### 15.1 类与方法再次改名，但锚点没动

| 角色 | 20.6.4 | 20.8.8 | 20.9.2 |
|---|---|---|---|
| 资格查询 | `we5.i#l(3 参)` | `pk5.i#l(3 参)` | **`xj5.i#s(4 参)`** |
| 发奖提交 | `we5.i#k(15 参)` | `pk5.i#m(16 参)` | `xj5.i#m(16 参)` |

两条 URL 锚点（`task_video/qualification`、`task_video/reward`）在三版上都只命中一次，
**零硬编码重构后完全靠锚点定位，这次一行映射表都没加**。

### 15.2 资格查询从 3 参变 4 参，且对外方法换人了

```java
// 20.9.2
private static RewardQualificationEntity s(JSONArray ids, String extBody,
                                           boolean withDefaults, boolean full)
public  static RewardQualificationEntity l(JSONArray ids, String extBody, boolean withDefaults) {
    return s(ids, extBody, withDefaults, true);   // 只是委托
}
public  static RewardQualificationEntity o(String taskId) {
    return s(new JSONArray().put(taskId), null, false, false);
}
```

URL 串在 `s` 里，所以 DexKit 扫到的是**私有的 4 参 `s`**，不是对外的 3 参 `l`。
按 3 个实参去反射 invoke 直接抛：

```
IllegalArgumentException: Wrong number of arguments; expected 4, got 3
```

现象是隐性的：领奖本身成功（走的是 submit），但领完那次「刷新资格」失败，
缓存停在领取前的 `authLeftSeconds`，只能等宿主自己下一次请求来纠正。
真机上表现为「补完了，额度显示还是旧的」。

两个 boolean 的语义（从 `s` 的实现读出）：

- `withDefaults`（下标 2）→ 传给 `e(ids, withDefaults)`，为 true 时往请求体塞
  `HomepageBannerclick` / `PlaypageClick` / `Freehomepage` / … 共 15 个宿主默认 taskId；
- `full`（下标 3）→ 为 true 时才回写 `xj5.i.a`（area_id 静态缓存）、
  `RewardAdFreeListenRecordManager.o2(userConfig)` 和 auto-open 配置。

我们刷新时取 `withDefaults=false`（不塞不认识的 id）、`full=true`（等价于宿主 `l()`，
顺带把 `area_id` 缓存刷新）。现在的实现按参数类型自动装配，不再写死 3 个实参。

### 15.3 阶梯表换了一份

| 日期 | 宿主 | `stepDuration` | level=4 的估算 |
|---|---|---|---|
| 2026-12-02 | 20.8.8 | `[2400, 1800×9]` | 7200s（实测发 7200） |
| 2026-12-04 | 20.9.2 | `[1800, 1200, 1800, 1200, …]` | 6000s |

表是**服务端下发**的，跟宿主版本没有必然关系，任何一版都不能照抄。
`task_type == 5` 分支在 20.9.2 里是 `yj5.t#b(level)`，`stepped_info` 是 `xj5.i#j(level)`。

### 15.4 `auth_sign` 的盐仍然只在「空 extJson」分支出现

`xj5.i#m` 里 `if (TextUtils.isEmpty(extJson))` 才走 `seconds` 计算与
`auth_sign = MD5(kugouid + seconds + <宿主内置盐值>)`。
我们一直传非空 extJson（自带 `seconds`），绕开这条分支，因此不受盐值变更影响。
照规矩不把盐值写进仓库与文档。

### 15.5 实测（2026-12-04，同一账号连续三次冷启动）

```
host versionCode=20929 matches supported profile (20.9.2)
auto claim targets [V20929]: qualification=xj5.i#s submit=xj5.i#m(16)
auto claim: qualification left=87580s used=0/10 canShow=1 area=02 steps=[1800, 1200, ...]
auto claim: submit ImportPlaylist type=1 level=1 asked=86400s
auto claim: granted=86400s detail=, 86400,86400,s_seconds == c_seconds
auto claim: qualification left=173967s used=1/10        ← 刷新成功（修复前这里是 IllegalArgumentException）
```

`ImportPlaylist` 在 20.9.2 上仍是候选第一名（`1/86400s`），请求多少发多少，未被截断。

## 十六、h5_task：`task_type == 3` 才是"能申请超大"的真正来源（2026-12-05）

### 16.1 结论先说

**跟宿主版本无关。** 20.6.4 能报 36000 拿到 36000，是因为当时打的是一条
`task_type == 3` 的 **h5_task**；后来换成普通任务，普通任务一律按卡片 `seconds` 截断。

### 16.2 `issued_detail` 的首段就是服务端的任务分类

| 实测 | `issued_detail` | 结果 |
|---|---|---|
| `RecommendationFreeDialog` 报 1800 | `dynamic task, 1800,1800,s_seconds == c_seconds` | 发 1800 |
| `freemodebanner` 报 10800 | `, 1800,10800,c_seconds > max_seconds` | 截成 1800 |
| `ImportPlaylist` 报 86400 | `, 86400,86400,s_seconds == c_seconds` | 发 86400 |

首段为空 = 普通任务（受 `max_seconds` 约束）；首段写 `dynamic task` = h5_task（不按卡片封顶）。
20.6.4 上那两次成功的 detail 都以 `dynamic task` 开头，与今天在 20.9.2 上看到的**完全一致**。

### 16.3 h5_task 有次数，用完就 30031

`RecommendationFreeDialog` 今天被领过一次（1800s），随后再报就返回：

```
{"status":0,"error_code":30031,"data":{"message":"user h5_task privileges limit exceeded"}}
```

再拉 qualification，该任务的 `total_number=1, used_times=1` —— 已经用满。

58 条任务里**只有它一条** `task_type == 3`（其余 31 条 type=1、26 条 type=5）。

### 16.4 为什么"后来就不行了"

不是能力消失，是**选择策略变了**：

- 20.6.4 时期的实现是 `CLAIM_SECONDS = 10800` 写死 + 固定 taskId，天天砸在 h5_task 上；
- 现在的实现按「预期实发量」排序，h5_task 卡片只有 1800 秒，排在
  `ImportPlaylist`(86400) 和阶梯任务(6000) 后面，**永远轮不到**。

配上 `reward.forceSeconds` 可以直接验证这条路径仍然存在（见 16.6）。

### 16.5 顺带纠正两个旧假设

- `total_number == 1` **不等于** h5_task：`freemodebanner` 也是 1，但它报 10800 仍被截成 1800。
- `task_type` 的 `3` 与 `1/5` 是两类东西：1/5 决定**客户端**怎么算秒数，3 决定**服务端**放不放行。

### 16.6 上限：86400 足额发放（2026-12-12 补测）

结论先行：**一次申请 86400 秒，服务端原样发放 86400 秒，没有截断。**

12-05 那次唯一的 h5_task 被 1800 消耗掉了，所以当时只能留待次日重测。12-12 换新的一天
（`used_times` 归 0）用 `reward.forceTask=RecommendationFreeDialog` +
`reward.forceSeconds=86400` + `reward.forceClaim=1` 提交：

```
auto claim: submit RecommendationFreeDialog type=1 level=1 asked=86400s
probe reward.submit result=... data=DataBean{status=1, seconds=86400,
    issued_detail='dynamic task, 1800,86400,s_seconds < c_seconds', ...}
auto claim: granted=86400s detail=dynamic task, 1800,86400,s_seconds < c_seconds
auto claim: qualification left=8821s → 95220s  used=1/10
```

申请 86400 → 实发 86400（余额 `8821 → 95220`，差的 86399 是中间过了一秒）。

**`s_seconds < c_seconds` 不是"被截断"的证据。** 那个比较是拿申请量跟**卡片自带的
1800** 比，不是跟实发量比；20.6.4 时代申请 36000 也是这条 `<` 却照样实发 36000。
所以它只能当分类标记读：首段 `dynamic task` = h5_task 不封顶。

再往上的值（604800 / 更长的多日额度）今天没有机会试——h5_task 每天只有一次，
一次试完当天就没了。要探得等下一次 `used_times` 重置；不过 86400 已经等于
`ImportPlaylist` 这个单值上限，日常使用没有继续加码的动机。

### 16.8 当作 `ImportPlaylist` 的下位

两个任务都能一次给满 24 h：

| 任务 | `task_type` | 卡片 `seconds` | 申请 | 实发 | 稀缺性 |
|---|---|---|---|---|---|
| `ImportPlaylist` | 1 | 86400 | 86400 | 86400 | 常态可用 |
| `RecommendationFreeDialog` | 3 | 1800 | 86400 | 86400 | `total_number=1`，用完 `30031` |

所以 h5_task 不必天天用，它的价值在**下位**：宿主有两套任务表，歌单页那套只有 19 条、
里面没有 `ImportPlaylist`；`ImportPlaylist` 被服务端拒（`30028` 之类）时也需要替身。

实现上只改了排序：`expectedSeconds` 对 `task_type == 3` 返回 `DYNAMIC_ASK_SECONDS`(86400)，
于是两者并列第一；并列时用 `thenBy { if (it.taskType == TASK_TYPE_DYNAMIC) 1 else 0 }`
把稀缺的动态任务压到后面。这样"预期给一样多时，先花不稀缺的"，动态任务只在
`ImportPlaylist` 缺失或失败时才被用掉。

真机上的排序证据（20.9.2，2026-12-12，冷启动一次的 qualification 捕获）：

```
auto claim: qualification left=94239s used=1/10 canShow=1 area=02
  candidates=50 top=ImportPlaylist(1/86400s),RecommendationFreeDialog(3/86400s),pushtips(5/6000s)
```

改之前同一行第二位是 `pushtips(5/6000s)`——动态任务卡片 1800，排在所有阶梯任务之后。
（`top=` 打印的是 `expectedSeconds`，所以这里显示的是 86400 而不是卡片的 1800。）

### 16.7 新增诊断开关

`reward.forceSeconds=<n>`：跳过"申请值跟着任务卡走"的推导，直接指定申请秒数，
与 `reward.forceTask` 配合可对任意 `(taskId, seconds)` 组合提交。
**无条件覆盖任务卡的 `seconds`**（否则表里已有的任务只会报它自己的值，探不到上限）。
仅在两个开关同时显式给出时才构造候选，并打 WARN 标注 `diagnostic only`。
