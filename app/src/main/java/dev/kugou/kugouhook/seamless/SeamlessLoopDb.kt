package dev.kugou.kugouhook.seamless

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import dev.kugou.kugouhook.runtime.ModuleLog
import java.io.File

/**
 * 轻量 SQLite 元数据与全局配置仓库（仅存每首歌的循环点、单曲禁用标记与全局配置，不存大体积 PCM）。
 *
 * 存储在 `<hostDataDir>/databases/kugouhook_seamless.db`，启用 WAL 与 busy_timeout，
 * 主进程与 `:support` 进程可安全并发读写。
 */
internal class SeamlessLoopDb(
    hostDataDir: String,
    private val log: ModuleLog
) {

    private val dbFile = File(hostDataDir, "databases/$DB_NAME")
    private val lock = Any()

    @Volatile
    private var db: SQLiteDatabase? = null

    companion object {
        private const val DB_NAME = "kugouhook_seamless.db"
        private const val TABLE_TRACKS = "loop_tracks"
        private const val TABLE_SETTINGS = "seamless_settings"

        private const val KEY_GLOBAL_ENABLED = "global_enabled"
        private const val KEY_GLOBAL_LOOP_COUNT = "global_loop_count"
    }

    private fun getDb(): SQLiteDatabase? {
        db?.takeIf { it.isOpen }?.let { return it }
        synchronized(lock) {
            db?.takeIf { it.isOpen }?.let { return it }
            return runCatching {
                dbFile.parentFile?.mkdirs()
                val opened = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
                runCatching { opened.enableWriteAheadLogging() }
                opened.rawQuery("PRAGMA busy_timeout=3000", null).use { it.moveToFirst() }
                opened.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS $TABLE_TRACKS (
                        song_hash TEXT PRIMARY KEY,
                        song_name TEXT NOT NULL,
                        duration_ms INTEGER NOT NULL,
                        sample_rate INTEGER NOT NULL,
                        rec_start_pts_us INTEGER NOT NULL,
                        candidates_json TEXT NOT NULL,
                        selected_idx INTEGER NOT NULL DEFAULT 0,
                        updated_at INTEGER NOT NULL,
                        skip_seamless INTEGER NOT NULL DEFAULT 0
                    )
                    """.trimIndent()
                )
                // 兼容老库升级：补 skip_seamless 列
                runCatching {
                    opened.execSQL(
                        "ALTER TABLE $TABLE_TRACKS ADD COLUMN skip_seamless INTEGER NOT NULL DEFAULT 0"
                    )
                }
                opened.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS $TABLE_SETTINGS (
                        k TEXT PRIMARY KEY,
                        v TEXT NOT NULL
                    )
                    """.trimIndent()
                )
                db = opened
                opened
            }.onFailure {
                log.error("seamless db open failed", it)
            }.getOrNull()
        }
    }

    fun getGlobalEnabled(): Boolean = getSetting(KEY_GLOBAL_ENABLED) == "1"

    fun setGlobalEnabled(enabled: Boolean): Boolean =
        setSetting(KEY_GLOBAL_ENABLED, if (enabled) "1" else "0")

    /** 0 = 无限循环；N >= 1 = 折返 N 次后播放尾奏切下一首 */
    fun getGlobalLoopCount(): Int =
        getSetting(KEY_GLOBAL_LOOP_COUNT)?.toIntOrNull()?.coerceAtLeast(0) ?: 0

    fun setGlobalLoopCount(count: Int): Boolean =
        setSetting(KEY_GLOBAL_LOOP_COUNT, count.coerceAtLeast(0).toString())

    private fun getSetting(key: String): String? {
        val database = getDb() ?: return null
        return synchronized(lock) {
            runCatching {
                database.query(
                    TABLE_SETTINGS,
                    arrayOf("v"),
                    "k = ?",
                    arrayOf(key),
                    null,
                    null,
                    null
                ).use { c -> if (c.moveToFirst()) c.getString(0) else null }
            }.getOrNull()
        }
    }

    private fun setSetting(key: String, value: String): Boolean {
        val database = getDb() ?: return false
        return synchronized(lock) {
            runCatching {
                val cv = ContentValues().apply {
                    put("k", key)
                    put("v", value)
                }
                database.insertWithOnConflict(
                    TABLE_SETTINGS,
                    null,
                    cv,
                    SQLiteDatabase.CONFLICT_REPLACE
                )
                true
            }.onFailure {
                log.warn("seamless db setSetting($key) failed: ${it.message}")
            }.getOrDefault(false)
        }
    }

    fun getTrack(songHash: String): LoopTrackRecord? {
        if (songHash.isBlank()) return null
        val database = getDb() ?: return null
        return synchronized(lock) {
            runCatching {
                database.query(
                    TABLE_TRACKS,
                    arrayOf(
                        "song_hash",
                        "song_name",
                        "duration_ms",
                        "sample_rate",
                        "rec_start_pts_us",
                        "candidates_json",
                        "selected_idx",
                        "updated_at",
                        "skip_seamless"
                    ),
                    "song_hash = ?",
                    arrayOf(songHash),
                    null,
                    null,
                    null
                ).use { cursor ->
                    if (!cursor.moveToFirst()) return@use null
                    LoopTrackRecord(
                        songHash = cursor.getString(0),
                        songName = cursor.getString(1),
                        durationMs = cursor.getLong(2),
                        sampleRate = cursor.getInt(3),
                        recStartPtsUs = cursor.getLong(4),
                        candidates = LoopCandidate.listFromJson(cursor.getString(5)),
                        selectedIdx = cursor.getInt(6),
                        updatedAt = cursor.getLong(7),
                        skipSeamless = cursor.getInt(8) != 0
                    )
                }
            }.onFailure {
                log.warn("seamless db query failed: ${it.message}")
            }.getOrNull()
        }
    }

    fun upsertTrack(record: LoopTrackRecord): Boolean {
        val database = getDb() ?: return false
        return synchronized(lock) {
            runCatching {
                val values = ContentValues().apply {
                    put("song_hash", record.songHash)
                    put("song_name", record.songName)
                    put("duration_ms", record.durationMs)
                    put("sample_rate", record.sampleRate)
                    put("rec_start_pts_us", record.recStartPtsUs)
                    put("candidates_json", LoopCandidate.listToJson(record.candidates))
                    put("selected_idx", record.selectedIdx)
                    put("updated_at", record.updatedAt)
                    put("skip_seamless", if (record.skipSeamless) 1 else 0)
                }
                database.insertWithOnConflict(
                    TABLE_TRACKS,
                    null,
                    values,
                    SQLiteDatabase.CONFLICT_REPLACE
                )
                true
            }.onFailure {
                log.warn("seamless db upsert failed: ${it.message}")
            }.getOrDefault(false)
        }
    }

    fun updateSelectedIndex(songHash: String, selectedIdx: Int): Boolean {
        val database = getDb() ?: return false
        return synchronized(lock) {
            runCatching {
                val values = ContentValues().apply {
                    put("selected_idx", selectedIdx)
                    put("updated_at", System.currentTimeMillis())
                }
                database.update(TABLE_TRACKS, values, "song_hash = ?", arrayOf(songHash)) > 0
            }.onFailure {
                log.warn("seamless db updateSelectedIndex failed: ${it.message}")
            }.getOrDefault(false)
        }
    }

    fun updateTrackSkip(songHash: String, skip: Boolean): Boolean {
        val database = getDb() ?: return false
        return synchronized(lock) {
            runCatching {
                val values = ContentValues().apply {
                    put("skip_seamless", if (skip) 1 else 0)
                    put("updated_at", System.currentTimeMillis())
                }
                database.update(TABLE_TRACKS, values, "song_hash = ?", arrayOf(songHash)) > 0
            }.onFailure {
                log.warn("seamless db updateTrackSkip failed: ${it.message}")
            }.getOrDefault(false)
        }
    }

    fun deleteTrack(songHash: String): Boolean {
        val database = getDb() ?: return false
        return synchronized(lock) {
            runCatching {
                database.delete(TABLE_TRACKS, "song_hash = ?", arrayOf(songHash)) > 0
            }.onFailure {
                log.warn("seamless db delete failed: ${it.message}")
            }.getOrDefault(false)
        }
    }

    fun close() {
        synchronized(lock) {
            runCatching { db?.close() }
            db = null
        }
    }
}
