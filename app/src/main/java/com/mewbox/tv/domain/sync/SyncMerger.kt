package com.mewbox.tv.domain.sync

import com.mewbox.tv.bean.ArchiveSnapshot
import com.mewbox.tv.bean.Config
import com.mewbox.tv.bean.History
import com.mewbox.tv.bean.HistorySyncItem
import com.mewbox.tv.bean.PlaybackBackupSnapshot
import com.mewbox.tv.bean.ReadingRecordEntity
import com.mewbox.tv.bean.SyncKeys
import com.mewbox.tv.bean.SyncTombstoneEntity
import com.mewbox.tv.bean.TrackPreference
import com.mewbox.tv.bean.TrackPreferenceSyncItem
import com.mewbox.tv.bean.WatchRecordEntity

/**
 * 纯函数双向合并引擎：
 * - LWW（Last-Write-Wins）+ 软删除墓碑（90 天自动过期清理）
 * - 永久档案保留最早非零首次观看/阅读时间、累计时长与最大观看次数
 * - 播放历史按跨设备自然主键 `normalizedConfigUrl|siteKey|vodId` 合并，并按 `configUrl` 自动绑定本地订阅
 */
object SyncMerger {
    const val TOMBSTONE_TTL_MS = 90L * 24L * 60L * 60L * 1000L

    data class ArchiveMergeResult(
        val watchRecords: List<WatchRecordEntity>,
        val readingRecords: List<ReadingRecordEntity>,
        val tombstones: List<SyncTombstoneEntity>,
        val deletedWatchIds: List<String>,
        val deletedReadingIds: List<String>,
        val localChanged: Boolean,
        val needUpload: Boolean,
    )

    data class PlaybackMergeResult(
        val histories: List<History>,
        val trackPreferences: List<TrackPreference>,
        val tombstones: List<SyncTombstoneEntity>,
        val deleteHistoryKeys: List<String>,
        val deleteTrackKeys: List<String>,
        val uploadItems: List<HistorySyncItem>,
        val uploadTrackItems: List<TrackPreferenceSyncItem>,
        val localChanged: Boolean,
        val needUpload: Boolean,
    )

    fun mergeArchive(
        localWatch: List<WatchRecordEntity>,
        localReading: List<ReadingRecordEntity>,
        localTombstones: List<SyncTombstoneEntity>,
        remoteSnapshot: ArchiveSnapshot?,
        nowMs: Long,
    ): ArchiveMergeResult {
        val remoteWatch = remoteSnapshot?.watchRecords.orEmpty()
        val remoteReading = remoteSnapshot?.readingRecords.orEmpty()
        val remoteTombstones = remoteSnapshot?.archiveTombstones.orEmpty()

        val archiveTypes = setOf(SyncTombstoneEntity.TYPE_WATCH, SyncTombstoneEntity.TYPE_READING)
        val mergedTombstoneMap = LinkedHashMap<Pair<String, String>, SyncTombstoneEntity>()
        for (t in localTombstones + remoteTombstones) {
            if (t.entityType !in archiveTypes) continue
            if (nowMs - t.deletedAt > TOMBSTONE_TTL_MS) continue
            val key = t.entityType to t.syncKey
            val prev = mergedTombstoneMap[key]
            if (prev == null || t.deletedAt > prev.deletedAt) {
                mergedTombstoneMap[key] = t
            }
        }

        // 1. 合并 WatchRecordEntity
        val localWatchMap = localWatch.associateBy { it.id }
        val remoteWatchMap = remoteWatch.associateBy { it.id }
        val allWatchIds = (localWatchMap.keys + remoteWatchMap.keys).sorted()
        val mergedWatch = ArrayList<WatchRecordEntity>(allWatchIds.size)
        val deletedWatchIds = mutableListOf<String>()

        for (id in allWatchIds) {
            val l = localWatchMap[id]
            val r = remoteWatchMap[id]
            val maxUpdated = maxOf(l?.updatedAt ?: 0L, r?.updatedAt ?: 0L)
            val tombKey = SyncTombstoneEntity.TYPE_WATCH to id
            val tomb = mergedTombstoneMap[tombKey]
            if (tomb != null && tomb.deletedAt >= maxUpdated) {
                if (l != null) deletedWatchIds.add(id)
                continue
            }
            if (tomb != null) {
                // 本地或远端存在比墓碑更新的编辑，撤销旧墓碑
                mergedTombstoneMap.remove(tombKey)
            }
            val merged = mergeWatchPair(l, r)
            if (merged != null) mergedWatch.add(merged)
        }

        // 2. 合并 ReadingRecordEntity
        val localReadingMap = localReading.associateBy { it.id }
        val remoteReadingMap = remoteReading.associateBy { it.id }
        val allReadingIds = (localReadingMap.keys + remoteReadingMap.keys).sorted()
        val mergedReading = ArrayList<ReadingRecordEntity>(allReadingIds.size)
        val deletedReadingIds = mutableListOf<String>()

        for (id in allReadingIds) {
            val l = localReadingMap[id]
            val r = remoteReadingMap[id]
            val maxUpdated = maxOf(l?.updatedAt ?: 0L, r?.updatedAt ?: 0L)
            val tombKey = SyncTombstoneEntity.TYPE_READING to id
            val tomb = mergedTombstoneMap[tombKey]
            if (tomb != null && tomb.deletedAt >= maxUpdated) {
                if (l != null) deletedReadingIds.add(id)
                continue
            }
            if (tomb != null) {
                mergedTombstoneMap.remove(tombKey)
            }
            val merged = mergeReadingPair(l, r)
            if (merged != null) mergedReading.add(merged)
        }

        val sortedWatch = mergedWatch.sortedByDescending { it.lastWatchedAt }
        val sortedReading = mergedReading.sortedByDescending { it.lastReadAt }
        val mergedTombstones = mergedTombstoneMap.values.sortedWith(compareBy({ it.entityType }, { it.syncKey }))

        val localArchiveTombstones = localTombstones
            .filter { it.entityType in archiveTypes }
            .sortedWith(compareBy({ it.entityType }, { it.syncKey }))
        val localChanged = sortedWatch.toSet() != localWatch.toSet() ||
            sortedReading.toSet() != localReading.toSet() ||
            mergedTombstones != localArchiveTombstones

        val needUpload = if (remoteSnapshot == null) {
            sortedWatch.isNotEmpty() || sortedReading.isNotEmpty() || mergedTombstones.isNotEmpty()
        } else {
            sortedWatch.toSet() != remoteWatch.toSet() ||
                sortedReading.toSet() != remoteReading.toSet() ||
                mergedTombstones.toSet() != remoteTombstones.filter { it.entityType in archiveTypes }.toSet()
        }

        return ArchiveMergeResult(
            watchRecords = sortedWatch,
            readingRecords = sortedReading,
            tombstones = mergedTombstones,
            deletedWatchIds = deletedWatchIds,
            deletedReadingIds = deletedReadingIds,
            localChanged = localChanged,
            needUpload = needUpload,
        )
    }

