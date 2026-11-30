package com.mewbox.tv.bean

import kotlinx.serialization.Serializable
import java.net.URI
import java.util.Locale

/** WebDAV 云同步配置（默认适配坚果云） */
data class WebDavConfig(
    val enabled: Boolean = false,
    val serverUrl: String = DEFAULT_SERVER_URL,
    val username: String = "",
    val password: String = "",
    val remoteDir: String = DEFAULT_REMOTE_DIR,
    val autoSync: Boolean = true,
    val syncPlaybackHistory: Boolean = true,
) {
    val isConfigured: Boolean
        get() = serverUrl.isNotBlank() && username.isNotBlank() && password.isNotBlank()

    companion object {
        const val DEFAULT_SERVER_URL = "https://dav.jianguoyun.com/dav/"
        const val DEFAULT_REMOTE_DIR = "/MewBox"
    }
}

/** 云同步状态枚举 */
enum class SyncStatus {
    Idle,
    Checking,
    Merging,
    Uploading,
    Success,
    RateLimited,
    Error,
}

/** 同步统计摘要 */
data class SyncSummary(
    val watchCount: Int = 0,
    val readingCount: Int = 0,
    val historyCount: Int = 0,
)

/** 对外暴露的不可变同步状态 */
data class SyncState(
    val status: SyncStatus = SyncStatus.Idle,
    val lastSyncAt: Long = 0L,
    val message: String = "",
    val backoffUntil: Long = 0L,
    val consecutiveFailures: Int = 0,
    val summary: SyncSummary = SyncSummary(),
) {
    val isSyncing: Boolean
        get() = status == SyncStatus.Checking || status == SyncStatus.Merging || status == SyncStatus.Uploading
}

/** 持久化同步元数据（DataStore 内部状态快照） */
data class SyncMetadata(
    val archiveEtag: String = "",
    val backupEtag: String = "",
    val archiveDirty: Boolean = false,
    val backupDirty: Boolean = false,
    val lastSyncAt: Long = 0L,
    val backoffUntil: Long = 0L,
    val consecutiveFailures: Int = 0,
    val lastMonthlyBackupYm: String = "",
    val legacyBackfilled: Boolean = false,
)

/** 永久档案快照（/MewBox/archive.json） */
@Serializable
data class ArchiveSnapshot(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val exportedAt: Long = 0L,
    val watchRecords: List<WatchRecordEntity> = emptyList(),
    val readingRecords: List<ReadingRecordEntity> = emptyList(),
    val archiveTombstones: List<SyncTombstoneEntity> = emptyList(),
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
    }
}

/** 播放历史同步条目（不绑定单一设备订阅 UUID，附带跨设备自然主键） */
@Serializable
data class HistorySyncItem(
    val syncKey: String,
    val configId: String = "",
    val configUrl: String = "",
    val configName: String = "",
    val siteKey: String,
    val siteName: String,
    val vodId: String,
    val vodName: String,
    val vodPic: String = "",
    val vodFlag: String = "",
    val episodeName: String = "",
    val episodeUrl: String = "",
    val episodeIndex: Int = 0,
    val position: Long = 0L,
    val duration: Long = 0L,
    val opening: Long = 0L,
    val ending: Long = 0L,
    val updatedAt: Long = 0L,
) {
    fun toHistory(resolvedKey: String, resolvedConfigId: String, resolvedConfigName: String): History =
        History(
            key = resolvedKey,
            configId = resolvedConfigId,
            configUrl = configUrl,
            configName = resolvedConfigName,
            siteKey = siteKey,
            siteName = siteName,
            vodId = vodId,
            vodName = vodName,
            vodPic = vodPic,
            vodFlag = vodFlag,
            episodeName = episodeName,
            episodeUrl = episodeUrl,
            episodeIndex = episodeIndex,
            position = position,
            duration = duration,
            opening = opening,
            ending = ending,
            updatedAt = updatedAt,
        )

    companion object {
        fun fromHistory(history: History): HistorySyncItem = HistorySyncItem(
            syncKey = SyncKeys.historySyncKey(history.configUrl, history.siteKey, history.vodId),
            configId = history.configId,
            configUrl = history.configUrl,
            configName = history.configName,
            siteKey = history.siteKey,
            siteName = history.siteName,
            vodId = history.vodId,
            vodName = history.vodName,
            vodPic = history.vodPic,
            vodFlag = history.vodFlag,
            episodeName = history.episodeName,
            episodeUrl = history.episodeUrl,
            episodeIndex = history.episodeIndex,
            position = history.position,
            duration = history.duration,
            opening = history.opening,
            ending = history.ending,
            updatedAt = history.updatedAt,
        )
    }
}

