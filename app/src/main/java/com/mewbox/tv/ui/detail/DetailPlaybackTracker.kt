package com.mewbox.tv.ui.detail

import android.os.SystemClock
import com.mewbox.tv.api.config.SettingsRepository
import com.mewbox.tv.api.tmdb.bean.TmdbDetail
import com.mewbox.tv.bean.Episode
import com.mewbox.tv.bean.Flag
import com.mewbox.tv.bean.History
import com.mewbox.tv.bean.Site
import com.mewbox.tv.bean.Vod
import com.mewbox.tv.domain.SiteRepository
import com.mewbox.tv.domain.archive.ArchiveRepository
import com.mewbox.tv.domain.archive.ArchiveRules
import com.mewbox.tv.domain.archive.WatchSessionInput
import com.mewbox.tv.domain.sync.SyncCoordinator
import com.mewbox.tv.player.PlaybackState
import com.mewbox.tv.player.Players
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import timber.log.Timber
import javax.inject.Inject

/**
 * 详情页播放会话与历史进度追踪器：
 * - 维护播放器状态监听机（首帧播放确认、5 秒节流记录、片尾自动跳过、自动下一集）
 * - 基于单调时钟精确统计真实观看时长（暂停/缓冲/拖动进度条不计入）
 * - 会话结束时自动采集永久观影档案并触发 15 秒防抖云同步
 */
