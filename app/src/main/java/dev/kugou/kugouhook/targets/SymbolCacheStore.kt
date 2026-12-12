package dev.kugou.kugouhook.targets

import dev.kugou.kugouhook.BuildConfig
import dev.kugou.kugouhook.runtime.ClassResolver
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/**
 * 符号快照的持久化模块：集中负责输入 APK 指纹、缓存解码/校验和原子写入。
 *
 * 符号发现由 DexKitScanner 执行；缓存契约和失效规则在此维护。编解码与自检可替换，
 * 让 JVM 单元测试覆盖缓存生命周期，而无需加载 Android JSON 实现或 DexKit native 库。
 */
internal class SymbolCacheStore(
    hostDataDir: String?,
    private val fingerprint: String,
    private val resolver: ClassResolver?,
    private val warn: (String) -> Unit = {},
    private val decode: (String) -> ResolvedSymbols? = ResolvedSymbols::fromJson,
    private val encode: (ResolvedSymbols) -> String = ResolvedSymbols::toJson,
    private val validate: (ResolvedSymbols) -> Boolean = { symbols ->
        resolver?.let { symbols.validateCache(it) } == true
    }
) {
    private val cacheFile = hostDataDir?.let { File(it, "cache/$CACHE_FILE") }

    fun load(): ResolvedSymbols? {
        val file = cacheFile ?: return null
        if (!file.isFile) return null

        val cached = runCatching { file.readText(Charsets.UTF_8) }
            .getOrNull()
            ?.let { raw -> runCatching { decode(raw) }.getOrNull() }
            ?: return null
        if (cached.schemaVersion != ResolvedSymbols.SCHEMA_VERSION ||
            cached.fingerprint != fingerprint ||
            cached.scanError != null
        ) {
            return null
        }
        if (!runCatching { validate(cached) }.getOrDefault(false)) {
            warn("symbol cache validation failed, rescan required")
            return null
        }
        return cached.copy(source = ResolvedSymbols.SOURCE_CACHE)
    }

    /** 仅保存属于当前输入指纹且完整结束的扫描结果。 */
    fun store(scanned: ResolvedSymbols) {
        if (scanned.schemaVersion != ResolvedSymbols.SCHEMA_VERSION ||
            scanned.fingerprint != fingerprint ||
            scanned.scanError != null
        ) return
        val file = cacheFile ?: return
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            try {
                tmp.writeText(encode(scanned), Charsets.UTF_8)
                try {
                    Files.move(tmp.toPath(), file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
                } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                    Files.move(tmp.toPath(), file.toPath(), REPLACE_EXISTING)
                }
            } finally {
                if (tmp.exists()) tmp.delete()
            }
        }.onFailure {
            warn("symbol cache write failed: ${it.javaClass.simpleName}: ${it.message}")
        }
    }

    companion object {
        private const val CACHE_FILE = "kugouhook.symbols.json"

        /** APK 列表以调用方给定顺序构成指纹；base 与每个 split 均参与失效判断。 */
        fun fingerprint(
            existingApks: List<String>,
            hostVersionCode: Long,
            moduleVersionCode: Int = BuildConfig.VERSION_CODE
        ): String {
            val apkStamps = if (existingApks.isEmpty()) {
                "-1:-1"
            } else {
                existingApks.joinToString("+") { path ->
                    val apk = File(path)
                    "${apk.length()}:${apk.lastModified()}"
                }
            }
            return "$hostVersionCode:$apkStamps:m$moduleVersionCode"
        }
    }
}