    fun mergePlaybackBackup(
        localHistories: List<History>,
        localTracks: List<TrackPreference>,
        localConfigs: List<Config>,
        localTombstones: List<SyncTombstoneEntity>,
        remoteSnapshot: PlaybackBackupSnapshot?,
        nowMs: Long,
    ): PlaybackMergeResult {
        val remoteHistories = remoteSnapshot?.histories.orEmpty()
        val remoteTracks = remoteSnapshot?.trackPreferences.orEmpty()
        val remoteTombstones = remoteSnapshot?.historyTombstones.orEmpty()

        val configByNormalizedUrl = LinkedHashMap<String, Config>()
        for (cfg in localConfigs.sortedByDescending { it.updatedAt }) {
            val norm = SyncKeys.normalizeConfigUrl(cfg.url)
            if (norm.isNotEmpty() && !configByNormalizedUrl.containsKey(norm)) {
                configByNormalizedUrl[norm] = cfg
            }
        }

        val mergedTombstoneMap = LinkedHashMap<String, SyncTombstoneEntity>()
        for (t in localTombstones + remoteTombstones) {
            if (t.entityType != SyncTombstoneEntity.TYPE_HISTORY) continue
            if (nowMs - t.deletedAt > TOMBSTONE_TTL_MS) continue
            val prev = mergedTombstoneMap[t.syncKey]
            if (prev == null || t.deletedAt > prev.deletedAt) {
                mergedTombstoneMap[t.syncKey] = t
            }
        }

        // 将本地历史按跨设备自然主键聚合（保留各自然主键最新记录与所有旧 key 列表用于清理）
        val localSyncKeyByRawKey = HashMap<String, String>(localHistories.size)
        val localBySyncKey = LinkedHashMap<String, History>()
        val localRawKeysBySyncKey = LinkedHashMap<String, MutableList<String>>()
        for (h in localHistories) {
            val syncKey = SyncKeys.historySyncKey(h.configUrl, h.siteKey, h.vodId)
            localSyncKeyByRawKey[h.key] = syncKey
            localRawKeysBySyncKey.getOrPut(syncKey) { mutableListOf() }.add(h.key)
            val prev = localBySyncKey[syncKey]
            if (prev == null || h.updatedAt >= prev.updatedAt) {
                localBySyncKey[syncKey] = h
            }
        }

        val remoteBySyncKey = LinkedHashMap<String, HistorySyncItem>()
        for (item in remoteHistories) {
            val prev = remoteBySyncKey[item.syncKey]
            if (prev == null || item.updatedAt >= prev.updatedAt) {
                remoteBySyncKey[item.syncKey] = item
            }
        }

        val localTracksBySyncAndType = LinkedHashMap<Pair<String, Int>, TrackPreferenceSyncItem>()
        for (pref in localTracks) {
            val syncKey = localSyncKeyByRawKey[pref.key] ?: continue
            val id = syncKey to pref.type
            val item = TrackPreferenceSyncItem.fromTrackPreference(syncKey, pref)
            val prev = localTracksBySyncAndType[id]
            if (prev == null || item.updatedAt >= prev.updatedAt) {
                localTracksBySyncAndType[id] = item
            }
        }

        val remoteTracksBySyncAndType = LinkedHashMap<Pair<String, Int>, TrackPreferenceSyncItem>()
        for (item in remoteTracks) {
            val id = item.historySyncKey to item.type
            val prev = remoteTracksBySyncAndType[id]
            if (prev == null || item.updatedAt >= prev.updatedAt) {
                remoteTracksBySyncAndType[id] = item
            }
        }

        val allSyncKeys = (localBySyncKey.keys + remoteBySyncKey.keys).sorted()
        val survivingSyncKeys = LinkedHashSet<String>()
        val deleteHistoryKeys = LinkedHashSet<String>()
        val deleteTrackKeys = LinkedHashSet<String>()
        val mergedHistories = ArrayList<History>(allSyncKeys.size)
        val uploadItems = ArrayList<HistorySyncItem>(allSyncKeys.size)
        val resolvedKeyBySyncKey = HashMap<String, String>(allSyncKeys.size)

        for (syncKey in allSyncKeys) {
            val localItem = localBySyncKey[syncKey]?.let { HistorySyncItem.fromHistory(it) }
            val remoteItem = remoteBySyncKey[syncKey]
            val maxUpdated = maxOf(localItem?.updatedAt ?: 0L, remoteItem?.updatedAt ?: 0L)
            val tomb = mergedTombstoneMap[syncKey]

            if (tomb != null && tomb.deletedAt >= maxUpdated) {
                localRawKeysBySyncKey[syncKey]?.forEach { rawKey ->
                    deleteHistoryKeys.add(rawKey)
                    deleteTrackKeys.add(rawKey)
                }
                continue
            }
            if (tomb != null) {
                mergedTombstoneMap.remove(syncKey)
            }

            val winner = when {
                localItem == null -> remoteItem
                remoteItem == null -> localItem
                remoteItem.updatedAt > localItem.updatedAt -> remoteItem
                else -> localItem
            } ?: continue

            survivingSyncKeys.add(syncKey)

            // 情况 A：按 normalizedConfigUrl 绑定至当前设备已配置的订阅 Config.id；未添加订阅时原样暂存
            val matchedConfig = configByNormalizedUrl[SyncKeys.normalizeConfigUrl(winner.configUrl)]
            val resolvedConfigId = matchedConfig?.id ?: winner.configId
            val resolvedConfigName = matchedConfig?.desc ?: winner.configName
            val resolvedKey = if (matchedConfig != null) {
                History.key(winner.siteKey, winner.vodId, matchedConfig.id)
            } else {
                localBySyncKey[syncKey]?.key ?: History.key(winner.siteKey, winner.vodId, winner.configId)
            }

            localRawKeysBySyncKey[syncKey]?.forEach { oldRawKey ->
                if (oldRawKey != resolvedKey) {
                    deleteHistoryKeys.add(oldRawKey)
                    deleteTrackKeys.add(oldRawKey)
                }
            }

            resolvedKeyBySyncKey[syncKey] = resolvedKey
            val resolvedHistory = winner.toHistory(
                resolvedKey = resolvedKey,
                resolvedConfigId = resolvedConfigId,
                resolvedConfigName = resolvedConfigName,
            )
            mergedHistories.add(resolvedHistory)
            uploadItems.add(winner.copy(syncKey = syncKey))
        }

        // 合并轨道偏好，仅保留仍存活的播放历史对应轨道
        val allTrackIds = (localTracksBySyncAndType.keys + remoteTracksBySyncAndType.keys)
            .filter { it.first in survivingSyncKeys }
            .sortedWith(compareBy({ it.first }, { it.second }))

        val mergedTracks = ArrayList<TrackPreference>(allTrackIds.size)
        val uploadTrackItems = ArrayList<TrackPreferenceSyncItem>(allTrackIds.size)
        for (id in allTrackIds) {
            val l = localTracksBySyncAndType[id]
            val r = remoteTracksBySyncAndType[id]
            val winner = when {
                l == null -> r
                r == null -> l
                r.updatedAt > l.updatedAt -> r
                else -> l
            } ?: continue
            val resolvedKey = resolvedKeyBySyncKey[id.first] ?: continue
            mergedTracks.add(winner.toTrackPreference(resolvedKey))
            uploadTrackItems.add(winner)
        }

        val sortedHistories = mergedHistories.sortedByDescending { it.updatedAt }
        val mergedTombstones = mergedTombstoneMap.values.sortedBy { it.syncKey }
        val localHistoryTombstones = localTombstones
            .filter { it.entityType == SyncTombstoneEntity.TYPE_HISTORY }
            .sortedBy { it.syncKey }

        val localChanged = deleteHistoryKeys.isNotEmpty() ||
            deleteTrackKeys.isNotEmpty() ||
            sortedHistories.toSet() != localHistories.toSet() ||
            mergedTracks.toSet() != localTracks.toSet() ||
            mergedTombstones != localHistoryTombstones

        val needUpload = if (remoteSnapshot == null) {
            uploadItems.isNotEmpty() || uploadTrackItems.isNotEmpty() || mergedTombstones.isNotEmpty()
        } else {
            uploadItems.toSet() != remoteHistories.toSet() ||
                uploadTrackItems.toSet() != remoteTracks.toSet() ||
                mergedTombstones.toSet() != remoteTombstones.filter { it.entityType == SyncTombstoneEntity.TYPE_HISTORY }.toSet()
        }

        return PlaybackMergeResult(
            histories = sortedHistories,
            trackPreferences = mergedTracks,
            tombstones = mergedTombstones,
            deleteHistoryKeys = deleteHistoryKeys.toList(),
            deleteTrackKeys = deleteTrackKeys.toList(),
            uploadItems = uploadItems,
            uploadTrackItems = uploadTrackItems,
            localChanged = localChanged,
            needUpload = needUpload,
        )
    }

