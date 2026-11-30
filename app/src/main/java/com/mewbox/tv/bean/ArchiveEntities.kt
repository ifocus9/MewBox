package com.mewbox.tv.bean

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable

/**
 * 个人永久观影档案：独立于运行态 `history`，不绑定 configId / siteKey / vodId。
 */
@Serializable
@Entity(
    tableName = "watch_record",
    indices = [
        Index(value = ["lastWatchedAt"], name = "idx_watch_last_at"),
        Index(value = ["status"], name = "idx_watch_status"),
    ],
)
data class WatchRecordEntity(
    /** 跨设备自然主键：优先 `tmdb:<movie|tv>:<tmdbId>`；无 TMDB 匹配时退化为 `title:<normalizedTitle>` */
    @PrimaryKey val id: String,
    val title: String,
    val year: String = "",
    /** `"movie"` / `"tv"` / `"unknown"` */
    val mediaType: String = MEDIA_TYPE_UNKNOWN,
    val posterUrl: String = "",
    val tmdbId: Int? = null,
    /** `"watching"` / `"watched"` */
    val status: String = STATUS_WATCHING,
    val lastEpisodeName: String = "",
    val lastEpisodeIndex: Int = 0,
    val totalEpisodes: Int = 0,
    val progress: Float = 0f,
    val watchCount: Int = 1,
    val totalWatchedSeconds: Long = 0L,
    val timezoneId: String = "",
    val firstWatchedAt: Long = 0L,
    val lastWatchedAt: Long = 0L,
    val finishedAt: Long = 0L,
    val updatedAt: Long = 0L,
) {
    companion object {
        const val STATUS_WATCHING = "watching"
        const val STATUS_WATCHED = "watched"
        const val MEDIA_TYPE_MOVIE = "movie"
        const val MEDIA_TYPE_TV = "tv"
        const val MEDIA_TYPE_UNKNOWN = "unknown"
    }
}

/**
 * 个人永久阅读档案：以本地书籍源文件 SHA-256 (`contentHash`) 为跨设备主键，删本地书不影响档案。
 */
@Serializable
@Entity(
    tableName = "reading_record",
    indices = [
        Index(value = ["lastReadAt"], name = "idx_reading_last_at"),
        Index(value = ["status"], name = "idx_reading_status"),
    ],
)
data class ReadingRecordEntity(
    /** 本地书籍源文件 SHA-256（小写十六进制） */
    @PrimaryKey val id: String,
    val title: String,
    val author: String = "",
    /** `"txt"` / `"epub"` */
    val format: String = "txt",
    /** `"reading"` / `"finished"` */
    val status: String = STATUS_READING,
    val chapterCount: Int = 0,
    val lastChapterIndex: Int = 0,
    val lastChapterTitle: String = "",
    val lastCharOffset: Int = 0,
    val lastTtsSentenceIndex: Int = 0,
    val progress: Float = 0f,
    val totalReadSeconds: Long = 0L,
    val timezoneId: String = "",
    val firstReadAt: Long = 0L,
    val lastReadAt: Long = 0L,
    val finishedAt: Long = 0L,
    val updatedAt: Long = 0L,
) {
    companion object {
        const val STATUS_READING = "reading"
        const val STATUS_FINISHED = "finished"
    }
}

/**
 * 软删除墓碑：防止多端同步时已删除记录复活，超过 90 天自动清理。
 */
@Serializable
@Entity(
    tableName = "sync_tombstone",
    primaryKeys = ["entityType", "syncKey"],
)
data class SyncTombstoneEntity(
    /** `"watch"` / `"reading"` / `"history"` */
    val entityType: String,
    val syncKey: String,
    val deletedAt: Long,
) {
    companion object {
        const val TYPE_WATCH = "watch"
        const val TYPE_READING = "reading"
        const val TYPE_HISTORY = "history"
    }
}
