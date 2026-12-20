# AGENTS.md

给接手这个仓库的编程 agent（也包括未来的我自己）看的工作约定。**用户文档在
[README.md](README.md)，架构原理在 [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)，本文只讲
"怎么动手、怎么验证、哪些不能碰"。**

## 项目定位

LSPosed 模块，目标进程 `com.kugou.android` 主进程。做**界面层**的广告与会员促销隐藏

## 环境事实

| 项 | 值 |
|---|---|
| 工作区 | `G:\hook_test`；仓库 `G:\hook_test\KugouHook` |
| 宿主版本 | 运行期解析，**代码里不认版本号**；验证机为酷狗 20.9.2 / versionCode `20929`（20.6.4 / 20889 为历史基线） |
| 设备 | 小米 23117RK66C / Android 16 / arm64 / `adb -s 1b862d7c` |
| 框架 | LSPosed v2.2.1（7912），Modern API 102 |
| 构建 | `.\gradlew.bat --offline :app:assembleDebug :app:assembleRelease` |
| SDK 工具 | `G:\Android_SDK\build-tools\36.1.0`、`G:\Android_SDK\platform-tools\adb.exe` |
| 冷启动 | `adb -s 1b862d7c shell 'am force-stop com.kugou.android && am start -W -n com.kugou.android/.app.splash.SplashActivity'` |

本机内存 16 GB。**JADX 已弃用**，反编译一律走 rust_ASC（见下文），不再有"跑后台任务前
先关图形界面"这类约束。

### adb 会挂住：先自己起 daemon，且永远带 timeout

MSYS Bash 下 adb 阻塞过很多次，看起来像设备掉线或命令有问题，实际分三类原因，
处理方式不同。

**一是 daemon 冷启动抢走了调用方的管道。** `adb` 客户端第一次运行会拉起 server，
daemon 继承当前 shell 的 stdin/stdout/stderr 并长期持有。当这些描述符指向管道
（工具捕获输出时正是如此）时，命令会等输出结束才返回——看起来就是死锁。

先自己把 daemon 起好，并且别让它继承任何句柄：

```bash
setsid adb start-server </dev/null >/dev/null 2>&1 &
```

之后每条 `adb` 都连已存在的 server，不会再触发这个问题。

**二是 `logcat` 本身不会退出。** 对它用 `timeout` 只是把等待换了个地方，应该丢后台写文件：

```bash
cd /g/hook_test/_artifacts && adb -s 1b862d7c logcat -v threadtime > capture.log 2>&1
```

跑完用 `job_output` 取、`job_kill` 停。

**三是单纯的慢或卡死。** 一律加超时，让它明确失败而不是干等：

```bash
timeout 15 adb -s 1b862d7c shell 'dumpsys activity activities | grep topResumed'
```

`screencap`、`uiautomator dump`、`logcat -d` 建议全部套 `timeout`。

#### 但 `uiautomator dump` 的失败**不是**这三条能解决的

它经常直接失败而不是阻塞：

```
ERROR: could not get idle state.
```

产物是 48 字节的空壳 `ui.xml`。播放页有动画时几乎稳定复现。根因没查实
（怀疑是 `com.kugou.snow.LooperThreadThief.snowLoop` 抢主 Looper 导致 "idle" 永不达成，
未验证），所以不要指望靠重试解决。

界面卡在动画上时，换用下面这几条路，这轮定位四条规则主要靠它们：

| 目标 | 手段 |
|---|---|
| 谁写了某段文字 / 谁改了可见性 | 加探针 hook `TextView#setText`、`setVisibility`，**按控件 ID 或文案前缀过滤**后打调用栈 |
| 某个类怎么组织、字段叫什么 | `rust_ASC getclass` 直接反编译，比 dump 快也更准 |
| 只想看界面长什么样 | `screencap` 存 png，再用 PIL 裁剪放大 |

`uiautomator dump` 能用的场景（静态页）当然还是用它，快；只是不要把它当成唯一手段，
更不要因为 dump 失败就断定"这个控件不存在"——它经常只是没抓到。

