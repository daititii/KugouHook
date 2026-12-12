# KugouHook

面向酷狗音乐 Android 客户端的 LSPosed 模块，用于隐藏广告和会员促销提示。

## 功能

- 推荐流内嵌广告卡与竞品 banner
- 开屏运营推广（「运营推广」全屏卡片，含上滑/摇一摇等互动形态）
- 「我的」页顶部动态运营 banner（"免费领会员"那条）
- 搜索首页视频广告（保留搜索历史、热搜榜和正常搜索结果）
- 首页「听书·电台」推荐卡标题右侧的「超值开通即享畅听」开通入口
- 「我的」页会员中心、金币中心卡片，以及顶部下拉弹出金币中心引导动画的入口
- 推荐页和「我的」页昵称旁的音乐、听书会员标
- 推荐页顶部的运营推广位（运营商积分兑会员、「免费领会员」等文案）
- 歌曲评论页信息流里的广告卡（带「广告」角标的下载推广）
- 播放页三个广告位（播放卡片、顶部气泡、手机直播卡片）
- 播放队列里的会员歌曲推广横幅
- 自动购买会员弹窗
- 迷你播放栏的试听提示
- 歌单页的三条付费推广（头部运营条、会员歌曲提示条、歌曲列表上方的「免费听歌权益剩余时长 / 赚更多时间」条，最后这条连占位高度一起收掉）
- 蓝牙耳机连接后的会员促销弹窗
- 推荐页顶栏的网赚 icon 广告
- 「我的」页顶栏装扮位的运营素材（会顶替原生图标，例如赛事奖杯图）
- 迷你播放栏上方的免费听 / 会员引导条
- 播放页右侧的免费听悬浮挂件（含关闭按钮、拖动与点击）
- 播放页「更多」菜单顶部的免费听提示条
- 首页与「我的」页昵称右侧的「靓」号徽标（20.8.8 新增）
- 「我的」页的免费听卡片（免费听 / 剩余分钟 / 分段进度 / 查看详情）
- 播放页右滑「听歌回忆」页里的「歌曲权益推荐」三行、今日听歌卡上的「1.5 倍加速」、
  用户名旁的 VIP 徽标、「单曲购买 / 去购买」
- 歌手页顶部轮播里的推广页（保留「你已收听 TA 的歌曲 N%」统计页）
- 歌单详情页头部的「歌单品味不错，用AI工具投稿赚赏金」引导条与列表顶部的「AI智能推荐相似歌曲 / 去听听」横条
- 「我喜欢」「最近播放」顶部歌单列表前的轮播横幅（含蓝宠唤醒 `听听收藏夹里...的歌 / 一键播放`、AI 一键翻唱、红心雷达及 VIP 横幅外层 `ViewFlipper` 空框）
- 首页推荐卡标题栏右侧的「▶ 免费听」按钮（保留「查看歌单」等正常跳转标签）与首页下拉刷新后的「推荐内容免费听」提示条
- 迷你播放栏与播放页底部的推广提示条及弹出/上移动画（`ListenPromptBarDelegate`、`PlayerListenPanel` 及全套 `Vip*PlayBarContactContainer`）
- 播放页进度条下方功能引导条（如蓝牙静噪强音、VIP/音效促销等 `CtrlTextEntryHostView` 入口）
- 播放页歌曲/歌手勋章星环弹出动画（保持原铃铛按钮可用，不再在功能栏上方弹出旋转勋章）
- 应用内顶部悬浮推广通知条（`notifikation_bar` / `FxNotificationViewV2` 现金红包与 VIP/直播导流卡片，保留私聊、导入歌单完成、AIK 创作发行通知）
- 首页搜索框下方的「听歌性能模式」引导条（电量低/过热/弱网触发的「立即开启」条，以及开启后的「已开启…」状态条；省电/守护模式本身与设置页入口不受影响）
- 其余 10 个已登记广告位的兜底屏蔽：播放页横幅 / 链接卡（`play_banner` / `playpage_link`）、CPM 全屏弹窗（`mobile_window`）、悬浮挂件与播放栏宠物（`multi_page_pendant` / `multi_page_pendant_playbar_pet`）、首页金刚位与歌单运营位（`home_kingkong` / `home_op_list`）、「我的」页任务中心入口与运营链接（`task_center_entrance` / `mine_link`），以及底部网赚/VIP tab（`mobile_bottom_tab`）

播放行为不变：会员歌曲仍按酷狗原有逻辑试听或跳转。

## 可选：免费听「按需补时长」

「免费听模式」里有个「点击浏览 N 秒领时长」的日任务。它的 5 秒门槛写在 H5 页面的 JS 里，
Java 侧没有可 hook 的入口；但**发奖调用本身是纯 Java 的**，所以这一项绕开了广告播放，
直接调宿主自己的发奖方法。原理和维护须知见 [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)。

默认**关闭**，因为它会消耗账号的每日领取次数。想开就在
`/data/data/com.kugou.android/cache/kugouhook.flags` 里加一行：

```
reward.autoClaim=1
```

