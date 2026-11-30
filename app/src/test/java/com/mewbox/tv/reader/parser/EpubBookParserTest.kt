package com.mewbox.tv.reader.parser

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class EpubBookParserTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val parser = EpubBookParser()

    @Test
    fun `parses metadata cover ncx toc and strips html tags`() = runTest {
        val bookDir = tempFolder.newFolder("epub_test")
        val epubFile = File(bookDir, "sample.epub")

        ZipOutputStream(epubFile.outputStream()).use { zos ->
            fun addText(name: String, content: String) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(content.toByteArray(StandardCharsets.UTF_8))
                zos.closeEntry()
            }

            addText(
                "META-INF/container.xml",
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                  <rootfiles>
                    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
                  </rootfiles>
                </container>
                """.trimIndent(),
            )
            addText(
                "OEBPS/content.opf",
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <package xmlns="http://www.idpf.org/2007/opf" version="2.0">
                  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                    <dc:title>星海漫游</dc:title>
                    <dc:creator>测试作者</dc:creator>
                    <meta name="cover" content="cover-img"/>
                  </metadata>
                  <manifest>
                    <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
                    <item id="cover-img" href="images/cover.jpg" media-type="image/jpeg"/>
                    <item id="ch1" href="text/ch1.xhtml" media-type="application/xhtml+xml"/>
                    <item id="ch2" href="text/ch2.xhtml" media-type="application/xhtml+xml"/>
                  </manifest>
                  <spine toc="ncx">
                    <itemref idref="ch1"/>
                    <itemref idref="ch2"/>
                  </spine>
                </package>
                """.trimIndent(),
            )
            addText(
                "OEBPS/toc.ncx",
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1">
                  <navMap>
                    <navPoint id="n1"><navLabel><text>启程</text></navLabel><content src="text/ch1.xhtml"/></navPoint>
                    <navPoint id="n2"><navLabel><text>抵达</text></navLabel><content src="text/ch2.xhtml#part1"/></navPoint>
                  </navMap>
                </ncx>
                """.trimIndent(),
            )
            zos.putNextEntry(ZipEntry("OEBPS/images/cover.jpg"))
            zos.write(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()))
            zos.closeEntry()

            addText(
                "OEBPS/text/ch1.xhtml",
                """
                <html><head><title>启程</title><style>p{color:red}</style></head>
                <body><h1>启程</h1><p>　　夜幕降临，&ldquo;飞船&rdquo;准备起飞。</p><p>第二段内容&amp;测试。</p></body></html>
                """.trimIndent(),
            )
            addText(
                "OEBPS/text/ch2.xhtml",
                """<html><body><p>抵达目的地。</p></body></html>""",
            )
        }

        val result = parser.parseIndex(bookDir, epubFile, "fallback")
        assertEquals("星海漫游", result.title)
        assertEquals("测试作者", result.author)
        assertTrue(File(result.coverPath).exists())
        assertEquals(listOf("启程", "抵达"), result.chapters.map { it.title })

        val ch1 = parser.loadChapter(bookDir, epubFile, result.chapters[0])
        assertEquals(listOf("夜幕降临，“飞船”准备起飞。", "第二段内容&测试。"), ch1.paragraphs)
    }
}
