package com.mewbox.tv.player

import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.exoplayer.ExoPlayer
import com.mewbox.tv.bean.TrackPreference
import timber.log.Timber

/**
 * 播放器轨道（音轨 / 字幕 / 视频）管理与偏好恢复协作者。
 */
internal class PlayerTrackController(
    private val playerProvider: () -> ExoPlayer,
    private val onTracksUpdated: (
        subtitles: List<PlayerTrack>,
        audios: List<PlayerTrack>,
        videos: List<PlayerTrack>,
        isSubtitleDisabled: Boolean,
    ) -> Unit,
) {
    private var currentHistoryKey: String? = null
    private val targetPreferences = mutableMapOf<Int, TrackPreference>()
    private val restoredTypes = mutableSetOf<Int>()

    fun resetRestoredTypes() {
        restoredTypes.clear()
    }

    /**
     * 若发生音频解码器初始化失败或不支持，且当前设置了音轨 override，自动恢复系统自适应音轨。
     */
    fun recoverFromAudioTrackErrorIfOverridden(error: PlaybackException): Boolean {
        if ((error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
                error.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ||
                error.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED) &&
            targetPreferences.containsKey(C.TRACK_TYPE_AUDIO)
        ) {
            val exoPlayer = playerProvider()
            Timber.w("ExoPlayer 音频解码失败，清除音轨偏好并尝试自适应恢复")
            targetPreferences.remove(C.TRACK_TYPE_AUDIO)
            val resetParams = exoPlayer.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
                .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                .build()
            exoPlayer.trackSelectionParameters = resetParams
            com.mewbox.tv.util.AppToast.show("音轨解码失败，已自动恢复默认音轨")
            exoPlayer.prepare()
            exoPlayer.play()
            return true
        }
        return false
    }

    fun onTracksChanged(tracks: Tracks) {
        restorePendingTracks(tracks)
        updateTracks(playerProvider().currentTracks)
    }

    /**
     * 设置当前播放会话（剧集 Key 与已持久化的轨道偏好）。
     * 会在切集或从历史进度进入时被调用。
     */
    fun setPlaybackSession(historyKey: String, preferences: List<TrackPreference>) {
        currentHistoryKey = historyKey
        targetPreferences.clear()
        restoredTypes.clear()
        for (pref in preferences) {
            targetPreferences[pref.type] = pref
        }
        val exoPlayer = playerProvider()
        val tracks = exoPlayer.currentTracks
        if (!tracks.isEmpty) {
            restorePendingTracks(tracks)
            updateTracks(exoPlayer.currentTracks)
        }
    }

    /**
     * 依据当前偏好智能恢复未应用的字幕/音轨/视轨
     */
    private fun restorePendingTracks(tracks: Tracks) {
        if (tracks.isEmpty || targetPreferences.isEmpty()) return
        val exoPlayer = playerProvider()
        var paramsBuilder: TrackSelectionParameters.Builder? = null

        for ((type, preference) in targetPreferences) {
            if (restoredTypes.contains(type)) continue

            if (preference.isDisabled) {
                // 恢复关闭字幕
                if (paramsBuilder == null) {
                    paramsBuilder = exoPlayer.trackSelectionParameters.buildUpon()
                }
                paramsBuilder.setTrackTypeDisabled(type, true)
                paramsBuilder.clearOverridesOfType(type)
                restoredTypes.add(type)
                Timber.d("restorePendingTracks: 成功恢复轨道禁用状态 type=%d", type)
                continue
            }

            // 智能多维匹配
            val match = PlayerTrackMatcher.findBestMatch(tracks, preference)
            if (match != null) {
                // 安全防线：若历史记录匹配到的偏好轨道在当前设备不受支持，跳过恢复，避免起播假死
                if (!match.group.isTrackSupported(match.trackIndex)) {
                    Timber.w("restorePendingTracks: 偏好匹配到的轨道不受当前设备支持，跳过恢复 type=%d", type)
                    restoredTypes.add(type)
                    continue
                }
                val override = TrackSelectionOverride(
                    match.group.mediaTrackGroup,
                    match.trackIndex,
                )
                if (paramsBuilder == null) {
                    paramsBuilder = exoPlayer.trackSelectionParameters.buildUpon()
                }
                paramsBuilder.setTrackTypeDisabled(type, false)
                paramsBuilder.setOverrideForType(override)
                restoredTypes.add(type)
                Timber.d(
                    "restorePendingTracks: 智能恢复轨道 type=%d, candidate=%s, score=%d",
                    type,
                    match.format.label ?: match.format.language,
                    match.score,
                )
            }
        }

        if (paramsBuilder != null) {
            exoPlayer.trackSelectionParameters = paramsBuilder.build()
        }
    }

    /**
     * 解析 ExoPlayer 当前所有的轨道组并映射为响应式 PlayerTrack 实体
     */
    private fun updateTracks(tracks: Tracks) {
        val exoPlayer = playerProvider()
        val disabledTypes = exoPlayer.trackSelectionParameters.disabledTrackTypes
        val isSubDisabled = disabledTypes.contains(C.TRACK_TYPE_TEXT)

        val subtitles = mutableListOf<PlayerTrack>()
        val audios = mutableListOf<PlayerTrack>()
        val videos = mutableListOf<PlayerTrack>()

        var textGroupIdx = 0
        var audioGroupIdx = 0
        var videoGroupIdx = 0

        for (group in tracks.groups) {
            when (group.type) {
                C.TRACK_TYPE_TEXT -> {
                    for (i in 0 until group.length) {
                        subtitles.add(createPlayerTrack(group, i, textGroupIdx))
                    }
                    textGroupIdx++
                }
                C.TRACK_TYPE_AUDIO -> {
                    for (i in 0 until group.length) {
                        audios.add(createPlayerTrack(group, i, audioGroupIdx))
                    }
                    audioGroupIdx++
                }
                C.TRACK_TYPE_VIDEO -> {
                    for (i in 0 until group.length) {
                        videos.add(createPlayerTrack(group, i, videoGroupIdx))
                    }
                    videoGroupIdx++
                }
            }
        }

        onTracksUpdated(subtitles, audios, videos, isSubDisabled)
    }

    private fun createPlayerTrack(
        group: Tracks.Group,
        trackIndex: Int,
        groupIndex: Int,
    ): PlayerTrack {
        val format = group.getTrackFormat(trackIndex)
        val isSelected = group.isTrackSelected(trackIndex)
        val isSupported = group.isTrackSupported(trackIndex)
        val type = group.type

        val name = PlayerTrackFormatter.formatTrackTitle(format, type, trackIndex)
        val details = PlayerTrackFormatter.formatTrackDetails(format, type)
        val formatDesc = PlayerTrackMatcher.describeFormat(format)

        return PlayerTrack(
            id = "${type}_${groupIndex}_${trackIndex}",
            name = name,
            type = type,
            isSelected = isSelected,
            isSupported = isSupported,
            groupIndex = groupIndex,
            trackIndex = trackIndex,
            language = format.language,
            label = format.label,
            width = if (format.width != C.LENGTH_UNSET) format.width else 0,
            height = if (format.height != C.LENGTH_UNSET) format.height else 0,
            details = details,
            formatDescription = formatDesc,
        )
    }

    /**
     * 选中指定轨道（对齐 FongMi TrackSelectionOverride）并更新当前会话偏好
     * @return true 表示切换成功，false 表示目标轨道不受当前设备解码器支持
     */
    fun selectTrack(track: PlayerTrack, onPersist: ((TrackPreference) -> Unit)? = null): Boolean {
        val exoPlayer = playerProvider()
        val groups = exoPlayer.currentTracks.groups.filter { it.type == track.type }
        val targetGroup = groups.getOrNull(track.groupIndex) ?: return false

        // 安全防线：若设备硬件/系统解码器不支持该轨道（如手机缺失 DTS 硬解），拒绝强行 Override，避免播放器静默假死
        if (!targetGroup.isTrackSupported(track.trackIndex)) {
            Timber.w(
                "selectTrack: 目标轨道不受设备解码器支持 type=%d, groupIdx=%d, trackIdx=%d, name=%s",
                track.type,
                track.groupIndex,
                track.trackIndex,
                track.name,
            )
            return false
        }

        val override = TrackSelectionOverride(targetGroup.mediaTrackGroup, track.trackIndex)
        val params = exoPlayer.trackSelectionParameters
            .buildUpon()
            .setTrackTypeDisabled(track.type, false)
            .setOverrideForType(override)
            .build()
        exoPlayer.trackSelectionParameters = params

        val pref = track.toPreference(currentHistoryKey.orEmpty())
        targetPreferences[track.type] = pref
        restoredTypes.add(track.type)
        onPersist?.invoke(pref)

        updateTracks(exoPlayer.currentTracks)
        return true
    }

    /**
     * 禁用或开启指定轨道类型（如关闭字幕）
     */
    fun setTrackTypeDisabled(type: Int, disabled: Boolean, onPersist: ((TrackPreference) -> Unit)? = null) {
        val exoPlayer = playerProvider()
        val builder = exoPlayer.trackSelectionParameters
            .buildUpon()
            .setTrackTypeDisabled(type, disabled)
        if (disabled) {
            builder.clearOverridesOfType(type)
            val pref = TrackPreference(
                key = currentHistoryKey.orEmpty(),
                type = type,
                name = if (type == C.TRACK_TYPE_TEXT) "关闭字幕" else "禁用",
                format = TrackPreference.DISABLED_FORMAT,
                isDisabled = true,
                updatedAt = System.currentTimeMillis(),
            )
            targetPreferences[type] = pref
            restoredTypes.add(type)
            onPersist?.invoke(pref)
        }
        exoPlayer.trackSelectionParameters = builder.build()
        updateTracks(exoPlayer.currentTracks)
    }

    /**
     * 重置轨道类型到系统自适应默认配置
     */
    fun resetTrackTypeToDefault(type: Int, onPersist: (() -> Unit)? = null) {
        val exoPlayer = playerProvider()
        val params = exoPlayer.trackSelectionParameters
            .buildUpon()
            .setTrackTypeDisabled(type, false)
            .clearOverridesOfType(type)
            .build()
        exoPlayer.trackSelectionParameters = params

        targetPreferences.remove(type)
        restoredTypes.add(type)
        onPersist?.invoke()

        updateTracks(exoPlayer.currentTracks)
    }
}
