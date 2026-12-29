package com.mewbox.tv.domain.dlna

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.mewbox.tv.MainActivity
import com.mewbox.tv.R
import com.mewbox.tv.bean.DlnaTransportState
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
 * DLNA 投屏前台保活服务：
 * - 在投屏期间保持 `mediaPlayback` 前台服务优先级，防止手机息屏后系统冻结主进程与 `:nodejs` 本地代理
 * - 持有 `PARTIAL_WAKE_LOCK` 与高性能 `WifiLock`，确保息屏后 Wi-Fi 不休眠、电视拉流与控制轮询不中断
 * - 提供通知栏「暂停/继续」与「退出投屏」快捷控制
 */
@AndroidEntryPoint
class DlnaCastService : Service() {

    @Inject lateinit var castManager: DlnaCastManager

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var stateJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        acquireLocks()
        stateJob = scope.launch {
            castManager.state.collectLatest { state ->
                if (!state.isCasting) {
                    stopForegroundAndSelf()
                } else {
                    startForegroundCompat(buildNotification(state))
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_TOGGLE -> {
                val snapshot = castManager.state.value
                startForegroundCompat(buildNotification(snapshot))
                scope.launch { castManager.togglePlayPause() }
            }
            ACTION_STOP -> {
                val snapshot = castManager.state.value
                startForegroundCompat(buildNotification(snapshot))
                scope.launch {
                    castManager.stopCast()
                    stopForegroundAndSelf()
                }
            }
            else -> {
                val snapshot = castManager.state.value
                startForegroundCompat(buildNotification(snapshot))
                if (!snapshot.isCasting) {
                    stopForegroundAndSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        stateJob?.cancel()
        scope.cancel()
        releaseLocks()
        super.onDestroy()
    }

    private fun startForegroundCompat(notification: Notification) {
        val fgType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgType)
    }

    private fun stopForegroundAndSelf() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) != null) return
            val channel = NotificationChannel(
                CHANNEL_ID,
                "DLNA 投屏",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "手机息屏期间保持局域网投屏与代理流稳定运行"
                setShowBadge(false)
                enableVibration(false)
                setSound(null, null)
            }
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(state: DlnaCastState): Notification {
        val contentIntent = PendingIntent.getActivity(
            this,
            200,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val isPlaying = state.transportState == DlnaTransportState.PLAYING ||
            state.transportState == DlnaTransportState.TRANSITIONING
        val deviceName = state.activeDevice?.friendlyName?.ifBlank { "电视设备" } ?: "电视设备"
        val title = "正在投屏 · $deviceName"
        val statusLabel = when (state.transportState) {
            DlnaTransportState.PLAYING -> "播放中"
            DlnaTransportState.PAUSED -> "已暂停"
            DlnaTransportState.TRANSITIONING -> "缓冲中"
            DlnaTransportState.STOPPED -> "已停止"
            DlnaTransportState.IDLE -> "已连接"
        }
        val subtitle = if (state.activeMediaTitle.isNotBlank()) {
            "${state.activeMediaTitle} · $statusLabel"
        } else {
            statusLabel
        }

        val toggleIntent = actionPendingIntent(ACTION_TOGGLE, 201)
        val stopIntent = actionPendingIntent(ACTION_STOP, 202)

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_mewbox)
            .setContentTitle(title)
            .setContentText(subtitle)
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(
                if (isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                if (isPlaying) "暂停" else "继续",
                toggleIntent,
            )
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                "退出投屏",
                stopIntent,
            )
            .build()
    }

    private fun actionPendingIntent(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(this, DlnaCastService::class.java).setAction(action)
        return PendingIntent.getService(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun acquireLocks() {
        try {
            val pm = getSystemService(PowerManager::class.java)
            if (pm != null) {
                val lock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "mewbox:dlna_cast_cpu")
                lock.setReferenceCounted(false)
                lock.acquire(MAX_WAKE_LOCK_MS)
                wakeLock = lock
            }
        } catch (e: Exception) {
            Timber.w(e, "申请投屏 PARTIAL_WAKE_LOCK 失败")
        }

        try {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            if (wm != null) {
                val lockMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    @Suppress("DEPRECATION")
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF
                }
                val lock = wm.createWifiLock(lockMode, "mewbox:dlna_cast_wifi")
                lock.setReferenceCounted(false)
                lock.acquire()
                wifiLock = lock
            }
        } catch (e: Exception) {
            Timber.w(e, "申请投屏 WifiLock 失败")
        }
    }

    private fun releaseLocks() {
        try {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        } catch (e: Exception) {
            Timber.d(e, "释放投屏 PARTIAL_WAKE_LOCK 失败")
        } finally {
            wakeLock = null
        }

        try {
            if (wifiLock?.isHeld == true) {
                wifiLock?.release()
            }
        } catch (e: Exception) {
            Timber.d(e, "释放投屏 WifiLock 失败")
        } finally {
            wifiLock = null
        }
    }

    companion object {
        private const val CHANNEL_ID = "mewbox_dlna_cast"
        private const val NOTIFICATION_ID = 3092
        private const val MAX_WAKE_LOCK_MS = 6L * 60L * 60L * 1000L

        private const val ACTION_TOGGLE = "com.mewbox.tv.dlna.TOGGLE"
        private const val ACTION_STOP = "com.mewbox.tv.dlna.STOP"

        fun ensureStarted(context: Context) {
            val appCtx = context.applicationContext
            val intent = Intent(appCtx, DlnaCastService::class.java)
            runCatching {
                ContextCompat.startForegroundService(appCtx, intent)
            }.onFailure { Timber.w(it, "启动 DlnaCastService 失败") }
        }

        fun ensureStopped(context: Context) {
            val appCtx = context.applicationContext
            runCatching {
                appCtx.stopService(Intent(appCtx, DlnaCastService::class.java))
            }.onFailure { Timber.d(it, "停止 DlnaCastService 失败") }
        }
    }
}
