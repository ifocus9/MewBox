package com.mewbox.tv.reader.parser

import com.mewbox.tv.bean.BookFormat
import com.mewbox.tv.bean.ChapterContent
import com.mewbox.tv.bean.ChapterIndex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.w3c.dom.Document
import org.w3c.dom.Element
import timber.log.Timber
import java.io.File
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import javax.inject.Inject
import javax.inject.Singleton
import javax.xml.parsers.DocumentBuilderFactory

internal data class EpubManifestItem(
    val id: String,
    val resolvedPath: String,
    val mediaType: String,
    val properties: String,
)

/**
 * EPUB 本地书籍解析器（纯 JDK ZipFile + DOM DocumentBuilderFactory，零第三方依赖）：
 * - 读取 container.xml -> content.opf 元数据 / 封面 / spine
 * - 匹配 toc.ncx 或 EPUB3 nav.xhtml 目录标题
 * - 提取单章 XHTML 正文并清洗为段落列表
 */
@Singleton
class EpubBookParser @Inject constructor() : BookParser {

    override fun supports(format: BookFormat): Boolean = format == BookFormat.EPUB

    override suspend fun parseIndex(
        bookDir: File,
        sourceFile: File,
        fallbackTitle: String,
    ): ParsedBookResult = withContext(Dispatchers.IO) {
        ZipFile(sourceFile).use { zip ->
            val opfPath = findOpfPath(zip)
                ?: throw IllegalArgumentException("无效的 EPUB 文件：缺少 OPF 入口")
            val opfDir = opfPath.substringBeforeLast('/', "")
            val opfData = zip.readTextEntry(opfPath)
                ?: throw IllegalArgumentException("无法读取 EPUB 元数据：$opfPath")

            val opf = parseOpf(opfData, opfDir)
            val coverPath = extractCover(zip, opf, bookDir)
            val tocEntries = EpubTocParser.parseTocEntries(zip, opf.tocId, opf.manifest)
                .filter { zip.findEntryFlexible(it.href) != null }

            val chapters = if (tocEntries.isNotEmpty()) {
                EpubTocParser.buildChaptersFromToc(tocEntries)
            } else {
                EpubTocParser.buildChaptersFromSpine(zip, opf.manifest, opf.spineIds)
            }

            val finalChapters = if (chapters.isNotEmpty()) {
                chapters
            } else {
                listOf(ChapterIndex(0, "正文", href = ""))
            }

            Timber.i(
                "EPUB 解析完成: title=%s, author=%s, chapters=%d, hasCover=%b",
                opf.title.ifBlank { fallbackTitle },
                opf.author,
                finalChapters.size,
                coverPath.isNotEmpty(),
            )

            ParsedBookResult(
                title = opf.title.ifBlank { fallbackTitle.ifBlank { sourceFile.nameWithoutExtension } },
                author = opf.author,
                coverPath = coverPath,
                chapters = finalChapters,
            )
        }
    }

    override suspend fun loadChapter(
        bookDir: File,
        sourceFile: File,
        chapter: ChapterIndex,
    ): ChapterContent = withContext(Dispatchers.IO) {
        if (chapter.href.isBlank()) {
            return@withContext ChapterContent(chapter.index, chapter.title, emptyList())
        }
        val chapterDir = chapter.href.substringBeforeLast('/', "")
        val imagesDir = File(bookDir, "images")
        ZipFile(sourceFile).use { zip ->
            val html = (zip.readTextEntry(chapter.href)
                ?: zip.readTextEntry(decodeEpubHref(chapter.href)))
                .orEmpty()
            val paragraphs = extractParagraphsFromHtml(html, chapter.title) { rawSrc ->
                EpubHtmlExtractor.extractChapterImage(zip, chapterDir, rawSrc, imagesDir)
            }
            ChapterContent(
                chapterIndex = chapter.index,
                title = chapter.title,
                paragraphs = paragraphs,
            )
        }
    }

    private data class OpfPackage(
        val title: String,
        val author: String,
        val coverId: String,
        val tocId: String,
        val manifest: Map<String, EpubManifestItem>,
        val spineIds: List<String>,
    )

    private fun findOpfPath(zip: ZipFile): String? {
        val containerXml = zip.readTextEntry("META-INF/container.xml") ?: return null
        val doc = parseEpubXmlDocument(containerXml) ?: return null
        val nodes = doc.getElementsByTagName("*")
        for (i in 0 until nodes.length) {
            val el = nodes.item(i) as? Element ?: continue
            if (el.tagName.localXmlName() == "rootfile") {
                val fullPath = el.getAttribute("full-path")
                if (!fullPath.isNullOrBlank()) return fullPath.trim()
            }
        }
        return null
    }

