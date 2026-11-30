package com.mewbox.tv.reader.parser

import com.mewbox.tv.bean.ReaderImageToken
import timber.log.Timber
import java.io.File
import java.util.zip.ZipFile

/**
 * EPUB XHTML 正文清洗与章节内嵌图片提取器。
 */
internal object EpubHtmlExtractor {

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

    fun extractParagraphsFromHtml(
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

    fun extractChapterImage(
        zip: ZipFile,
        chapterDir: String,
        rawSrc: String,
        imagesDir: File,
    ): String? {
        val cleanSrc = rawSrc.trim().substringBefore('#').substringBefore('?')
        if (cleanSrc.isBlank() || cleanSrc.startsWith("data:", ignoreCase = true)) return null
        val resolvedZipPath = resolveEpubRelativePath(chapterDir, decodeEpubHref(cleanSrc))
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

    fun stripAllTags(input: String): String = TAG_REGEX.replace(input, "")

    fun decodeHtmlEntities(input: String): String {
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
}
