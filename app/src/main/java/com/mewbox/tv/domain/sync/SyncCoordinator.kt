package com.mewbox.tv.domain.sync

import androidx.room.withTransaction
import com.mewbox.tv.api.sync.RemoteFetchResult
import com.mewbox.tv.api.sync.RemotePutResult
import com.mewbox.tv.api.sync.RemoteStorageException
import com.mewbox.tv.api.sync.RemoteSyncStorage
import com.mewbox.tv.api.sync.WebDavConfigRepository
import com.mewbox.tv.bean.ArchiveSnapshot
import com.mewbox.tv.bean.HistorySyncItem
import com.mewbox.tv.bean.PlaybackBackupSnapshot
import com.mewbox.tv.bean.SyncKeys
import com.mewbox.tv.bean.SyncMetadata
import com.mewbox.tv.bean.SyncState
import com.mewbox.tv.bean.SyncStatus
import com.mewbox.tv.bean.SyncSummary
import com.mewbox.tv.bean.SyncTombstoneEntity
import com.mewbox.tv.bean.TrackPreferenceSyncItem
import com.mewbox.tv.bean.WebDavConfig
import com.mewbox.tv.db.AppDatabase
import com.mewbox.tv.db.BookDao
import com.mewbox.tv.db.ConfigDao
import com.mewbox.tv.db.HistoryDao
import com.mewbox.tv.db.ReadingRecordDao
import com.mewbox.tv.db.SyncTombstoneDao
import com.mewbox.tv.db.TrackDao
import com.mewbox.tv.db.WatchRecordDao
import com.mewbox.tv.domain.archive.LegacyArchiveBackfiller
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import timber.log.Timber
import java.text.SimpleDateFormat
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * WebDAV 双向同步总控协调器：
 * - 单 Mutex 串行执行同步任务，同步进行中收到新请求仅置 `pendingResync = true`
 * - 独立域（`archive.json` 与 `playback_backup.json`）各自执行 `ETag` 条件拉取 → `SyncMerger` → 按需上传
 * - 429 / 503 限流退避（`Retry-After` 或 `5m → 15m → 30m → 60m`）
 * - 月度只读快照（`backups/YYYY-MM.json`，每月最多写 1 次，保留最近 12 份）
 */