class DetailPlaybackTracker internal constructor(
    private val repository: SiteRepository,
    private val settingsRepository: SettingsRepository,
    val players: Players,
    private val onRecordWatch: suspend (WatchSessionInput) -> Boolean,
    private val onScheduleSync: (includeBackup: Boolean) -> Unit,
    private val elapsedClockMs: () -> Long,
) {
    @Inject
    constructor(
        repository: SiteRepository,
        settingsRepository: SettingsRepository,
        players: Players,
        archiveRepository: ArchiveRepository,
        syncCoordinator: SyncCoordinator,
    ) : this(
        repository = repository,
        settingsRepository = settingsRepository,
        players = players,
        onRecordWatch = { input -> archiveRepository.recordWatchSession(input) },
        onScheduleSync = { includeBackup -> syncCoordinator.scheduleDebouncedSync(includeBackup) },
        elapsedClockMs = { SystemClock.elapsedRealtime() },
    )

    data class ActivePlaySession(
        val site: Site,
        val vod: Vod,
        val flag: Flag,
        val episode: Episode,
        val totalEpisodes: Int = flag.episodes.size,
        var hasSucceeded: Boolean = false,
        var lastSavedPositionMs: Long = -1L,
        var lastKnownPositionMs: Long = 0L,
        var lastKnownDurationMs: Long = 0L,
        val watchTimer: WatchTimeAccumulator = WatchTimeAccumulator(),
        var flushedWatchMs: Long = 0L,
        var hasRecordedArchive: Boolean = false,
        var tmdbDetail: TmdbDetail? = null,
        var tmdbImageBase: String = "",
    )

    class WatchTimeAccumulator(
        private val elapsedClockMs: () -> Long = { SystemClock.elapsedRealtime() },
    ) {
        var accumulatedMs: Long = 0L
            private set
        private var playingSinceMs: Long? = null

        fun onPlayerState(playbackState: PlaybackState, isPlaying: Boolean) {
            if (playbackState == PlaybackState.READY && isPlaying) {
                resume()
            } else {
                pause()
            }
        }

        fun resume() {
            if (playingSinceMs == null) {
                playingSinceMs = elapsedClockMs()
            }
        }

        fun pause() {
            val since = playingSinceMs ?: return
            accumulatedMs += (elapsedClockMs() - since).coerceAtLeast(0L)
            playingSinceMs = null
        }
    }

    var activeSession: ActivePlaySession? = null
        private set

    private var playbackEndHandled: Boolean = false
    private var endingSkipHandled: Boolean = false
    private val ioScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    fun createSession(
        site: Site,
        vod: Vod,
        flag: Flag,
        episode: Episode,
        opening: Long,
        ending: Long,
        tmdbDetail: TmdbDetail? = null,
        tmdbImageBase: String = "",
    ) {
        saveActiveSessionIfSucceeded(opening, ending)
        activeSession = ActivePlaySession(
            site = site,
            vod = vod,
            flag = flag,
            episode = episode,
            totalEpisodes = flag.episodes.size,
            hasSucceeded = false,
            watchTimer = WatchTimeAccumulator(elapsedClockMs),
            tmdbDetail = tmdbDetail,
            tmdbImageBase = tmdbImageBase,
        )
        playbackEndHandled = false
        endingSkipHandled = false
    }

    fun updateTmdbInfo(tmdbDetail: TmdbDetail?, tmdbImageBase: String) {
        activeSession?.let { session ->
            session.tmdbDetail = tmdbDetail
            session.tmdbImageBase = tmdbImageBase
        }
    }

    fun clearSession() {
        activeSession?.let { pauseWatchClock(it) }
        activeSession = null
        playbackEndHandled = false
        endingSkipHandled = false
    }

    /**
     * 当原片海报缺失或加载失败并从 TMDB 补充高清海报后，同步更新当前播放会话与已存在的历史记录
     */
    fun updateVodPic(siteKey: String, vodId: String, vodPic: String) {
        if (vodPic.isBlank()) return
        activeSession?.let { session ->
            if (session.site.key == siteKey && session.vod.vodId == vodId && session.vod.vodPic != vodPic) {
                activeSession = session.copy(vod = session.vod.copy(vodPic = vodPic))
            }
        }
        ioScope.launch {
            try {
                val existing = repository.getHistory(siteKey, vodId)
                if (existing != null && existing.vodPic != vodPic) {
                    repository.saveHistory(existing.copy(vodPic = vodPic))
                    Timber.i("补充更新播放历史海报: $siteKey/$vodId -> $vodPic")
                }
            } catch (e: Exception) {
                Timber.w(e, "补充更新播放历史海报失败: $siteKey/$vodId")
            }
        }
    }

    /**
     * 监听播放器状态：
     * - 仅当 READY && isPlaying 时推进单调时钟真实观看时长
     * - 播放期间仅本地保存历史检查点，严禁发起网络同步
     */
    fun observePlayerState(
        scope: CoroutineScope,
        getOpening: () -> Long,
        getEnding: () -> Long,
        onPlaybackStarted: (resumeEpisodeText: String) -> Unit,
        onAutoPlayNext: () -> Unit,
    ) {
        scope.launch {
            players.state.collect { playerState ->
                val session = activeSession ?: return@collect
                when (playerState.playbackState) {
                    PlaybackState.READY -> {
                        playbackEndHandled = false
                        session.lastKnownPositionMs = playerState.currentPosition
                        if (playerState.duration > 0L) {
                            session.lastKnownDurationMs = playerState.duration
                        }
                        if (playerState.isPlaying) {
                            resumeWatchClock(session)
                        } else {
                            pauseWatchClock(session)
                        }

                        if (!session.hasSucceeded) {
                            if (playerState.isPlaying) {
                                session.hasSucceeded = true
                                session.lastSavedPositionMs = playerState.currentPosition
                                saveSessionHistory(session, session.lastKnownPositionMs, session.lastKnownDurationMs, getOpening(), getEnding())
                                onPlaybackStarted(session.episode.name)
                            }
                        } else if (!playerState.isPlaying ||
                            kotlin.math.abs(playerState.currentPosition - session.lastSavedPositionMs) >= 5_000L
                        ) {
                            session.lastSavedPositionMs = playerState.currentPosition
                            saveSessionHistory(session, session.lastKnownPositionMs, session.lastKnownDurationMs, getOpening(), getEnding())
                        }

                        // 片尾自动跳过：对齐 FongMi VodPlaybackController
                        val ending = getEnding()
                        val opening = getOpening()
                        if (ending > 0L &&
                            playerState.duration > ending &&
                            playerState.currentPosition > opening &&
                            playerState.isPlaying
                        ) {
                            val remaining = playerState.duration - playerState.currentPosition
                            if (remaining <= ending) {
                                if (!endingSkipHandled) {
                                    endingSkipHandled = true
                                    playbackEndHandled = true // 避免随后 ENDED 重复触发跳集
                                    Timber.i("触发片尾自动跳过: remaining=${remaining}ms, ending=${ending}ms")
                                    flushArchiveAndScheduleSync(
                                        session = session,
                                        positionMs = session.lastKnownPositionMs,
                                        durationMs = session.lastKnownDurationMs,
                                        reachedEndOrEndingSkip = true,
                                    )
                                    onAutoPlayNext()
                                }
                            } else {
                                endingSkipHandled = false
                            }
                        }
                    }
                    PlaybackState.ENDED -> {
                        pauseWatchClock(session)
                        if (!playbackEndHandled && !endingSkipHandled) {
                            playbackEndHandled = true
                            if (session.hasSucceeded) {
                                if (playerState.currentPosition > 0L) {
                                    session.lastKnownPositionMs = playerState.currentPosition
                                }
                                if (playerState.duration > 0L) {
                                    session.lastKnownDurationMs = playerState.duration
                                }
                                session.lastSavedPositionMs = session.lastKnownPositionMs
                                saveSessionHistory(session, session.lastKnownPositionMs, session.lastKnownDurationMs, getOpening(), getEnding())
                                flushArchiveAndScheduleSync(
                                    session = session,
                                    positionMs = session.lastKnownPositionMs,
                                    durationMs = session.lastKnownDurationMs,
                                    reachedEndOrEndingSkip = true,
                                )
                                onAutoPlayNext()
                            }
                        }
                    }
                    PlaybackState.ERROR -> {
                        pauseWatchClock(session)
                        playbackEndHandled = false
                        if (!session.hasSucceeded) {
                            activeSession = null
                        }
                    }
                    PlaybackState.IDLE, PlaybackState.BUFFERING -> {
                        pauseWatchClock(session)
                    }
                }
            }
        }
    }

    fun saveActiveSessionIfSucceeded(opening: Long, ending: Long) {
        activeSession?.takeIf { it.hasSucceeded }?.let { prev ->
            pauseWatchClock(prev)
            val playerState = players.state.value
            val pos = playerState.currentPosition.takeIf { it > 0L } ?: prev.lastKnownPositionMs
            val dur = playerState.duration.takeIf { it > 0L } ?: prev.lastKnownDurationMs
            saveSessionHistory(prev, pos, dur, opening, ending)
            flushArchiveAndScheduleSync(prev, pos, dur, reachedEndOrEndingSkip = false)
        }
    }

    fun handleExitFullscreen(opening: Long, ending: Long): Boolean {
        val session = activeSession
        return if (session != null && session.hasSucceeded) {
            pauseWatchClock(session)
            val playerState = players.state.value
            val pos = playerState.currentPosition.takeIf { it > 0L } ?: session.lastKnownPositionMs
            val dur = playerState.duration.takeIf { it > 0L } ?: session.lastKnownDurationMs
            players.pause()
            saveSessionHistory(session, pos, dur, opening, ending)
            flushArchiveAndScheduleSync(session, pos, dur, reachedEndOrEndingSkip = false)
            true
        } else {
            activeSession?.let { pauseWatchClock(it) }
            activeSession = null
            players.stop()
            false
        }
    }

    fun handleCleared(opening: Long, ending: Long) {
        val session = activeSession
        if (session != null && session.hasSucceeded) {
            pauseWatchClock(session)
            val playerState = players.state.value
            val pos = playerState.currentPosition.takeIf { it > 0L } ?: session.lastKnownPositionMs
            val dur = playerState.duration.takeIf { it > 0L } ?: session.lastKnownDurationMs
            saveSessionHistory(session, pos, dur, opening, ending)
            flushArchiveAndScheduleSync(session, pos, dur, reachedEndOrEndingSkip = false)
        }
        activeSession = null
        players.stop()
    }

    private fun resumeWatchClock(session: ActivePlaySession) {
        session.watchTimer.resume()
    }

    private fun pauseWatchClock(session: ActivePlaySession) {
        session.watchTimer.pause()
    }

    internal fun flushArchiveAndScheduleSync(
        session: ActivePlaySession,
        positionMs: Long,
        durationMs: Long,
        reachedEndOrEndingSkip: Boolean,
    ) {
        pauseWatchClock(session)
        val totalSessionMs = session.watchTimer.accumulatedMs
        val totalSessionSec = totalSessionMs / 1000L
        val deltaSec = ((totalSessionMs - session.flushedWatchMs) / 1000L).coerceAtLeast(0L)
        val progress = ArchiveRules.calculateProgress(positionMs, durationMs)
        val shouldRecord = session.hasRecordedArchive ||
            ArchiveRules.shouldRecordWatch(totalSessionSec, progress, reachedEndOrEndingSkip)

        val input = if (shouldRecord && (deltaSec > 0L || reachedEndOrEndingSkip || !session.hasRecordedArchive)) {
            session.flushedWatchMs += deltaSec * 1000L
            session.hasRecordedArchive = true
            WatchSessionInput(
                rawTitle = session.vod.vodName,
                fallbackPosterUrl = session.vod.vodPic,
                episodeName = session.episode.name,
                episodeIndex = session.episode.index,
                totalEpisodes = session.totalEpisodes,
                positionMs = positionMs,
                durationMs = durationMs,
                accumulatedWatchSeconds = deltaSec,
                reachedEndOrEndingSkip = reachedEndOrEndingSkip,
                tmdbDetail = session.tmdbDetail,
                tmdbImageBase = session.tmdbImageBase,
            )
        } else {
            null
        }

        ioScope.launch {
            if (input != null) {
                runCatching { onRecordWatch(input) }
                    .onFailure { Timber.w(it, "采集永久观影档案失败") }
            }
            onScheduleSync(true)
        }
    }

    fun saveSessionHistory(
        session: ActivePlaySession,
        positionMs: Long,
        durationMs: Long,
        opening: Long,
        ending: Long,
    ) {
        val site = session.site
        val vod = session.vod
        val flag = session.flag
        val episode = session.episode
        ioScope.launch {
            try {
                val currentConfigId = repository.getActiveConfigId()
                val currentConfigUrl = settingsRepository.currentConfigUrl
                val currentConfigName = repository.getConfigDesc(currentConfigUrl)
                val history = History(
                    key = History.key(site.key, vod.vodId, currentConfigId),
                    configId = currentConfigId,
                    configUrl = currentConfigUrl,
                    configName = currentConfigName,
                    siteKey = site.key,
                    siteName = site.name,
                    vodId = vod.vodId,
                    vodName = vod.vodName,
                    vodPic = vod.vodPic,
                    vodFlag = flag.flag,
                    episodeName = episode.name,
                    episodeUrl = episode.url,
                    episodeIndex = episode.index,
                    position = positionMs.coerceAtLeast(0L),
                    duration = durationMs.coerceAtLeast(0L),
                    opening = opening,
                    ending = ending,
                )
                repository.saveHistory(history)
                Timber.i("成功记录播放历史: ${vod.vodName} - ${episode.name}, position=$positionMs, key=${history.key}")
            } catch (e: Exception) {
                Timber.e(e, "保存播放历史失败")
            }
        }
    }

    fun persistOpEd(
        site: Site,
        vod: Vod,
        flag: Flag?,
        episode: Episode?,
        opening: Long,
        ending: Long,
    ) {
        ioScope.launch {
            try {
                val existing = repository.getHistory(site.key, vod.vodId)
                val currentConfigId = repository.getActiveConfigId()
                val currentConfigUrl = settingsRepository.currentConfigUrl
                val currentConfigName = repository.getConfigDesc(currentConfigUrl)
                val toSave = existing?.copy(
                    opening = opening,
                    ending = ending,
                    updatedAt = System.currentTimeMillis(),
                ) ?: History(
                    key = History.key(site.key, vod.vodId, currentConfigId),
                    configId = currentConfigId,
                    configUrl = currentConfigUrl,
                    configName = currentConfigName,
                    siteKey = site.key,
                    siteName = site.name,
                    vodId = vod.vodId,
                    vodName = vod.vodName,
                    vodPic = vod.vodPic,
                    vodFlag = flag?.flag.orEmpty(),
                    episodeName = episode?.name.orEmpty(),
                    episodeUrl = episode?.url.orEmpty(),
                    episodeIndex = episode?.index ?: 0,
                    position = players.state.value.currentPosition.coerceAtLeast(0L),
                    duration = players.state.value.duration.coerceAtLeast(0L),
                    opening = opening,
                    ending = ending,
                )
                repository.saveHistory(toSave)
            } catch (e: Exception) {
                Timber.e(e, "持久化保存片头片尾失败")
            }
        }
    }
}
