package com.mewbox.tv.reader.tts

import android.content.Context
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import timber.log.Timber
import java.io.File

/**
 * 听书网络语音独立轻量 ExoPlayer 封装（严格与影视播放器隔离）。
 */
internal class TtsExoAudioPlayer(
    private val context: Context,
    private val onSentenceTransition: (sentenceIndex: Int) -> Unit,
    private val onPlaybackEnded: () -> Unit,
    private val onPlayerError: (PlaybackException) -> Unit,
) {
    private var audioPlayer: ExoPlayer? = null

    private fun ensurePlayer(): ExoPlayer {
        audioPlayer?.let { return it }
        val attrs = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
            .build()
        val player = ExoPlayer.Builder(context)
            .setAudioAttributes(attrs, false)
            .setHandleAudioBecomingNoisy(true)
            .build()
        player.addListener(
            object : Player.Listener {
                override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                    val idx = mediaItem?.mediaId?.toIntOrNull() ?: return
                    onSentenceTransition(idx)
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_ENDED) {
                        onPlaybackEnded()
                    }
                }

                override fun onPlayerError(error: PlaybackException) {
                    Timber.w(error, "听书 ExoPlayer 播放出错")
                    onPlayerError(error)
                }
            },
        )
        audioPlayer = player
        return player
    }

    fun playSingle(sentenceIndex: Int, file: File) {
        val player = ensurePlayer()
        player.stop()
        player.clearMediaItems()
        player.setMediaItem(buildMediaItem(sentenceIndex, file))
        player.prepare()
        player.play()
    }

    fun enqueue(sentenceIndex: Int, file: File) {
        audioPlayer?.addMediaItem(buildMediaItem(sentenceIndex, file))
    }

    fun resumeIfReady(): Boolean {
        val player = audioPlayer ?: return false
        if (player.mediaItemCount > 0 && player.playbackState != Player.STATE_IDLE) {
            player.play()
            return true
        }
        return false
    }

    fun pause() {
        audioPlayer?.pause()
    }

    fun stopAndClear() {
        audioPlayer?.stop()
        audioPlayer?.clearMediaItems()
    }

    fun resetPlaybackParameters() {
        audioPlayer?.playbackParameters = PlaybackParameters(1.0f)
    }

    private fun buildMediaItem(sentenceIndex: Int, file: File): MediaItem =
        MediaItem.Builder()
            .setUri(file.toURI().toString())
            .setMediaId(sentenceIndex.toString())
            .build()
}
