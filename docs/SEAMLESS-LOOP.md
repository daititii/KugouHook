# 曲中无缝循环（Seamless Loop）

> 独立子系统文档。说明酷狗音乐 `:support` 进程内曲中任意 A→B 智能无缝循环的**产品逻辑、双进程架构、Native Hook 原理、踩坑记录与排查方式**。
> 本功能仅在 `arm64-v8a` 宿主进程启用，32 位进程自动降级跳过，不影响模块其余广告/促销屏蔽功能。

---

## 1. 功能行为与交互逻辑

### 入口与状态提示
- **入口**：播放页左下角「播放模式（循环）」按钮**长按**，弹出深色圆角卡片控制面板（纯代码绘制，无资源冲突，打开时实时响应 `:support` 状态刷新）。
- **按钮角标**（`ViewOverlay` 独立圆点，不被宿主皮肤引擎覆盖）：
  - **绿色**：已进入循环段 `A` 开始蓄水（`CAPTURING`）或正在环形循环播放（`LOOPING`）；
  - **橙色**：采样中（`RECORDING`）、分析中（`ANALYZING`）或等待到达 `A` 点（`ARMED`）；
  - **灰色**：全局已开启，但当前歌曲单曲设为跳过（`SKIPPED`）；
  - **无圆点**：全局关闭（`OFF`）或有限次数循环完毕正在播尾奏（`OUTRO`）。

### 播放策略（持久化于 SQLite，切歌与重启均保留）
1. **全局无缝循环开关**（默认关闭）：
   - 关闭时所有歌曲完全走酷狗原生逻辑；
   - 开启后切歌不关闭，每次切歌自动查库决定行为：
     - **已探测且未禁用**：自动加载首选 `[A, B]` 循环点，到达 `A` 点开始蓄水并亮绿点，到达 `B` 点折返无缝循环；
     - **已探测但单曲设为跳过**：按原曲正常播完，不拦截切歌；
     - **未探测新歌（无感养库）**：从头自然播放时自动后台静默采样（不强制跳回 `00:00`、不拦 `onCompletion` 队列推进）；若完整播完（起点 ≤ 5s 且覆盖率 ≥ 80%），后台线程约 1 秒内算出 Top 5 候选点写入数据库，下次播到该曲自动生效。
2. **全局无缝次数**（`0` = 无限 `∞`，`N >= 1` = 有限次）：
   - 正常播放 `00:00 → A → B` 后，每次从 `B` 折返到 `A` 记为 1 次无缝循环；
   - 设为 `N` 次时，折返满 `N` 次回到 `B` 点后**不再折返**，而是直接交还给停留在 `B` 点的原解码器**无缝续播原曲尾奏 `B → 曲尾`**，播完自然放行 `onCompletion` 切下一首；
   - 设为 `无限 ∞` 时持续循环，直至手动切歌、关闭全局开关或对本曲关闭无缝。
3. **单曲控制**：
   - 已探测歌曲支持在面板内开关「本曲启用无缝循环」（仅影响当前歌曲，保留已分析候选点）、切换 Top 5 候选循环段、或「从头重新采样分析」；
   - 未探测歌曲可点击「立即从头采样并循环」（主动采样：跳回 `00:00`、播完吞掉 `onCompletion` 立即分析并预装入环）。

---

## 2. 双进程架构与文件清单

酷狗的播放引擎完全运行在独立进程 `:support`（`com.kugou.android.support`），主进程仅负责界面渲染。两者同属 `com.kugou.android` UID，共享数据目录与 WAL 模式 SQLite，通过定向 Broadcast（`RECEIVER_NOT_EXPORTED` + `setPackage`）通信。

```
app/src/main/
├── cpp/
│   ├── CMakeLists.txt           NDK 28 / CMake 3.22 构建配置（arm64 完整引擎 + armv7 占位桩）
│   ├── arm64_hook.h/.cpp        自包含 ARM64 16 字节 inline hook（LDR X16 #8; BR X16 + PC 相对指令安全校验）
│   ├── seamless_engine.cpp      qss 音频流状态机、ELF 跨命名空间解析、int16/float32 自适配、loopfinder 桥接
│   └── seamless_stub.cpp        armeabi-v7a JNI 空桩
├── jniLibs/arm64-v8a/
│   └── libloopfinder.so         无 libomp 依赖的循环点 DSP 分析库（C ABI: lf_analyze_pcm）
└── java/dev/kugou/kugouhook/
    ├── KugouModule.kt           进程分流：主进程走广告/UI 装配，:support 进程仅装配 SeamlessSupportController
    ├── features/
    │   └── SeamlessLoopUiFeature.kt      主进程 UI 入口、ViewOverlay 角标、深色圆角卡片控制面板
    └── seamless/
        ├── SeamlessIpc.kt                跨进程 Broadcast 协议常量与 LoopCandidate / LoopTrackRecord 模型
        ├── SeamlessNativeBridge.kt       四级 .so 加载回退链（复用 DexKitLoader 策略）与 JNI 声明
        ├── SeamlessLoopDb.kt             WAL 模式 SQLite 仓库（loop_tracks + seamless_settings）
        └── SeamlessSupportController.kt  :support 播放状态机、Java 锚点挂钩、后台分析调度与守望线程
```