`gradlew.bat` 在 MSYS Bash 下直接把 stdout 接到终端时，**构建其实已经完成、daemon 也已
返回 `Success`，但客户端进程迟迟不退出**，看起来像卡死。判断依据是 daemon 日志
（`G:/Gradle/daemon/<版本>/daemon-*.out.log`）里的 `daemon has finished executing the build`
和 `BUILD SUCCESSFUL`——那条出现了就说明活儿干完了。

稳妥写法是后台跑 + 输出进文件：

```bash
./gradlew.bat --offline :app:assembleRelease > /g/hook_test/_artifacts/build.log 2>&1
```

然后看 `build.log` 里的 `BUILD SUCCESSFUL`，不要等进程退出信号。

### 控制台打不出中文：Python 的 stdout 是 GBK，读取侧按 UTF-8 解

这个坑反复踩，而且**看起来像"命令没执行"或"控件不存在"**，实际是编码。实测事实：

```
sys.stdout.encoding = gbk        sys.getfilesystemencoding = utf-8
print('中文')      → d6 d0 ce c4          （GBK 字节）
printf '中文'      → e4 b8 ad e6 96 87    （UTF-8 字节，bash 内建）
```

同一条输出里，shell 打出来的部分是 UTF-8、Python 打出来的是 GBK，读侧统一按 UTF-8 解码，
所以 Python 那部分变成 `��`。GBK 编不出的字符（如 `♥`）更糟，直接
`UnicodeEncodeError: 'gbk' codec can't encode character`，**整段输出连同后面的内容一起丢**。

`python -X utf8 -c "print('中文')"` 才会吐 UTF-8。所以按下面的规矩来：

| 场景 | 做法 |
|---|---|
| 探针/脚本的返回结果 | **写 UTF-8 文件再用 read 工具读**（`last_result.json`、`probe_out.json` 等），完全不过控制台 |
| 确实要打控制台 | 中文按 `backslashreplace` 转义成 `\uXXXX`（`frida/run.py` 已内置这一条） |
| 脚本里的中文常量 | 写进 `.py` 源码（源码默认 UTF-8），不要指望终端 |
| `adb` 侧的日志、`uiautomator dump` | 先 `pull` 成本地文件或重定向到文件，再解析，**不要 `cat` 到终端** |
| 想在终端直接看中文 | `export PYTHONIOENCODING=utf-8` 或每次 `python -X utf8`；控制台再 `chcp 65001` |

**这两件事经实测不是编码问题，不要误判**：

1. 命令行把中文传给 Python —— Windows 下 Python 用宽字符 API 取 argv，`python -c ... 中文`
   得到的是正确的 `\u4e2d\u6587`；中文经 `-a` 送进 Frida JS 也正确（`-a text=水月陵` 命中 14 条）。
2. 探针按文案命中 0 —— 先怀疑目标本身，别先怀疑编码。自检办法是拿一个**确定存在**的串
   （歌名、`HesitationSnow`）跑一遍，命中正常就说明参数链路没问题；
   命中 0 通常意味着那段文案根本不在 View 树里（服务端下发 / H5），
   参见 [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) 的「第三类载体：H5 侧栏」。

### git push 曾因 credential.helper 指向不存在的程序而静默挂住

症状和上面的构建一样：命令没有任何输出，也不返回，看起来像网络卡住。
实际原因是 `credential.helper=manager` 指向 Git Credential Manager，
而本机没装，git 调用它时报 `git: 'credential-manager' is not a git command`，
然后**停在等待输入用户名密码**。

修法：全局的 `credential.helper` 已经去掉，仓库内改为调用 gh 的凭据接口
（`gh` 本身是登录好的，见下表）。用一个包装脚本避开路径里的空格：

```bash
# /g/hook_test/_artifacts/gh-cred.sh
#!/bin/sh
exec "/c/Program Files/GitHub CLI/gh.exe" auth git-credential "$@"
```

```bash
git config --local credential.helper '!/g/hook_test/_artifacts/gh-cred.sh'
```

**遇到任何 git 命令长时间无输出，先加 `GIT_TERMINAL_PROMPT=0` 跑一次**，
它会立刻报错而不是干等。

## 动代码前必须知道的三件事

1. **hook 点是精确反射 + 资源 ID，不是模糊扫描。** 类名逐版本漂移，但漂移是逐条的。
   `HookManager` 逐条 `try/catch`，某条找不到只跳过它并记 `lost`，其余照常装。
   不要写成"版本号不认识就一条都不装"。
