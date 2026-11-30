package com.mewbox.tv.domain.book

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.mewbox.tv.bean.BookEntity
import com.mewbox.tv.bean.BookFormat
import com.mewbox.tv.bean.ChapterContent
import com.mewbox.tv.bean.ChapterIndex
import com.mewbox.tv.bean.ReadingRecordEntity
import com.mewbox.tv.db.BookDao
import com.mewbox.tv.domain.archive.ArchiveRepository
import com.mewbox.tv.domain.sync.SyncCoordinator
import com.mewbox.tv.reader.parser.BookParser
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import timber.log.Timber
import java.io.File
import java.io.InputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

data class BookImportResult(
    val book: BookEntity,
    val restoredFromCloud: Boolean = false,
)

/**
 * 本地书籍仓储：负责 SAF 文件拷贝（同步计算 SHA-256）、章节索引落盘、按章懒加载与 LRU 缓存、
 * 阅读/听书进度镜像至永久档案（云端同哈希进度自动续接）及本地删除（删书保留永久记录）。
 */
@Singleton
class BookRepository internal constructor(
    private val context: Context,
    private val bookDao: BookDao,
    private val parsers: Set<@JvmSuppressWildcards BookParser>,
    private val findReadingByHash: suspend (String) -> ReadingRecordEntity?,
    private val mirrorReadingProgress: suspend (
        book: BookEntity,
        chapterIndex: Int,
        chapterTitle: String,
        charOffset: Int,
        ttsSentenceIndex: Int,
        progress: Float,
        totalChapters: Int,
        deltaReadSeconds: Long,
    ) -> Unit,
    private val scheduleArchiveSync: () -> Unit,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        bookDao: BookDao,
        parsers: Set<@JvmSuppressWildcards BookParser>,
        archiveRepository: ArchiveRepository,
        syncCoordinator: SyncCoordinator,
    ) : this(
        context = context,
        bookDao = bookDao,
        parsers = parsers,
        findReadingByHash = { hash -> archiveRepository.findReadingRecordByHash(hash) },
        mirrorReadingProgress = { book, chapterIndex, chapterTitle, charOffset, ttsIdx, progress, totalChapters, deltaSec ->
            archiveRepository.upsertReadingProgress(
                book = book,
                chapterIndex = chapterIndex,
                chapterTitle = chapterTitle,
                charOffset = charOffset,
                ttsSentenceIndex = ttsIdx,
                progress = progress,
                totalChapters = totalChapters,
                deltaReadSeconds = deltaSec,
            )
        },
        scheduleArchiveSync = { syncCoordinator.scheduleDebouncedSync(includeBackup = false) },
    )

    private val json = Json { ignoreUnknownKeys = true }
    private val booksRootDir: File get() = File(context.filesDir, "books")

    /** 最近 3 章内存 LRU 缓存，key = "$bookId:$chapterIndex" */
    private val chapterCacheMutex = Mutex()
    private val chapterCache = object : LinkedHashMap<String, ChapterContent>(4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ChapterContent>?): Boolean {
            return size > MAX_CACHED_CHAPTERS
        }
    }

    /** 章节目录缓存，key = bookId */
    private val indexCacheMutex = Mutex()
    private val indexCache = HashMap<String, List<ChapterIndex>>()

    fun observeBooks(): Flow<List<BookEntity>> = bookDao.observeAll()

    fun observeBook(bookId: String): Flow<BookEntity?> = bookDao.observeById(bookId)

    suspend fun getBook(bookId: String): BookEntity? = withContext(Dispatchers.IO) {
        bookDao.getById(bookId)
    }

    suspend fun importFromUri(uri: Uri): Result<BookImportResult> = withContext(Dispatchers.IO) {
        val displayName = resolveDisplayName(uri)
        importFromStream(displayName) {
            context.contentResolver.openInputStream(uri)
        }
    }

    internal suspend fun importFromStream(
        displayName: String,
        openStream: () -> InputStream?,
    ): Result<BookImportResult> = withContext(Dispatchers.IO) {
        val format = BookFormat.fromFileName(displayName)
            ?: return@withContext Result.failure(IllegalArgumentException("仅支持导入 TXT 或 EPUB 格式书籍"))
        val parser = parsers.firstOrNull { it.supports(format) }
            ?: return@withContext Result.failure(IllegalStateException("未找到对应格式解析器：${format.label}"))

        val bookId = UUID.randomUUID().toString().replace("-", "")
        val bookDir = File(booksRootDir, bookId)
        try {
            if (!bookDir.exists() && !bookDir.mkdirs()) {
                return@withContext Result.failure(IllegalStateException("无法创建书籍目录"))
            }
            val sourceFile = File(bookDir, "source.${format.extension}")
            val digest = MessageDigest.getInstance("SHA-256")
            openStream()?.use { input ->
                DigestInputStream(input, digest).use { dis ->
                    sourceFile.outputStream().use { out -> dis.copyTo(out) }
                }
            } ?: return@withContext Result.failure(IllegalStateException("无法读取所选文件"))

            if (sourceFile.length() == 0L) {
                bookDir.deleteRecursively()
                return@withContext Result.failure(IllegalArgumentException("所选文件为空"))
            }

            val contentHash = digest.digest().joinToString("") { "%02x".format(it) }
            val fallbackTitle = displayName.substringBeforeLast('.', displayName).ifBlank { "未命名书籍" }
            val parsed = parser.parseIndex(bookDir, sourceFile, fallbackTitle)

            val chaptersFile = File(bookDir, CHAPTERS_FILE_NAME)
            chaptersFile.writeText(json.encodeToString(parsed.chapters))
            if (format == BookFormat.EPUB) {
                runCatching { File(bookDir, TOC_V2_MARKER).writeText("2") }
            }
            indexCacheMutex.withLock { indexCache[bookId] = parsed.chapters }

            val cloudRecord = findReadingByHash(contentHash)
            val now = System.currentTimeMillis()
            val maxChapterIdx = (parsed.chapters.size - 1).coerceAtLeast(0)
            val restoredChapterIndex = cloudRecord?.lastChapterIndex?.coerceIn(0, maxChapterIdx) ?: 0
            val restoredCharOffset = cloudRecord?.lastCharOffset?.coerceAtLeast(0) ?: 0
            val restoredTtsIndex = cloudRecord?.lastTtsSentenceIndex?.coerceAtLeast(0) ?: 0
            val restoredProgress = cloudRecord?.progress?.coerceIn(0f, 1f) ?: 0f
            val restored = cloudRecord != null &&
                (restoredChapterIndex > 0 || restoredCharOffset > 0 || restoredTtsIndex > 0 || restoredProgress > 0f)

            val entity = BookEntity(
                id = bookId,
                title = parsed.title.ifBlank { fallbackTitle },
                author = parsed.author.ifBlank { cloudRecord?.author.orEmpty() },
                format = format.storageValue,
                filePath = sourceFile.absolutePath,
                coverPath = parsed.coverPath,
                chapterCount = parsed.chapters.size,
                lastChapterIndex = restoredChapterIndex,
                lastCharOffset = restoredCharOffset,
                lastTtsSentenceIndex = restoredTtsIndex,
                progress = restoredProgress,
                fileSize = sourceFile.length(),
                contentHash = contentHash,
                addedAt = now,
                lastReadAt = cloudRecord?.lastReadAt?.coerceAtLeast(now) ?: now,
            )
            bookDao.upsert(entity)
            Result.success(BookImportResult(book = entity, restoredFromCloud = restored))
        } catch (t: Throwable) {
            Timber.w(t, "导入本地书籍失败: name=%s", displayName)
            bookDir.deleteRecursively()
            Result.failure(t)
        }
    }

    suspend fun getChapters(bookId: String): List<ChapterIndex> = withContext(Dispatchers.IO) {
        val bookDir = File(booksRootDir, bookId)
        val epubSource = File(bookDir, "source.${BookFormat.EPUB.extension}")
        val tocV2Marker = File(bookDir, TOC_V2_MARKER)
        if (epubSource.exists() && !tocV2Marker.exists()) {
            val epubParser = parsers.firstOrNull { it.supports(BookFormat.EPUB) }
            if (epubParser != null) {
                runCatching {
                    val book = bookDao.getById(bookId)
                    val parsed = epubParser.parseIndex(bookDir, epubSource, book?.title.orEmpty())
                    File(bookDir, CHAPTERS_FILE_NAME).writeText(json.encodeToString(parsed.chapters))
                    tocV2Marker.writeText("2")
                    if (book != null && book.chapterCount != parsed.chapters.size) {
                        bookDao.upsert(book.copy(chapterCount = parsed.chapters.size))
                    }
                    indexCacheMutex.withLock { indexCache[bookId] = parsed.chapters }
                    return@withContext parsed.chapters
                }.onFailure { Timber.w(it, "升级 EPUB 目录索引失败: bookId=%s", bookId) }
            }
        }

        indexCacheMutex.withLock {
            indexCache[bookId]?.let { return@withContext it }
        }
        val chaptersFile = File(bookDir, CHAPTERS_FILE_NAME)
        if (!chaptersFile.exists()) return@withContext emptyList()
        val parsed = runCatching {
            json.decodeFromString<List<ChapterIndex>>(chaptersFile.readText())
        }.onFailure { Timber.w(it, "读取章节索引失败: bookId=%s", bookId) }
            .getOrDefault(emptyList())

        indexCacheMutex.withLock { indexCache[bookId] = parsed }
        parsed
    }

    suspend fun loadChapter(book: BookEntity, chapterIndex: Int): ChapterContent = withContext(Dispatchers.IO) {
        val chapters = getChapters(book.id)
        val safeIdx = chapterIndex.coerceIn(0, (chapters.size - 1).coerceAtLeast(0))
        val cacheKey = "${book.id}:$safeIdx"
        chapterCacheMutex.withLock {
            chapterCache[cacheKey]?.let { return@withContext it }
        }

        val chapter = chapters.getOrNull(safeIdx)
            ?: return@withContext ChapterContent(safeIdx, "正文", emptyList())
        val parser = parsers.firstOrNull { it.supports(book.bookFormat) }
            ?: return@withContext ChapterContent(safeIdx, chapter.title, emptyList())

        val sourceFile = File(book.filePath)
        val bookDir = File(booksRootDir, book.id)
        val content = parser.loadChapter(bookDir, sourceFile, chapter)
        chapterCacheMutex.withLock {
            chapterCache[cacheKey] = content
        }
        content
    }

    suspend fun updateProgress(
        bookId: String,
        chapterIndex: Int,
        charOffset: Int,
        ttsSentenceIndex: Int,
        totalChapters: Int,
    ) = withContext(Dispatchers.IO) {
        val safeChapter = chapterIndex.coerceAtLeast(0)
        val safeOffset = charOffset.coerceAtLeast(0)
        val safeTts = ttsSentenceIndex.coerceAtLeast(0)
        val progress = if (totalChapters > 0) {
            ((safeChapter + 1).toFloat() / totalChapters.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }
        bookDao.updateProgress(
            bookId = bookId,
            chapterIndex = safeChapter,
            charOffset = safeOffset,
            ttsSentenceIndex = safeTts,
            progress = progress,
            lastReadAt = System.currentTimeMillis(),
        )
        val book = bookDao.getById(bookId) ?: return@withContext
        if (book.contentHash.isNotBlank()) {
            val chapterTitle = getChapters(bookId).getOrNull(safeChapter)?.title.orEmpty()
            mirrorReadingProgress(
                book,
                safeChapter,
                chapterTitle,
                safeOffset,
                safeTts,
                progress,
                totalChapters.coerceAtLeast(book.chapterCount),
                0L,
            )
        }
    }

    /** 退出阅读器 / 停止听书时刷新累计阅读时长并触发 15 秒防抖同步（仅 archive.json） */
    suspend fun finishReadingSession(bookId: String, deltaReadSeconds: Long) = withContext(Dispatchers.IO) {
        val book = bookDao.getById(bookId)
        if (book != null && book.contentHash.isNotBlank() && deltaReadSeconds > 0L) {
            val chapterTitle = getChapters(bookId).getOrNull(book.lastChapterIndex)?.title.orEmpty()
            mirrorReadingProgress(
                book,
                book.lastChapterIndex,
                chapterTitle,
                book.lastCharOffset,
                book.lastTtsSentenceIndex,
                book.progress,
                book.chapterCount,
                deltaReadSeconds,
            )
        }
        scheduleArchiveSync()
    }

    suspend fun renameBook(bookId: String, newTitle: String) = withContext(Dispatchers.IO) {
        val trimmed = newTitle.trim()
        if (trimmed.isNotEmpty()) {
            bookDao.updateTitle(bookId, trimmed)
        }
    }

    /** 删除本地书架条目与缓存文件，永久阅读档案保留不删 */
    suspend fun deleteBook(bookId: String) = withContext(Dispatchers.IO) {
        bookDao.deleteById(bookId)
        indexCacheMutex.withLock { indexCache.remove(bookId) }
        chapterCacheMutex.withLock {
            val prefix = "$bookId:"
            val keysToRemove = chapterCache.keys.filter { it.startsWith(prefix) }
            keysToRemove.forEach { chapterCache.remove(it) }
        }
        val bookDir = File(booksRootDir, bookId)
        if (bookDir.exists()) {
            bookDir.deleteRecursively()
        }
    }

    private fun resolveDisplayName(uri: Uri): String {
        if ("content".equals(uri.scheme, ignoreCase = true)) {
            runCatching {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                            if (idx >= 0) {
                                val name = cursor.getString(idx)
                                if (!name.isNullOrBlank()) return name
                            }
                        }
                    }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { "book.txt" } ?: "book.txt"
    }

    companion object {
        private const val CHAPTERS_FILE_NAME = "chapters.json"
        private const val TOC_V2_MARKER = ".toc_v2"
        private const val MAX_CACHED_CHAPTERS = 3
    }
}
