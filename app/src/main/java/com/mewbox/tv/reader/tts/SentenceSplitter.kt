package com.mewbox.tv.reader.tts

import com.mewbox.tv.bean.ReaderImageToken
import com.mewbox.tv.bean.TtsSentence

/**
 * 中文小说智能分句器：
 * - 自动过滤装饰分隔线（如 ==== / ---- / ****）
 * - 按中英文终结标点断句，并向后吸收紧邻右引号/右括号，避免下句以右引号开头
 * - 超长句按逗号/顿号二次切分
 * - 标记是否处于引号对话内，支持旁白/对话双音色
 */
object SentenceSplitter {

    private const val MAX_SENTENCE_CHARS = 120
    private val DECORATIVE_LINE_REGEX = Regex("^[-=*~_—·•.。\\s]{3,}$")
    private val SENTENCE_END_CHARS = setOf('。', '！', '？', '!', '?', '；', ';', '…')
    private val TRAILING_ABSORB_CHARS = setOf('”', '’', '』', '」', '》', '）', ')', '】', ']', '"', '\'')
    private val SECONDARY_SPLIT_CHARS = setOf('，', ',', '、', '：', ':')
    private val SPEAKABLE_CHAR_REGEX = Regex("[\\p{L}\\p{N}\\u4e00-\\u9fff]")

    fun splitChapter(paragraphs: List<String>): List<TtsSentence> {
        val result = ArrayList<TtsSentence>(paragraphs.size * 2)
        paragraphs.forEachIndexed { pIdx, rawParagraph ->
            if (rawParagraph.isBlank() ||
                ReaderImageToken.isImage(rawParagraph) ||
                DECORATIVE_LINE_REGEX.matches(rawParagraph.trim())
            ) {
                return@forEachIndexed
            }
            val segments = splitParagraph(rawParagraph)
            for (seg in segments) {
                val text = rawParagraph.substring(seg.first, seg.second).trim()
                if (text.isEmpty() || !SPEAKABLE_CHAR_REGEX.containsMatchIn(text)) continue
                result.add(
                    TtsSentence(
                        index = result.size,
                        paragraphIndex = pIdx,
                        startInParagraph = seg.first,
                        endInParagraph = seg.second,
                        text = text,
                        isDialog = isDialogSentence(text),
                    ),
                )
            }
        }
        return result
    }

    private fun splitParagraph(paragraph: String): List<Pair<Int, Int>> {
        val primary = ArrayList<Pair<Int, Int>>()
        var start = 0
        var i = 0
        val len = paragraph.length
        while (i < len) {
            val ch = paragraph[i]
            if (ch in SENTENCE_END_CHARS) {
                // 吞并连续的句末标点（如 ？！ 或 ……）
                while (i + 1 < len && paragraph[i + 1] in SENTENCE_END_CHARS) {
                    i++
                }
                // 吸收紧邻的后置引号与括号
                while (i + 1 < len && paragraph[i + 1] in TRAILING_ABSORB_CHARS) {
                    i++
                }
                val end = i + 1
                if (end > start) {
                    primary.add(start to end)
                }
                start = end
            }
            i++
        }
        if (start < len) {
            primary.add(start to len)
        }

        // 超长句按逗号/顿号做二次切分
        val finalSegments = ArrayList<Pair<Int, Int>>(primary.size)
        for ((segStart, segEnd) in primary) {
            if (segEnd - segStart <= MAX_SENTENCE_CHARS) {
                finalSegments.add(segStart to segEnd)
            } else {
                splitLongSegment(paragraph, segStart, segEnd, finalSegments)
            }
        }
        return finalSegments
    }

    private fun splitLongSegment(
        paragraph: String,
        segStart: Int,
        segEnd: Int,
        out: MutableList<Pair<Int, Int>>,
    ) {
        var cursor = segStart
        while (segEnd - cursor > MAX_SENTENCE_CHARS) {
            val upper = (cursor + MAX_SENTENCE_CHARS).coerceAtMost(segEnd)
            var splitPos = -1
            for (pos in upper downTo (cursor + 24)) {
                if (pos < segEnd && paragraph[pos] in SECONDARY_SPLIT_CHARS) {
                    splitPos = pos + 1
                    break
                }
            }
            if (splitPos <= cursor) {
                splitPos = upper
            }
            out.add(cursor to splitPos)
            cursor = splitPos
        }
        if (cursor < segEnd) {
            out.add(cursor to segEnd)
        }
    }

    private fun isDialogSentence(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.length < 2) return false
        val first = trimmed.first()
        val last = trimmed.last()
        return (first == '“' && last == '”') ||
            (first == '「' && last == '」') ||
            (first == '『' && last == '』') ||
            (first == '"' && last == '"')
    }
}