行为：剩余免费听时长低于 **15 分钟（900 秒）** 时，自动按当前候选任务自身的最高预期额度补领（一次枯水期只补一次，全部候选被拒时冷却 3 分钟），次数用尽或服务端不允许时自动停手。

次数上限（`number=10`）和每天是否重置都由服务端下发，模块只读不猜。

## 兼容范围

| 项目 | 内容 |
|---|---|
| 适配版本 | 酷狗音乐 `com.kugou.android` v20.6.4（versionCode 20649）、v20.8.8（20889）、v20.9.2（20929）与 v20.9.4（20949） |
| 其他版本 | 部分规则可能失效。失效的规则会被单独跳过并写进日志，其余照常生效 |
| Android | 8.0（API 26）及以上，`arm64-v8a` / `armeabi-v7a` |
| LSPosed | Modern API 102 及以上 |
| 作用域 | `com.kugou.android` |
| 模块包名 | `io.github.daititii.kugouhook` |

全部核心规则现已统一为单轨零硬编码实现：不再依赖写死的 `0x7f0a...` 控件 ID 或混淆名表，而是通过「唯一签名 / 全 DEX 唯一字符串 / 结构字段与视图类语义」在首次启动时由 DexKit 定位并缓存，因此在 20.6.4、20.8.8、20.9.2 与 20.9.4 上表现一致——其中推荐流间距装饰采用「结构规则优先、字符串锚点兜底」，兼容 20.6.4 无 `onDrawOver` 的旧实现。再往后的新版本属于「部分规则可能失效」这一档：哪条没解析到，日志里的 `install summary` 会写清楚，其余照常。

## 安装

1. 安装并启用 LSPosed（需支持 Modern API 102）
2. 安装 Release 里的 `app-release.apk`
3. 在 LSPosed 中启用本模块，勾选作用域 `com.kugou.android`
4. 强制停止酷狗音乐后重新打开

**第一次打开会自动重启一次酷狗**，这是正常的：模块需要先解析一遍宿主符号，
解析在后台进行，完成后自动重启，之后每次启动都直接复用结果。
只有酷狗升级（或模块升级）后会再出现一次，其余启动无感。

## 排查

看不到效果时，先确认模块是否真的装上了。日志需要 root：

```bash
adb shell su -c 'cat /data/data/com.kugou.android/cache/kugouhook.log'
```

先找 `KugouHook start (pid=...)` 定位本次启动，再看 `install summary`：
`skipped` 里列出的规则就是这次没装上的。

如果看到的是 `symbols: source=pending` 与 `deferred=... (symbol scan pending)`，说明这是
**符号缓存还没生成的首启**：模块正在后台解析宿主符号，完成后会自动重启一次；
这不是规则失效，也不会记进 `skipped`。

想知道每条规则是否真的被调用：

```bash
adb shell su -c 'touch /data/data/com.kugou.android/cache/kugouhook.audit'
```

再冷启动一次，日志里会出现 `hook hit`。

`cache/kugouhook.flags` 是运行期开关文件（`key=1` 为开，`#` 开头是注释），
改完不需要重新打包，冷启动即生效。可用键：`reward.autoClaim`（见上文，默认关）、
`ui.probe` / `reward.probe`（观测探针，只打印不改行为，默认关）、
`dexkit.rescan`（丢弃符号缓存并重跑一次解析，配合下一次自动重启生效）。

还有一个只给排查用的键 `hooks.off`，值是逗号分隔的 hook id，命中的规则不安装：

```
hooks.off=vip.ui.feeBanner,play.card.ads   # 只关这几条
hooks.off=*                                # 全关，等效于模块没装
```

被它关掉的规则会在 `install summary` 里单独记成 `off=[...]`，不和「目标找不到」的
`skipped` 混在一起——后者才代表宿主升级后真的破了。

## 构建

需要 JDK 17+ 与 Android SDK 35：

```bash
./gradlew :app:assembleDebug      # 不混淆，装机调试用
./gradlew :app:assembleRelease    # R8 混淆 + 资源收缩，发布用
```

发布流程、签名配置和版本号约定见 [AGENTS.md](AGENTS.md)，
同步到 LSPosed 模块仓库的步骤见 [docs/RELEASING.md](docs/RELEASING.md)。

## 已知未处理

酷狗 20.8.8 在代码里登记的全部 20 个 `ba.d` 广告位（含 10 个实测极少下发的兜底位）已全部接入拦截；仅 20.6.4 特有的 `mine_page_under_tab_banner` 在 20.8.8 中已被宿主移除，未单独处理。

歌手页的演唱会/专辑等真实内容仍保留未处理。

## 致谢

架构（`HookManager` 的逐条隔离与记账、`ClassResolver`、建议性版本门禁）以及
`ApkVersion.kt` 的 AXML manifest 解析移植自 [FanqieHook](https://github.com/afwfv/FanqieHook)（MIT），
已在 [LICENSE](LICENSE) 保留原作者版权声明。

## 免责声明

仅供学习研究。绕过广告可能违反酷狗音乐《用户协议》，安装使用前请自行评估账号风险。
本项目不分发宿主 APK，也不修改宿主安装包。