    private fun mergeWatchPair(local: WatchRecordEntity?, remote: WatchRecordEntity?): WatchRecordEntity? {
        if (local == null) return remote
        if (remote == null) return local
        val winner = if (remote.updatedAt > local.updatedAt) remote else local
        val other = if (winner === remote) local else remote

        val firstWatchedAt = minPositive(local.firstWatchedAt, remote.firstWatchedAt)
        val lastWatchedAt = maxOf(local.lastWatchedAt, remote.lastWatchedAt)
        val watchCount = maxOf(local.watchCount, remote.watchCount)
        val totalWatchedSeconds = maxOf(local.totalWatchedSeconds, remote.totalWatchedSeconds)
        val finishedAt = if (winner.status == WatchRecordEntity.STATUS_WATCHED) {
            winner.finishedAt.takeIf { it > 0L } ?: other.finishedAt
        } else {
            winner.finishedAt
        }
        return winner.copy(
            year = winner.year.ifBlank { other.year },
            posterUrl = winner.posterUrl.ifBlank { other.posterUrl },
            tmdbId = winner.tmdbId ?: other.tmdbId,
            timezoneId = winner.timezoneId.ifBlank { other.timezoneId },
            firstWatchedAt = firstWatchedAt,
            lastWatchedAt = lastWatchedAt,
            watchCount = watchCount,
            totalWatchedSeconds = totalWatchedSeconds,
            finishedAt = finishedAt,
        )
    }