    private fun parseOpf(opfXml: String, opfDir: String): OpfPackage {
        val doc = parseEpubXmlDocument(opfXml)
            ?: return OpfPackage("", "", "", "", emptyMap(), emptyList())
        var title = ""
        var author = ""
        var coverId = ""
        var tocId = ""
        val manifest = LinkedHashMap<String, EpubManifestItem>()
        val spineIds = ArrayList<String>()

        val nodes = doc.getElementsByTagName("*")
        for (i in 0 until nodes.length) {
            val el = nodes.item(i) as? Element ?: continue
            when (el.tagName.localXmlName()) {
                "title" -> {
                    val text = el.textContent?.trim().orEmpty()
                    if (title.isEmpty() && text.isNotEmpty()) title = text
                }
                "creator" -> {
                    val text = el.textContent?.trim().orEmpty()
                    if (author.isEmpty() && text.isNotEmpty()) author = text
                }
                "meta" -> {
                    val name = el.getAttribute("name").orEmpty()
                    val content = el.getAttribute("content").orEmpty()
                    if (name.equals("cover", ignoreCase = true) && content.isNotBlank()) {
                        coverId = content.trim()
                    }
                }
                "item" -> {
                    val id = el.getAttribute("id").orEmpty()
                    val href = el.getAttribute("href").orEmpty()
                    val mediaType = el.getAttribute("media-type").orEmpty()
                    val properties = el.getAttribute("properties").orEmpty()
                    if (id.isNotBlank() && href.isNotBlank()) {
                        manifest[id] = EpubManifestItem(
                            id = id,
                            resolvedPath = resolveEpubRelativePath(opfDir, decodeEpubHref(href)),
                            mediaType = mediaType,
                            properties = properties,
                        )
                    }
                }
                "spine" -> {
                    tocId = el.getAttribute("toc").orEmpty()
                }
                "itemref" -> {
                    val idRef = el.getAttribute("idref").orEmpty()
                    if (idRef.isNotBlank()) spineIds.add(idRef)
                }
            }
        }

        return OpfPackage(
            title = title,
            author = author,
            coverId = coverId,
            tocId = tocId,
            manifest = manifest,
            spineIds = spineIds,
        )
    }

    private fun extractCover(zip: ZipFile, opf: OpfPackage, bookDir: File): String {
        val coverItem = opf.manifest[opf.coverId]
            ?: opf.manifest.values.firstOrNull {
                it.properties.split(' ').any { prop -> prop.equals("cover-image", ignoreCase = true) }
            }
            ?: opf.manifest.values.firstOrNull {
                it.mediaType.startsWith("image/") &&
                    (it.id.contains("cover", ignoreCase = true) || it.resolvedPath.contains("cover", ignoreCase = true))
            }
            ?: return ""

        val entry = zip.findEntryFlexible(coverItem.resolvedPath) ?: return ""
        val coverFile = File(bookDir, "cover.jpg")
        runCatching {
            zip.getInputStream(entry).use { input ->
                coverFile.outputStream().use { out -> input.copyTo(out) }
            }
            return coverFile.absolutePath
        }.onFailure {
            Timber.w(it, "提取 EPUB 封面失败: %s", coverItem.resolvedPath)
            coverFile.delete()
        }
        return ""
    }

    internal fun extractParagraphsFromHtml(
        html: String,
        chapterTitle: String,
        imageResolver: ((String) -> String?)? = null,
    ): List<String> = EpubHtmlExtractor.extractParagraphsFromHtml(html, chapterTitle, imageResolver)
}

internal fun parseEpubXmlDocument(xml: String): Document? = runCatching {
    val factory = DocumentBuilderFactory.newInstance().apply {
        isNamespaceAware = false
        runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
        runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
    }
    factory.newDocumentBuilder().parse(xml.byteInputStream(StandardCharsets.UTF_8))
}.getOrNull()

internal fun ZipFile.findEntryFlexible(path: String): ZipEntry? =
    getEntry(path) ?: getEntry(path.trimStart('/')) ?: entries().asSequence()
        .firstOrNull { it.name.equals(path, ignoreCase = true) }

internal fun ZipFile.readTextEntry(path: String): String? {
    val entry = findEntryFlexible(path) ?: return null
    return getInputStream(entry).use { input -> input.readBytes().toString(StandardCharsets.UTF_8) }
}

internal fun String.localXmlName(): String = substringAfter(':')

internal fun decodeEpubHref(href: String): String {
    return runCatching {
        URLDecoder.decode(href.replace("+", "%2B"), StandardCharsets.UTF_8.name())
    }.getOrDefault(href)
}

internal fun resolveEpubRelativePath(baseDir: String, relative: String): String {
    val combined = if (baseDir.isBlank()) relative else "$baseDir/$relative"
    val stack = ArrayDeque<String>()
    for (part in combined.split('/')) {
        when (part) {
            "", "." -> Unit
            ".." -> if (stack.isNotEmpty()) stack.removeLast()
            else -> stack.addLast(part)
        }
    }
    return stack.joinToString("/")
}
