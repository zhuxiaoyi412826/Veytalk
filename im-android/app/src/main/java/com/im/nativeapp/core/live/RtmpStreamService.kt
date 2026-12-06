package com.im.nativeapp.core.live

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.im.nativeapp.MainActivity
import com.im.nativeapp.R
import com.im.nativeapp.core.log.AppLog
import com.im.nativeapp.core.network.ApiClient
import com.im.nativeapp.core.network.LiveApi
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.decodeFromJsonElement
import javax.inject.Inject

/**
 * 手机开播前台服务：进入推流后常驻，负责「通知 + 心跳续期 + 结束清理」。
 *
 * 为什么推流放前台服务里保活：Android 9+ 后台不允许访问相机，
 * 而直播需要锁屏/切后台后继续采集；同时心跳必须与推流同生共死，
 * 一旦服务被系统回收，onDestroy 会立刻停止推流，避免出现「后台黑推」。
 */
@AndroidEntryPoint
class RtmpStreamService : Service() {

    companion object {
        const val EXTRA_ROOM_ID = "extra_room_id"
        const val EXTRA_PLAY_URL = "extra_play_url"
        const val EXTRA_HEARTBEAT_SECONDS = "extra_heartbeat_seconds"

        private const val CHANNEL_ID = "im_live_stream"
        private const val NOTIFICATION_ID = 4201
    }

    @Inject
    lateinit var apiClient: ApiClient

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var heartbeatJob: Job? = null
    private var roomId: String? = null
    private var ended = false

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        val fgsType = if (Build.VERSION.SDK_INT >= 30) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        } else {
            0
        }
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            buildNotification("直播推流准备中…"),
            fgsType
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        roomId = intent?.getStringExtra(EXTRA_ROOM_ID)
        val playUrl = intent?.getStringExtra(EXTRA_PLAY_URL).orEmpty()
        val seconds = intent?.getIntExtra(EXTRA_HEARTBEAT_SECONDS, 20) ?: 20
        updateNotification(if (playUrl.isBlank()) "直播推流中" else "直播推流中 · $playUrl")

        val rid = roomId
        if (rid != null) startHeartbeat(rid, seconds.coerceAtLeast(10))
        return START_NOT_STICKY
    }

    /** 心跳：后端返回 false 或请求失败都视为房间已关闭，立即停推并退出 */
    private fun startHeartbeat(roomId: String, seconds: Int) {
        heartbeatJob?.cancel()
        val api = apiClient.service(LiveApi::class.java)
        heartbeatJob = scope.launch {
            while (isActive) {
                delay(seconds * 1000L)
                val alive = runCatching {
                    val envelope = api.roomHeartbeat(roomId)
                    val ok = envelope.code == 200 &&
                        (envelope.data?.let { apiClient.json.decodeFromJsonElement<Boolean>(it) } ?: true)
                    AppLog.i("LIVE", "服务心跳 roomId=$roomId code=${envelope.code} alive=$ok")
                    ok
                }.getOrElse {
                    AppLog.w("LIVE", "服务心跳异常 roomId=$roomId：${it.stackTraceToString()}")
                    false
                }
                if (!alive) {
                    AppLog.w("LIVE", "服务心跳判定直播已结束 roomId=$roomId")
                    onRemoteEnded("直播已被结束")
                    break
                }
            }
        }
    }

    private fun onRemoteEnded(message: String) {
        if (ended) return
        ended = true
        updateNotification(message)
        // 推流器必须在主线程停止
        mainHandlerPost { LiveStreamManager.stopWithError(message) }
        stopSelf()
    }

    override fun onDestroy() {
        AppLog.i("LIVE", "推流前台服务销毁 roomId=$roomId ended=$ended streaming=${LiveStreamManager.isStreaming}")
        heartbeatJob?.cancel()
        scope.cancel()
        // 不是主动停播（页面还在推流），说明服务被系统回收：立即停推，避免黑推
        if (!ended && LiveStreamManager.state.value == LiveStreamManager.State.Streaming) {
            LiveStreamManager.stopWithError("推流服务已停止")
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun mainHandlerPost(block: () -> Unit) {
        android.os.Handler(android.os.Looper.getMainLooper()).post(block)
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < 26) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "手机开播推流",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "相机推流期间的常驻状态通知"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(text: String): Notification {
        val pi = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("手机开播")
            .setContentText(text)
            .setContentIntent(pi)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun updateNotification(text: String) {
        // Android 13+ 没有通知权限时 notify 会抛 SecurityException，静默跳过即可
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        runCatching {
            val manager = getSystemService(NotificationManager::class.java) ?: return@runCatching
            manager.notify(NOTIFICATION_ID, buildNotification(text))
        }
    }
}
