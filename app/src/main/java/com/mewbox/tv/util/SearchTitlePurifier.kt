package com.mewbox.tv.util

/**
 * 搜索结果标题本地净化规则（纯 Kotlin 实现，无 Android 依赖）。
 *
 * 目标：剥离网盘/资源站/字幕组/分辨率/编码/音频/文件体积等噪音，
 * 同时尽量保留「片名」「季度信息」与「显式更新状态」。
 * 当用户未配置 API Key 或大模型调用失败时作为即时预览与降级兜底。
 */
object SearchTitlePurifier {

    private val FILE_EXTENSION = Regex(
        "(?i)\\.(mp4|mkv|avi|mov|flv|wmv|ts|m2ts|m3u8|rmvb|webm)$",
    )

    private val BRACKET_CONTENT = Regex("([\\[【(（])([^\\]】)）]+)([\\]】)）])")

    /** 显式更新状态（用于保留，防止误删） */
    private val UPDATE_STATUS_PATTERNS = listOf(
        Regex("(?:更新至|更至|连载至)\\s*第?\\s*\\d+(?:[-~～]\\d+)?\\s*(?:集|话|話|期|章|回)?"),
        Regex("(?:全|共)\\s*\\d+\\s*(?:集|话|話|期|章|回)"),
        Regex("更新至\\s*\\d{4}[-._/]?\\d{1,2}[-._/]?\\d{1,2}\\s*期?"),
        Regex("已完结|完结|全集"),
    )

    /** 季度信息（用于判断括号内容是否应保留） */
    private val SEASON_PATTERN = Regex(
        "(?i)(?:第\\s*[0-9一二三四五六七八九十百零〇两兩]+\\s*季|Season\\s*\\d{1,2}|S\\d{1,2}(?!E\\d))",
    )

    /** 常见技术/网盘/字幕组/宣传噪音标记（用于判断括号内容是否丢弃） */
    private val NOISE_BRACKET_PATTERN = Regex(
        "(?i)(?:4320|2160|1440|1080|720|576|480)[pi]" +
            "|[248]K|UHD|FHD|HD|SD|HQ|HDR10(?:\\+|⁺)?|HDR|SDR|DV|DoVi" +
            "|杜比(?:视界|全景声)?|蓝光|原盘|超清|高清|高码率?|臻彩|帧享|无水印|收藏版|精修|重制|修复版?" +
            "|HEVC|AVC|AV1|[hx]\\.?26[45]|10\\s*-?bits?|8\\s*-?bits?|\\d{2,3}\\s*fps" +
            "|AAC|E?AC3|DDP|DTS(?:-HD)?|TrueHD|Atmos|FLAC|PCM|WEB-?DL|WEB-?RIP|Blu-?Ray|BDRip|HDTV|REMUX" +
            "|国粤(?:双语|双音)|国语|粤语|英语|日语|韩语|普通话|台配|中英(?:双字|字幕)?|简繁(?:中字)?|中字|简中|繁中|双语|双字|内嵌(?:中字|字幕)?|外挂(?:中字|字幕)?|软字幕|硬字幕|无字|纯净版?" +
            "|夸克(?:网盘)?|百度(?:网盘|云)?|阿里(?:云盘)?|迅雷(?:云盘)?|UC(?:网盘)?|天翼(?:云盘)?|115(?:网盘)?|123(?:云盘)?|微云|磁力|秒传|资源|分享|合集|更新|更至|压制|字幕组" +
            "|\\d+(?:\\.\\d+)?\\s*(?:TB|GB|MB|T|G|M)" +
            "|https?://\\S+|www\\.\\S+|\\.(?:com|cn|net|org|tv|cc|top|me)\\b",
    )

    private val URL_OR_DOMAIN = Regex("(?i)(?:https?://\\S+|www\\.\\S+)")