/** 轨道偏好同步条目 */
@Serializable
data class TrackPreferenceSyncItem(
    val historySyncKey: String,
    val type: Int,
    val name: String = "",
    val format: String = "",
    val language: String? = null,
    val label: String? = null,
    val width: Int = 0,
    val height: Int = 0,
    val isDisabled: Boolean = false,
    val updatedAt: Long = 0L,
) {
    fun toTrackPreference(resolvedHistoryKey: String): TrackPreference =
        TrackPreference(
            key = resolvedHistoryKey,
            type = type,
            name = name,
            format = format,
            language = language,
            label = label,
            width = width,
            height = height,
            isDisabled = isDisabled,
            updatedAt = updatedAt,
        )

    companion object {
        fun fromTrackPreference(historySyncKey: String, pref: TrackPreference): TrackPreferenceSyncItem =
            TrackPreferenceSyncItem(
                historySyncKey = historySyncKey,
                type = pref.type,
                name = pref.name,
                format = pref.format,
                language = pref.language,
                label = pref.label,
                width = pref.width,
                height = pref.height,
                isDisabled = pref.isDisabled,
                updatedAt = pref.updatedAt,
            )
    }
}

/** 播放历史备份快照（/MewBox/playback_backup.json，不含订阅源 config） */
@Serializable
data class PlaybackBackupSnapshot(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val exportedAt: Long = 0L,
    val histories: List<HistorySyncItem> = emptyList(),
    val trackPreferences: List<TrackPreferenceSyncItem> = emptyList(),
    val historyTombstones: List<SyncTombstoneEntity> = emptyList(),
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
    }
}

/** 跨设备同步主键归一化工具 */
object SyncKeys {
    fun normalizeConfigUrl(raw: String): String {
        val trimmed = raw.trim().trimEnd('/')
        if (trimmed.isEmpty()) return ""
        val parsed = runCatching { URI(trimmed) }.getOrNull() ?: return trimmed
        val scheme = parsed.scheme?.lowercase(Locale.ROOT) ?: return trimmed
        val host = parsed.host?.lowercase(Locale.ROOT)
        return if ((scheme == "http" || scheme == "https") && !host.isNullOrBlank()) {
            val portPart = if (parsed.port != -1) ":${parsed.port}" else ""
            val pathPart = (parsed.rawPath ?: "").trimEnd('/')
            val queryPart = parsed.rawQuery?.let { "?$it" }.orEmpty()
            "$scheme://$host$portPart$pathPart$queryPart"
        } else {
            trimmed
        }
    }

    fun historySyncKey(configUrl: String, siteKey: String, vodId: String): String =
        "${normalizeConfigUrl(configUrl)}|${siteKey.trim()}|${vodId.trim()}"

    fun watchTmdbKey(mediaType: String, tmdbId: Int): String {
        val type = if (mediaType == WatchRecordEntity.MEDIA_TYPE_TV) {
            WatchRecordEntity.MEDIA_TYPE_TV
        } else {
            WatchRecordEntity.MEDIA_TYPE_MOVIE
        }
        return "tmdb:$type:$tmdbId"
    }

    fun watchTitleKey(normalizedTitle: String): String =
        "title:${normalizedTitle.trim().lowercase(Locale.ROOT)}"
}