@Singleton
class SyncCoordinator @Inject constructor(
    private val database: AppDatabase,
    private val watchRecordDao: WatchRecordDao,
    private val readingRecordDao: ReadingRecordDao,
    private val historyDao: HistoryDao,
    private val trackDao: TrackDao,
    private val configDao: ConfigDao,
    private val bookDao: BookDao,
    private val syncTombstoneDao: SyncTombstoneDao,
    private val webDavConfigRepository: WebDavConfigRepository,
    private val storage: RemoteSyncStorage,
    private val legacyArchiveBackfiller: LegacyArchiveBackfiller,
) {
    enum class ForceDirection {
        Upload,
        Restore,
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val syncMutex = Mutex()
    private val pendingLock = Any()
    private var pendingResync = false
    private var pendingIncludeBackup = false
    private var debounceJob: Job? = null

    private val _state = MutableStateFlow(SyncState())
    val state: StateFlow<SyncState> = _state.asStateFlow()

    init {
        scope.launch {
            combine(
                watchRecordDao.observeCount(),
                readingRecordDao.observeCount(),
                historyDao.observeCount(),
                webDavConfigRepository.metadataFlow,
            ) { watchCount, readingCount, historyCount, meta ->
                SyncSummary(watchCount, readingCount, historyCount) to meta
            }.collect { (summary, meta) ->
                _state.update { cur ->
                    val status = when {
                        cur.isSyncing -> cur.status
                        meta.backoffUntil > System.currentTimeMillis() -> SyncStatus.RateLimited
                        else -> cur.status
                    }
                    cur.copy(
                        status = status,
                        lastSyncAt = meta.lastSyncAt,
                        backoffUntil = meta.backoffUntil,
                        consecutiveFailures = meta.consecutiveFailures,
                        summary = summary,
                    )
                }
            }
        }
    }

    /** 15 秒防抖触发同步（连续切集 / 删除 / 退出阅读自动合并为一次同步） */
    fun scheduleDebouncedSync(includeBackup: Boolean) {
        synchronized(pendingLock) {
            pendingIncludeBackup = pendingIncludeBackup || includeBackup
        }
        debounceJob?.cancel()
        debounceJob = scope.launch {
            delay(DEBOUNCE_MS)
            val include = synchronized(pendingLock) {
                val flag = pendingIncludeBackup
                pendingIncludeBackup = false
                flag
            }
            val config = webDavConfigRepository.getConfig()
            if (!config.enabled || !config.autoSync || !config.isConfigured) return@launch
            executeOrQueueSync(
                includeBackup = include,
                respectCooldown = false,
                respectBackoff = true,
            )
        }
    }

    /** App 冷启动或切回前台（onStart）：先确保回填，有遗留脏标记立即补推，否则走 10 分钟冷却拉取 */
    fun onAppForeground() {
        scope.launch {
            legacyArchiveBackfiller.ensureBackfilled()
            val config = webDavConfigRepository.getConfig()
            if (!config.enabled || !config.autoSync || !config.isConfigured) return@launch
            val meta = webDavConfigRepository.getMetadata()
            val hasDirty = meta.archiveDirty || (config.syncPlaybackHistory && meta.backupDirty)
            executeOrQueueSync(
                includeBackup = true,
                respectCooldown = !hasDirty,
                respectBackoff = true,
            )
        }
    }

    /** App 退入后台（onStop）：仅当存在未同步脏标记时立即取消防抖并补推一次 */
    fun onAppBackground() {
        scope.launch {
            val config = webDavConfigRepository.getConfig()
            if (!config.enabled || !config.autoSync || !config.isConfigured) return@launch
            val meta = webDavConfigRepository.getMetadata()
            val backupDirty = config.syncPlaybackHistory && meta.backupDirty
            if (!meta.archiveDirty && !backupDirty) return@launch
            debounceJob?.cancel()
            debounceJob = null
            executeOrQueueSync(
                includeBackup = backupDirty,
                respectCooldown = false,
                respectBackoff = true,
            )
        }
    }

    /** 网络恢复可用：仅当存在遗留脏标记时自动补推一次 */
    fun onNetworkAvailable() {
        scope.launch {
            val config = webDavConfigRepository.getConfig()
            if (!config.enabled || !config.autoSync || !config.isConfigured) return@launch
            val meta = webDavConfigRepository.getMetadata()
            val backupDirty = config.syncPlaybackHistory && meta.backupDirty
            if (!meta.archiveDirty && !backupDirty) return@launch
            executeOrQueueSync(
                includeBackup = backupDirty,
                respectCooldown = false,
                respectBackoff = true,
            )
        }
    }

    /** 设置页显式点击「立即同步」：忽略 10 分钟冷却与 429 退避窗 */
    suspend fun syncNow(): Result<String> {
        debounceJob?.cancel()
        debounceJob = null
        return runSyncInternal(
            includeBackup = true,
            respectCooldown = false,
            respectBackoff = false,
            forceDirection = null,
        )
    }

    /** 强制单向覆盖远端或从远端覆盖本地（需用户二次确认后调用） */
    suspend fun forceSync(direction: ForceDirection): Result<String> {
        debounceJob?.cancel()
        debounceJob = null
        return runSyncInternal(
            includeBackup = true,
            respectCooldown = false,
            respectBackoff = false,
            forceDirection = direction,
        )
    }

    private suspend fun executeOrQueueSync(
        includeBackup: Boolean,
        respectCooldown: Boolean,
        respectBackoff: Boolean,
    ) {
        if (!syncMutex.tryLock()) {
            synchronized(pendingLock) {
                pendingResync = true
                pendingIncludeBackup = pendingIncludeBackup || includeBackup
            }
            return
        }
        try {
            runLocked(
                includeBackup = includeBackup,
                respectCooldown = respectCooldown,
                respectBackoff = respectBackoff,
                forceDirection = null,
            )
            // 同步期间如有新触发，最多补跑 1 次合并任务
            while (true) {
                val followUp = synchronized(pendingLock) {
                    if (!pendingResync) {
                        null
                    } else {
                        pendingResync = false
                        val inc = pendingIncludeBackup
                        pendingIncludeBackup = false
                        inc
                    }
                } ?: break
                runLocked(
                    includeBackup = followUp,
                    respectCooldown = false,
                    respectBackoff = true,
                    forceDirection = null,
                )
            }
        } finally {
            syncMutex.unlock()
        }
    }

    private suspend fun runSyncInternal(
        includeBackup: Boolean,
        respectCooldown: Boolean,
        respectBackoff: Boolean,
        forceDirection: ForceDirection?,
    ): Result<String> {
        return syncMutex.withLock {
            runLocked(
                includeBackup = includeBackup,
                respectCooldown = respectCooldown,
                respectBackoff = respectBackoff,
                forceDirection = forceDirection,
            )
        }
    }

    private suspend fun runLocked(
        includeBackup: Boolean,
        respectCooldown: Boolean,
        respectBackoff: Boolean,
        forceDirection: ForceDirection?,
    ): Result<String> {
        val config = webDavConfigRepository.getConfig()
        if (!config.enabled) {
            return Result.failure(IllegalStateException("请先开启 WebDAV 云同步"))
        }
        if (!config.isConfigured) {
            return Result.failure(IllegalStateException("请完整填写 WebDAV 服务器地址、用户名与应用专用密码"))
        }

        val nowMs = System.currentTimeMillis()
        val metadata = webDavConfigRepository.getMetadata()

        if (respectBackoff && metadata.backoffUntil > nowMs) {
            val recoverText = formatClock(metadata.backoffUntil)
            val msg = "坚果云请求频繁，将在 $recoverText 后自动恢复"
            _state.update {
                it.copy(
                    status = SyncStatus.RateLimited,
                    backoffUntil = metadata.backoffUntil,
                    message = msg,
                )
            }
            return Result.failure(IllegalStateException(msg))
        }

        if (respectCooldown && metadata.lastSyncAt > 0L && nowMs - metadata.lastSyncAt < COOLDOWN_MS) {
            return Result.success("同步处于冷却窗口内")
        }

        return try {
            _state.update { it.copy(status = SyncStatus.Checking, message = "正在检查远端数据…") }

            val archiveTouched = when (forceDirection) {
                ForceDirection.Upload -> forceUploadArchive(config, nowMs)
                ForceDirection.Restore -> forceRestoreArchive(config, nowMs)
                null -> syncArchiveDomain(config, metadata, nowMs)
            }

            if (includeBackup && config.syncPlaybackHistory) {
                when (forceDirection) {
                    ForceDirection.Upload -> forceUploadBackup(config, nowMs)
                    ForceDirection.Restore -> forceRestoreBackup(config, nowMs)
                    null -> syncBackupDomain(config, metadata, nowMs)
                }
            }

            // 仅当本次 archive 同步成功且当月尚未写过只读快照时补写 backups/YYYY-MM.json
            if (forceDirection != ForceDirection.Restore) {
                maybeCreateMonthlyBackup(config, metadata.lastMonthlyBackupYm, nowMs)
            }

            webDavConfigRepository.updateLastSyncAt(nowMs)
            val successMsg = when (forceDirection) {
                ForceDirection.Upload -> "已强制上传覆盖云端数据"
                ForceDirection.Restore -> "已从云端强制恢复本地数据"
                null -> if (archiveTouched) "云同步完成" else "云端已是最新状态"
            }
            _state.update {
                it.copy(
                    status = SyncStatus.Success,
                    lastSyncAt = nowMs,
                    backoffUntil = 0L,
                    consecutiveFailures = 0,
                    message = successMsg,
                )
            }
            Result.success(successMsg)
        } catch (e: CancellationException) {
            throw e
        } catch (e: RemoteStorageException.RateLimitException) {
            val nextFailures = metadata.consecutiveFailures + 1
            val delayMs = e.retryAfterSeconds?.let { it * 1000L }
                ?: BACKOFF_STEPS_MS[(nextFailures - 1).coerceIn(0, BACKOFF_STEPS_MS.lastIndex)]
            val backoffUntil = nowMs + delayMs
            webDavConfigRepository.recordRateLimit(backoffUntil, nextFailures)
            val msg = "坚果云请求频繁，将在 ${formatClock(backoffUntil)} 后自动恢复"
            Timber.w("WebDAV 触发限流退避: status=${e.statusCode}, failures=$nextFailures, until=$backoffUntil")
            _state.update {
                it.copy(
                    status = SyncStatus.RateLimited,
                    backoffUntil = backoffUntil,
                    consecutiveFailures = nextFailures,
                    message = msg,
                )
            }
            Result.failure(RemoteStorageException.RateLimitException(e.statusCode, e.retryAfterSeconds, msg, e))
        } catch (e: Exception) {
            val msg = e.message?.takeIf { it.isNotBlank() } ?: "同步失败，请稍后重试"
            Timber.w(e, "WebDAV 同步失败")
            _state.update {
                it.copy(
                    status = SyncStatus.Error,
                    message = msg,
                )
            }
            Result.failure(e)
        }
    }

    private suspend fun syncArchiveDomain(
        config: WebDavConfig,
        metadata: SyncMetadata,
        nowMs: Long,
    ): Boolean {
        val ifNoneMatch = if (metadata.archiveDirty) null else metadata.archiveEtag.ifBlank { null }
        val fetchResult = storage.fetchFile(config, ARCHIVE_FILE, ifNoneMatch)

        if (fetchResult is RemoteFetchResult.NotModified && !metadata.archiveDirty) {
            return false
        }

        val (remoteSnapshot, remoteEtag, remoteMissing) = when (fetchResult) {
            is RemoteFetchResult.NotFound -> Triple(null, null, true)
            is RemoteFetchResult.NotModified -> {
                // archiveDirty 为 true 时需拿完整远端快照再合并，确保不丢失其他端新增
                when (val full = storage.fetchFile(config, ARCHIVE_FILE, null)) {
                    is RemoteFetchResult.Success -> Triple(parseArchiveSnapshot(full.body), full.etag, false)
                    is RemoteFetchResult.NotFound -> Triple(null, null, true)
                    is RemoteFetchResult.NotModified -> Triple(null, full.etag, false)
                }
            }
            is RemoteFetchResult.Success -> Triple(parseArchiveSnapshot(fetchResult.body), fetchResult.etag, false)
        }

        _state.update { it.copy(status = SyncStatus.Merging, message = "正在合并观影与阅读档案…") }
        val localWatch = watchRecordDao.getAll()
        val localReading = readingRecordDao.getAll()
        val localTombstones = syncTombstoneDao.getByTypes(
            listOf(SyncTombstoneEntity.TYPE_WATCH, SyncTombstoneEntity.TYPE_READING),
        )
        val merged = SyncMerger.mergeArchive(
            localWatch = localWatch,
            localReading = localReading,
            localTombstones = localTombstones,
            remoteSnapshot = remoteSnapshot,
            nowMs = nowMs,
        )

        if (!merged.localChanged && !merged.needUpload && !metadata.archiveDirty && !remoteMissing) {
            webDavConfigRepository.recordArchiveSyncSuccess(remoteEtag, nowMs)
            return false
        }

        if (merged.localChanged) {
            persistMergedArchive(merged)
        } else {
            syncTombstoneDao.deleteOlderThan(nowMs - SyncMerger.TOMBSTONE_TTL_MS)
        }

        if (metadata.archiveDirty || merged.needUpload || remoteMissing) {
            _state.update { it.copy(status = SyncStatus.Uploading, message = "正在上传观影与阅读档案…") }
            val newEtag = uploadArchiveWithRetry(config, merged, remoteEtag, nowMs)
            webDavConfigRepository.recordArchiveSyncSuccess(newEtag, nowMs)
            return true
        } else {
            webDavConfigRepository.recordArchiveSyncSuccess(remoteEtag, nowMs)
            return merged.localChanged
        }
    }

    private suspend fun uploadArchiveWithRetry(
        config: WebDavConfig,
        initialMerge: SyncMerger.ArchiveMergeResult,
        initialEtag: String?,
        nowMs: Long,
    ): String? {
        var currentMerge = initialMerge
        var currentEtag = initialEtag
        var conflictRetried = false
        var dirRetried = false

        while (true) {
            val payload = json.encodeToString(
                ArchiveSnapshot(
                    schemaVersion = ArchiveSnapshot.CURRENT_SCHEMA_VERSION,
                    exportedAt = nowMs,
                    watchRecords = currentMerge.watchRecords,
                    readingRecords = currentMerge.readingRecords,
                    archiveTombstones = currentMerge.tombstones,
                ),
            )
            when (val putRes = storage.putFile(config, ARCHIVE_FILE, payload, currentEtag?.ifBlank { null })) {
                is RemotePutResult.Success -> return putRes.etag ?: currentEtag
                is RemotePutResult.Conflict -> {
                    if (dirRetried) throw RemoteStorageException.NetworkException("远端目录创建冲突，请稍后重试")
                    dirRetried = true
                    storage.ensureDirectory(config)
                }
                is RemotePutResult.PreconditionFailed -> {
                    if (conflictRetried) throw RemoteStorageException.NetworkException("云端档案并发修改冲突，请重试")
                    conflictRetried = true
                    val freshFetch = storage.fetchFile(config, ARCHIVE_FILE, null)
                    val (freshRemote, freshEtag) = when (freshFetch) {
                        is RemoteFetchResult.Success -> parseArchiveSnapshot(freshFetch.body) to freshFetch.etag
                        is RemoteFetchResult.NotFound -> null to null
                        is RemoteFetchResult.NotModified -> null to freshFetch.etag
                    }
                    currentMerge = SyncMerger.mergeArchive(
                        localWatch = watchRecordDao.getAll(),
                        localReading = readingRecordDao.getAll(),
                        localTombstones = syncTombstoneDao.getByTypes(
                            listOf(SyncTombstoneEntity.TYPE_WATCH, SyncTombstoneEntity.TYPE_READING),
                        ),
                        remoteSnapshot = freshRemote,
                        nowMs = nowMs,
                    )
                    if (currentMerge.localChanged) {
                        persistMergedArchive(currentMerge)
                    }
                    currentEtag = freshEtag
                }
            }
        }
    }

    private suspend fun persistMergedArchive(merged: SyncMerger.ArchiveMergeResult) {
        database.withTransaction {
            for (id in merged.deletedWatchIds) {
                watchRecordDao.deleteById(id)
            }
            for (id in merged.deletedReadingIds) {
                readingRecordDao.deleteById(id)
            }
            if (merged.watchRecords.isNotEmpty()) {
                watchRecordDao.upsertAll(merged.watchRecords)
            }
            if (merged.readingRecords.isNotEmpty()) {
                readingRecordDao.upsertAll(merged.readingRecords)
            }
            syncTombstoneDao.clearByTypes(
                listOf(SyncTombstoneEntity.TYPE_WATCH, SyncTombstoneEntity.TYPE_READING),
            )
            if (merged.tombstones.isNotEmpty()) {
                syncTombstoneDao.upsertAll(merged.tombstones)
            }
            // 若本地书架已导入同哈希书籍且云端进度更新，同步刷新书架展示进度
            for (rec in merged.readingRecords) {
                val localBook = bookDao.findByContentHash(rec.id)
                if (localBook != null && rec.lastReadAt > localBook.lastReadAt) {
                    val safeChapter = if (localBook.chapterCount > 0) {
                        rec.lastChapterIndex.coerceIn(0, localBook.chapterCount - 1)
                    } else {
                        rec.lastChapterIndex.coerceAtLeast(0)
                    }
                    bookDao.updateProgress(
                        bookId = localBook.id,
                        chapterIndex = safeChapter,
                        charOffset = rec.lastCharOffset.coerceAtLeast(0),
                        ttsSentenceIndex = rec.lastTtsSentenceIndex.coerceAtLeast(0),
                        progress = rec.progress.coerceIn(0f, 1f),
                        lastReadAt = rec.lastReadAt,
                    )
                }
            }
        }
    }

    private suspend fun syncBackupDomain(
        config: WebDavConfig,
        metadata: SyncMetadata,
        nowMs: Long,
    ): Boolean {
        val ifNoneMatch = if (metadata.backupDirty) null else metadata.backupEtag.ifBlank { null }
        val fetchResult = storage.fetchFile(config, PLAYBACK_BACKUP_FILE, ifNoneMatch)

        if (fetchResult is RemoteFetchResult.NotModified && !metadata.backupDirty) {
            return false
        }

        val (remoteSnapshot, remoteEtag, remoteMissing) = when (fetchResult) {
            is RemoteFetchResult.NotFound -> Triple(null, null, true)
            is RemoteFetchResult.NotModified -> {
                when (val full = storage.fetchFile(config, PLAYBACK_BACKUP_FILE, null)) {
                    is RemoteFetchResult.Success -> Triple(parseBackupSnapshot(full.body), full.etag, false)
                    is RemoteFetchResult.NotFound -> Triple(null, null, true)
                    is RemoteFetchResult.NotModified -> Triple(null, full.etag, false)
                }
            }
            is RemoteFetchResult.Success -> Triple(parseBackupSnapshot(fetchResult.body), fetchResult.etag, false)
        }

        _state.update { it.copy(status = SyncStatus.Merging, message = "正在合并播放历史与轨偏好…") }
        val localHistories = historyDao.getAll()
        val localTracks = trackDao.getAll()
        val localConfigs = configDao.getAll()
        val localTombstones = syncTombstoneDao.getByTypes(listOf(SyncTombstoneEntity.TYPE_HISTORY))

        val merged = SyncMerger.mergePlaybackBackup(
            localHistories = localHistories,
            localTracks = localTracks,
            localConfigs = localConfigs,
            localTombstones = localTombstones,
            remoteSnapshot = remoteSnapshot,
            nowMs = nowMs,
        )

        if (!merged.localChanged && !merged.needUpload && !metadata.backupDirty && !remoteMissing) {
            webDavConfigRepository.recordBackupSyncSuccess(remoteEtag, nowMs)
            return false
        }

        if (merged.localChanged) {
            persistMergedBackup(merged)
        }

        if (metadata.backupDirty || merged.needUpload || remoteMissing) {
            _state.update { it.copy(status = SyncStatus.Uploading, message = "正在上传播放历史备份…") }
            val newEtag = uploadBackupWithRetry(config, merged, remoteEtag, nowMs)
            webDavConfigRepository.recordBackupSyncSuccess(newEtag, nowMs)
            return true
        } else {
            webDavConfigRepository.recordBackupSyncSuccess(remoteEtag, nowMs)
            return merged.localChanged
        }
    }

    private suspend fun uploadBackupWithRetry(
        config: WebDavConfig,
        initialMerge: SyncMerger.PlaybackMergeResult,
        initialEtag: String?,
        nowMs: Long,
    ): String? {
        var currentMerge = initialMerge
        var currentEtag = initialEtag
        var conflictRetried = false
        var dirRetried = false

        while (true) {
            val payload = json.encodeToString(
                PlaybackBackupSnapshot(
                    schemaVersion = PlaybackBackupSnapshot.CURRENT_SCHEMA_VERSION,
                    exportedAt = nowMs,
                    histories = currentMerge.uploadItems,
                    trackPreferences = currentMerge.uploadTrackItems,
                    historyTombstones = currentMerge.tombstones,
                ),
            )
            when (val putRes = storage.putFile(config, PLAYBACK_BACKUP_FILE, payload, currentEtag?.ifBlank { null })) {
                is RemotePutResult.Success -> return putRes.etag ?: currentEtag
                is RemotePutResult.Conflict -> {
                    if (dirRetried) throw RemoteStorageException.NetworkException("远端目录创建冲突，请稍后重试")
                    dirRetried = true
                    storage.ensureDirectory(config)
                }
                is RemotePutResult.PreconditionFailed -> {
                    if (conflictRetried) throw RemoteStorageException.NetworkException("云端播放备份并发修改冲突，请重试")
                    conflictRetried = true
                    val freshFetch = storage.fetchFile(config, PLAYBACK_BACKUP_FILE, null)
                    val (freshRemote, freshEtag) = when (freshFetch) {
                        is RemoteFetchResult.Success -> parseBackupSnapshot(freshFetch.body) to freshFetch.etag
                        is RemoteFetchResult.NotFound -> null to null
                        is RemoteFetchResult.NotModified -> null to freshFetch.etag
                    }
                    currentMerge = SyncMerger.mergePlaybackBackup(
                        localHistories = historyDao.getAll(),
                        localTracks = trackDao.getAll(),
                        localConfigs = configDao.getAll(),
                        localTombstones = syncTombstoneDao.getByTypes(listOf(SyncTombstoneEntity.TYPE_HISTORY)),
                        remoteSnapshot = freshRemote,
                        nowMs = nowMs,
                    )
                    if (currentMerge.localChanged) {
                        persistMergedBackup(currentMerge)
                    }
                    currentEtag = freshEtag
                }
            }
        }
    }

    private suspend fun persistMergedBackup(merged: SyncMerger.PlaybackMergeResult) {
        database.withTransaction {
            if (merged.deleteTrackKeys.isNotEmpty()) {
                trackDao.deleteByKeys(merged.deleteTrackKeys)
            }
            if (merged.deleteHistoryKeys.isNotEmpty()) {
                historyDao.deleteByKeys(merged.deleteHistoryKeys)
            }
            if (merged.histories.isNotEmpty()) {
                historyDao.upsertAll(merged.histories)
            }
            if (merged.trackPreferences.isNotEmpty()) {
                trackDao.upsertAll(merged.trackPreferences)
            }
            syncTombstoneDao.clearByTypes(listOf(SyncTombstoneEntity.TYPE_HISTORY))
            if (merged.tombstones.isNotEmpty()) {
                syncTombstoneDao.upsertAll(merged.tombstones)
            }
        }
    }

    private suspend fun forceUploadArchive(config: WebDavConfig, nowMs: Long): Boolean {
        _state.update { it.copy(status = SyncStatus.Uploading, message = "正在强制上传档案…") }
        storage.ensureDirectory(config)
        val snapshot = ArchiveSnapshot(
            schemaVersion = ArchiveSnapshot.CURRENT_SCHEMA_VERSION,
            exportedAt = nowMs,
            watchRecords = watchRecordDao.getAll(),
            readingRecords = readingRecordDao.getAll(),
            archiveTombstones = syncTombstoneDao.getByTypes(
                listOf(SyncTombstoneEntity.TYPE_WATCH, SyncTombstoneEntity.TYPE_READING),
            ),
        )
        val res = storage.putFile(config, ARCHIVE_FILE, json.encodeToString(snapshot), ifMatch = null)
        val etag = (res as? RemotePutResult.Success)?.etag
        webDavConfigRepository.recordArchiveSyncSuccess(etag, nowMs)
        return true
    }

    private suspend fun forceRestoreArchive(config: WebDavConfig, nowMs: Long): Boolean {
        val fetchRes = storage.fetchFile(config, ARCHIVE_FILE, null)
        val (snapshot, etag) = when (fetchRes) {
            is RemoteFetchResult.Success -> parseArchiveSnapshot(fetchRes.body) to fetchRes.etag
            is RemoteFetchResult.NotFound -> throw RemoteStorageException.NotFoundException("云端不存在档案文件 archive.json")
            is RemoteFetchResult.NotModified -> throw RemoteStorageException.NetworkException("未获取到远端档案内容")
        }
        _state.update { it.copy(status = SyncStatus.Merging, message = "正在恢复本地观影与阅读档案…") }
        database.withTransaction {
            watchRecordDao.clear()
            readingRecordDao.clear()
            syncTombstoneDao.clearByTypes(listOf(SyncTombstoneEntity.TYPE_WATCH, SyncTombstoneEntity.TYPE_READING))
            if (snapshot.watchRecords.isNotEmpty()) watchRecordDao.upsertAll(snapshot.watchRecords)
            if (snapshot.readingRecords.isNotEmpty()) readingRecordDao.upsertAll(snapshot.readingRecords)
            if (snapshot.archiveTombstones.isNotEmpty()) syncTombstoneDao.upsertAll(snapshot.archiveTombstones)
        }
        webDavConfigRepository.recordArchiveSyncSuccess(etag, nowMs)
        return true
    }

    private suspend fun forceUploadBackup(config: WebDavConfig, nowMs: Long) {
        storage.ensureDirectory(config)
        val histories = historyDao.getAll()
        val syncKeyByRawKey = histories.associate {
            it.key to SyncKeys.historySyncKey(it.configUrl, it.siteKey, it.vodId)
        }
        val tracks = trackDao.getAll().mapNotNull { pref ->
            val syncKey = syncKeyByRawKey[pref.key] ?: return@mapNotNull null
            TrackPreferenceSyncItem.fromTrackPreference(syncKey, pref)
        }
        val snapshot = PlaybackBackupSnapshot(
            schemaVersion = PlaybackBackupSnapshot.CURRENT_SCHEMA_VERSION,
            exportedAt = nowMs,
            histories = histories.map { HistorySyncItem.fromHistory(it) },
            trackPreferences = tracks,
            historyTombstones = syncTombstoneDao.getByTypes(listOf(SyncTombstoneEntity.TYPE_HISTORY)),
        )
        val res = storage.putFile(config, PLAYBACK_BACKUP_FILE, json.encodeToString(snapshot), ifMatch = null)
        val etag = (res as? RemotePutResult.Success)?.etag
        webDavConfigRepository.recordBackupSyncSuccess(etag, nowMs)
    }

    private suspend fun forceRestoreBackup(config: WebDavConfig, nowMs: Long) {
        val fetchRes = storage.fetchFile(config, PLAYBACK_BACKUP_FILE, null)
        val (snapshot, etag) = when (fetchRes) {
            is RemoteFetchResult.Success -> parseBackupSnapshot(fetchRes.body) to fetchRes.etag
            is RemoteFetchResult.NotFound -> return
            is RemoteFetchResult.NotModified -> return
        }
        val localConfigs = configDao.getAll()
        // 通过 mergePlaybackBackup 对空本地数据集执行重绑定（完美复用按 configUrl 绑本地订阅规则）
        val bound = SyncMerger.mergePlaybackBackup(
            localHistories = emptyList(),
            localTracks = emptyList(),
            localConfigs = localConfigs,
            localTombstones = emptyList(),
            remoteSnapshot = snapshot,
            nowMs = nowMs,
        )
        database.withTransaction {
            trackDao.clear()
            historyDao.clear()
            syncTombstoneDao.clearByTypes(listOf(SyncTombstoneEntity.TYPE_HISTORY))
            if (bound.histories.isNotEmpty()) historyDao.upsertAll(bound.histories)
            if (bound.trackPreferences.isNotEmpty()) trackDao.upsertAll(bound.trackPreferences)
            if (bound.tombstones.isNotEmpty()) syncTombstoneDao.upsertAll(bound.tombstones)
        }
        webDavConfigRepository.recordBackupSyncSuccess(etag, nowMs)
    }

    private suspend fun maybeCreateMonthlyBackup(
        config: WebDavConfig,
        lastYm: String,
        nowMs: Long,
    ) {
        val currentYm = YearMonth.now().format(YM_FORMATTER)
        if (currentYm == lastYm) return
        val watches = watchRecordDao.getAll()
        val readings = readingRecordDao.getAll()
        if (watches.isEmpty() && readings.isEmpty()) return

        runCatching {
            storage.ensureDirectory(config, BACKUPS_SUBDIR)
            val existingFiles = storage.listFiles(config, BACKUPS_SUBDIR)
            val targetName = "$currentYm.json"
            if (targetName !in existingFiles) {
                val tombstones = syncTombstoneDao.getByTypes(
                    listOf(SyncTombstoneEntity.TYPE_WATCH, SyncTombstoneEntity.TYPE_READING),
                )
                val payload = json.encodeToString(
                    ArchiveSnapshot(
                        schemaVersion = ArchiveSnapshot.CURRENT_SCHEMA_VERSION,
                        exportedAt = nowMs,
                        watchRecords = watches,
                        readingRecords = readings,
                        archiveTombstones = tombstones,
                    ),
                )
                storage.putFile(config, "$BACKUPS_SUBDIR/$targetName", payload, ifMatch = null)
            }
            val monthlyFiles = (existingFiles + targetName)
                .distinct()
                .filter { MONTHLY_BACKUP_REGEX.matches(it) }
                .sorted()
            if (monthlyFiles.size > MAX_MONTHLY_BACKUPS) {
                val toDelete = monthlyFiles.take(monthlyFiles.size - MAX_MONTHLY_BACKUPS)
                for (name in toDelete) {
                    storage.deleteFile(config, "$BACKUPS_SUBDIR/$name")
                }
            }
            webDavConfigRepository.setLastMonthlyBackupYm(currentYm)
        }.onFailure { err ->
            Timber.w(err, "写入月度只读快照失败（不影响主同步结果）")
        }
    }

    private fun parseArchiveSnapshot(raw: String): ArchiveSnapshot {
        val parsed = runCatching { json.decodeFromString<ArchiveSnapshot>(raw) }
            .getOrElse { throw IllegalStateException("云端档案 JSON 格式异常，已保护本地数据", it) }
        if (parsed.schemaVersion != ArchiveSnapshot.CURRENT_SCHEMA_VERSION) {
            throw IllegalStateException("云端档案版本过新 (v${parsed.schemaVersion})，请升级客户端后再同步")
        }
        return parsed
    }

    private fun parseBackupSnapshot(raw: String): PlaybackBackupSnapshot {
        val parsed = runCatching { json.decodeFromString<PlaybackBackupSnapshot>(raw) }
            .getOrElse { throw IllegalStateException("云端播放备份 JSON 格式异常，已保护本地数据", it) }
        if (parsed.schemaVersion != PlaybackBackupSnapshot.CURRENT_SCHEMA_VERSION) {
            throw IllegalStateException("云端播放备份版本过新 (v${parsed.schemaVersion})，请升级客户端后再同步")
        }
        return parsed
    }

    private fun formatClock(epochMs: Long): String =
        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(epochMs))

    companion object {
        const val ARCHIVE_FILE = "archive.json"
        const val PLAYBACK_BACKUP_FILE = "playback_backup.json"
        const val BACKUPS_SUBDIR = "backups"

        private const val DEBOUNCE_MS = 15_000L
        private const val COOLDOWN_MS = 10L * 60L * 1000L
        private const val MAX_MONTHLY_BACKUPS = 12

        private val BACKOFF_STEPS_MS = longArrayOf(
            5L * 60L * 1000L,
            15L * 60L * 1000L,
            30L * 60L * 1000L,
            60L * 60L * 1000L,
        )
        private val YM_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM", Locale.US)
        private val MONTHLY_BACKUP_REGEX = Regex("""\d{4}-\d{2}\.json""")
    }
}
