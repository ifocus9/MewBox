package com.mewbox.tv.ui.archive

import com.mewbox.tv.bean.ReadingRecordEntity
import com.mewbox.tv.bean.WatchRecordEntity
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.util.Locale

data class ArchiveGroup<T>(
    val key: String,
    val label: String,
    val items: List<T>,
)

/**
 * 将归档条目按排序模式分组：
 * - [ArchiveSortMode.Progress]：统一归入「按进度从高到低」单分组；
 * - [ArchiveSortMode.Time]：归类为「本周」「M月d日」「yyyy年M月d日」或「更早」，保持原顺序。
 */
fun <T> groupArchiveItems(
    items: List<T>,
    sortMode: ArchiveSortMode,
    timestampOf: (T) -> Long,
    nowEpochMs: Long = System.currentTimeMillis(),
    zoneId: ZoneId = ZoneId.systemDefault(),
): List<ArchiveGroup<T>> {
    if (items.isEmpty()) return emptyList()
    if (sortMode == ArchiveSortMode.Progress) {
        return listOf(
            ArchiveGroup(
                key = "progress",
                label = "按进度从高到低",
                items = items,
            ),
        )
    }

    val nowDate = Instant.ofEpochMilli(nowEpochMs).atZone(zoneId).toLocalDate()
    val weekStart = nowDate.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    val weekEnd = weekStart.plusDays(6)

    val buckets = LinkedHashMap<String, Pair<String, MutableList<T>>>()
    for (item in items) {
        val ts = timestampOf(item)
        val (key, label) = if (ts <= 0L) {
            "earlier" to "更早"
        } else {
            val date = Instant.ofEpochMilli(ts).atZone(zoneId).toLocalDate()
            when {
                !date.isBefore(weekStart) && !date.isAfter(weekEnd) -> "this_week" to "本周"
                date.year == nowDate.year -> "date_$date" to "${date.monthValue}月${date.dayOfMonth}日"
                else -> "date_$date" to "${date.year}年${date.monthValue}月${date.dayOfMonth}日"
            }
        }
        val bucket = buckets.getOrPut(key) { label to mutableListOf() }
        bucket.second.add(item)
    }
    return buckets.entries.map { (key, pair) ->
        ArchiveGroup(key = key, label = pair.first, items = pair.second)
    }
}

/**
 * 构建观影条目精简副标题，过滤与片名重复的冗余集数文本（例如电影源常把片名当作集名）。
 */
fun buildWatchSubtitle(record: WatchRecordEntity): String {
    val isWatched = record.status == WatchRecordEntity.STATUS_WATCHED
    val cleanTitle = record.title.trim()
    val rawEp = record.lastEpisodeName.trim()
    val distinctEpisode = rawEp.takeIf {
        it.isNotEmpty() && !it.equals(cleanTitle, ignoreCase = true)
    }

    val primaryPart = when (record.mediaType) {
        WatchRecordEntity.MEDIA_TYPE_MOVIE -> "电影"
        WatchRecordEntity.MEDIA_TYPE_TV -> distinctEpisode ?: "剧集"
        else -> distinctEpisode ?: if (record.totalEpisodes > 1) "剧集" else null
    }

    val parts = buildList {
        if (!primaryPart.isNullOrBlank()) add(primaryPart)
        if (isWatched) {
            add("已看完")
        } else if (record.totalWatchedSeconds > 0L) {
            add("累计 ${formatArchiveDurationShort(record.totalWatchedSeconds)}")
        }
        if (record.watchCount > 1) {
            add("${record.watchCount}刷")
        }
    }
    return parts.joinToString(" · ")
}

/**
 * 构建阅读条目精简副标题，过滤与书名重复的章节名。
 */
fun buildReadingSubtitle(
    record: ReadingRecordEntity,
    hasLocalBook: Boolean,
): String {
    val cleanTitle = record.title.trim()
    val rawChapter = record.lastChapterTitle.trim()
    val distinctChapter = rawChapter.takeIf {
        it.isNotEmpty() && !it.equals(cleanTitle, ignoreCase = true)
    }
    val author = record.author.trim().takeIf { it.isNotEmpty() }
    val isFinished = record.status == ReadingRecordEntity.STATUS_FINISHED

    val leadPart = distinctChapter ?: author ?: if (hasLocalBook) "本地书籍" else "云端记录"
    val tailPart = when {
        isFinished -> "已读完"
        record.totalReadSeconds > 0L -> "累计 ${formatArchiveDurationShort(record.totalReadSeconds)}"
        distinctChapter != null || author != null -> if (hasLocalBook) "本地已关联" else "仅云端记录"
        else -> null
    }
    return listOfNotNull(leadPart, tailPart).distinct().joinToString(" · ")
}

fun formatArchiveDurationShort(totalSeconds: Long): String {
    val minutes = (totalSeconds / 60L).coerceAtLeast(1L)
    if (minutes < 60L) return "$minutes 分钟"
    val hours = minutes / 60L
    val remMin = minutes % 60L
    return if (remMin == 0L) "$hours 小时" else "$hours 小时 $remMin 分"
}

private val ARCHIVE_SHORT_DATE_FORMATTER: DateTimeFormatter =
    DateTimeFormatter.ofPattern("MM-dd HH:mm", Locale.getDefault())

fun formatArchiveShortDateTime(
    epochMs: Long,
    zoneId: ZoneId = ZoneId.systemDefault(),
): String = Instant.ofEpochMilli(epochMs).atZone(zoneId).format(ARCHIVE_SHORT_DATE_FORMATTER)
