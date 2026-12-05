package dev.kugou.kugouhook.runtime

import org.json.JSONObject
import java.io.File

/**
 * 宿主版本「上次启动时装上了哪些 feature」的记忆。
 *
 * 存在的原因只有一个：**把"这个 hook 点不存在"和"这个 hook 点丢了"分开，同时不需要任何人
 * 记住"某个功能是哪个版本才有的"。**
 *
 * 早先这件事是靠 `HostProfile.V20649` 这类版本判断做的——效果是每来一个新宿主版本，都要有人
 * 回代码里补一条"这个功能在新版才有"。那是纯粹的跨版本维护负担，而且补错了会把真回归
 * 静音。改成自学习：本轮装上 hook 的 feature 集合按 versionCode 落盘，下次同一版本启动时
 * 拿它当基线。
 *
 * | 情况 | 判定 |
 * |---|---|
 * | 基线里有、本轮没装上 | 真回归，WARN |
 * | 基线里没有 | 这个宿主版本本来就没这功能，INFO |
 * | 首次见到该 versionCode | 用最近一个已知版本的基线当预测，偏保守（可能多报一条 WARN），
 *   下一轮起自动收敛 |
 *
 * 文件：`<hostDataDir>/cache/kugouhook.host-baseline.json`，形如
 * `{"20929":["ad.home.kingkong", ...], "20889":[...]}`。只保留最近 [MAX_VERSIONS] 个版本，
 * 老版本被挤掉时退回"首次见到"的处理方式，不会误报回归。
 */
class HostBaseline(private val file: File?, private val log: ModuleLog) {

    /** versionCode → 该版本上确认能装上 hook 的 feature id。 */
    private val entries = LinkedHashMap<Long, MutableSet<String>>()

    init {
        load()
    }

    /**
     * 这个宿主版本上**预期能装上 hook** 的 feature 集合。
     *
     * 返回 null 表示毫无先验（第一次运行、或基线文件不可用），调用方不应据此判定任何东西——
     * 那时候既不能说"丢了"，也不能说"没有"。
     */
    fun expectedFor(versionCode: Long): Set<String>? {
        if (versionCode <= 0L) return null
        entries[versionCode]?.let { return it.toSet() }
        val newest = entries.keys.maxOrNull() ?: return null
        return entries[newest]?.toSet()
    }

    /**
     * 记下本轮的结果。
     *
     * `merged = 本轮装上 ∪ 该版本上历史记录`——**只增不减**，这是有意的：
     * 同一个 versionCode 就意味着同一份 APK，某个 feature 以前装得上、现在装不上，
     * 那就是回归，每一轮都要接着报，不能报一次就把它从基线里抹掉、下一轮装作没事。
     *
     * 真正的"宿主把这功能删了"发生在**新的 versionCode** 上：那是一个新的键，
     * 基线从这一轮的实际结果重新起算，所以只会报一次，下一轮自动收敛。
     */
    fun record(versionCode: Long, installed: Set<String>) {
        if (file == null || versionCode <= 0L) return
        val merged = LinkedHashSet<String>(entries[versionCode].orEmpty())
        merged += installed
        entries[versionCode] = merged
        while (entries.size > MAX_VERSIONS) {
            entries.remove(entries.keys.min())
        }
        write()
    }

    fun describe(versionCode: Long): String {
        if (versionCode <= 0L) return "baseline=unavailable (invalid versionCode)"
        val same = entries[versionCode]
        if (same != null) return "baseline=$versionCode ${same.size} features"
        val newest = entries.keys.maxOrNull()
        return if (newest == null) "baseline=empty (first run)" else "baseline=inferred from $newest"
    }

    private fun load() {
        val f = file ?: return
        if (!f.isFile) return
        runCatching {
            val root = JSONObject(f.readText())
            for (key in root.keys()) {
                val versionCode = key.toLongOrNull() ?: continue
                val arr = root.optJSONArray(key) ?: continue
                val set = LinkedHashSet<String>(arr.length())
                for (i in 0 until arr.length()) {
                    arr.optString(i).takeIf { it.isNotEmpty() }?.let(set::add)
                }
                entries[versionCode] = set
            }
        }.onFailure {
            log.warn("host baseline unreadable, treating as first run: ${it.javaClass.simpleName}")
            entries.clear()
        }
    }

    private fun write() {
        val f = file ?: return
        runCatching {
            val root = JSONObject()
            for ((versionCode, ids) in entries) {
                root.put(versionCode.toString(), org.json.JSONArray(ids.toList()))
            }
            f.parentFile?.mkdirs()
            val tmp = File(f.parentFile, "${f.name}.tmp")
            tmp.writeText(root.toString())
            if (!tmp.renameTo(f)) {
                f.delete()
                tmp.renameTo(f)
            }
        }.onFailure {
            log.warn("host baseline write failed: ${it.javaClass.simpleName}")
        }
    }

    companion object {
        const val FILE_NAME = "kugouhook.host-baseline.json"
        private const val MAX_VERSIONS = 4
    }
}
