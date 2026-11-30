package com.mewbox.tv.reader.parser

import com.mewbox.tv.bean.BookFormat
import com.mewbox.tv.bean.ChapterContent
import com.mewbox.tv.bean.ChapterIndex
import com.mewbox.tv.bean.ReaderImageToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.w3c.dom.Element
import timber.log.Timber
import java.io.File
import java.io.InputStream
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.zip.ZipFile
import javax.inject.Inject
import javax.inject.Singleton
import javax.xml.parsers.DocumentBuilderFactory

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
            val tocEntries = parseTocEntries(zip, opf)
                .filter { zip.findEntryFlexible(it.href) != null }

            val chapters = if (tocEntries.isNotEmpty()) {
                buildChaptersFromToc(tocEntries)
            } else {
                buildChaptersFromSpine(zip, opf)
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
                ?: zip.readTextEntry(decodeHref(chapter.href)))
                .orEmpty()
            val paragraphs = extractParagraphsFromHtml(html, chapter.title) { rawSrc ->
                extractChapterImage(zip, chapterDir, rawSrc, imagesDir)
            }
            ChapterContent(
                chapterIndex = chapter.index,
                title = chapter.title,
                paragraphs = paragraphs,
            )
        }
    }

    private data class TocEntry(
        val title: String,
        val href: String,
        val level: Int,
    )

    private data class ManifestItem(
        val id: String,
        val resolvedPath: String,
        val mediaType: String,
        val properties: String,
    )

    private data class OpfPackage(
        val title: String,
        val author: String,
        val coverId: String,
        val tocId: String,
        val manifest: Map<String, ManifestItem>,
        val spineIds: List<String>,
    )

    private fun parseXmlDocument(xml: String) = runCatching {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = false
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        }
        factory.newDocumentBuilder().parse(xml.byteInputStream(StandardCharsets.UTF_8))
    }.getOrNull()

    private fun findOpfPath(zip: ZipFile): String? {
        val containerXml = zip.readTextEntry("META-INF/container.xml") ?: return null
        val doc = parseXmlDocument(containerXml) ?: return null
        val nodes = doc.getElementsByTagName("*")
        for (i in 0 until nodes.length) {
            val el = nodes.item(i) as? Element ?: continue
            if (el.tagName.localName() == "rootfile") {
                val fullPath = el.getAttribute("full-path")
                if (!fullPath.isNullOrBlank()) return fullPath.trim()
            }
        }
        return null
    }

    private fun parseOpf(opfXml: String, opfDir: String): OpfPackage {
        val doc = parseXmlDocument(opfXml)
            ?: return OpfPackage("", "", "", "", emptyMap(), emptyList())
        var title = ""
        var author = ""
        var coverId = ""
        var tocId = ""
        val manifest = LinkedHashMap<String, ManifestItem>()
        val spineIds = ArrayList<String>()

        val nodes = doc.getElementsByTagName("*")
        for (i in 0 until nodes.length) {
            val el = nodes.item(i) as? Element ?: continue
            when (el.tagName.localName()) {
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
                        manifest[id] = ManifestItem(
                            id = id,
                            resolvedPath = resolveRelativePath(opfDir, decodeHref(href)),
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

    private fun buildChaptersFromToc(tocEntries: List<TocEntry>): List<ChapterIndex> {
        val result = ArrayList<ChapterIndex>(tocEntries.size)
        for (entry in tocEntries) {
            val title = normalizeChapterTitle(entry.title)
            val prev = result.lastOrNull()
            if (prev != null && prev.title == title && prev.href.equals(entry.href, ignoreCase = true)) {
                continue
            }
            result.add(
                ChapterIndex(
                    index = result.size,
                    title = title,
                    href = entry.href,
                    level = entry.level,
                ),
            )
        }
        return result
    }

    private fun buildChaptersFromSpine(zip: ZipFile, opf: OpfPackage): List<ChapterIndex> {
        val result = ArrayList<ChapterIndex>(opf.spineIds.size)
        opf.spineIds.forEachIndexed { idx, idRef ->
            val item = opf.manifest[idRef] ?: return@forEachIndexed
            val entryPath = item.resolvedPath
            val rawTitle = extractTitleFromXhtml(zip.readTextEntry(entryPath)) ?: "第 ${idx + 1} 章"
            val title = normalizeChapterTitle(rawTitle)
            if (title == "封面" && result.lastOrNull()?.title == "封面") {
                return@forEachIndexed
            }
            result.add(
                ChapterIndex(
                    index = result.size,
                    title = title,
                    href = entryPath,
                    level = 0,
                ),
            )
        }
        return result
    }

    private fun normalizeChapterTitle(raw: String): String {
        val trimmed = raw.trim()
        return when (trimmed.lowercase()) {
            "cover", "coverpage", "cover-page" -> "封面"
            "contents", "toc", "table of contents" -> "目录"
            else -> trimmed
        }
    }

    private fun parseTocEntries(zip: ZipFile, opf: OpfPackage): List<TocEntry> {
        val result = ArrayList<TocEntry>()
        val ncxItem = opf.manifest[opf.tocId]
            ?: opf.manifest.values.firstOrNull { it.mediaType.equals("application/x-dtbncx+xml", ignoreCase = true) }
        if (ncxItem != null) {
            val ncxDir = ncxItem.resolvedPath.substringBeforeLast('/', "")
            val ncxXml = zip.readTextEntry(ncxItem.resolvedPath)
            if (!ncxXml.isNullOrBlank()) {
                parseNcx(ncxXml, ncxDir, result)
            }
        }
        if (result.isEmpty()) {
            val navItem = opf.manifest.values.firstOrNull {
                it.properties.split(' ').any { prop -> prop.equals("nav", ignoreCase = true) }
            }
            if (navItem != null) {
                val navDir = navItem.resolvedPath.substringBeforeLast('/', "")
                val navHtml = zip.readTextEntry(navItem.resolvedPath)
                if (!navHtml.isNullOrBlank()) {
                    parseEpub3Nav(navHtml, navDir, result)
                }
            }
        }
        return result
    }

    private fun parseNcx(ncxXml: String, ncxDir: String, out: MutableList<TocEntry>) {
        val doc = parseXmlDocument(ncxXml) ?: return
        val nodes = doc.getElementsByTagName("*")
        for (i in 0 until nodes.length) {
            val el = nodes.item(i) as? Element ?: continue
            if (el.tagName.localName() == "navMap") {
                collectNcxNavPoints(el, level = 0, ncxDir = ncxDir, out = out)
                break
            }
        }
    }

    private fun collectNcxNavPoints(
        parent: Element,
        level: Int,
        ncxDir: String,
        out: MutableList<TocEntry>,
    ) {
        val children = parent.childNodes
        for (i in 0 until children.length) {
            val child = children.item(i) as? Element ?: continue
            if (child.tagName.localName() != "navPoint") continue
            var label = ""
            var src = ""
            val grandChildren = child.childNodes
            for (j in 0 until grandChildren.length) {
                val gc = grandChildren.item(j) as? Element ?: continue
                when (gc.tagName.localName()) {
                    "navLabel" -> label = gc.textContent?.trim().orEmpty()
                    "content" -> src = gc.getAttribute("src").orEmpty().substringBefore('#')
                }
            }
            if (label.isNotBlank() && src.isNotBlank()) {
                val resolved = resolveRelativePath(ncxDir, decodeHref(src))
                out.add(TocEntry(title = label, href = resolved, level = level))
            }
            collectNcxNavPoints(child, level = level + 1, ncxDir = ncxDir, out = out)
        }
    }

    private fun parseEpub3Nav(navHtml: String, navDir: String, out: MutableList<TocEntry>) {
        val doc = parseXmlDocument(navHtml)
        if (doc != null) {
            val navNodes = doc.getElementsByTagName("*")
            var tocNav: Element? = null
            for (i in 0 until navNodes.length) {
                val el = navNodes.item(i) as? Element ?: continue
                if (el.tagName.localName() != "nav") continue
                val typeAttr = el.getAttribute("epub:type").ifBlank { el.getAttribute("type") }
                if (typeAttr.equals("toc", ignoreCase = true)) {
                    tocNav = el
                    break
                }
                if (tocNav == null) tocNav = el
            }
            if (tocNav != null) {
                collectNavList(tocNav, level = 0, navDir = navDir, out = out)
                if (out.isNotEmpty()) return
            }
        }

        val linkRegex = Regex(
            "<a\\b[^>]*href\\s*=\\s*[\"']([^\"']+)[\"'][^>]*>(.*?)</a>",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )
        for (match in linkRegex.findAll(navHtml)) {
            val href = match.groupValues[1].substringBefore('#').trim()
            val label = decodeHtmlEntities(stripAllTags(match.groupValues[2])).trim()
            if (href.isNotBlank() && label.isNotBlank()) {
                val resolved = resolveRelativePath(navDir, decodeHref(href))
                out.add(TocEntry(title = label, href = resolved, level = 0))
            }
        }
    }

    private fun collectNavList(
        element: Element,
        level: Int,
        navDir: String,
        out: MutableList<TocEntry>,
    ) {
        val children = element.childNodes
        for (i in 0 until children.length) {
            val child = children.item(i) as? Element ?: continue
            when (child.tagName.localName()) {
                "ol", "ul" -> {
                    val liNodes = child.childNodes
                    for (j in 0 until liNodes.length) {
                        val li = liNodes.item(j) as? Element ?: continue
                        if (li.tagName.localName() != "li") continue
                        var addedFromLi = false
                        val liChildren = li.childNodes
                        for (k in 0 until liChildren.length) {
                            val item = liChildren.item(k) as? Element ?: continue
                            when (item.tagName.localName()) {
                                "a" -> {
                                    val href = item.getAttribute("href").substringBefore('#').trim()
                                    val label = item.textContent?.trim().orEmpty()
                                    if (href.isNotBlank() && label.isNotBlank()) {
                                        val resolved = resolveRelativePath(navDir, decodeHref(href))
                                        out.add(TocEntry(title = label, href = resolved, level = level))
                                        addedFromLi = true
                                    }
                                }
                                "ol", "ul" -> {
                                    collectNavList(
                                        item,
                                        level = if (addedFromLi) level + 1 else level,
                                        navDir = navDir,
                                        out = out,
                                    )
                                }
                            }
                        }
                    }
                }
                else -> collectNavList(child, level = level, navDir = navDir, out = out)
            }
        }
    }

    private fun extractTitleFromXhtml(html: String?): String? {
        if (html.isNullOrBlank()) return null
        val headingRegex = Regex(
            "<(?:h1|h2|h3|title)\\b[^>]*>(.*?)</(?:h1|h2|h3|title)>",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )
        val raw = headingRegex.find(html)?.groupValues?.getOrNull(1) ?: return null
        val cleaned = decodeHtmlEntities(stripAllTags(raw)).trim()
        return cleaned.takeIf { it.isNotBlank() && it.length <= 60 }
    }

    internal fun extractParagraphsFromHtml(
        html: String,
        chapterTitle: String,
        imageResolver: ((String) -> String?)? = null,
    ): List<String> {
        if (html.isBlank()) return emptyList()
        var text = html
        text = HEAD_REGEX.replace(text, "")
        text = SCRIPT_REGEX.replace(text, "")
        text = STYLE_REGEX.replace(text, "")
        if (imageResolver != null) {
            text = IMG_TAG_REGEX.replace(text) { match ->
                val resolved = imageResolver(match.groupValues[1])
                if (resolved != null) "\n${ReaderImageToken.encode(resolved)}\n" else ""
            }
            text = SVG_IMAGE_TAG_REGEX.replace(text) { match ->
                val resolved = imageResolver(match.groupValues[1])
                if (resolved != null) "\n${ReaderImageToken.encode(resolved)}\n" else ""
            }
        }
        text = BLOCK_BREAK_REGEX.replace(text, "\n")
        text = stripAllTags(text)
        text = decodeHtmlEntities(text)

        val lines = text.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val paragraphs = ArrayList<String>(lines.size)
        lines.forEachIndexed { idx, line ->
            val cleaned = ReaderTextCleaner.cleanParagraph(line)
            if (cleaned.isEmpty()) return@forEachIndexed
            if (idx <= 2 && paragraphs.isEmpty() && cleaned == chapterTitle.trim()) {
                return@forEachIndexed
            }
            paragraphs.add(cleaned)
        }
        return paragraphs
    }

    private fun extractChapterImage(
        zip: ZipFile,
        chapterDir: String,
        rawSrc: String,
        imagesDir: File,
    ): String? {
        val cleanSrc = rawSrc.trim().substringBefore('#').substringBefore('?')
        if (cleanSrc.isBlank() || cleanSrc.startsWith("data:", ignoreCase = true)) return null
        val resolvedZipPath = resolveRelativePath(chapterDir, decodeHref(cleanSrc))
        val entry = zip.findEntryFlexible(resolvedZipPath) ?: return null
        if (!imagesDir.exists()) imagesDir.mkdirs()
        val ext = resolvedZipPath.substringAfterLast('.', "img").take(8)
        val safeName = "${resolvedZipPath.hashCode().toUInt().toString(16)}.$ext"
        val outFile = File(imagesDir, safeName)
        if (!outFile.exists() || outFile.length() == 0L) {
            runCatching {
                zip.getInputStream(entry).use { input ->
                    outFile.outputStream().use { out -> input.copyTo(out) }
                }
            }.onFailure {
                Timber.w(it, "提取 EPUB 章节图片失败: %s", resolvedZipPath)
                outFile.delete()
                return null
            }
        }
        return outFile.absolutePath
    }

    private fun ZipFile.findEntryFlexible(path: String) =
        getEntry(path) ?: getEntry(path.trimStart('/')) ?: entries().asSequence()
            .firstOrNull { it.name.equals(path, ignoreCase = true) }

    private fun ZipFile.readTextEntry(path: String): String? {
        val entry = findEntryFlexible(path) ?: return null
        return getInputStream(entry).use { input -> readUtf8(input) }
    }

    private fun readUtf8(input: InputStream): String =
        input.readBytes().toString(StandardCharsets.UTF_8)

    private fun String.localName(): String = substringAfter(':')

    private fun decodeHref(href: String): String {
        return runCatching {
            URLDecoder.decode(href.replace("+", "%2B"), StandardCharsets.UTF_8.name())
        }.getOrDefault(href)
    }

    private fun resolveRelativePath(baseDir: String, relative: String): String {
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

    private fun stripAllTags(input: String): String = TAG_REGEX.replace(input, "")

    private fun decodeHtmlEntities(input: String): String {
        var out = input
            .replace("&nbsp;", " ")
            .replace("&#160;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&#39;", "'")
            .replace("&ldquo;", "“")
            .replace("&rdquo;", "”")
            .replace("&lsquo;", "‘")
            .replace("&rsquo;", "’")
            .replace("&mdash;", "—")
            .replace("&hellip;", "…")
        out = NUMERIC_ENTITY_REGEX.replace(out) { m ->
            val raw = m.groupValues[1]
            val code = if (raw.startsWith("x", ignoreCase = true)) {
                raw.drop(1).toIntOrNull(16)
            } else {
                raw.toIntOrNull(10)
            }
            if (code != null && code in 1..0xFFFF) code.toChar().toString() else m.value
        }
        return out
    }

    companion object {
        private val HEAD_REGEX = Regex("<head\\b[^>]*>.*?</head>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        private val SCRIPT_REGEX = Regex("<script\\b[^>]*>.*?</script>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        private val STYLE_REGEX = Regex("<style\\b[^>]*>.*?</style>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        private val IMG_TAG_REGEX = Regex(
            "<img\\b[^>]*\\bsrc\\s*=\\s*[\"']([^\"']+)[\"'][^>]*>",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )
        private val SVG_IMAGE_TAG_REGEX = Regex(
            "<image\\b[^>]*\\b(?:xlink:)?href\\s*=\\s*[\"']([^\"']+)[\"'][^>]*>",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )
        private val BLOCK_BREAK_REGEX = Regex(
            "<\\s*(?:/?(?:p|div|h[1-6]|li|blockquote|section|article|tr)|br\\s*/?)\\b[^>]*>",
            RegexOption.IGNORE_CASE,
        )
        private val TAG_REGEX = Regex("<[^>]+>")
        private val NUMERIC_ENTITY_REGEX = Regex("&#(x[0-9a-fA-F]+|\\d+);")
    }
}
