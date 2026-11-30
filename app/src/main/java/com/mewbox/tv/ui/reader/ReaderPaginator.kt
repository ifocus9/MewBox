package com.mewbox.tv.ui.reader

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Constraints
import com.mewbox.tv.bean.ReaderImageToken
import kotlin.math.ceil

/** 某一段落在单页中的字符区间切片 */
data class ParagraphSlice(
    val paragraphIndex: Int,
    /** 原段落内的起始字符偏移（含） */
    val startChar: Int,
    /** 原段落内的结束字符偏移（不含） */
    val endChar: Int,
    /** 是否为该段落的第一个切片（仅首切片展示段首两字缩进） */
    val isFirstSlice: Boolean,
    val text: String,
    /** 该切片首字相对于本章开头（不含标题）的全局字符偏移 */
    val chapterCharOffset: Int,
    /** 若为内嵌图片段落，则为本地图片路径 */
    val imagePath: String? = null,
)

/** 测算出的单页内容 */
data class ReaderPage(
    val pageIndex: Int,
    val showChapterTitle: Boolean,
    val slices: List<ParagraphSlice>,
    val startCharOffset: Int,
    val endCharOffset: Int,
)

/**
 * 基于 Compose TextMeasurer 的章节分页测算器
 */
object ReaderPaginator {
    const val PARAGRAPH_INDENT = "\u3000\u3000"

    fun paginate(
        title: String,
        paragraphs: List<String>,
        textMeasurer: TextMeasurer,
        viewportWidthPx: Int,
        viewportHeightPx: Int,
        bodyStyle: TextStyle,
        titleStyle: TextStyle,
        paragraphSpacingPx: Float,
        titleBottomSpacingPx: Float,
        imageAspectProvider: (String) -> Float? = { null },
    ): List<ReaderPage> {
        if (viewportWidthPx <= 40 || viewportHeightPx <= 40) {
            return listOf(ReaderPage(0, true, emptyList(), 0, 0))
        }
        val constraints = Constraints(maxWidth = viewportWidthPx)
        val pages = ArrayList<ReaderPage>()
        val currentSlices = ArrayList<ParagraphSlice>()

        var showTitleOnCurrentPage = true
        var remainingHeight = viewportHeightPx.toFloat()

        // 计算章节标题占用高度
        if (title.isNotBlank()) {
            val titleLayout = textMeasurer.measure(
                text = AnnotatedString(title),
                style = titleStyle,
                constraints = constraints,
            )
            val titleHeight = titleLayout.size.height + titleBottomSpacingPx
            if (titleHeight < remainingHeight) {
                remainingHeight -= titleHeight
            }
        }

        // 计算各段在本章中的起始全局偏移
        val paragraphGlobalOffsets = IntArray(paragraphs.size)
        var accOffset = 0
        for (i in paragraphs.indices) {
            paragraphGlobalOffsets[i] = accOffset
            accOffset += paragraphs[i].length + 1
        }

        fun flushPage() {
            val start = currentSlices.firstOrNull()?.chapterCharOffset ?: 0
            val last = currentSlices.lastOrNull()
            val end = if (last != null) {
                paragraphGlobalOffsets[last.paragraphIndex] + last.endChar
            } else {
                start
            }
            pages.add(
                ReaderPage(
                    pageIndex = pages.size,
                    showChapterTitle = showTitleOnCurrentPage,
                    slices = currentSlices.toList(),
                    startCharOffset = start,
                    endCharOffset = end,
                ),
            )
            currentSlices.clear()
            showTitleOnCurrentPage = false
            remainingHeight = viewportHeightPx.toFloat()
        }

        for (pIdx in paragraphs.indices) {
            val raw = paragraphs[pIdx]
            if (raw.isEmpty()) continue
            val imgPath = ReaderImageToken.decode(raw)
            if (imgPath != null) {
                val aspect = imageAspectProvider(imgPath)?.takeIf { it > 0.05f } ?: 1.33f
                val desiredHeight = (viewportWidthPx / aspect).coerceAtMost(viewportHeightPx * 0.85f)
                if (desiredHeight > remainingHeight && (currentSlices.isNotEmpty() || showTitleOnCurrentPage)) {
                    flushPage()
                }
                currentSlices.add(
                    ParagraphSlice(
                        paragraphIndex = pIdx,
                        startChar = 0,
                        endChar = raw.length,
                        isFirstSlice = true,
                        text = raw,
                        chapterCharOffset = paragraphGlobalOffsets[pIdx],
                        imagePath = imgPath,
                    ),
                )
                remainingHeight -= (desiredHeight + paragraphSpacingPx)
                if (remainingHeight < ceil(bodyStyle.lineHeight.value).coerceAtLeast(24f)) {
                    flushPage()
                }
                continue
            }
            var cursor = 0
            while (cursor < raw.length) {
                val isFirst = cursor == 0
                val remainingRaw = raw.substring(cursor)
                val prefix = if (isFirst) PARAGRAPH_INDENT else ""
                val displayText = prefix + remainingRaw
                val layout = textMeasurer.measure(
                    text = AnnotatedString(displayText),
                    style = bodyStyle,
                    constraints = constraints,
                )

                var fitEndLine = -1
                for (line in 0 until layout.lineCount) {
                    val lineBottom = layout.getLineBottom(line)
                    if (lineBottom <= remainingHeight) {
                        fitEndLine = line
                    } else {
                        break
                    }
                }

                if (fitEndLine < 0) {
                    // 当前页连这一段的第一行都放不下
                    if (currentSlices.isNotEmpty() || showTitleOnCurrentPage) {
                        flushPage()
                        continue
                    } else {
                        // 极端情况：单行高度就大于视口，强制放一行防死循环
                        fitEndLine = 0
                    }
                }

                val sliceDisplayEnd = layout.getLineEnd(fitEndLine, visibleEnd = false)
                val sliceRawLen = (sliceDisplayEnd - prefix.length).coerceAtLeast(1)
                val nextCursor = (cursor + sliceRawLen).coerceAtMost(raw.length)
                val rawSliceText = raw.substring(cursor, nextCursor)

                val usedHeight = layout.getLineBottom(fitEndLine)
                val isParagraphComplete = nextCursor >= raw.length
                val spacingAfter = if (isParagraphComplete) paragraphSpacingPx else 0f

                currentSlices.add(
                    ParagraphSlice(
                        paragraphIndex = pIdx,
                        startChar = cursor,
                        endChar = nextCursor,
                        isFirstSlice = isFirst,
                        text = rawSliceText,
                        chapterCharOffset = paragraphGlobalOffsets[pIdx] + cursor,
                    ),
                )
                remainingHeight -= (usedHeight + spacingAfter)
                cursor = nextCursor

                if (!isParagraphComplete || remainingHeight < ceil(bodyStyle.lineHeight.value).coerceAtLeast(24f)) {
                    flushPage()
                }
            }
        }

        if (currentSlices.isNotEmpty() || pages.isEmpty()) {
            flushPage()
        }
        return pages
    }
}
