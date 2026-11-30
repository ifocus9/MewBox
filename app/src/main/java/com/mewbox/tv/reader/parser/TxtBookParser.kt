package com.mewbox.tv.reader.parser

import com.mewbox.tv.bean.BookFormat
import com.mewbox.tv.bean.ChapterContent
import com.mewbox.tv.bean.ChapterIndex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import javax.inject.Inject
import javax.inject.Singleton

/**
 * TXT 本地书籍解析器：
 * - 自动探测 UTF-8 / UTF-16LE / UTF-16BE / GB18030(GBK/GB2312) 编码
 * - 流式逐行记录字节偏移分章（无章节大文本按约 18KB 换行边界自动分段，防 OOM）
 * - 阅读时通过 RandomAccessFile 按需读取单章
 */
@Singleton
class TxtBookParser @Inject constructor() : BookParser {

    override fun supports(format: BookFormat): Boolean = format == BookFormat.TXT

    override suspend fun parseIndex(
        bookDir: File,
        sourceFile: File,
        fallbackTitle: String,
    ): ParsedBookResult = withContext(Dispatchers.IO) {
        val detection = detectCharset(sourceFile)
        File(bookDir, CHARSET_FILE_NAME).writeText(detection.charset.name(), StandardCharsets.UTF_8)

        val chapters = scanChapters(sourceFile, detection.charset, detection.bomBytes)
        Timber.i(
            "TXT 解析完成: title=%s, charset=%s, chapters=%d, size=%d",
            fallbackTitle,
            detection.charset.name(),
            chapters.size,
            sourceFile.length(),
        )
        ParsedBookResult(
            title = fallbackTitle.ifBlank { sourceFile.nameWithoutExtension },
            chapters = chapters,
        )
    }

    override suspend fun loadChapter(
        bookDir: File,
        sourceFile: File,
        chapter: ChapterIndex,
    ): ChapterContent = withContext(Dispatchers.IO) {
        val charset = readCachedCharset(bookDir, sourceFile)
        val length = (chapter.endOffset - chapter.startOffset).coerceAtLeast(0L).toInt()
        if (length == 0) {
            return@withContext ChapterContent(chapter.index, chapter.title, emptyList())
        }

        val bytes = ByteArray(length)
        RandomAccessFile(sourceFile, "r").use { raf ->
            raf.seek(chapter.startOffset)
            raf.readFully(bytes)
        }

        val rawText = String(bytes, charset)
        val rawLines = rawText.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val paragraphs = ArrayList<String>(rawLines.size)
        rawLines.forEachIndexed { idx, line ->
            val cleaned = ReaderTextCleaner.cleanParagraph(line)
            if (cleaned.isEmpty()) return@forEachIndexed
            // 首行若与章节标题完全一致，避免正文顶部重复显示两遍标题
            if (idx == 0 && paragraphs.isEmpty() && cleaned == chapter.title.trim()) {
                return@forEachIndexed
            }
            paragraphs.add(cleaned)
        }

        ChapterContent(
            chapterIndex = chapter.index,
            title = chapter.title,
            paragraphs = paragraphs,
        )
    }

    private fun readCachedCharset(bookDir: File, sourceFile: File): Charset {
        val cached = File(bookDir, CHARSET_FILE_NAME)
        if (cached.exists()) {
            val name = runCatching { cached.readText(StandardCharsets.UTF_8).trim() }.getOrNull()
            if (!name.isNullOrBlank()) {
                runCatching { return Charset.forName(name) }
            }
        }
        return detectCharset(sourceFile).charset
    }

    internal data class CharsetDetection(
        val charset: Charset,
        val bomBytes: Int,
    )

    internal fun detectCharset(file: File): CharsetDetection {
        val sampleSize = minOf(file.length(), 64L * 1024L).toInt()
        if (sampleSize <= 0) return CharsetDetection(StandardCharsets.UTF_8, 0)
        val sample = ByteArray(sampleSize)
        FileInputStream(file).use { input ->
            var read = 0
            while (read < sampleSize) {
                val n = input.read(sample, read, sampleSize - read)
                if (n <= 0) break
                read += n
            }
        }
        return detectCharsetFromBytes(sample)
    }