2. **UI 隐藏不等于功能可用。** 隐藏按钮或横幅时，必须确保原逻辑不 proceed
   （否则宿主仍会渲染），同时**不能**截断试听计时、改变播放状态或伪造会员返回。
3. **共享容器不要整体 `View.GONE`。** 搜索历史那次事故就是这么来的：`uo_` 是历史和
   快捷入口共用的容器，隐藏它等于删掉用户的历史。拦截要落在**专用**控件或专用回调上。

## 验证纪律

**没在真机上验证过的改动不进 `main`。**

最小验证回路：

1. `adb install -r` 装 Debug 包 → 冷启动 → `adb logcat -d -s KugouHook:V` 找
   `KugouHook start (pid=...)`，确认本次启动的 `install summary`。
2. 需要逐条命中证据时：`adb shell su -c 'touch /data/data/com.kugou.android/cache/kugouhook.audit'`
   再冷启动。**没有 `hook hit` 说明入口找错了；有 `hook hit` 但界面没变，说明 hook 点不对。**
   两种情况修法相反，不许靠猜。
3. 关掉模块作用域做对照（冷启动各一次），确认差异是模块造成的而不是缓存。
4. 具体观察写进 [docs/DEVICE-VERIFICATION.md](docs/DEVICE-VERIFICATION.md)，写"看到了什么"，
   不写"应该可以"。

日志位置：`adb shell su -c 'cat /data/data/com.kugou.android/cache/kugouhook.log'`

## 发布流程

| 场景 | 操作 | 结果 |
|---|---|---|
| 日常推送 | push `main` | 只构建 + R8 入口检查，产物在 Actions Artifacts，**不建 Release** |
| 发预发布 | Actions 手动触发 | 建 `v<versionName>` 预发布 |
| 发正式版 | 手动触发 + 勾 `stable` | 建正式版并标 latest |
| 同版本重建 | 手动触发 + 勾 `force` | 删旧 Release 重建；不勾则失败并提示升版本 |
| 上 LSPosed 模块列表 | `pwsh scripts/publish-lsposed.ps1` | 同步到镜像仓库，站点才会显示新版本 |

**版本号以 `module.prop` 为单一数据源**，`app/build.gradle.kts` 在配置期读取并注入 `BuildConfig` 与 `defaultConfig`（CI 也会校验 `build.gradle.kts` 未重新引入硬编码数字）：

- `app/src/main/resources/META-INF/xposed/module.prop` 的 `version` / `versionCode`（唯一需要修改的地方）

