package com.mewbox.tv.domain.archive

import androidx.room.withTransaction
import com.mewbox.tv.api.sync.WebDavConfigRepository
import com.mewbox.tv.api.tmdb.TmdbClient
import com.mewbox.tv.bean.ChapterIndex
import com.mewbox.tv.bean.ReadingRecordEntity
import com.mewbox.tv.bean.SyncKeys
import com.mewbox.tv.bean.WatchRecordEntity
import com.mewbox.tv.db.AppDatabase
import com.mewbox.tv.db.BookDao
import com.mewbox.tv.db.HistoryDao
import com.mewbox.tv.db.ReadingRecordDao
import com.mewbox.tv.db.WatchRecordDao
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import timber.log.Timber
import java.io.File
import java.security.MessageDigest
import java.util.TimeZone
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 存量数据一次性平滑回填器：
 * 升级至 v10 后首次进入业务时在后台幂等执行一次：
 * 1. 为存量 `book` 补齐 `contentHash`（SHA-256）并回填至 `reading_record`；
 * 2. 将存量 `history` 按清洗规范片名去重回填至 `watch_record`。
 */
@Singleton
class LegacyArchiveBackfiller @Inject constructor(
    private val database: AppDatabase,
    private val bookDao: BookDao,
    private val historyDao: HistoryDao,
    private val watchRecordDao: WatchRecordDao,
    private val readingRecordDao: ReadingRecordDao,
    private val webDavConfigRepository: WebDavConfigRepository,
) {
    private val mutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun ensureBackfilled() = mutex.withLock {
        if (webDavConfigRepository.isLegacyBackfilled()) return@withLock
        withContext(Dispatchers.IO) {
            try {
                val tzId = TimeZone.getDefault().id
                val books = bookDao.getAll()
                val histories = historyDao.getAll()
                val existingWatches = watchRecordDao.getAll().associateBy { it.id }.toMutableMap()
                val existingReadings = readingRecordDao.getAll().associateBy { it.id }.toMutableMap()

                val bookHashUpdates = mutableListOf<Pair<String, String>>()
                val readingUpserts = mutableListOf<ReadingRecordEntity>()
                val watchUpserts = mutableListOf<WatchRecordEntity>()

                for (book in books) {
                    val file = File(book.filePath)
                    val hash = book.contentHash.ifBlank {
                        if (file.exists() && file.isFile) sha256File(file) else ""
                    }
                    if (hash.isBlank()) continue
                    if (book.contentHash.isBlank()) {
                        bookHashUpdates.add(book.id to hash)
                    }
                    if (!existingReadings.containsKey(hash)) {
                        val chapters = readBookChapters(file.parentFile)
                        val chapterTitle = chapters.getOrNull(book.lastChapterIndex)?.title.orEmpty()
                        val isFinished = book.chapterCount > 0 &&
                            book.lastChapterIndex >= book.chapterCount - 1 &&
                            book.progress >= 0.98f
                        val record = ReadingRecordEntity(
                            id = hash,
                            title = book.title,
                            author = book.author,
                            format = book.format,
                            status = if (isFinished) ReadingRecordEntity.STATUS_FINISHED else ReadingRecordEntity.STATUS_READING,
                            chapterCount = book.chapterCount,
                            lastChapterIndex = book.lastChapterIndex,
                            lastChapterTitle = chapterTitle,
                            lastCharOffset = book.lastCharOffset,
                            lastTtsSentenceIndex = book.lastTtsSentenceIndex,
                            progress = book.progress,
                            totalReadSeconds = 0L,
                            timezoneId = tzId,
                            firstReadAt = book.addedAt.takeIf { it > 0L } ?: book.lastReadAt,
                            lastReadAt = book.lastReadAt,
                            finishedAt = if (isFinished) book.lastReadAt else 0L,
                            updatedAt = book.lastReadAt.coerceAtLeast(book.addedAt),
                        )
                        existingReadings[hash] = record
                        readingUpserts.add(record)
                    }
                }

                // 按规范片名去重回填存量播放历史（已存在同 title: 主键记录则跳过）
                for (history in histories.sortedByDescending { it.updatedAt }) {
                    val cleaned = TmdbClient.cleanTitle(history.vodName).ifBlank { history.vodName.trim() }
                    if (cleaned.isBlank()) continue
                    val titleId = SyncKeys.watchTitleKey(cleaned)
                    val hasMatchingTitleOrTitleKey = existingWatches.containsKey(titleId) ||
                        existingWatches.values.any {
                            TmdbClient.cleanTitle(it.title).equals(cleaned, ignoreCase = true)
                        }
                    if (hasMatchingTitleOrTitleKey) continue

                    val progress = if (history.duration > 0L) {
                        (history.position.toFloat() / history.duration.toFloat()).coerceIn(0f, 1f)
                    } else {
                        0f
                    }
                    val record = WatchRecordEntity(
                        id = titleId,
                        title = cleaned,
                        year = "",
                        mediaType = WatchRecordEntity.MEDIA_TYPE_UNKNOWN,
                        posterUrl = history.vodPic,
                        tmdbId = null,
                        status = WatchRecordEntity.STATUS_WATCHING,
                        lastEpisodeName = history.episodeName,
                        lastEpisodeIndex = history.episodeIndex.coerceAtLeast(0),
                        totalEpisodes = 0,
                        progress = progress,
                        watchCount = 1,
                        totalWatchedSeconds = (history.position / 1000L).coerceAtLeast(0L),
                        timezoneId = tzId,
                        firstWatchedAt = history.updatedAt,
                        lastWatchedAt = history.updatedAt,
                        finishedAt = 0L,
                        updatedAt = history.updatedAt,
                    )
                    existingWatches[titleId] = record
                    watchUpserts.add(record)
                }

                database.withTransaction {
                    for ((bookId, hash) in bookHashUpdates) {
                        bookDao.updateContentHash(bookId, hash)
                    }
                    if (readingUpserts.isNotEmpty()) {
                        readingRecordDao.upsertAll(readingUpserts)
                    }
                    if (watchUpserts.isNotEmpty()) {
                        watchRecordDao.upsertAll(watchUpserts)
                    }
                }

                if (readingUpserts.isNotEmpty() || watchUpserts.isNotEmpty()) {
                    webDavConfigRepository.markArchiveDirty()
                }
                webDavConfigRepository.markLegacyBackfilled()
                Timber.i(
                    "存量档案回填完成: books=${bookHashUpdates.size}, reading=${readingUpserts.size}, watch=${watchUpserts.size}",
                )
            } catch (e: Exception) {
                Timber.w(e, "存量档案回填失败，将在下次启动重试")
            }
        }
    }

    private fun readBookChapters(bookDir: File?): List<ChapterIndex> {
        if (bookDir == null) return emptyList()
        val chaptersFile = File(bookDir, "chapters.json")
        if (!chaptersFile.exists()) return emptyList()
        return runCatching {
            json.decodeFromString<List<ChapterIndex>>(chaptersFile.readText())
        }.getOrDefault(emptyList())
    }

    companion object {
        fun sha256File(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buf = ByteArray(8192)
                var read = input.read(buf)
                while (read != -1) {
                    digest.update(buf, 0, read)
                    read = input.read(buf)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
