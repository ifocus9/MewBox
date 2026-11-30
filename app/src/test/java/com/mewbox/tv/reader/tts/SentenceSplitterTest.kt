package com.mewbox.tv.reader.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SentenceSplitterTest {

    @Test
    fun `absorbs closing quotes and flags dialog vs narration`() {
        val paragraphs = listOf(
            "=====",
            "他推门走进屋子。“今天天气真不错！”她笑着回答。",
            "“我们走吧。”",
        )
        val sentences = SentenceSplitter.splitChapter(paragraphs)
        assertEquals(4, sentences.size)

        assertEquals("他推门走进屋子。", sentences[0].text)
        assertEquals(1, sentences[0].paragraphIndex)
        assertFalse(sentences[0].isDialog)

        assertEquals("“今天天气真不错！”", sentences[1].text)
        assertTrue(sentences[1].isDialog)

        assertEquals("她笑着回答。", sentences[2].text)
        assertFalse(sentences[2].isDialog)

        assertEquals("“我们走吧。”", sentences[3].text)
        assertTrue(sentences[3].isDialog)

        // 验证偏移可准确还原原始段落切片
        for (s in sentences) {
            val slice = paragraphs[s.paragraphIndex].substring(s.startInParagraph, s.endInParagraph)
            assertEquals(s.text, slice)
        }
    }

    @Test
    fun `splits overly long sentence at secondary punctuation`() {
        val longPara = "这是一个很长的句子用来测试二次切分能力，" +
            "这里有很多逗号用来保证长度超过一百二十个字以后会被合理切分成多个朗读小句，" +
            "避免一次性送入语音引擎导致超长等待，同时保证阅读器里的高亮和声音节奏完全对齐。" +
            "最后一小段也加进来凑够长度。"
        val sentences = SentenceSplitter.splitChapter(listOf(longPara))
        assertTrue(sentences.size >= 2)
        assertTrue(sentences.all { it.text.length <= 125 })
    }
}