签名材料在 `%LOCALAPPDATA%\KugouHook\Signing\`（`release.jks` + DPAPI 保护的
`release-password.dpapi`），仓库 Actions secrets 已配置。**任何情况下不打印密钥、口令或 token。**

`applicationId`（`io.github.daititii.kugouhook`）是 Android 与 LSPosed 的模块身份，
改名等于换一个模块：用户必须先禁用旧包再启用新包。Kotlin 包名
`dev.kugou.kugouhook`、`java_init.list` 入口、R8 规则、作用域 `com.kugou.android` 与之无关，不要跟着改。

### LSPosed 模块仓库是另一个仓库

`modules.lsposed.org` **只读 `Xposed-Modules-Repo/io.github.daititii.kugouhook`**，不读本仓库。
上游发版和站点更新是两件独立的事，漏了后者不会报错，只是站点上永远停在旧版本
（v0.1.2 → v0.1.3 就是这样卡住的）。

发完上游 Release 后再跑一次：

```powershell
pwsh scripts/publish-lsposed.ps1 -DryRun   # 先看要发什么
pwsh scripts/publish-lsposed.ps1           # 实际同步
```

脚本从上游 Release 直接取 APK（不重复构建，保证两边字节一致），tag 按官方硬性格式
`versionCode-versionName`（`4-0.1.3`，**不是** `v0.1.3`）。格式写错不会报错，只是模块列表里
不显示更新。已存在同 tag 会先删再建（连 git tag 一起删）。

站点由爬虫定时抓取，同步后几分钟到几十分钟才显示，不用反复刷。

## 逆向工具：优先用 rust_ASC，不要用 JADX

宿主 APK：`G:\hook_test\kugou-20649-base.apk`（161 MB，29 个 dex，**233,727 个类**）。

**[rust_ASC](https://github.com/MG1937/rust_ASC) 是首选工具**，可执行文件在
`G:\hook_test\_ref\rust_ASC\rust_ASC.exe`。CLI 无状态、不建索引、不落盘缓存，直接 mmap APK
跨 dex 并行扫描，内存峰值几百 MB。已作为 MCP server 接入（工具前缀 `rust_ASC`）。

> **2026-12-15 已换新版**：二进制换成 PR #13 的 release 构建（`-V` 输出 `rust_ASC 0.1.0`，
> radguard `4e0c5ec`）；旧版备份为同目录 `rust_ASC.exe.bak-20261124`。新版带来：
> `getclass` 可批量（多个类名 / `--classes-file`，单进程并行）、各查询命令支持 `--json`、
> `findrefs string --max-match/--no-match`、`liststring -u`、`export --prefix/--classes-file`、
> 坏 APK 会 exit 1（不再空输出 exit 0）；反编译质量也随之提升（泛型、参数名恢复）。
> 注意：`--no-match` / `--max-match` 必须写在 `string` 子命令之后，写前面 clap 会报错且 stdout 为空；
> `--debug` 日志走 stderr；`getclass --json` 永远返回数组（含 `member_references` spans）；
> `listclass` 不带过滤会输出 11 MB+（27 万类），别直接喂给模型，带 `--prefix`。
> MCP 进程内加了 8 条 APK mmap 缓存（不落盘）；MCP server 已更新至新版 schema，其中 `listclass` / `listmethod` / `liststring` 传 `output` 时 stdout 为空，`getclass` / `getmanifest` / `findrefs` / `export` 传 `output` 时仍会同时返回内容。

本机实测（就是这个 APK）：

| 操作 | 耗时 |
|---|---|
| `listclass --prefix yk0` | 0.47 s |
| `getclass yk0.g` | 0.6 s |
| 全量 `export`（233,727 个类，715 MB） | **150 s** |

对照：同一份 APK 用 JADX 全量导出跑了 46 分钟，到 72%（43,873/60,686）就正常退出，
漏掉 10/20 个本模块实际用到的宿主类（`yk0.g`、`newtingtab.mc`、`version.upgrade.b` 全缺），
且 `resources/` 因命令带 `-r` 为空。**JADX 在本项目里已经没有使用价值。**

```powershell
$exe = 'G:\hook_test\_ref\rust_ASC\rust_ASC.exe'
$apk = 'G:\hook_test\kugou-20649-base.apk'

# 按界面文案直接找代码引用点——这是最常用的入口，比猜类名快一个数量级
& $exe findrefs $apk string "免费领会员"

# 按类型 / 方法 / 字段 / 继承关系查
& $exe findrefs $apk type com.kugou.version.upgrade.IVersionUpgrade
& $exe findrefs $apk impl com.kugou.version.upgrade.IVersionUpgrade
& $exe findrefs $apk method k --class com.kugou.version.upgrade.b

# 单类反编译 / 列类 / 列方法 / 列字符串池 / 解清单
& $exe getclass $apk yk0.g
& $exe getclass $apk yk0.g yk0.a                    # 批量，一个进程
& $exe getclass --classes-file classes.txt $apk   # 批量，从文件读类名
& $exe listclass --prefix com.kugou.android.app.newtingtab $apk
& $exe listmethod --class com.kugou.version.upgrade.b $apk
& $exe liststring -f 会员 $apk
& $exe getmanifest $apk

