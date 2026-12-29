package com.mewbox.tv.reader.tts

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.mewbox.tv.MainActivity
import com.mewbox.tv.R
import com.mewbox.tv.bean.TtsPlaybackStatus
import com.mewbox.tv.bean.TtsUiState
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import timber.log.Timber
import javax.inject.Inject

/**
 * 听书前台媒体服务：
 * - 在朗读活跃期间保活并提供通知栏「上一句 / 播放暂停 / 下一句 / 停止」控制
 * - 点击通知直接携带 mewbox://reader/{bookId} 回到对应书籍阅读页，不启动 Node.js
 */
@AndroidEntryPoint
class ReaderTtsService : Service() {

    @Inject lateinit var ttsController: ReaderTtsController

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var stateJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        stateJob = scope.launch {
            ttsController.state.collectLatest { state ->
                if (!state.isActive) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                } else {
                    val notification = buildNotification(state)
                    startForeground(NOTIFICATION_ID, notification)
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_TOGGLE -> ttsController.togglePlayPause()
            ACTION_PREV -> ttsController.previousSentence()
            ACTION_NEXT -> ttsController.nextSentence()
            ACTION_STOP -> ttsController.stop()
            else -> {
                val snapshot = ttsController.state.value
                if (snapshot.isActive) {
                    startForeground(NOTIFICATION_ID, buildNotification(snapshot))
                } else {
                    // Android 8+ startForegroundService 必须先调用 startForeground 再停止，防 RemoteServiceException
                    startForeground(NOTIFICATION_ID, buildNotification(snapshot))
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        stateJob?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            val channel = NotificationChannel(
                CHANNEL_ID,
                "听书朗读",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "控制后台听书朗读播放"
                setShowBadge(false)
            }
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(state: TtsUiState): Notification {
        val isPlaying = state.status == TtsPlaybackStatus.Playing || state.status == TtsPlaybackStatus.Loading
        val contentIntent = PendingIntent.getActivity(
            this,
            100,
            Intent(this, MainActivity::class.java).apply {
                action = Intent.ACTION_VIEW
                data = Uri.parse("mewbox://reader/${Uri.encode(state.bookId)}")
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val prevIntent = actionPendingIntent(ACTION_PREV, 101)
        val toggleIntent = actionPendingIntent(ACTION_TOGGLE, 102)
        val nextIntent = actionPendingIntent(ACTION_NEXT, 103)
        val stopIntent = actionPendingIntent(ACTION_STOP, 104)

        val title = state.bookTitle.ifBlank { "听书朗读中" }
        val subtitle = buildString {
            if (state.chapterTitle.isNotBlank()) append(state.chapterTitle)
            if (state.totalSentences > 0 && state.sentenceIndex >= 0) {
                if (isNotEmpty()) append(" · ")
                append("${state.sentenceIndex + 1}/${state.totalSentences}")
            }
        }.ifBlank {
            when (state.status) {
                TtsPlaybackStatus.Loading -> "正在合成语音…"
                TtsPlaybackStatus.Paused -> "已暂停"
                else -> "朗读中"
            }
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_mewbox)
            .setContentTitle(title)
            .setContentText(subtitle)
            .setContentIntent(contentIntent)
            .setOngoing(isPlaying)
            .setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(android.R.drawable.ic_media_previous, "上一句", prevIntent)
            .addAction(
                if (isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                if (isPlaying) "暂停" else "继续",
                toggleIntent,
            )
            .addAction(android.R.drawable.ic_media_next, "下一句", nextIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "停止", stopIntent)
            .build()
    }

    private fun actionPendingIntent(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(this, ReaderTtsService::class.java).setAction(action)
        return PendingIntent.getService(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    companion object {
        private const val CHANNEL_ID = "mewbox_reader_tts"
        private const val NOTIFICATION_ID = 3091

        private const val ACTION_TOGGLE = "com.mewbox.tv.tts.TOGGLE"
        private const val ACTION_PREV = "com.mewbox.tv.tts.PREV"
        private const val ACTION_NEXT = "com.mewbox.tv.tts.NEXT"
        private const val ACTION_STOP = "com.mewbox.tv.tts.STOP"

        fun ensureStarted(context: Context) {
            val intent = Intent(context, ReaderTtsService::class.java)
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }.onFailure { Timber.w(it, "启动 ReaderTtsService 失败") }
        }
    }
}
