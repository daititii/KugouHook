package dev.kugou.kugouhook.seamless

import org.json.JSONArray
import org.json.JSONObject

/**
 * 主进程（UI 入口）与 `:support` 进程（音频引擎）之间的跨进程协议与数据模型。
 *
 * 两进程同属 `com.kugou.android` UID，使用定向 Broadcast（`setPackage`）通信，
 * 并共享 `<hostDataDir>/databases/kugouhook_seamless.db`（WAL 模式）。
 */
internal object SeamlessIpc {

    const val SUPPORT_PROCESS = "com.kugou.android.support"

    const val ACTION_CMD = "dev.kugou.kugouhook.action.SEAMLESS_CMD"
    const val ACTION_STATE = "dev.kugou.kugouhook.action.SEAMLESS_STATE"

    // Commands (Main -> :support)
    const val EXTRA_CMD = "cmd"
    const val EXTRA_INDEX = "index"
    const val EXTRA_BOOL = "flag"
    const val EXTRA_COUNT = "count"

    const val CMD_TOGGLE = "toggle"
    const val CMD_SET_GLOBAL_ENABLED = "set_global_enabled"
    const val CMD_SET_LOOP_COUNT = "set_loop_count"
    const val CMD_SET_TRACK_SKIP = "set_track_skip"
    const val CMD_SELECT_CANDIDATE = "select_candidate"
    const val CMD_REANALYZE = "reanalyze"
    const val CMD_QUERY_STATE = "query_state"

    // State payload (:support -> Main)
    const val EXTRA_STATE = "state"
    const val EXTRA_GLOBAL_ENABLED = "global_enabled"
    const val EXTRA_LOOP_COUNT = "loop_count"
    const val EXTRA_TRACK_SKIP = "track_skip"
    const val EXTRA_TRACK_ANALYZED = "track_analyzed"
    const val EXTRA_PASSIVE_REC = "passive_rec"
    const val EXTRA_SONG_HASH = "song_hash"
    const val EXTRA_SONG_NAME = "song_name"
    const val EXTRA_MESSAGE = "message"
    const val EXTRA_REC_SECONDS = "rec_seconds"
    const val EXTRA_LOOP_WRAPS = "loop_wraps"
    const val EXTRA_SELECTED_IDX = "selected_idx"
    const val EXTRA_CANDIDATES_JSON = "candidates_json"
    const val EXTRA_HOOK_READY = "hook_ready"

    const val STATE_OFF = "OFF"
    const val STATE_SKIPPED = "SKIPPED"
    const val STATE_RECORDING = "RECORDING"
    const val STATE_ANALYZING = "ANALYZING"
    const val STATE_ARMED = "ARMED"
    const val STATE_CAPTURING = "CAPTURING"
    const val STATE_LOOPING = "LOOPING"
    const val STATE_OUTRO = "OUTRO"
    const val STATE_ERROR = "ERROR"
}

internal data class LoopCandidate(
    val startFrame: Long,
    val endFrame: Long,
    val ptsAUs: Long,
    val ptsBUs: Long,
    val score: Double,
    val noteDiff: Double,
    val loudnessDiff: Double
) {
    val durationSec: Double
        get() = ((ptsBUs - ptsAUs).coerceAtLeast(0L)) / 1_000_000.0

    fun toJson(): JSONObject = JSONObject().apply {
        put("startFrame", startFrame)
        put("endFrame", endFrame)
        put("ptsAUs", ptsAUs)
        put("ptsBUs", ptsBUs)
        put("score", score)
        put("noteDiff", noteDiff)
        put("loudnessDiff", loudnessDiff)
    }

    companion object {
        fun fromJson(obj: JSONObject): LoopCandidate = LoopCandidate(
            startFrame = obj.optLong("startFrame", 0L),
            endFrame = obj.optLong("endFrame", 0L),
            ptsAUs = obj.optLong("ptsAUs", 0L),
            ptsBUs = obj.optLong("ptsBUs", 0L),
            score = obj.optDouble("score", 0.0),
            noteDiff = obj.optDouble("noteDiff", 0.0),
            loudnessDiff = obj.optDouble("loudnessDiff", 0.0)
        )

        fun listToJson(list: List<LoopCandidate>): String {
            val arr = JSONArray()
            for (c in list) arr.put(c.toJson())
            return arr.toString()
        }

        fun listFromJson(raw: String?): List<LoopCandidate> {
            if (raw.isNullOrBlank()) return emptyList()
            return runCatching {
                val arr = JSONArray(raw)
                buildList(arr.length()) {
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        add(fromJson(obj))
                    }
                }
            }.getOrDefault(emptyList())
        }
    }
}

internal data class LoopTrackRecord(
    val songHash: String,
    val songName: String,
    val durationMs: Long,
    val sampleRate: Int,
    val recStartPtsUs: Long,
    val candidates: List<LoopCandidate>,
    val selectedIdx: Int,
    val updatedAt: Long,
    val skipSeamless: Boolean = false
) {
    val selectedCandidate: LoopCandidate?
        get() = candidates.getOrNull(selectedIdx) ?: candidates.firstOrNull()
}