# 全量导出（需要全文 grep 时用，8 线程约 150 s）
& $exe export --thread 8 $apk G:\hook_test\kugou-20649-asc
& $exe export --prefix yk0 --thread 8 $apk G:\hook_test\kugou-20649-asc   # 只导一个包
```

全量导出在 `G:\hook_test\kugou-20649-asc`（233,727 个 `.java`），可以放心 grep。

**JADX 图形界面不再需要**。它自身可占到 4.8 GB（`-XX:MaxRAMPercentage=70.0`），
历史上多次把整机拖到卡死——那个时代结束了。下面几条留作记录，说明为什么放弃它：

1. 整包 `aapt2 dump resources`、`search_in=code` 全量搜索、无分页拉 Manifest 都会打满索引线程
2. `-Xmx4g` 在 `load()` 阶段 OOM；`-Xmx9g` 能跑但容易和图形界面抢内存
3. 按 dex 拆分导出会产出跨 dex 引用断裂的废码（实测 2,795 个文件全是空壳）

## 已确认的逆向事实

- `com.kugou.android.app.splash.SplashActivity` 在清单里存在，但**代码里不存在**同名类，
  启动页是动态代理的壳。查启动期逻辑不要从这个类名入手。
- **开屏广告有两条独立链路**，不要以为拦了一条就干净了：
  1. TME 运营开屏：`UniParallelFetcher` 存在时走 `ce.f` 分发，拦 `onADFetch` 有效。
  2. 全屏「运营推广」卡片：`BaseSplashUnitAgent#e0` 的 `z16` 分支，由 `SplashV4` 直接
     驱动 `SplashCard` 绘制（`SplashDrawer` 是 SurfaceView 自绘）。**这条没有任何
     "下载→回调→展示"环节**，所有回调层的 hook 都碰不到它。有效拦点是
     `yk0.g#e(SplashV4)` 返回 false。
- 宿主带 `libFireEye-rqd.so` 等反调试库；Frida 时代实测 hook `Activity.onCreate` 会
  `raise(SIGSEGV)`。`Java.enumerateLoadedClassesSync()` 在 23 万类上要 13 秒。
- `com.kugou.snow.LooperThreadThief.snowLoop` 会抢主 Looper，任何依赖主线程时序的设计都不稳。
- 不要往子进程（`:support`、`:message`）注 hook，没有收益只有风险。
- **没有统一的广告拦截点。** `q8.d` 的构造函数登记了 19 个广告位名，是目前最可靠的
  "还有哪些位置"参照；19 个位的数据结构、绑定时机各不相同，只能逐条处理。
  三条看起来"一处拦全部"的路都验证过不可行（请求层 `h8.a`、统计字段 `q8.d.i`、
  广告 SDK 初始化层），原因见 [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)
  的「广告位总表」与「为什么不能拦广告 SDK 初始化」两节。
  **别再去试初始化层**：GDT 侧拦了会抛未捕获异常、开屏静默卡到超时，还会堵死
  `GdtPreloadAdManager` 的免费听领时长；且 `AbstractAD$1` 会在每个广告对象构造时自愈重 init。
- **SDK 请求层可行但没做，作为备选留档。** `TMENativeAD#loadAd(int, LoadAdParams)` 是
  20.6.4 上 TME 原生广告的唯一发请求方法（13 个宿主类都走它），拦它能一次性覆盖所有
  TME 原生位；GDT 对应的 `NativeUnifiedAD#loadData` 因回调是构造时传入的私有字段，
  要反射取，稳定性差。**没做的原因**：产品维度（19 个位）和技术维度（SDK 层）不能互相
  替代；且会误伤 `g7.b$a` / `FXCommonFreeModeDialog` 的免费听领时长功能。
  细节和"以后怎么做"的形态见 [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)
  的「备选：SDK 请求层兜底」一节。
- **付费推广层是 SSR H5，不是原生页面。** 点击 VIP 歌曲弹出的「会员专属歌曲，付费享
  上亿曲库」底部弹层，地址写死在 `FeeFrontInterceptDialogUtils` 里
  （`https://gateway.kugou.com/ssr_vippopup/intercept`），所以整包搜不到那句文案——
  文案由服务端下发。拦的是 `FeeFrontInterceptDialogUtils$a#run()` 直接返回。
- **`%1$s` 这类带占位符的文案是资源，不是代码常量。** `findrefs string` 找不到时，
  按 `aapt2 dump strings` → `aapt2 dump resources` 的顺序反查资源名，再用
  `layout/xxx` 反查布局。资源 ID 在 axml 里是小端 uint32，直接按字节搜比调 aapt2 快得多。

## 定位方法：Frida 现场定位 → rust_ASC 提炼锚点 → LSPosed 验收

找新版本或新广告/弹窗入口时，**不要靠改 Kotlin 重编译猜目标，也不要硬等动效卡死的 `uiautomator dump`**。按三段推进：

