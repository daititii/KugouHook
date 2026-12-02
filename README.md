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
- 歌单页两条付费推广（头部运营条、会员歌曲提示条）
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
- 歌单详情页头部的「歌单品味不错，用AI工具投稿赚赏金」引导条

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

行为：剩余免费听时长低于 **0.5 小时**时，自动补 **3 小时**；一次枯水期只补一次，
失败冷却 10 分钟，次数用尽或服务端不允许时自动停手。

次数上限（`number=10`）和每天是否重置都由服务端下发，模块只读不猜。

## 兼容范围

| 项目 | 内容 |
|---|---|
| 适配版本 | 酷狗音乐 `com.kugou.android` v20.6.4（versionCode 20649）与 v20.8.8（versionCode 20889） |
| 其他版本 | 部分规则可能失效。失效的规则会被单独跳过并写进日志，其余照常生效 |
| Android | 8.0（API 26）及以上，仅 `arm64-v8a` |
| LSPosed | Modern API 102 及以上 |
| 作用域 | `com.kugou.android` |
| 模块包名 | `io.github.daititii.kugouhook` |

20.8.8 上，会员促销相关规则不再依赖具体控件 ID，而是按「唯一签名 / 全 DEX 唯一字符串 /
结构字段」解析目标，所以上面两个版本的界面效果一致（20.6.4 走已审计的精确符号，20.8.8 走
结构解析 + 逐版本资源 ID）。再往后的新版本属于「部分规则可能失效」这一档：哪条没解析到，
日志里的 `install summary` 会写清楚，其余照常。

## 安装

1. 安装并启用 LSPosed（需支持 Modern API 102）
2. 安装 Release 里的 `app-release.apk`
3. 在 LSPosed 中启用本模块，勾选作用域 `com.kugou.android`
4. 强制停止酷狗音乐后重新打开

## 排查

看不到效果时，先确认模块是否真的装上了。日志需要 root：

```bash
adb shell su -c 'cat /data/data/com.kugou.android/cache/kugouhook.log'
```

先找 `KugouHook start (pid=...)` 定位本次启动，再看 `install summary`：
`skipped` 里列出的规则就是这次没装上的。想知道每条规则是否真的被调用：

```bash
adb shell su -c 'touch /data/data/com.kugou.android/cache/kugouhook.audit'
```

再冷启动一次，日志里会出现 `hook hit`。

`cache/kugouhook.flags` 是运行期开关文件（`key=1` 为开，`#` 开头是注释），
改完不需要重新打包，冷启动即生效。可用键：`reward.autoClaim`（见上文，默认关）、
`ui.probe` / `reward.probe`（观测探针，只打印不改行为，默认关）。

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

酷狗在代码里登记了 20 个广告位名，但**登记不等于会出广告**：空填充时宿主连控件都不插入。
用内置探针（`cache/kugouhook.flags` 里写 `ad.probe.slots=1`）实测本账号，除已处理的
`home_userinfo_bar` 外，其余位一次都没有出现，因此未实现：

- `play_banner`（播放页顶部弹出层横幅）、`playpage_link`（播放页链接卡）
- `mobile_window`（CPM 全屏弹窗）
- `multi_page_pendant` / `multi_page_pendant_playbar_pet`（悬浮挂件 / 播放栏宠物）
- `home_kingkong`（首页金刚位广告卡）、`home_op_list`（首页歌单运营位）
- `task_center_entrance`（乐签里的任务中心入口）、`mine_link`（「我的」页运营链接）
- `mobile_bottom_tab`（底部 tab 里的网赚 tab，当前账号不下发这个 tab）

歌单详情页的「AI智能推荐相似歌曲 / 去听听」、歌手页的演唱会/专辑等真实内容也保留未处理。

## 致谢

架构（`HookManager` 的逐条隔离与记账、`ClassResolver`、建议性版本门禁）以及
`ApkVersion.kt` 的 AXML manifest 解析移植自 [FanqieHook](https://github.com/afwfv/FanqieHook)（MIT），
已在 [LICENSE](LICENSE) 保留原作者版权声明。

## 免责声明

仅供学习研究。绕过广告可能违反酷狗音乐《用户协议》，安装使用前请自行评估账号风险。
本项目不分发宿主 APK，也不修改宿主安装包。
