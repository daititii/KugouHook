package dev.kugou.kugouhook.runtime

import java.io.File

/**
 * 运行期开关：`<hostDataDir>/cache/kugouhook.flags`，`key=value`，`#` 开头为注释。
 *
 * 文件不存在时全部走 [defaults]，模块行为与没有这个机制时完全一致。
 * 宿主 cache 目录可能因为清数据、换设备而消失，因此 `defaults` 是唯一真相，文件只做覆盖。
 *
 * 值按**原始字符串**保存，布尔解释推迟到 [enabled]：`hooks.off=a,b,c` 这类列表开关
 * 也要走同一个文件，不能因为"不是 0/1"就被丢掉。
 */
class Flags(hostDataDir: String?) {

    private val file: File? = hostDataDir?.let { File("$it/cache/$FLAG_FILE") }

    @Volatile
    private var values: Map<String, String> = emptyMap()

    @Volatile
    private var loaded = false

    fun enabled(key: String): Boolean = when (val v = raw(key)) {
        null -> defaults[key] ?: false
        else -> v == "1" || v.equals("true", true)
    }

    /** 原始字符串值；文件没有这个键时返回 null。 */
    fun raw(key: String): String? {
        if (!loaded) reload()
        return values[key]
    }

    /** `a,b,c` 形式的列表值，拆成去空白、去空项后的集合。 */
    fun list(key: String): Set<String> =
        raw(key).orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()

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
                    if (k.isEmpty()) null else k to v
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
                append(values.entries.joinToString(", ") { "${it.key}=${it.value}" })
                append("]")
            }
        }
    }

    companion object {
        private const val FLAG_FILE = "kugouhook.flags"

        const val UI_PROBE = "ui.probe"

        /**
         * 动态 UI 探针：按逗号分隔的文案子串过滤 `TextView#setText`（无需重编即可抓任意文案调用栈）。
         */
        const val UI_PROBE_TEXT = "ui.probe.text"

        /**
         * 动态 UI 探针：按逗号分隔的 `0x...` 或十进制控件 ID 过滤
         * `LayoutInflater#inflate`、`TextView#setText` 与 `View#setVisibility(int)`。
         */
        const val UI_PROBE_ID = "ui.probe.id"

        const val REWARD_PROBE = "reward.probe"
        const val REWARD_AUTO_CLAIM = "reward.autoClaim"

        /**
         * 广告位实际出没统计：挂 `登记表类#n(slot,id,entity)`（曝光/点击的唯一上报口），
         * 把真实出现过的位名打进日志，用来判断"哪些位在我账号上真的会出广告"。
         *
         * 登记表只说明代码里声明过哪些位，空填充时宿主根本不插入控件，
         * 所以静态清单不能当作"该做哪些位"的依据。
         */
        const val AD_PROBE_SLOTS = "ad.probe.slots"

        /**
         * 调试用：强制用某个 taskId 提交发奖，并跳过"剩余时长低于阈值"的判断。
         *
         * 用来在真机上单独验证某条任务的发奖路径（阶梯 vs 单值），
         * 不必等剩余时长掉下来。不设或设为空 = 正常按需补。
         */
        const val REWARD_FORCE_TASK = "reward.forceTask"

        /** 调试用：忽略剩余时长阈值，立刻触发一次补时长。 */
        const val REWARD_FORCE_CLAIM = "reward.forceClaim"

        /**
         * 调试用：跳过"申请多少秒跟着任务卡走"的推导，直接指定申请值。
         *
         * 只用于**探测服务端上限**：配合 `reward.forceTask`，可以对任意 taskId
         * 申请任意秒数，观察 `issued_detail` 里到底是被放行（`s_seconds < c_seconds`）
         * 还是被截断（`c_seconds > max_seconds`）。
         *
         * 不设时行为完全不变。
         */
        const val REWARD_FORCE_SECONDS = "reward.forceSeconds"

        /** 调试用：探针把整张任务表逐条打出来（默认只打大额任务与汇总行）。 */
        const val REWARD_PROBE_FULL = "reward.probeFull"

        /**
         * 福利页「看视频必领1天会员」自动任务（Hippy 卡片，taskid=2238）。
         *
         * 开启后由 VideoVipCardFeature 在后台完成：定时直调宿主发奖接口累计到
         * 5/5，再调宿主内置的 gift/excharge 协议把 1 天会员兑换到账。
         * 全程不依赖福利页打开，也不合成点击。默认关闭。
         */
        const val REWARD_VIDEO_VIP = "reward.videoVip"

        /**
         * 调试用：跳过进度提交，直接用指定的 `giftId:coins` 调一次兑换协议，
         * 用来单独验证「不打开页面直接兑换」这条路能不能走通（不消耗当日提交次数）。
         * 例如 `reward.videoVip.exchange=3518:5000`。不设时行为不变。
         */
        const val REWARD_VIDEO_VIP_EXCHANGE = "reward.videoVip.exchange"

        /** 调试用：把 DEBUG 级别也写进日志文件（默认只进 logcat，避免文件无上限增长）。 */
        const val LOG_DEBUG = "log.debug"

        /** 逗号分隔的 hook id 黑名单，用于真机上逐条关掉某几个 hook 做二分排查。 */
        const val HOOKS_OFF = "hooks.off"

        /** DexKit 跨版本语义扫描开关，默认开启；设为 0 可关闭 native 扫描仅保留纯反射规则。 */
        const val DEXKIT_SCAN = "dexkit.scan"

        /** 设为 1 强制忽略符号缓存重新扫描（排查用）。 */
        const val DEXKIT_RESCAN = "dexkit.rescan"

        private val defaults = mapOf(
            UI_PROBE to false,
            REWARD_PROBE to false,
            REWARD_AUTO_CLAIM to false,
            REWARD_FORCE_CLAIM to false,
            REWARD_VIDEO_VIP to false,
            AD_PROBE_SLOTS to false,
            DEXKIT_SCAN to true,
            DEXKIT_RESCAN to false
        )
    }
}