    private val INLINE_NOISE_TOKENS = Regex(
        "(?i)(?:(?<![\\p{L}\\p{N}])(?:" +
            "(?:4320|2160|1440|1080|720|576|480)[pi](?:60|30)?(?:fps)?" +
            "|[248]K|UHD|FHD|HD|SD|HQ" +
            "|HDR10(?:\\+|⁺)?|HDR|SDR|DV|DoVi|Dolby(?:[\\s._-]*(?:Vision|Atmos|Digital))?" +
            "|HEVC|AVC|AV1|[hx]\\.?26[45]|Hi10P|(?:10|8)\\s*-?\\s*bits?|\\d{2,3}\\s*fps" +
            "|AAC(?:\\s*[0-9][.·][0-9])?|E?AC3|DDP(?:\\s*[0-9][.·][0-9])?|DTS(?:-HD(?:\\s*MA)?)?|TrueHD|Atmos|FLAC|PCM" +
            "|WEB-?DL|WEB-?RIP|Blu-?Ray|BDRip|DVDRip|TVRip|HDTV|REMUX|RAW|ISO|PROPER|REPACK|UNRATED|EXTENDED" +
            "|\\d+(?:\\.\\d+)?\\s*(?:TB|GB|MB)" +
            ")(?![\\p{L}\\p{N}])" +
            "|(?:杜比视界|杜比全景声|杜比音效|蓝光原盘|蓝光|超清|高清|高码率?|臻彩视界|臻彩|帧享|无水印" +
            "|国粤双语|国粤双音|中英双字|中英字幕|简繁中字|简繁字幕|内嵌中字|内嵌字幕|外挂字幕|双语字幕|中字|简中|繁中|无字" +
            "|夸克网盘|百度网盘|百度云|阿里云盘|迅雷云盘|迅雷|UC网盘|天翼云盘|115网盘|123云盘|夸克|秒传)" +
            ")",
    )

    private val STANDALONE_SIZE = Regex("(?i)(?<![0-9])\\d+(?:\\.\\d+)?\\s*(?:T|G|M)(?![A-Za-z0-9])")

    private val TRAILING_GROUP = Regex("(?i)-[A-Za-z0-9]{2,14}$")

    private val EDGE_SEPARATORS = Regex("^[\\s._\\-·|｜丨/\\\\:：,，;；~～—–+]+|[\\s._\\-·|｜丨/\\\\:：,，;；~～—–+]+$")

    private val MULTI_SEPARATORS = Regex("[\\s_·|｜丨]+")

    private val PURE_YEAR_OR_TAG_PUNCT = Regex("\\s+[-–—/]+\\s*$")

    private val EMPTY_BRACKETS = Regex("[\\[【(（]\\s*[\\]】)）]")

    /**
     * 对单条搜索结果标题执行本地规则净化。
     * 若净化后为空，则回退为原始标题去首尾空白。
     */
    fun purifyLocal(rawTitle: String): String {
        val original = rawTitle.trim()
        if (original.isEmpty()) return original

        var text = URL_OR_DOMAIN.replace(original, " ")
        text = FILE_EXTENSION.replace(text, "")

        // 处理括号内容：保留季度与显式更新状态，剔除纯技术/网盘/字幕组噪音括号
        text = BRACKET_CONTENT.replace(text) { match ->
            val inner = match.groupValues[2].trim()
            if (inner.isEmpty()) return@replace " "
            val status = extractUpdateStatus(inner)
            when {
                status != null -> " $status "
                SEASON_PATTERN.containsMatchIn(inner) && !NOISE_BRACKET_PATTERN.matches(inner) -> {
                    // 例如 "(第二季)" -> 保留内部季度信息
                    val cleanedInner = INLINE_NOISE_TOKENS.replace(inner, " ").trim()
                    if (cleanedInner.isNotEmpty()) " $cleanedInner " else " "
                }
                NOISE_BRACKET_PATTERN.containsMatchIn(inner) -> " "
                else -> match.value
            }
        }

        // 剥离尾部常见发布组标记（如 -WiKi / -CHD / -HDS）
        text = TRAILING_GROUP.replace(text, "")

        // 剥离行内技术标签与网盘广告词
        text = INLINE_NOISE_TOKENS.replace(text, " ")
        text = STANDALONE_SIZE.replace(text, " ")

        // 清理空括号、连续分隔符与首尾标点
        text = EMPTY_BRACKETS.replace(text, " ")
        text = text.replace(Regex("\\s*\\.\\s*(?=[^0-9])"), " ")
        text = MULTI_SEPARATORS.replace(text, " ")
        text = PURE_YEAR_OR_TAG_PUNCT.replace(text, "")
        text = EDGE_SEPARATORS.replace(text.trim(), "")
        text = text.replace(Regex("\\s{2,}"), " ").trim()

        // 若原始标题包含显式更新状态且净化过程中意外丢失，则补回末尾
        val originalStatus = extractUpdateStatus(original)
        if (originalStatus != null && !text.contains(originalStatus.replace(" ", ""))) {
            val compactText = text.replace(" ", "")
            val hasEquivalentStatus = UPDATE_STATUS_PATTERNS.any { it.containsMatchIn(compactText) }
            if (!hasEquivalentStatus) {
                text = if (text.isNotEmpty()) "$text $originalStatus" else originalStatus
            }
        }

        return text.ifBlank { original }
    }

    private fun extractUpdateStatus(text: String): String? {
        for (pattern in UPDATE_STATUS_PATTERNS) {
            val match = pattern.find(text) ?: continue
            return match.value.trim()
        }
        return null
    }
}
