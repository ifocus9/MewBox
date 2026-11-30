package com.mewbox.tv.reader.tts

import android.content.Context
import android.media.AudioAttributes as AndroidAudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build

/**
 * 听书音频焦点管理器：负责请求/释放系统音频焦点并响应瞬时/永久抢占。
 */
internal class TtsAudioFocusHelper(
    context: Context,
    private val isPlaying: () -> Boolean,
    private val isPaused: () -> Boolean,
    private val onPauseForFocusLoss: () -> Unit,
    private val onResumeFromFocusGain: () -> Unit,
) {
    private val audioManager: AudioManager? = context.getSystemService(AudioManager::class.java)
    private var audioFocusRequest: AudioFocusRequest? = null
    private var pausedByFocusLoss = false

    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            -> {
                if (isPlaying()) {
                    pausedByFocusLoss = focusChange == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
                    onPauseForFocusLoss()
                }
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                if (pausedByFocusLoss && isPaused()) {
                    pausedByFocusLoss = false
                    onResumeFromFocusGain()
                }
            }
        }
    }

    fun resetFocusLossFlag() {
        pausedByFocusLoss = false
    }

    fun request() {
        val am = audioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    AndroidAudioAttributes.Builder()
                        .setUsage(AndroidAudioAttributes.USAGE_MEDIA)
                        .setContentType(AndroidAudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                .setOnAudioFocusChangeListener(focusChangeListener)
                .build()
            audioFocusRequest = req
            am.requestAudioFocus(req)
        } else {
            @Suppress("DEPRECATION")
            am.requestAudioFocus(
                focusChangeListener,
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN,
            )
        }
    }

    fun abandon() {
        val am = audioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            audioFocusRequest?.let { am.abandonAudioFocusRequest(it) }
            audioFocusRequest = null
        } else {
            @Suppress("DEPRECATION")
            am.abandonAudioFocus(focusChangeListener)
        }
    }
}