---

## 3. 核心原理与锚点

### 3.1 Java 侧零混淆名锚点
- **主进程 UI**：`com.kugou.android.app.player.domain.func.view.CtrlFuncView` 上按唯一方法签名 `(boolean, <Enum>) -> void` 挂钩播放模式刷新方法（20.6.4 为 `s3`、20.9.4 为 `g4`），遍历子视图按 `contentDescription`（`"单曲循环"` / `"顺序播放"` / `"随机播放"` 等）定位按钮，零硬编码资源 ID 与混淆名。
- **`:support` 进程**：
  - `com.kugou.framework.service.KGPlayerManager`：按唯一静态字段类型定位单例（`Y3`），沿父类 `QueuePlayerManager` 按唯一 `IMedia` 字段类型取当前 `KGMusicWrapper`，调用未混淆的 `getHashValue()` / `getDisplayName()`；挂钩未混淆的 `onCompletion()`；
  - `com.kugou.common.player.kugouplayer.PlayController`：挂钩所有 `setDataSource` 重载与 `start()` 捕获活实例并感知切歌；挂钩 `getCurrentPosition()` 将循环中扬声器进度取模映射回 `[A, B]`；挂钩 `seekTo(long)` 保留已蓄满的 `ringBuf`；通过反射调用 `setLoop(int)`、`getDuration()`、`seekTo(long)`。

### 3.2 Native 音频流状态机（`libkugouplayer.so`）
- **目标符号**：
  - `_ZN11KugouPlayer16CacheAudioOutput33readBufferWithQualitySeamlessPlayEPiPlS2_`（主音频包出口，返回堆分配 PCM 缓冲，调用方 `readBufferWithPts` 负责 `_ZdlPv` 释放）；
  - `_ZNK11KugouPlayer16CacheAudioOutput17effectSampleRate_Ev`（动态查询当前流采样率）。
- **跨 Linker Namespace 解析**：LSPosed 模块 `.so` 与宿主 `libkugouplayer.so` 不在同一个 Android linker namespace，`dlopen(..., RTLD_NOLOAD)` 会返回 `NULL`。改用 `dl_iterate_phdr` 遍历进程全部已加载 ELF，直接解析内存 `PT_DYNAMIC`（同时兼容 `DT_HASH` 与 `DT_GNU_HASH`）拿到符号虚拟地址。
- **四态状态机**：
  1. `MODE_PASSTHROUGH`：无锁原子快路径，零开销透传；
  2. `MODE_RECORDING`：流式写原始 PCM 至 `<cache>/seamless/rec_live.pcm`（防大内存 OOM，10 分钟上限）；自动识别 `int16`/`float32`；检测 >250ms PTS 跳变重置缓冲，并在曲尾回绕至 `pts < 2s` 时立即封存文件；
  3. `MODE_ARMED_CAPTURE`：等待 `pts` 跨越 `A` 点时按**精确采样帧偏移拆包**（前段维护 15ms `preRoll` 滚窗，后段作为 `ringBuf` 起点），锁定当前 `CacheAudioOutput*` 实例并按 `loopfinder` 给出的精确 `endFrame - startFrame` 字节数蓄水（上限 600 秒，免疫解码器包 PTS 抖动）；抵达精确 `B` 点拆包时，将 15ms `preRoll` 按 Hann 余弦权重烘焙至 `ringBuf` 尾部，并按跨越包切点位置对首次 B→A 跳变做前向或后向余弦淡化，同时从 `ringBuf[0..]` 零溢出接续当前包剩余字节切入 `MODE_LOOPING`；
  4. `MODE_LOOPING`：**直接绕过 `orig()`**，从 `ringBuf` 现分配 `8192` 字节包返回并写单调递增虚拟 PTS。原文件解码器冻结在 `B` 点不推进，既彻底消除原曲 EOF 重填导致的播放中间卡顿，又使得有限次数循环结束切回 `PASSTHROUGH` 时能无缝续播 `B → 尾奏`。

### 3.3 SQLite 元数据表（`<hostDataDir>/databases/kugouhook_seamless.db`）
- `loop_tracks`：`song_hash (PK)`, `song_name`, `duration_ms`, `sample_rate`, `rec_start_pts_us`, `candidates_json`, `selected_idx`, `updated_at`, `skip_seamless`（每首歌仅数百字节，不存 PCM）。
- `seamless_settings`：`k (PK)`, `v`（保存 `global_enabled`、`global_loop_count`）。

---