    internal fun detectCharsetFromBytes(sample: ByteArray): CharsetDetection {
        if (sample.size >= 3 &&
            sample[0] == 0xEF.toByte() &&
            sample[1] == 0xBB.toByte() &&
            sample[2] == 0xBF.toByte()
        ) {
            return CharsetDetection(StandardCharsets.UTF_8, 3)
        }
        if (sample.size >= 2) {
            if (sample[0] == 0xFF.toByte() && sample[1] == 0xFE.toByte()) {
                return CharsetDetection(StandardCharsets.UTF_16LE, 2)
            }
            if (sample[0] == 0xFE.toByte() && sample[1] == 0xFF.toByte()) {
                return CharsetDetection(StandardCharsets.UTF_16BE, 2)
            }
        }

        // 截断末尾可能不完整的多字节 UTF-8 序列再做严格校验
        val safeLen = trimIncompleteUtf8Tail(sample)
        val decoder = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        val isValidUtf8 = runCatching {
            decoder.decode(ByteBuffer.wrap(sample, 0, safeLen))
            true
        }.getOrDefault(false)

        return if (isValidUtf8) {
            CharsetDetection(StandardCharsets.UTF_8, 0)
        } else {
            CharsetDetection(Charset.forName("GB18030"), 0)
        }
    }

    private fun trimIncompleteUtf8Tail(bytes: ByteArray): Int {
        var len = bytes.size
        var checked = 0
        while (len > 0 && checked < 4) {
            val b = bytes[len - 1].toInt() and 0xFF
            if (b < 0x80) break
            len--
            checked++
            if ((b and 0xC0) == 0xC0) break
        }
        return if (len <= 0) bytes.size else len
    }

    private fun scanChapters(
        file: File,
        charset: Charset,
        bomBytes: Int,
    ): List<ChapterIndex> {
        val totalLength = file.length()
        if (totalLength <= bomBytes) {
            return listOf(ChapterIndex(0, "正文", bomBytes.toLong(), totalLength))
        }

        val isUtf16 = charset == StandardCharsets.UTF_16LE || charset == StandardCharsets.UTF_16BE
        val matched = ArrayList<Pair<Long, String>>()

        BufferedInputStream(FileInputStream(file), 64 * 1024).use { input ->
            if (bomBytes > 0) {
                input.skip(bomBytes.toLong())
            }
            var offset = bomBytes.toLong()
            val lineBuf = ByteArrayOutputStream(256)

            // UTF-16 与单字节/UTF-8 分别按换行字节扫描，保证偏移精准
            if (!isUtf16) {
                var lastOffset = offset
                var b = input.read()
                while (b != -1) {
                    offset++
                    if (b == '\n'.code) {
                        val lineBytes = lineBuf.toByteArray()
                        val lineText = String(lineBytes, charset)
                            .trim('\r', '\n', ' ', '\t', '\u3000')
                        lineBuf.reset()
                        if (lineText.isNotEmpty() && lineText.length <= MAX_CHAPTER_TITLE_LEN && isChapterHeading(lineText)) {
                            matched.add(lastOffset to lineText)
                        }
                        lastOffset = offset
                    } else {
                        if (lineBuf.size() < 512) {
                            lineBuf.write(b)
                        }
                    }
                    b = input.read()
                }
                if (lineBuf.size() > 0) {
                    val lineText = String(lineBuf.toByteArray(), charset)
                        .trim('\r', '\n', ' ', '\t', '\u3000')
                    if (lineText.isNotEmpty() && lineText.length <= MAX_CHAPTER_TITLE_LEN && isChapterHeading(lineText)) {
                        matched.add(lastOffset to lineText)
                    }
                }
            } else {
                // UTF-16 双字节按字符扫描
                val isLe = charset == StandardCharsets.UTF_16LE
                var lastOffset = offset
                while (true) {
                    val b1 = input.read()
                    val b2 = input.read()
                    if (b1 == -1 || b2 == -1) break
                    offset += 2
                    val codeUnit = if (isLe) (b1 or (b2 shl 8)) else ((b1 shl 8) or b2)
                    if (codeUnit == '\n'.code) {
                        val lineText = String(lineBuf.toByteArray(), charset)
                            .trim('\r', '\n', ' ', '\t', '\u3000')
                        lineBuf.reset()
                        if (lineText.isNotEmpty() && lineText.length <= MAX_CHAPTER_TITLE_LEN && isChapterHeading(lineText)) {
                            matched.add(lastOffset to lineText)
                        }
                        lastOffset = offset
                    } else {
                        if (lineBuf.size() < 1024) {
                            lineBuf.write(b1)
                            lineBuf.write(b2)
                        }
                    }
                }
            }
        }

        if (matched.isEmpty()) {
            return splitByChunkSize(file, bomBytes.toLong(), totalLength, isUtf16)
        }

        val chapters = ArrayList<ChapterIndex>(matched.size + 1)
        // 第一章前若有超过 200 字节的前言/简介内容，自动切出「序言」
        val firstStart = matched.first().first
        if (firstStart - bomBytes > 200L) {
            chapters.add(
                ChapterIndex(
                    index = 0,
                    title = "序言",
                    startOffset = bomBytes.toLong(),
                    endOffset = firstStart,
                ),
            )
        }

        for (i in matched.indices) {
            val start = if (i == 0 && chapters.isEmpty()) bomBytes.toLong() else matched[i].first
            val end = if (i + 1 < matched.size) matched[i + 1].first else totalLength
            chapters.add(
                ChapterIndex(
                    index = chapters.size,
                    title = matched[i].second,
                    startOffset = start,
                    endOffset = end,
                ),
            )
        }
        return chapters
    }

