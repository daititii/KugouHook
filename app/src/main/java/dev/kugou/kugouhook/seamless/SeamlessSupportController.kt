package dev.kugou.kugouhook.seamless

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import dev.kugou.kugouhook.runtime.ClassResolver
import dev.kugou.kugouhook.runtime.HookManager
import dev.kugou.kugouhook.runtime.ModuleLog
import dev.kugou.kugouhook.targets.KugouTargets
import io.github.libxposed.api.XposedModule
import org.json.JSONObject
import java.io.File
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicLong

/**
 * `:support` 进程无缝循环核心控制器。
 *
 * 核心行为：
 * - **全局开关**（持久化在 SQLite）：切歌/重启均保持；
 * - **全局次数**（0=无限，N>=1=折返 N 次后无缝续播 `B→尾奏` 并放行 `onCompletion` 切下一首）；
 * - **单曲跳过**（已探测歌曲可单独禁用无缝循环）；
 * - **无感养库**：全局开启且切到未探测新歌时，从头自动静默采样，播完不打断队列直接后台分析入库。
 */
internal class SeamlessSupportController(
    private val module: XposedModule,
    private val hostDataDir: String,
    private val resolver: ClassResolver,
    private val hooks: HookManager,
    private val log: ModuleLog
) {
    private val db = SeamlessLoopDb(hostDataDir, log)
    private val cacheDir = File(hostDataDir, "cache/seamless").apply { mkdirs() }
    private val recFile = File(cacheDir, "rec_live.pcm")
    private val analyzeSeq = AtomicLong(0L)

    private val stateLock = Any()

    @Volatile
    private var nativeReady = false

    @Volatile
    private var qssHooked = false

    @Volatile
    private var globalEnabled = false

    @Volatile
    private var globalLoopCount = 0 // 0 = 无限, N >= 1 = 有限次

    @Volatile
    private var state: String = SeamlessIpc.STATE_OFF

    /** true=切新歌时自动静默采样（播完不拦截切歌）；false=用户手动主动采样（播完立即入环） */
    @Volatile
    private var passiveRecording = false

    @Volatile
    private var currentSongHash: String = ""

    @Volatile
    private var currentSongName: String = ""

    @Volatile
    private var lastMessage: String = ""

    @Volatile
    private var activePcRef: WeakReference<Any>? = null

    @Volatile
    private var receiverRegistered = false

    @Volatile
    private var receiverApp: Application? = null

    private val internalSeekDepth = ThreadLocal.withInitial { 0 }

    @Volatile
    private var lastLoopRawPosMs = -1L

    @Volatile
    private var outroDrainHighWaterMs = 0L

    @Volatile
    private var outroOffsetMs = 0L

    @Volatile
    private var activePtsAMs = 0L

    @Volatile
    private var activePtsBMs = 0L

    @Volatile
    private var watcherGeneration = 0L

    // 反射缓存（全部基于稳定类名与唯一字段类型，无混淆名硬编码）
    private var kgPlayerMgrClass: Class<*>? = null
    private var kgPlayerMgrSingletonField: Field? = null
    private var queueMediaField: Field? = null
    private var mediaGetHashMethod: Method? = null
    private var mediaGetDisplayNameMethod: Method? = null

    private var pcSetLoopMethod: Method? = null
    private var pcGetPosMethod: Method? = null
    private var pcGetDurMethod: Method? = null
    private var pcSeekToMethod: Method? = null
    private var pcGetStatusMethod: Method? = null

    private val cmdReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent == null || intent.action != SeamlessIpc.ACTION_CMD) return
            val cmd = intent.getStringExtra(SeamlessIpc.EXTRA_CMD) ?: return
            val index = intent.getIntExtra(SeamlessIpc.EXTRA_INDEX, 0)
            val flag = intent.getBooleanExtra(SeamlessIpc.EXTRA_BOOL, false)
            val count = intent.getIntExtra(SeamlessIpc.EXTRA_COUNT, 0)
            runCatching { handleCommand(cmd, index, flag, count) }
                .onFailure { log.error("seamless: handleCommand($cmd) failed", it) }
        }
    }

    fun install() {
        val loadErr = SeamlessNativeBridge.ensureLoaded(module, hostDataDir, log)
        if (loadErr != null) {
            log.warn("seamless: native unavailable: $loadErr")
            return
        }
        nativeReady = true

        cleanupStaleAnalyzeFiles()

        // 恢复持久化的全局配置
        globalEnabled = db.getGlobalEnabled()
        globalLoopCount = db.getGlobalLoopCount()
        SeamlessNativeBridge.nativeSetMaxLoopWraps(globalLoopCount)
        log.info("seamless: loaded settings globalEnabled=$globalEnabled loopCount=$globalLoopCount")

        resolveJavaReflection()
        installJavaHooks()
        tryInstallNativeQssHook()
        ensureReceiverRegisteredAsync()

        hooks.onTeardown("seamless-support") {
            teardown()
        }
        log.info("seamless: support controller installed (qssHooked=$qssHooked)")
    }

    private fun resolveJavaReflection() {
        val mgrCls = resolver.findClass("com.kugou.framework.service.KGPlayerManager")
        kgPlayerMgrClass = mgrCls
        if (mgrCls != null) {
            kgPlayerMgrSingletonField = mgrCls.declaredFields.firstOrNull { f ->
                Modifier.isStatic(f.modifiers) && f.type == mgrCls
            }?.apply { isAccessible = true }
            log.info("seamless: KGPlayerManager singleton field=${kgPlayerMgrSingletonField?.name}")
        }

        val iMediaCls = resolver.findClass("com.kugou.common.player.manager.IMedia")
        val queueMgrCls = resolver.findClass("com.kugou.common.player.manager.QueuePlayerManager")
        if (iMediaCls != null && queueMgrCls != null) {
            queueMediaField = queueMgrCls.declaredFields.firstOrNull { f ->
                !Modifier.isStatic(f.modifiers) && f.type == iMediaCls
            }?.apply { isAccessible = true }
            log.info("seamless: QueuePlayerManager IMedia field=${queueMediaField?.name}")
        }

        val wrapperCls = resolver.findClass("com.kugou.framework.service.entity.KGMusicWrapper")
        if (wrapperCls != null) {
            mediaGetHashMethod = runCatching { wrapperCls.getMethod("getHashValue") }.getOrNull()
            mediaGetDisplayNameMethod = runCatching { wrapperCls.getMethod("getDisplayName") }.getOrNull()
        }

        val pcCls = resolver.findClass("com.kugou.common.player.kugouplayer.PlayController")
        if (pcCls != null) {
            pcSetLoopMethod = runCatching { pcCls.getDeclaredMethod("setLoop", Int::class.javaPrimitiveType) }
                .getOrNull()?.apply { isAccessible = true }
            pcGetPosMethod = runCatching { pcCls.getMethod("getCurrentPosition") }.getOrNull()
            pcGetDurMethod = runCatching { pcCls.getMethod("getDuration") }.getOrNull()
            pcSeekToMethod = runCatching { pcCls.getMethod("seekTo", Long::class.javaPrimitiveType) }.getOrNull()
            pcGetStatusMethod = runCatching { pcCls.getMethod("getStatus") }.getOrNull()
        }
    }

    private fun installJavaHooks() {
        val pcCls = resolver.findClass("com.kugou.common.player.kugouplayer.PlayController")
        if (pcCls != null) {
            val dsMethods = pcCls.declaredMethods.filter { it.name == "setDataSource" }
            dsMethods.forEachIndexed { idx, method ->
                hooks.install("seamless.pc.setDataSource.$idx", method) { chain ->
                    val res = chain.proceed()
                    onPlayControllerActive(chain.thisObject, trackResetHint = true)
                    res
                }
            }
            val startMethod = runCatching { pcCls.getMethod("start") }.getOrNull()
            hooks.install("seamless.pc.start", startMethod) { chain ->
                val res = chain.proceed()
                onPlayControllerActive(chain.thisObject, trackResetHint = false)
                res
            }
            // 循环中把进度条/时间/歌词映射回 [A, B] 区间（基于宿主真实扬声器进度取模）
            hooks.install("seamless.pc.getCurrentPosition", pcGetPosMethod) { chain ->
                val rawObj = chain.proceed()
                if (globalEnabled && nativeReady) {
                    val loopPosMs = SeamlessNativeBridge.nativeGetLoopDisplayPosMs()
                    if (loopPosMs >= 0L) {
                        var transitioned = false
                        synchronized(stateLock) {
                            if (state == SeamlessIpc.STATE_ARMED || state == SeamlessIpc.STATE_CAPTURING) {
                                state = SeamlessIpc.STATE_LOOPING
                                lastMessage = "无缝循环中"
                                transitioned = true
                            }
                        }
                        if (transitioned) broadcastState()
                        val rawPosMs = (rawObj as? Number)?.toLong() ?: loopPosMs
                        lastLoopRawPosMs = rawPosMs
                        outroDrainHighWaterMs = 0L
                        outroOffsetMs = 0L
                        val aMs = activePtsAMs
                        val bMs = activePtsBMs
                        val loopLenMs = minOf(bMs - aMs, MAX_RING_MS)
                        if (loopLenMs > 0L && rawPosMs >= aMs) {
                            return@install aMs + ((rawPosMs - aMs) % loopLenMs)
                        }
                        return@install rawPosMs
                    } else if (state == SeamlessIpc.STATE_LOOPING || state == SeamlessIpc.STATE_OUTRO) {
                        val rawPosMs = (rawObj as? Number)?.toLong() ?: -1L
                        val aMs = activePtsAMs
                        val bMs = activePtsBMs
                        val loopLenMs = minOf(bMs - aMs, MAX_RING_MS)
                        val effectiveBMs = aMs + loopLenMs
                        val dropThresholdMs = minOf(1500L, (loopLenMs / 2L).coerceAtLeast(200L))
                        if (outroDrainHighWaterMs == 0L &&
                            loopLenMs > 0L &&
                            lastLoopRawPosMs > effectiveBMs + dropThresholdMs
                        ) {
                            val extraLoops = (lastLoopRawPosMs - aMs) / loopLenMs
                            if (extraLoops >= 1L) {
                                outroDrainHighWaterMs = lastLoopRawPosMs
                                outroOffsetMs = extraLoops * loopLenMs
                            }
                        }
                        if (outroDrainHighWaterMs > 0L && outroOffsetMs > 0L) {
                            if (rawPosMs < outroDrainHighWaterMs - dropThresholdMs) {
                                outroDrainHighWaterMs = 0L
                                outroOffsetMs = 0L
                                lastLoopRawPosMs = -1L
                            } else {
                                outroDrainHighWaterMs = maxOf(outroDrainHighWaterMs, rawPosMs)
                                // 用固定偏移减去已完成循环总时长（而非继续取模）：
                                // 排水期平滑走到 B，进入尾奏后沿 B -> 曲尾自然推进，不再跳回 A
                                return@install (rawPosMs - outroOffsetMs).coerceAtLeast(aMs)
                            }
                        }
                    }
                }
                rawObj
            }
            // 循环中发生外部 seekTo 时，保留已蓄满的 ringBuf 切回预装 ARMED
            hooks.install("seamless.pc.seekTo", pcSeekToMethod) { chain ->
                if ((internalSeekDepth.get() ?: 0) == 0 && globalEnabled) {
                    if (state == SeamlessIpc.STATE_LOOPING) {
                        val targetMs = (chain.args.firstOrNull() as? Number)?.toLong() ?: -1L
                        log.info("seamless: external seekTo(${targetMs}ms) during LOOPING -> rearming keeping ring")
                        synchronized(stateLock) {
                            SeamlessNativeBridge.nativeRearmKeepingRing()
                            lastLoopRawPosMs = -1L
                            outroDrainHighWaterMs = 0L
                            outroOffsetMs = 0L
                            state = SeamlessIpc.STATE_ARMED
                            lastMessage = "已跳转，保留循环缓冲等待入环"
                        }
                        startStateWatcher()
                        broadcastState()
                    } else if (state == SeamlessIpc.STATE_OUTRO) {
                        lastLoopRawPosMs = -1L
                        outroDrainHighWaterMs = 0L
                        outroOffsetMs = 0L
                    }
                }
                chain.proceed()
            }
        } else {
            hooks.reportLoss("seamless.pc", "PlayController not found")
        }

        val mgrCls = kgPlayerMgrClass
        val onCompletion = mgrCls?.let { runCatching { it.getDeclaredMethod("onCompletion") }.getOrNull() }
        hooks.install("seamless.mgr.onCompletion", onCompletion, requireVoid = true) { chain ->
            if (handleOnCompletion()) {
                log.info("seamless: swallowed onCompletion (state=$state, song=$currentSongHash)")
                null
            } else {
                chain.proceed()
            }
        }
    }

    private fun onPlayControllerActive(pc: Any?, trackResetHint: Boolean) {
        if (pc != null) {
            activePcRef = WeakReference(pc)
        }
        ensureReceiverRegistered()
        if (!qssHooked) {
            tryInstallNativeQssHook()
        }
        val (hash, name) = readCurrentTrackInfo()
        if (hash.isNotBlank() && hash != currentSongHash) {
            onSongChanged(hash, name)
        } else if (hash.isNotBlank() && globalEnabled && state == SeamlessIpc.STATE_OFF) {
            // 冷启后首次进入播放，自动应用全局无缝策略
            applyPolicyForTrack(hash, name, isManualTrigger = false)
        } else if (trackResetHint && hash.isBlank() && state != SeamlessIpc.STATE_OFF) {
            // 新歌 setDataSource 尚未刷新 hash，先安全暂停原生改写
            synchronized(stateLock) {
                SeamlessNativeBridge.nativeSetPassthrough()
                setPlayerLoop(0)
                state = SeamlessIpc.STATE_OFF
                passiveRecording = false
            }
        }
    }

    private fun onSongChanged(newHash: String, newName: String) {
        val prev: String
        synchronized(stateLock) {
            prev = currentSongHash
            currentSongHash = newHash
            currentSongName = newName
            watcherGeneration++
            SeamlessNativeBridge.nativeSetPassthrough()
            setPlayerLoop(0)
            lastLoopRawPosMs = -1L
            outroDrainHighWaterMs = 0L
            outroOffsetMs = 0L
            state = SeamlessIpc.STATE_OFF
            passiveRecording = false
            lastMessage = ""
        }
        if (prev.isNotEmpty() && prev != newHash) {
            log.info("seamless: song changed $prev -> $newHash ($newName), globalEnabled=$globalEnabled")
        }
        if (globalEnabled) {
            applyPolicyForTrack(newHash, newName, isManualTrigger = false)
        } else {
            broadcastState()
        }
    }

    /**
     * 按当前全局开关与单曲数据库状态决定本曲行为：
     * - 已探测 & 单曲禁用 -> STATE_SKIPPED（正常原曲播放）
     * - 已探测 & 启用 -> 加载循环点进入 ARMED/CAPTURING/LOOPING
     * - 未探测 ->
     *   - 切歌自动触发：开启静默采样（passiveRecording=true），不跳回 0、不拦切歌
     *   - 手动开启全局：若进度 <= 5s 开启静默采样，否则保持 OFF 等待用户手动「从头采样」或下首自动采样
     */
    private fun applyPolicyForTrack(hash: String, name: String, isManualTrigger: Boolean) {
        if (!globalEnabled) {
            stopActivePlayback(seekResume = false, targetState = SeamlessIpc.STATE_OFF, msg = "全局无缝循环已关闭")
            return
        }
        if (!tryInstallNativeQssHook()) {
            synchronized(stateLock) {
                state = SeamlessIpc.STATE_OFF
                lastMessage = "音频引擎等待就绪"
            }
            broadcastState()
            return
        }

        val record = db.getTrack(hash)
        if (record != null) {
            if (record.skipSeamless) {
                stopActivePlayback(seekResume = false, targetState = SeamlessIpc.STATE_SKIPPED, msg = "本曲已禁用无缝循环")
                return
            }
            val cand = record.selectedCandidate
            if (cand != null) {
                armFromRecord(record, cand, allowSeekBack = isManualTrigger, msg = "已加载循环点")
                return
            }
        }

        // 未探测歌曲：选项 A（无感养库）
        val posMs = getPlayerPositionMs()
        if (!isManualTrigger || posMs <= 5_000L) {
            startRecording(seekToZero = false, passive = true, msg = "自动采样中（播完静默入库）")
        } else {
            synchronized(stateLock) {
                SeamlessNativeBridge.nativeSetPassthrough()
                setPlayerLoop(0)
                passiveRecording = false
                state = SeamlessIpc.STATE_OFF
                lastMessage = "本曲未探测，可点从头采样分析"
            }
            broadcastState()
        }
    }

    private fun tryInstallNativeQssHook(): Boolean {
        if (!nativeReady) return false
        if (qssHooked) return true
        val rc = SeamlessNativeBridge.nativeInstallHook()
        if (rc == 0 || rc == 1) {
            qssHooked = true
            log.info("seamless: native qss hook installed (rc=$rc)")
            return true
        }
        if (rc != -10) {
            log.warn("seamless: nativeInstallHook failed rc=$rc")
        }
        return false
    }

    private fun handleOnCompletion(): Boolean {
        var shouldStartAnalysis = false
        var wasPassive = false
        var transitionedToLooping = false
        var recSnap: LongArray? = null
        var renamedJobFile: File? = null
        var snapHash = ""
        var snapName = ""
        var snapDurMs = 0L

        synchronized(stateLock) {
            if (!globalEnabled) return false
            transitionedToLooping = syncStateFromNativeLocked()

            when (state) {
                SeamlessIpc.STATE_SKIPPED, SeamlessIpc.STATE_OUTRO, SeamlessIpc.STATE_OFF -> {
                    // 跳过 / 尾奏播完 / 未启用 -> 正常放行切下一首
                    return false
                }
                SeamlessIpc.STATE_LOOPING -> {
                    if (globalLoopCount > 0) {
                        val stats = SeamlessNativeBridge.getStats()
                        if (stats.loopCompleted) {
                            state = SeamlessIpc.STATE_OUTRO
                            return false
                        }
                    }
                    if (!transitionedToLooping) return true
                }
                SeamlessIpc.STATE_ANALYZING -> {
                    return !passiveRecording
                }
                SeamlessIpc.STATE_ARMED, SeamlessIpc.STATE_CAPTURING -> {
                    // 有限次数且未进入循环（例如极端情况）或无限循环：无限循环才吞
                    return globalLoopCount == 0
                }
                SeamlessIpc.STATE_RECORDING -> {
                    recSnap = SeamlessNativeBridge.nativeStopRecording()
                    val candidateJob = File(cacheDir, "rec_analyze_${analyzeSeq.incrementAndGet()}.pcm")
                    if (candidateJob.exists()) candidateJob.delete()
                    renamedJobFile = if (recFile.renameTo(candidateJob)) candidateJob else null
                    snapHash = currentSongHash
                    snapName = currentSongName
                    snapDurMs = getPlayerDurationMs()
                    wasPassive = passiveRecording
                    shouldStartAnalysis = true
                    if (wasPassive) {
                        // 静默采样：不阻塞队列，正常放行切下一首！后台悄悄分析写库
                        state = SeamlessIpc.STATE_OFF
                        passiveRecording = false
                    } else {
                        // 主动采样：吞掉完成回调，让 setLoop(-1) 保持播放，分析完立刻入环
                        state = SeamlessIpc.STATE_ANALYZING
                        lastMessage = "正在分析循环点..."
                    }
                }
                else -> return false
            }
        }

        if (transitionedToLooping) {
            broadcastState()
            return true
        }

        if (shouldStartAnalysis && recSnap != null) {
            broadcastState()
            val frames = recSnap!![0]
            val sr = recSnap!![1].toInt().coerceIn(8000, 192000)
            val startPtsUs = recSnap!![2]
            val bps = recSnap!!.getOrElse(4) { 4L }.toInt().let { if (it == 2) 2 else 4 }
            launchAnalysis(snapHash, snapName, snapDurMs, frames, sr, bps, startPtsUs, wasPassive, renamedJobFile)
            return !wasPassive // 被动采样返回 false 放行切歌；主动采样返回 true 吞掉
        }
        return false
    }

    private fun launchAnalysis(
        songHash: String,
        songName: String,
        durationMs: Long,
        frames: Long,
        sampleRate: Int,
        bytesPerSample: Int,
        recStartPtsUs: Long,
        wasPassive: Boolean,
        stagedJobFile: File?
    ) {
        val lfPath = SeamlessNativeBridge.getLoopfinderPath()
        if (lfPath.isNullOrBlank()) {
            stagedJobFile?.delete()
            if (!wasPassive) {
                stopActivePlayback(false, SeamlessIpc.STATE_ERROR, "缺少 libloopfinder.so，无法分析")
            }
            return
        }

        val recDurMs = if (sampleRate > 0) (frames * 1000L) / sampleRate else 0L
        val incompleteStart = recStartPtsUs > 5_000_000L
        val incompleteCoverage = durationMs > 10_000L && recDurMs < (durationMs * 8L / 10L)
        if (frames < sampleRate * 4L || incompleteStart || incompleteCoverage) {
            stagedJobFile?.delete()
            log.info(
                "seamless: incomplete recording (passive=$wasPassive recDurMs=$recDurMs durMs=$durationMs startPtsUs=$recStartPtsUs)"
            )
            if (wasPassive) {
                // 静默采样不完整直接放弃，不打扰用户
                return
            }
            var started = false
            synchronized(stateLock) {
                if (globalEnabled && currentSongHash == songHash) {
                    if (SeamlessNativeBridge.nativeStartRecording(recFile.absolutePath)) {
                        state = SeamlessIpc.STATE_RECORDING
                        passiveRecording = false
                        lastMessage = "检测到中途跳转，正在从头重新完整采样..."
                        started = true
                    } else {
                        state = SeamlessIpc.STATE_OFF
                        lastMessage = "启动采样失败"
                    }
                }
            }
            if (started) startStateWatcher()
            broadcastState()
            return
        }

        val jobFile = stagedJobFile ?: run {
            if (!wasPassive) {
                stopActivePlayback(false, SeamlessIpc.STATE_ERROR, "暂存采样文件失败")
            }
            return
        }

        val t = Thread({
            try {
                log.info(
                    "seamless: analyzing $songHash ($songName) passive=$wasPassive " +
                        "frames=$frames sr=$sampleRate bps=$bytesPerSample"
                )
                val t0 = System.currentTimeMillis()
                val rawJson = SeamlessNativeBridge.nativeAnalyzeFile(
                    lfPath,
                    jobFile.absolutePath,
                    sampleRate,
                    bytesPerSample,
                    5
                )
                val elapsed = System.currentTimeMillis() - t0
                log.info("seamless: analysis finished in ${elapsed}ms: $rawJson")

                val obj = JSONObject(rawJson)
                if (obj.has("error")) {
                    val err = obj.optString("error", "unknown")
                    jobFile.delete()
                    if (!wasPassive && currentSongHash == songHash) {
                        stopActivePlayback(false, SeamlessIpc.STATE_ERROR, "分析失败：$err")
                    }
                    return@Thread
                }

                val ptsArr = obj.optJSONArray("points")
                val candidates = buildList {
                    if (ptsArr != null) {
                        for (i in 0 until ptsArr.length()) {
                            val p = ptsArr.optJSONObject(i) ?: continue
                            val s = p.optLong("startFrame", 0L)
                            val e = p.optLong("endFrame", 0L)
                            if (e <= s + sampleRate) continue
                            val ptsA = recStartPtsUs + (s * 1_000_000L) / sampleRate
                            val ptsB = recStartPtsUs + (e * 1_000_000L) / sampleRate
                            add(
                                LoopCandidate(
                                    startFrame = s,
                                    endFrame = e,
                                    ptsAUs = ptsA,
                                    ptsBUs = ptsB,
                                    score = p.optDouble("score", 0.0),
                                    noteDiff = p.optDouble("noteDiff", 0.0),
                                    loudnessDiff = p.optDouble("loudnessDiff", 0.0)
                                )
                            )
                        }
                    }
                }

                if (candidates.isEmpty()) {
                    jobFile.delete()
                    if (!wasPassive && currentSongHash == songHash) {
                        stopActivePlayback(false, SeamlessIpc.STATE_OFF, "未找到合适的无缝循环点")
                    }
                    return@Thread
                }

                val existingSkip = db.getTrack(songHash)?.skipSeamless ?: false
                val record = LoopTrackRecord(
                    songHash = songHash,
                    songName = songName,
                    durationMs = durationMs,
                    sampleRate = sampleRate,
                    recStartPtsUs = recStartPtsUs,
                    candidates = candidates,
                    selectedIdx = 0,
                    updatedAt = System.currentTimeMillis(),
                    skipSeamless = if (wasPassive) existingSkip else false
                )
                db.upsertTrack(record)

                if (wasPassive) {
                    // 静默养库完成：如果此时酷狗单曲循环仍停留在同一首歌且未禁用，直接顺手预装！
                    val best = candidates.first()
                    var armedSameTrack = false
                    synchronized(stateLock) {
                        if (globalEnabled && !existingSkip && currentSongHash == songHash &&
                            (state == SeamlessIpc.STATE_OFF || state == SeamlessIpc.STATE_RECORDING)
                        ) {
                            SeamlessNativeBridge.nativeSetMaxLoopWraps(globalLoopCount)
                            val loadedDirect = SeamlessNativeBridge.nativeLoadRingFromFile(
                                jobFile.absolutePath,
                                best.startFrame,
                                best.endFrame,
                                best.ptsAUs,
                                best.ptsBUs,
                                sampleRate,
                                bytesPerSample,
                                false
                            )
                            activePtsAMs = best.ptsAUs / 1000L
                            activePtsBMs = best.ptsBUs / 1000L
                            if (!loadedDirect) {
                                SeamlessNativeBridge.nativeArmCapture(
                                    best.ptsAUs,
                                    best.ptsBUs,
                                    (best.endFrame - best.startFrame).coerceAtLeast(0L),
                                    sampleRate
                                )
                            }
                            setPlayerLoop(if (globalLoopCount == 0) -1 else 0)
                            state = SeamlessIpc.STATE_ARMED
                            lastMessage = "静默入库完成，已就绪"
                            armedSameTrack = true
                        }
                    }
                    jobFile.delete()
                    if (armedSameTrack) {
                        startStateWatcher()
                        broadcastState()
                    }
                    return@Thread
                }

                // 主动采样完成：立即预装并入环
                val best = candidates.first()
                synchronized(stateLock) {
                    if (globalEnabled && currentSongHash == songHash) {
                        SeamlessNativeBridge.nativeSetMaxLoopWraps(globalLoopCount)
                        val loadedDirect = SeamlessNativeBridge.nativeLoadRingFromFile(
                            jobFile.absolutePath,
                            best.startFrame,
                            best.endFrame,
                            best.ptsAUs,
                            best.ptsBUs,
                            sampleRate,
                            bytesPerSample,
                            false
                        )
                        activePtsAMs = best.ptsAUs / 1000L
                        activePtsBMs = best.ptsBUs / 1000L
                        if (!loadedDirect) {
                            SeamlessNativeBridge.nativeArmCapture(
                                best.ptsAUs,
                                best.ptsBUs,
                                (best.endFrame - best.startFrame).coerceAtLeast(0L),
                                sampleRate
                            )
                        }
                        setPlayerLoop(if (globalLoopCount == 0) -1 else 0)
                        state = SeamlessIpc.STATE_ARMED
                        lastMessage = "分析完成（评分 ${"%.2f".format(best.score)}）"
                    }
                }
                jobFile.delete()
                if (state == SeamlessIpc.STATE_ARMED) {
                    startStateWatcher()
                }
                broadcastState()
            } catch (t: Throwable) {
                log.error("seamless: analysis thread failed", t)
                jobFile.delete()
                if (!wasPassive && currentSongHash == songHash) {
                    stopActivePlayback(false, SeamlessIpc.STATE_ERROR, "分析异常：${t.javaClass.simpleName}")
                }
            }
        }, "kugouhook-seamless-analyze")
        t.isDaemon = true
        t.start()
    }

    private fun handleCommand(cmd: String, index: Int, flag: Boolean, count: Int) {
        refreshTrackInfoIfNeeded()
        when (cmd) {
            SeamlessIpc.CMD_QUERY_STATE -> {
                synchronized(stateLock) { syncStateFromNativeLocked() }
                broadcastState()
            }
            SeamlessIpc.CMD_TOGGLE -> {
                setGlobalEnabled(!globalEnabled)
            }
            SeamlessIpc.CMD_SET_GLOBAL_ENABLED -> {
                setGlobalEnabled(flag)
            }
            SeamlessIpc.CMD_SET_LOOP_COUNT -> {
                setGlobalLoopCount(count)
            }
            SeamlessIpc.CMD_SET_TRACK_SKIP -> {
                setCurrentTrackSkip(flag)
            }
            SeamlessIpc.CMD_SELECT_CANDIDATE -> {
                selectCandidate(index)
            }
            SeamlessIpc.CMD_REANALYZE -> {
                reanalyzeCurrentTrack()
            }
        }
    }

    private fun setGlobalEnabled(enabled: Boolean) {
        globalEnabled = enabled
        db.setGlobalEnabled(enabled)
        log.info("seamless: globalEnabled -> $enabled")
        if (!enabled) {
            stopActivePlayback(seekResume = true, targetState = SeamlessIpc.STATE_OFF, msg = "全局无缝循环已关闭")
        } else {
            val (hash, name) = readCurrentTrackInfo()
            if (hash.isNotBlank()) {
                synchronized(stateLock) {
                    currentSongHash = hash
                    currentSongName = name
                }
                applyPolicyForTrack(hash, name, isManualTrigger = true)
            } else {
                broadcastState()
            }
        }
    }

    private fun setGlobalLoopCount(count: Int) {
        val normalized = count.coerceAtLeast(0)
        globalLoopCount = normalized
        db.setGlobalLoopCount(normalized)
        if (nativeReady) {
            SeamlessNativeBridge.nativeSetMaxLoopWraps(normalized)
        }
        synchronized(stateLock) {
            if (globalEnabled && (state == SeamlessIpc.STATE_ARMED ||
                    state == SeamlessIpc.STATE_CAPTURING ||
                    state == SeamlessIpc.STATE_LOOPING)
            ) {
                setPlayerLoop(if (normalized == 0) -1 else 0)
            }
        }
        log.info("seamless: globalLoopCount -> $normalized")
        broadcastState()
    }

    private fun setCurrentTrackSkip(skip: Boolean) {
        val hash = currentSongHash
        if (hash.isBlank()) return
        if (!db.updateTrackSkip(hash, skip)) return
        log.info("seamless: track $hash skipSeamless -> $skip")
        if (skip) {
            stopActivePlayback(seekResume = true, targetState = SeamlessIpc.STATE_SKIPPED, msg = "本曲已禁用无缝循环")
        } else if (globalEnabled) {
            applyPolicyForTrack(hash, currentSongName, isManualTrigger = true)
        } else {
            broadcastState()
        }
    }

    private fun armFromRecord(
        record: LoopTrackRecord,
        cand: LoopCandidate,
        allowSeekBack: Boolean,
        msg: String
    ) {
        val posMs = getPlayerPositionMs()
        val decodePtsMs = SeamlessNativeBridge.getStats().lastPtsUs / 1000L
        val effectivePosMs = maxOf(posMs, decodePtsMs)
        val ptsAMs = cand.ptsAUs / 1000L
        val ptsBMs = cand.ptsBUs / 1000L
        synchronized(stateLock) {
            activePtsAMs = ptsAMs
            activePtsBMs = ptsBMs
            lastLoopRawPosMs = -1L
            outroDrainHighWaterMs = 0L
            outroOffsetMs = 0L
            passiveRecording = false
            SeamlessNativeBridge.nativeSetMaxLoopWraps(globalLoopCount)
            setPlayerLoop(if (globalLoopCount == 0) -1 else 0)
            SeamlessNativeBridge.nativeArmCapture(
                cand.ptsAUs,
                cand.ptsBUs,
                (cand.endFrame - cand.startFrame).coerceAtLeast(0L),
                record.sampleRate
            )
            state = SeamlessIpc.STATE_ARMED
            lastMessage = msg
        }
        if (allowSeekBack && effectivePosMs >= ptsAMs - 1500L) {
            val targetMs = (ptsAMs - 2000L).coerceAtLeast(0L)
            log.info(
                "seamless: pos=${posMs}ms decode=${decodePtsMs}ms >= ptsA=${ptsAMs}ms, " +
                    "seeking to ${targetMs}ms for clean ring capture"
            )
            seekPlayer(targetMs)
        }
        startStateWatcher()
        broadcastState()
    }

    private fun startRecording(seekToZero: Boolean, passive: Boolean, msg: String) {
        var started = false
        synchronized(stateLock) {
            if (!SeamlessNativeBridge.nativeStartRecording(recFile.absolutePath)) {
                passiveRecording = false
                state = SeamlessIpc.STATE_ERROR
                lastMessage = "无法创建采样缓存文件"
            } else {
                passiveRecording = passive
                setPlayerLoop(if (passive) 0 else -1)
                state = SeamlessIpc.STATE_RECORDING
                lastMessage = msg
                started = true
            }
        }
        if (seekToZero) {
            seekPlayer(0L)
        }
        if (started && !passive) {
            startStateWatcher()
        }
        broadcastState()
    }

    private fun selectCandidate(index: Int) {
        val hash = currentSongHash
        if (hash.isBlank()) return
        val record = db.getTrack(hash) ?: return
        val cand = record.candidates.getOrNull(index) ?: return
        db.updateSelectedIndex(hash, index)
        if (globalEnabled && !record.skipSeamless) {
            armFromRecord(
                record.copy(selectedIdx = index),
                cand,
                allowSeekBack = true,
                msg = "已切换至候选 #${index + 1}"
            )
        } else {
            lastMessage = "已选择候选 #${index + 1}"
            broadcastState()
        }
    }

    private fun reanalyzeCurrentTrack() {
        if (!tryInstallNativeQssHook()) {
            broadcastState()
            return
        }
        val (hash, name) = readCurrentTrackInfo()
        if (hash.isBlank()) return
        synchronized(stateLock) {
            currentSongHash = hash
            currentSongName = name
            if (!globalEnabled) {
                globalEnabled = true
                db.setGlobalEnabled(true)
            }
        }
        // 保留既有候选记录：仅在新采样分析成功后通过 upsertTrack 覆盖，避免中途失败丢库。
        startRecording(seekToZero = true, passive = false, msg = "正在从头采样分析...")
    }

    private fun stopActivePlayback(seekResume: Boolean, targetState: String, msg: String) {
        val resumeMs = if (seekResume && nativeReady && state == SeamlessIpc.STATE_LOOPING) {
            val rawPos = getPlayerPositionMs()
            val aMs = activePtsAMs
            val bMs = activePtsBMs
            val loopLen = bMs - aMs
            if (loopLen > 0L && rawPos >= aMs) aMs + ((rawPos - aMs) % loopLen) else -1L
        } else {
            -1L
        }
        synchronized(stateLock) {
            watcherGeneration++
            passiveRecording = false
            lastLoopRawPosMs = -1L
            outroDrainHighWaterMs = 0L
            outroOffsetMs = 0L
            state = targetState
            lastMessage = msg
            if (nativeReady) {
                SeamlessNativeBridge.nativeSetPassthrough()
            }
            setPlayerLoop(0)
        }
        if (resumeMs >= 0L) {
            seekPlayer(resumeMs)
        }
        broadcastState()
    }

    private fun syncStateFromNativeLocked(): Boolean {
        if (!nativeReady || !globalEnabled) return false
        val stats = SeamlessNativeBridge.getStats()

        if (stats.loopCompleted && state == SeamlessIpc.STATE_LOOPING) {
            state = SeamlessIpc.STATE_OUTRO
            lastMessage = "循环完成，正在播放尾奏"
            setPlayerLoop(0)
            return true
        }
        if ((state == SeamlessIpc.STATE_ARMED || state == SeamlessIpc.STATE_CAPTURING) &&
            stats.mode == SeamlessNativeBridge.MODE_LOOPING
        ) {
            state = SeamlessIpc.STATE_LOOPING
            lastMessage = "无缝循环中"
            return true
        }
        if (state == SeamlessIpc.STATE_ARMED &&
            stats.mode == SeamlessNativeBridge.MODE_ARMED_CAPTURE &&
            stats.captureActive
        ) {
            state = SeamlessIpc.STATE_CAPTURING
            lastMessage = "已进入循环段（蓄水中）"
            return true
        }
        if (state == SeamlessIpc.STATE_CAPTURING &&
            stats.mode == SeamlessNativeBridge.MODE_ARMED_CAPTURE &&
            !stats.captureActive
        ) {
            state = SeamlessIpc.STATE_ARMED
            lastMessage = "等待进入循环段"
            return true
        }
        return false
    }

    private fun startStateWatcher() {
        val watchHash = currentSongHash
        val myGen = synchronized(stateLock) { ++watcherGeneration }
        val t = Thread({
            var autoSeekedMissedA = false
            var lastBroadcastWraps = -1L
            var lastBroadcastRecSec = -1
            while (globalEnabled &&
                currentSongHash == watchHash &&
                watcherGeneration == myGen &&
                (state == SeamlessIpc.STATE_RECORDING ||
                    state == SeamlessIpc.STATE_ARMED ||
                    state == SeamlessIpc.STATE_CAPTURING ||
                    state == SeamlessIpc.STATE_LOOPING)
            ) {
                try {
                    Thread.sleep(400L)
                } catch (_: InterruptedException) {
                    return@Thread
                }
                var changed = false
                var needRecoverSeek = false
                var wrapsChanged = false
                var recSecChanged = false
                synchronized(stateLock) {
                    if (!globalEnabled || currentSongHash != watchHash || watcherGeneration != myGen) {
                        return@Thread
                    }
                    changed = syncStateFromNativeLocked()
                    val stats = SeamlessNativeBridge.getStats()
                    if (!autoSeekedMissedA && state == SeamlessIpc.STATE_ARMED &&
                        stats.missedA && stats.mode == SeamlessNativeBridge.MODE_ARMED_CAPTURE
                    ) {
                        autoSeekedMissedA = true
                        needRecoverSeek = true
                    }
                    if (state == SeamlessIpc.STATE_LOOPING && stats.loopWraps != lastBroadcastWraps) {
                        lastBroadcastWraps = stats.loopWraps
                        wrapsChanged = true
                    }
                    if (state == SeamlessIpc.STATE_RECORDING && !passiveRecording) {
                        val recSec = if (stats.sampleRate > 0) (stats.recFrames / stats.sampleRate).toInt() else 0
                        if (lastBroadcastRecSec < 0 || kotlin.math.abs(recSec - lastBroadcastRecSec) >= 3) {
                            lastBroadcastRecSec = recSec
                            recSecChanged = true
                        }
                    }
                }
                if (needRecoverSeek) {
                    val targetMs = (activePtsAMs - 2000L).coerceAtLeast(0L)
                    log.info("seamless: watcher detected missed A (ptsA=${activePtsAMs}ms), seeking to ${targetMs}ms")
                    seekPlayer(targetMs)
                }
                if (changed || wrapsChanged || recSecChanged) {
                    if (changed) log.info("seamless: watcher state -> $state")
                    broadcastState()
                    if (state == SeamlessIpc.STATE_OUTRO) return@Thread
                }
            }
        }, "kugouhook-seamless-watch")
        t.isDaemon = true
        t.start()
    }

    private fun broadcastState() {
        val app = currentApplication() ?: return
        val hash: String
        val name: String
        val curState: String
        val msg: String
        val isPassive: Boolean
        val stats: SeamlessNativeBridge.NativeStats
        synchronized(stateLock) {
            syncStateFromNativeLocked()
            stats = SeamlessNativeBridge.getStats()
            hash = currentSongHash
            name = currentSongName
            curState = state
            msg = lastMessage
            isPassive = passiveRecording
        }

        val record = if (hash.isNotBlank()) db.getTrack(hash) else null
        val recSec = if (stats.sampleRate > 0) (stats.recFrames / stats.sampleRate).toInt() else 0

        val intent = Intent(SeamlessIpc.ACTION_STATE).apply {
            setPackage(KugouTargets.TARGET_PACKAGE)
            putExtra(SeamlessIpc.EXTRA_STATE, curState)
            putExtra(SeamlessIpc.EXTRA_GLOBAL_ENABLED, globalEnabled)
            putExtra(SeamlessIpc.EXTRA_LOOP_COUNT, globalLoopCount)
            putExtra(SeamlessIpc.EXTRA_TRACK_SKIP, record?.skipSeamless ?: false)
            putExtra(SeamlessIpc.EXTRA_TRACK_ANALYZED, record != null && record.candidates.isNotEmpty())
            putExtra(SeamlessIpc.EXTRA_PASSIVE_REC, isPassive)
            putExtra(SeamlessIpc.EXTRA_SONG_HASH, hash)
            putExtra(SeamlessIpc.EXTRA_SONG_NAME, name)
            putExtra(SeamlessIpc.EXTRA_MESSAGE, msg)
            putExtra(SeamlessIpc.EXTRA_REC_SECONDS, recSec)
            putExtra(SeamlessIpc.EXTRA_LOOP_WRAPS, stats.loopWraps)
            putExtra(SeamlessIpc.EXTRA_SELECTED_IDX, record?.selectedIdx ?: 0)
            putExtra(
                SeamlessIpc.EXTRA_CANDIDATES_JSON,
                record?.let { LoopCandidate.listToJson(it.candidates) } ?: "[]"
            )
            putExtra(SeamlessIpc.EXTRA_HOOK_READY, qssHooked)
        }
        runCatching { app.sendBroadcast(intent) }
            .onFailure { log.warn("seamless: broadcastState failed: ${it.message}") }
    }

    private fun refreshTrackInfoIfNeeded() {
        val (hash, name) = readCurrentTrackInfo()
        if (hash.isNotBlank()) {
            synchronized(stateLock) {
                if (currentSongHash.isBlank() || currentSongHash != hash) {
                    currentSongHash = hash
                    currentSongName = name
                }
            }
        }
    }

    private fun readCurrentTrackInfo(): Pair<String, String> {
        val mgrField = kgPlayerMgrSingletonField ?: return "" to ""
        val mediaField = queueMediaField ?: return "" to ""
        return runCatching {
            val mgr = mgrField.get(null) ?: return "" to ""
            val media = mediaField.get(mgr) ?: return "" to ""
            val hash = (mediaGetHashMethod?.invoke(media) as? String).orEmpty()
            val name = (mediaGetDisplayNameMethod?.invoke(media) as? String).orEmpty()
            hash to name
        }.getOrDefault("" to "")
    }

    private fun getActivePlayController(): Any? {
        activePcRef?.get()?.let { return it }
        val mgr = runCatching { kgPlayerMgrSingletonField?.get(null) }.getOrNull() ?: return null
        val pcCls = resolver.findClass("com.kugou.common.player.kugouplayer.PlayController") ?: return null
        val found = runCatching {
            for (f in mgr.javaClass.declaredFields) {
                if (Modifier.isStatic(f.modifiers)) continue
                f.isAccessible = true
                val v = f.get(mgr) ?: continue
                if (pcCls.isInstance(v)) return@runCatching v
                for (sub in v.javaClass.declaredFields) {
                    if (Modifier.isStatic(sub.modifiers)) continue
                    if (sub.type == pcCls) {
                        sub.isAccessible = true
                        val pc = sub.get(v)
                        if (pc != null) return@runCatching pc
                    }
                }
            }
            null
        }.getOrNull()
        if (found != null) {
            activePcRef = WeakReference(found)
            log.info("seamless: resolved PlayController via KGPlayerManager fallback")
        }
        return found
    }

    private fun setPlayerLoop(count: Int) {
        val pc = getActivePlayController() ?: return
        runCatching { pcSetLoopMethod?.invoke(pc, count) }
            .onFailure { log.warn("seamless: setLoop($count) failed: ${it.message}") }
    }

    private fun getPlayerPositionMs(): Long {
        val pc = getActivePlayController() ?: return 0L
        return runCatching { (pcGetPosMethod?.invoke(pc) as? Number)?.toLong() ?: 0L }.getOrDefault(0L)
    }

    private fun getPlayerDurationMs(): Long {
        val pc = getActivePlayController() ?: return 0L
        return runCatching { (pcGetDurMethod?.invoke(pc) as? Number)?.toLong() ?: 0L }.getOrDefault(0L)
    }

    private fun seekPlayer(posMs: Long) {
        val pc = getActivePlayController() ?: return
        val prev = internalSeekDepth.get() ?: 0
        internalSeekDepth.set(prev + 1)
        try {
            runCatching { pcSeekToMethod?.invoke(pc, posMs) }
                .onFailure { log.warn("seamless: seekTo($posMs) failed: ${it.message}") }
        } finally {
            internalSeekDepth.set(prev)
        }
    }

    private fun ensureReceiverRegisteredAsync() {
        if (ensureReceiverRegistered()) return
        val t = Thread({
            for (i in 0 until 20) {
                try {
                    Thread.sleep(250L)
                } catch (_: InterruptedException) {
                    return@Thread
                }
                if (ensureReceiverRegistered()) return@Thread
            }
            log.warn("seamless: timed out waiting for Application to register receiver")
        }, "kugouhook-seamless-reg")
        t.isDaemon = true
        t.start()
    }

    private fun ensureReceiverRegistered(): Boolean {
        if (receiverRegistered) return true
        val app = currentApplication() ?: return false
        synchronized(this) {
            if (receiverRegistered) return true
            val filter = IntentFilter(SeamlessIpc.ACTION_CMD)
            return runCatching {
                if (Build.VERSION.SDK_INT >= 33) {
                    app.registerReceiver(cmdReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
                } else {
                    @Suppress("DEPRECATION")
                    app.registerReceiver(cmdReceiver, filter)
                }
                receiverApp = app
                receiverRegistered = true
                log.info("seamless: command BroadcastReceiver registered in :support")
                true
            }.onFailure {
                log.warn("seamless: registerReceiver failed: ${it.message}")
            }.getOrDefault(false)
        }
    }

    private fun currentApplication(): Application? = runCatching {
        val at = Class.forName("android.app.ActivityThread")
        at.getMethod("currentApplication").invoke(null) as? Application
    }.getOrNull()

    private fun cleanupStaleAnalyzeFiles() {
        runCatching {
            cacheDir.listFiles { f ->
                f.isFile && f.name.startsWith("rec_analyze_") && f.name.endsWith(".pcm")
            }?.forEach { it.delete() }
        }
    }

    private fun teardown() {
        synchronized(stateLock) {
            watcherGeneration++
            passiveRecording = false
            lastLoopRawPosMs = -1L
            outroDrainHighWaterMs = 0L
            outroOffsetMs = 0L
            state = SeamlessIpc.STATE_OFF
        }
        if (nativeReady) {
            runCatching { SeamlessNativeBridge.nativeUninstallHook() }
        }
        setPlayerLoop(0)
        receiverApp?.let { app ->
            runCatching { app.unregisterReceiver(cmdReceiver) }
        }
        receiverRegistered = false
        receiverApp = null
        db.close()
        recFile.delete()
        cleanupStaleAnalyzeFiles()
        log.info("seamless: support controller torn down")
    }

    private companion object {
        const val MAX_RING_MS = 600_000L // 与 Native kMaxRingSeconds = 600 对齐
    }
}
