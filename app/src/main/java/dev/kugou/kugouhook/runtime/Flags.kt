package dev.kugou.kugouhook.runtime

import java.io.File

/**
 * 运行期开关：`<hostDataDir>/cache/kugouhook.flags`，`key=0|1`，`#` 开头为注释。
 *
 * 文件不存在时全部走 [defaults]，模块行为与没有这个机制时完全一致。
 * 宿主 cache 目录可能因为清数据、换设备而消失，因此 `defaults` 是唯一真相，文件只做覆盖。
 */
class Flags(hostDataDir: String?) {

    private val file: File? = hostDataDir?.let { File("$it/cache/$FLAG_FILE") }

    @Volatile
    private var values: Map<String, Boolean> = emptyMap()

    @Volatile
    private var loaded = false

    fun enabled(key: String): Boolean {
        if (!loaded) reload()
        return values[key] ?: defaults[key] ?: false
    }

    @Synchronized
    fun reload() {
        loaded = true
        val f = file
        if (f == null || !f.exists()) {
            values = emptyMap()
            return
        }
        values = runCatching {
            f.readLines()
                .map { it.substringBefore('#').trim() }
                .filter { it.contains('=') }
                .mapNotNull { line ->
                    val k = line.substringBefore('=').trim()
                    val v = line.substringAfter('=').trim()
                    if (k.isEmpty()) null else k to (v == "1" || v.equals("true", true))
                }
                .toMap()
        }.getOrElse { emptyMap() }
    }

    /** 本次实际生效的条目，供日志自报。 */
    fun describe(): String {
        if (!loaded) reload()
        if (values.isEmpty() && defaults.isEmpty()) return "none"
        return buildString {
            append("defaults=[")
            append(defaults.entries.joinToString(", ") { "${it.key}=${if (it.value) 1 else 0}" })
            append("]")
            if (values.isNotEmpty()) {
                append(" file=[")
                append(values.entries.joinToString(", ") { "${it.key}=${if (it.value) 1 else 0}" })
                append("]")
            }
        }
    }

    companion object {
        private const val FLAG_FILE = "kugouhook.flags"

        const val UI_PROBE = "ui.probe"
        const val REWARD_PROBE = "reward.probe"
        const val REWARD_AUTO_CLAIM = "reward.autoClaim"

        private val defaults = mapOf(
            UI_PROBE to false,
            REWARD_PROBE to false,
            REWARD_AUTO_CLAIM to false
        )
    }
}
