package dev.kugou.kugouhook.runtime

import io.github.libxposed.api.XposedModule
import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * 三通道日志：框架日志 / logcat / 宿主 cache 目录下的纯文本文件。
 *
 * 三条都写是刻意冗余的，原因都在实机踩过：
 *  - LSPosed 的部分分支（以及 MIUI 上的某些版本）不会 flush 模块日志；
 *  - 有些设备把系统日志整体关掉，logcat 即便有 root 也拿不到东西；
 *  - 排查「偶发漏拦」时必须拿到用户复现那一刻的现场，而这通常只能靠用户自己
 *    去文件管理器里捞一个 txt。
 *
 * 线程安全约定：本类会被 UI 线程、Rx IO 线程和后台看门狗线程并发调用，
 * 因此时间格式化使用不可变线程安全的 [DateTimeFormatter]，状态文件写入使用独立锁与缓冲流。
 */
class ModuleLog(private val module: XposedModule?) {

    private val fileLock = Any()
    private var currentStatusFile: File? = null
    private var writer: BufferedWriter? = null
    private var writerTarget: File? = null

    var statusFile: File?
        get() = synchronized(fileLock) { currentStatusFile }
        set(value) {
            synchronized(fileLock) {
                if (currentStatusFile?.path != value?.path) {
                    closeWriterLocked()
                }
                currentStatusFile = value
            }
        }

    private fun fmt(level: String, msg: String): String =
        "${TIME_FORMATTER.format(LocalDateTime.now())} [$level] $msg"

    private fun writeToFile(level: String, msg: String) {
        synchronized(fileLock) {
            val target = currentStatusFile ?: return
            runCatching {
                val out = ensureWriterLocked(target)
                out.write(fmt(level, msg))
                out.newLine()
                out.flush()
            }
        }
    }

    private fun ensureWriterLocked(target: File): BufferedWriter {
        val existing = writer
        if (existing != null && writerTarget?.path == target.path) {
            return existing
        }
        closeWriterLocked()
        target.parentFile?.mkdirs()
        val created = BufferedWriter(OutputStreamWriter(FileOutputStream(target, true), Charsets.UTF_8))
        writer = created
        writerTarget = target
        return created
    }

    private fun closeWriterLocked() {
        val old = writer ?: return
        writer = null
        writerTarget = null
        runCatching { old.flush() }
        runCatching { old.close() }
    }

    fun close() {
        synchronized(fileLock) {
            closeWriterLocked()
        }
    }

    fun info(msg: String) {
        module?.log(android.util.Log.INFO, TAG, msg)
        android.util.Log.i(TAG, msg)
        writeToFile("INFO", msg)
    }

    /**
     * DEBUG 级别只进框架日志与 logcat，**默认不落文件**。
     *
     * 落文件的每条都会 `flush()`，而 DEBUG 里有不少每帧/每轮都会触发的内容
     * （探针打点、feature 计时），全量落盘会让日志文件无上限增长：
     * 实测一次会话能到 2.9 MB，其中近一半是这类噪声。
     * 需要把 DEBUG 也留档时设 `log.debug=1`。
     */
    fun debug(msg: String) {
        module?.log(android.util.Log.DEBUG, TAG, msg)
        android.util.Log.d(TAG, msg)
        if (debugToFile) writeToFile("DEBUG", msg)
    }

    /** 是否把 DEBUG 也写进状态文件；由 `log.debug=1` 打开。 */
    @Volatile
    var debugToFile: Boolean = false

    fun warn(msg: String) {
        module?.log(android.util.Log.WARN, TAG, msg)
        android.util.Log.w(TAG, msg)
        writeToFile("WARN", msg)
    }

    fun error(msg: String, t: Throwable? = null) {
        val full = if (t != null) "$msg :: ${t.javaClass.simpleName}: ${t.message}" else msg
        module?.log(android.util.Log.ERROR, TAG, full)
        android.util.Log.e(TAG, full)
        writeToFile("ERROR", full)
    }

    companion object {
        const val TAG = "KugouHook"
        private val TIME_FORMATTER: DateTimeFormatter =
            DateTimeFormatter.ofPattern("MM-dd HH:mm:ss.SSS", Locale.US)
    }
}