/**
 * 按 configUrl 将本地尚未绑定的历史记录与轨偏好重映射至新订阅的 Config.id。
 * 放置于 bean 层以便 SubscriptionCoordinator (api/) 与 domain/ 共用且不破坏单向依赖。
 */
object HistoryRebinder {
    data class RebindPlan(
        val deleteHistoryKeys: List<String>,
        val upsertHistories: List<History>,
        val deleteTrackKeys: List<String>,
        val upsertTracks: List<TrackPreference>,
    ) {
        val isEmpty: Boolean
            get() = deleteHistoryKeys.isEmpty() &&
                upsertHistories.isEmpty() &&
                deleteTrackKeys.isEmpty() &&
                upsertTracks.isEmpty()
    }

    fun planForConfig(
        config: Config,
        allHistories: List<History>,
        allTracks: List<TrackPreference>,
    ): RebindPlan {
        val normalizedTargetUrl = SyncKeys.normalizeConfigUrl(config.url)
        if (normalizedTargetUrl.isEmpty() || config.id.isBlank()) {
            return RebindPlan(emptyList(), emptyList(), emptyList(), emptyList())
        }

        val matching = allHistories.filter {
            SyncKeys.normalizeConfigUrl(it.configUrl) == normalizedTargetUrl
        }
        if (matching.isEmpty()) {
            return RebindPlan(emptyList(), emptyList(), emptyList(), emptyList())
        }

        val needsRebind = matching.any {
            it.configId != config.id || it.key != History.key(it.siteKey, it.vodId, config.id)
        }
        if (!needsRebind) {
            return RebindPlan(emptyList(), emptyList(), emptyList(), emptyList())
        }

        val existingByKey = allHistories.associateBy { it.key }
        val keyRemap = LinkedHashMap<String, String>()
        val deleteHistoryKeys = LinkedHashSet<String>()
        val bestByNewKey = LinkedHashMap<String, History>()

        for (history in matching) {
            val targetKey = History.key(history.siteKey, history.vodId, config.id)
            keyRemap[history.key] = targetKey
            if (history.key != targetKey) {
                deleteHistoryKeys.add(history.key)
            }
            val rebound = history.copy(
                key = targetKey,
                configId = config.id,
                configUrl = config.url,
                configName = config.desc,
            )
            val prevBest = bestByNewKey[targetKey] ?: existingByKey[targetKey]
            val winner = if (prevBest == null || rebound.updatedAt >= prevBest.updatedAt) {
                rebound
            } else {
                prevBest.copy(
                    configId = config.id,
                    configUrl = config.url,
                    configName = config.desc,
                )
            }
            bestByNewKey[targetKey] = winner
        }

        val deleteTrackKeys = LinkedHashSet<String>()
        val bestTracks = LinkedHashMap<Pair<String, Int>, TrackPreference>()

        // 先保留目标键上原本已存在的轨偏好，再与重映射过来的按 updatedAt 归并
        for (pref in allTracks) {
            val targetKey = keyRemap[pref.key]
            if (targetKey != null) {
                if (pref.key != targetKey) {
                    deleteTrackKeys.add(pref.key)
                }
                val remapped = pref.copy(key = targetKey)
                val id = targetKey to pref.type
                val existing = bestTracks[id]
                if (existing == null || remapped.updatedAt >= existing.updatedAt) {
                    bestTracks[id] = remapped
                }
            }
        }

        val upsertHistories = bestByNewKey.values.filter { target ->
            val orig = existingByKey[target.key]
            orig == null || orig != target
        }
        val upsertTracks = bestTracks.values.filter { pref ->
            val orig = allTracks.firstOrNull { it.key == pref.key && it.type == pref.type }
            orig == null || orig != pref
        }

        return RebindPlan(
            deleteHistoryKeys = deleteHistoryKeys.toList(),
            upsertHistories = upsertHistories,
            deleteTrackKeys = deleteTrackKeys.toList(),
            upsertTracks = upsertTracks,
        )
    }
}