1. **阶段 1：Frida `attach` 现场抓入口与副作用（0.2 秒/次，`G:\hook_test\frida`）**
   - 起常驻守护 `python -u frida_daemon.py`，再用 `run.py -a key=value` 现场查活进程（只 `attach` 避免 `spawn` 延迟和开屏漏抓）：
     - `js\dump_views.js`：扫 `WindowManagerGlobal.mViews` 按 `text`/`id`/`res`/`cls` 输出完整祖先链与 `resName`；
     - `js\trace_ui.js`：现场挂/卸 `setText`/`setVisibility`/`inflate`/`dialog` 调用栈探针（`mode=text|vis|inflate|dialog`，`dump=1` 取结果，`clear=1` 卸载）；
     - `js\try_hide.js`：现场试验藏自身或 `depth=N` 父节点是否会把封面等正常控件一起藏掉（`action=restore` 一键恢复）。
   - **红线同旧**：不 hook `Activity.onCreate`（`libFireEye-rqd.so` 会 `SIGSEGV`），不调 `Java.enumerateLoadedClassesSync()`；
     Android 16 + LSPosed 下 `frida_daemon.py` 已内置 JVMTI 内存屏蔽并统一走 `Java.performNow`（避免 `EnsurePluginLoaded("libopenjdkjvmti.so")` 触发 `access violation`），脚本侧切主线程用纯 Java `Handler(Looper.getMainLooper()).post` 而不用会插 `epoll_wait` 钩子的 `Java.scheduleOnMainThread`。
2. **阶段 2：`rust_ASC` 升格为跨版本锚点**
   - 拿到宿主类名/方法名后，用 `rust_ASC getclass` 读源码，再在多个宿主 APK 上用 `findrefs string / impl / method` 找 Tier 2 唯一签名或 Tier 3 全 DEX 唯一字符串锚点。
   - **如果已经知道界面上的文案，也可以直接先跑 `findrefs string "<文案>"`**（例如「免费领会员」直接拿到埋点或业务类，几秒排除伪线索）。
3. **阶段 3：落进 Kotlin + LSPosed 冷启动/无 Frida 兜底**
   - 开屏与冷启动早期 1~2 秒链路，以及设备未跑 `frida-server` 时，用 `cache/kugouhook.flags` 运行期开关触发内置探针（无需重编 APK）：
     - `ui.probe=1`：通用弹窗、`PopupWindow`、`WindowManager.addView`、`SurfaceView` 探针；
     - `ui.probe.text=关键词1,关键词2` / `ui.probe.id=0x7f0a...,0x7f0a...`：动态过滤 `TextView#setText`、`LayoutInflater#inflate` 与 `View#setVisibility` 并打去系统帧后的调用栈。
   - 拦完后用 `kugouhook.audit` + 界面肉眼确认，**不要用"日志有 hit"当作成功**。
   - `ad.probe.slots=1`：广告位**实际出没**统计。登记表只说明代码里声明过哪些位，
     空填充时宿主连控件都不插，所以"表里有、界面上永远没有"是常态；
     这个探针挂登记表的 `#n(slot, id, entity)`（所有位曝光/点击的唯一上报口，
     `mobile_bottom_tab` 除外），按 slot 名计数打进日志。
     **判断"某个位值不值得做"要先看这个，不要只看静态清单。**

Frida 脚本已移出本仓库，存在 `G:\hook_test\frida`，不进 git，仅供本地逆向调试使用。

## 不许做的事

- 不提交任何宿主 APK、反编译产物、日志文件到仓库。
- 不发布"编译通过但没上机验证"的版本。
- 不在 README 里写内部规则数量、类名清单这类只对开发者有意义的细节。
- 不为了"让功能看起来更多"去 hook 与广告无关的路径。
- **不往代码里加宿主版本号表、版本枚举或"这个功能是新版才有"的版本分支。** 目标符号一律
  运行期解析；某个 hook 点是不是这个版本才有，交给 `cache/kugouhook.host-baseline.json`
  自学习（见 [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) 的「宿主基线」）。
  加一行版本表不改变任何行为，却让每次宿主升级都得回来改一次——这正是已经删掉的东西。