    private fun mergeReadingPair(local: ReadingRecordEntity?, remote: ReadingRecordEntity?): ReadingRecordEntity? {
        if (local == null) return remote
        if (remote == null) return local
        val winner = if (remote.updatedAt > local.updatedAt) remote else local
        val other = if (winner === remote) local else remote

        val firstReadAt = minPositive(local.firstReadAt, remote.firstReadAt)
        val lastReadAt = maxOf(local.lastReadAt, remote.lastReadAt)
        val totalReadSeconds = maxOf(local.totalReadSeconds, remote.totalReadSeconds)
        val finishedAt = if (winner.status == ReadingRecordEntity.STATUS_FINISHED) {
            winner.finishedAt.takeIf { it > 0L } ?: other.finishedAt
        } else {
            winner.finishedAt
        }
        return winner.copy(
            author = winner.author.ifBlank { other.author },
            lastChapterTitle = winner.lastChapterTitle.ifBlank { other.lastChapterTitle },
            timezoneId = winner.timezoneId.ifBlank { other.timezoneId },
            firstReadAt = firstReadAt,
            lastReadAt = lastReadAt,
            totalReadSeconds = totalReadSeconds,
            finishedAt = finishedAt,
        )
    }

    private fun minPositive(a: Long, b: Long): Long = when {
        a > 0L && b > 0L -> minOf(a, b)
        a > 0L -> a
        b > 0L -> b
        else -> 0L
    }
}