## 4. 关键踩坑记录

| 问题现象 | 根因 | 解决方案 |
|---|---|---|
| `dlopen("libkugouplayer.so", RTLD_NOLOAD)` 失败（`-10`） | 模块 `.so` 与宿主库分属不同 Android linker namespace | 改用 `dl_iterate_phdr` + `PT_DYNAMIC` 内存符号解析 |
| 部分歌曲整首播完仍报「样本不完整」（时长恰好差 2 倍） | 酷狗不同音源/音效下 `qss` 会分别吐出 `int16`（176.4 KB/s）与 `float32`（352.8 KB/s） | 首包字节特征启发 + 累计 ≥0.5s 窗口 `bytes / (dt * sr * 2)` 锁定 `bytesPerSample`（避免 8192/4608 交替包单包抖动），送入 `lf_analyze_pcm` 前自动将 `int16` 转为 `float32` |
| 主动采样播完瞬间 `recDurMs=13ms` | `setLoop(-1)` 下原生解码器比 Java `onCompletion` 早 ~9ms 绕回 `pts=0`，被 seek 检测误清文件 | 已录 ≥10s 且 `pts` 绕回 `<2s` 时判定为曲尾回绕，立即冻结封存录音文件 |
| 蓄水漏截前几秒 / 进度条提前跳回 A | `CacheAudioOutput` 超前扬声器解码 5~10 秒 | 开启蓄水同时对比 `max(posMs, decodePtsMs)`，接近/越过 A 即回跳 `A-2s`；进度条基于宿主 `rawPosMs` 取模 `A + (rawPosMs - A) % (B - A)` 与听感毫秒对齐 |
| 长时间循环中每隔原曲总长出现偶发卡顿 | `MODE_LOOPING` 仍调 `orig()`，底层解码器每到原曲 EOF 触发 seek/flush/重填 | `MODE_LOOPING` 完全绕过 `orig()`，自行 `::operator new(8192)` 供包；关闭循环时再按显示进度 `seekTo` 续播 |
| 循环按钮着色被宿主皮肤刷掉 / 入环不变绿 | 宿主频繁刷新图标 drawable，且后台 `onCompletion` 静默改态未广播 | 改用 `ViewOverlay` 独立圆点 + `invalidate()`；`:support` 守望线程（400ms）实时推送 `ARMED→CAPTURING→LOOPING→OUTRO` 状态，UI 每次 attach/刷新节流回查 |
| 长 OST 循环段（如 132.6s、373.4s）被截断导致进度条错位 | `kMaxRingSeconds` 原上限偏小（120s/300s），Native 截断后 Java 仍按原 `B - A` 取模 | 放宽至 600s（10 分钟，与 `kMaxRecordSeconds` 对齐），且 Java 进度映射同步按 `MAX_RING_MS` 兜底对齐 |
| B→A 折返时稳定复现爆音（click/pop） | 旧蓄水按整包（23~46ms）截断破坏 `loopfinder` 采样级相位对齐，且首尾硬切无波形过渡 | A/B 跨越包按采样帧精确切分并按 `endFrame - startFrame` 严格定长；将 A 前 15ms `preRoll` 按 Hann 余弦淡化烘焙进 `ringBuf` 尾部（实时蓄水与文件预加载均覆盖），首跳跨越包按 `take` 与 `rem` 较长侧自动选前向/后向余弦淡化，彻底消除首跳与后续所有折返爆音 |

---

## 5. 实机验证与排查

- **验证环境**：小米 `23117RK66C` / Android 16 / `arm64-v8a` / 酷狗 `20.9.4 (20949)` / LSPosed API 102。
- **已验证链路**：
  - `float32` 音源（`安瀬聖 - 刻む時はおだやかで`、`戸越まごめ - 星の世界`、`折戸伸治 - 虹の蝶`、`アンスリウム` 连续循环超 1 小时）与 `int16` 音源（`ICE-Everyday`、`萃夢想`）均能自动识别格式，0.6~1.2s 内完成分析入库（Top 1 评分 0.78~1.00）；
  - 深色圆角卡片控制面板、全局开关、有限次数、单曲跳过、前后台切换与 R8 Release 构建均已实机通过。
- **常用排查命令**：

```bash
# 查看 :support 进程装载、采样分析与状态切换日志
adb shell su -c 'cat /data/data/com.kugou.android/cache/kugouhook-support.log'

# 查看 C++ 原生钩子与环形缓冲日志
adb logcat -d -s KugouSeamless:V

# 查看主进程 UI 入口日志
adb shell su -c 'grep seamless /data/data/com.kugou.android/cache/kugouhook.log'

# 查看已入库歌曲与全局配置
adb shell su -c 'sqlite3 /data/data/com.kugou.android/databases/kugouhook_seamless.db "SELECT song_name, sample_rate, selected_idx, skip_seamless FROM loop_tracks;"'
```