    private fun splitByChunkSize(
        file: File,
        startPos: Long,
        totalLength: Long,
        isUtf16: Boolean,
    ): List<ChapterIndex> {
        val result = ArrayList<ChapterIndex>()
        val step = if (isUtf16) CHUNK_SIZE_BYTES * 2 else CHUNK_SIZE_BYTES
        RandomAccessFile(file, "r").use { raf ->
            var cursor = startPos
            while (cursor < totalLength) {
                var end = (cursor + step).coerceAtMost(totalLength)
                if (end < totalLength && !isUtf16) {
                    // 尽量对齐到换行符，避免把一行汉字从中间腰斩
                    raf.seek(end)
                    var probe = 0
                    while (end < totalLength && probe < 1024) {
                        val b = raf.read()
                        end++
                        probe++
                        if (b == '\n'.code || b == -1) break
                    }
                }
                if (isUtf16 && (end - cursor) % 2L != 0L) {
                    end = (end - 1).coerceAtLeast(cursor)
                }
                val idx = result.size
                result.add(
                    ChapterIndex(
                        index = idx,
                        title = "第 ${idx + 1} 节",
                        startOffset = cursor,
                        endOffset = end,
                    ),
                )
                cursor = end
            }
        }
        return result.ifEmpty { listOf(ChapterIndex(0, "正文", startPos, totalLength)) }
    }

    internal fun isChapterHeading(line: String): Boolean {
        return CHAPTER_REGEXES.any { it.matches(line) }
    }

    companion object {
        private const val CHARSET_FILE_NAME = "charset.txt"
        private const val MAX_CHAPTER_TITLE_LEN = 50
        private const val CHUNK_SIZE_BYTES = 18_000L

        private val CHAPTER_REGEXES = listOf(
            Regex("^第[零一二三四五六七八九十百千万两0-9]+[章回节卷集部篇](?:\\s+.*|：.*|:.*|、.*|$)"),
            Regex("^(?:Chapter|CHAPTER|chapter)\\s+[0-9IVX]+(?:[\\s:：.\\-].*|$)"),
            Regex("^(?:序章|序言|楔子|引子|前言|后记|尾声|番外)(?:[\\s:：].*|$)"),
            Regex("^[【\\[](?:第[零一二三四五六七八九十百千万两0-9]+[章回节卷]|番外).*"),
        )
    }
}
