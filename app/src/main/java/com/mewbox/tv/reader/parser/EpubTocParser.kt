package com.mewbox.tv.reader.parser

import com.mewbox.tv.bean.ChapterIndex
import org.w3c.dom.Element
import java.util.zip.ZipFile

internal data class EpubTocEntry(
    val title: String,
    val href: String,
    val level: Int,
)

/**
 * EPUB 目录解析器：支持 NCX (EPUB2)、nav.xhtml (EPUB3) 与 Spine 兜底目录生成。
 */
internal object EpubTocParser {

    fun parseTocEntries(zip: ZipFile, tocId: String, manifest: Map<String, EpubManifestItem>): List<EpubTocEntry> {
        val result = ArrayList<EpubTocEntry>()
        val ncxItem = manifest[tocId]
            ?: manifest.values.firstOrNull { it.mediaType.equals("application/x-dtbncx+xml", ignoreCase = true) }
        if (ncxItem != null) {
            val ncxDir = ncxItem.resolvedPath.substringBeforeLast('/', "")
            val ncxXml = zip.readTextEntry(ncxItem.resolvedPath)
            if (!ncxXml.isNullOrBlank()) {
                parseNcx(ncxXml, ncxDir, result)
            }
        }
        if (result.isEmpty()) {
            val navItem = manifest.values.firstOrNull {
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

    fun buildChaptersFromToc(tocEntries: List<EpubTocEntry>): List<ChapterIndex> {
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

    fun buildChaptersFromSpine(
        zip: ZipFile,
        manifest: Map<String, EpubManifestItem>,
        spineIds: List<String>,
    ): List<ChapterIndex> {
        val result = ArrayList<ChapterIndex>(spineIds.size)
        spineIds.forEachIndexed { idx, idRef ->
            val item = manifest[idRef] ?: return@forEachIndexed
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

    private fun parseNcx(ncxXml: String, ncxDir: String, out: MutableList<EpubTocEntry>) {
        val doc = parseEpubXmlDocument(ncxXml) ?: return
        val nodes = doc.getElementsByTagName("*")
        for (i in 0 until nodes.length) {
            val el = nodes.item(i) as? Element ?: continue
            if (el.tagName.localXmlName() == "navMap") {
                collectNcxNavPoints(el, level = 0, ncxDir = ncxDir, out = out)
                break
            }
        }
    }

    private fun collectNcxNavPoints(
        parent: Element,
        level: Int,
        ncxDir: String,
        out: MutableList<EpubTocEntry>,
    ) {
        val children = parent.childNodes
        for (i in 0 until children.length) {
            val child = children.item(i) as? Element ?: continue
            if (child.tagName.localXmlName() != "navPoint") continue
            var label = ""
            var src = ""
            val grandChildren = child.childNodes
            for (j in 0 until grandChildren.length) {
                val gc = grandChildren.item(j) as? Element ?: continue
                when (gc.tagName.localXmlName()) {
                    "navLabel" -> label = gc.textContent?.trim().orEmpty()
                    "content" -> src = gc.getAttribute("src").orEmpty().substringBefore('#')
                }
            }
            if (label.isNotBlank() && src.isNotBlank()) {
                val resolved = resolveEpubRelativePath(ncxDir, decodeEpubHref(src))
                out.add(EpubTocEntry(title = label, href = resolved, level = level))
            }
            collectNcxNavPoints(child, level = level + 1, ncxDir = ncxDir, out = out)
        }
    }

    private fun parseEpub3Nav(navHtml: String, navDir: String, out: MutableList<EpubTocEntry>) {
        val doc = parseEpubXmlDocument(navHtml)
        if (doc != null) {
            val navNodes = doc.getElementsByTagName("*")
            var tocNav: Element? = null
            for (i in 0 until navNodes.length) {
                val el = navNodes.item(i) as? Element ?: continue
                if (el.tagName.localXmlName() != "nav") continue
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
            val label = EpubHtmlExtractor.decodeHtmlEntities(
                EpubHtmlExtractor.stripAllTags(match.groupValues[2]),
            ).trim()
            if (href.isNotBlank() && label.isNotBlank()) {
                val resolved = resolveEpubRelativePath(navDir, decodeEpubHref(href))
                out.add(EpubTocEntry(title = label, href = resolved, level = 0))
            }
        }
    }

    private fun collectNavList(
        element: Element,
        level: Int,
        navDir: String,
        out: MutableList<EpubTocEntry>,
    ) {
        val children = element.childNodes
        for (i in 0 until children.length) {
            val child = children.item(i) as? Element ?: continue
            when (child.tagName.localXmlName()) {
                "ol", "ul" -> {
                    val liNodes = child.childNodes
                    for (j in 0 until liNodes.length) {
                        val li = liNodes.item(j) as? Element ?: continue
                        if (li.tagName.localXmlName() != "li") continue
                        var addedFromLi = false
                        val liChildren = li.childNodes
                        for (k in 0 until liChildren.length) {
                            val item = liChildren.item(k) as? Element ?: continue
                            when (item.tagName.localXmlName()) {
                                "a" -> {
                                    val href = item.getAttribute("href").substringBefore('#').trim()
                                    val label = item.textContent?.trim().orEmpty()
                                    if (href.isNotBlank() && label.isNotBlank()) {
                                        val resolved = resolveEpubRelativePath(navDir, decodeEpubHref(href))
                                        out.add(EpubTocEntry(title = label, href = resolved, level = level))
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
        val cleaned = EpubHtmlExtractor.decodeHtmlEntities(EpubHtmlExtractor.stripAllTags(raw)).trim()
        return cleaned.takeIf { it.isNotBlank() && it.length <= 60 }
    }
}
