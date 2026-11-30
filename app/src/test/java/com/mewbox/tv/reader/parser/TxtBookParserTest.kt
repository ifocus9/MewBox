package com.mewbox.tv.reader.parser

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

class TxtBookParserTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val parser = TxtBookParser()

    @Test
    fun `detects utf8 and gbk encodings accurately`() = runTest {
        val bookDir = tempFolder.newFolder("book_gbk")
        val gbkFile = File(bookDir, "gbk.txt")
        val content = "第一章 初入江湖\n\u3000\u3000这是中文简体测试内容。\n第二章 风起云涌\n    第二章正文内容。"
        gbkFile.writeBytes(content.toByteArray(Charset.forName("GB18030")))

        val parsed = parser.parseIndex(bookDir, gbkFile, "测试小说")
        assertEquals(2, parsed.chapters.size)
        assertEquals("第一章 初入江湖", parsed.chapters[0].title)
        assertEquals("第二章 风起云涌", parsed.chapters[1].title)

        val ch1 = parser.loadChapter(bookDir, gbkFile, parsed.chapters[0])
        assertEquals(listOf("这是中文简体测试内容。"), ch1.paragraphs)

        val ch2 = parser.loadChapter(bookDir, gbkFile, parsed.chapters[1])
        assertEquals(listOf("第二章正文内容。"), ch2.paragraphs)
    }

    @Test
    fun `splits large chapterless txt into multiple sections`() = runTest {
        val bookDir = tempFolder.newFolder("book_chunk")
        val file = File(bookDir, "plain.txt")
        val sb = StringBuilder()
        repeat(800) { idx ->
            sb.append("这是一段没有章节标题的测试小说正文，用来验证大文件自动分段能力，第").append(idx).append("行。\n")
        }
        file.writeText(sb.toString(), StandardCharsets.UTF_8)

        val parsed = parser.parseIndex(bookDir, file, "长文")
        assertTrue("无章节长文应自动分段", parsed.chapters.size > 1)
        assertEquals("第 1 节", parsed.chapters[0].title)

        val ch0 = parser.loadChapter(bookDir, file, parsed.chapters[0])
        assertTrue(ch0.paragraphs.isNotEmpty())
    }
}
