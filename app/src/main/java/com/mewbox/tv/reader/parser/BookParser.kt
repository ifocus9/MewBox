package com.mewbox.tv.reader.parser

import com.mewbox.tv.bean.BookFormat
import com.mewbox.tv.bean.ChapterContent
import com.mewbox.tv.bean.ChapterIndex
import java.io.File

/** 书籍索引解析结果 */
data class ParsedBookResult(
    val title: String,
    val author: String = "",
    val coverPath: String = "",
    val chapters: List<ChapterIndex>,
)

/**
 * 本地书籍解析器统一契约（预留扩展接口：TXT / EPUB 及二期 MOBI）
 */
interface BookParser {
    fun supports(format: BookFormat): Boolean

    suspend fun parseIndex(
        bookDir: File,
        sourceFile: File,
        fallbackTitle: String,
    ): ParsedBookResult

    suspend fun loadChapter(
        bookDir: File,
        sourceFile: File,
        chapter: ChapterIndex,
    ): ChapterContent
}

internal object ReaderTextCleaner {
    private val leadingSpacesRegex = Regex("^[\u3000\\s]+")
    private val trailingSpacesRegex = Regex("[\u3000\\s]+$")

    /** 清洗单段文本：去掉原书自带首尾全角/半角空白，由阅读器统一做两字缩进 */
    fun cleanParagraph(raw: String): String {
        return raw
            .replace('\u00A0', ' ')
            .replace(leadingSpacesRegex, "")
            .replace(trailingSpacesRegex, "")
    }
}
