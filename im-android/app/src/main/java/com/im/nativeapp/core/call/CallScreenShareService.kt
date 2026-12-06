package com.im.nativeapp.core.call

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.im.nativeapp.R
import org.webrtc.ScreenCapturerAndroid

/**
 * 视频通话「共享屏幕」前台服务。
 *
 * 为什么必须放到前台服务里：Android 14+ 规定 MediaProjection 只能由
 * `foregroundServiceType=mediaProjection` 的前台服务持有，直接在 Activity 里
 * getMediaProjection 会抛 SecurityException。因此授权结果交给本服务，
 * 由服务先 startForeground 再创建 ScreenCapturerAndroid。
 */
class CallScreenShareService : Service() {

    companion object {
        private const val CHANNEL_ID = "call_screen_share"
        private const val NOTIFICATION_ID = 2001
        private const val EXTRA_RESULT_CODE = "result_code"
        private const val EXTRA_DATA = "data"

        fun start(context: Context, resultCode: Int, data: Intent) {
            val intent = Intent(context, CallScreenShareService::class.java).apply {
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_DATA, data)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, CallScreenShareService::class.java))
        }
    }

    private var capturer: ScreenCapturerAndroid? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, "通话屏幕共享", NotificationManager.IMPORTANCE_LOW)
                )
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("正在共享屏幕")
            .setContentText("视频通话中，他人可看到你的屏幕")
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        val data = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent?.getParcelableExtra(EXTRA_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra(EXTRA_DATA)
        }
        if (data == null) {
            stopSelf()
            return START_NOT_STICKY
        }

        // 先 startForeground 再创建采集器：ScreenCapturerAndroid 内部会 getMediaProjection
        capturer?.let { runCatching { it.dispose() } }
        val created = runCatching {
            ScreenCapturerAndroid(data, object : MediaProjection.Callback() {
                override fun onStop() {
                    // 用户在系统弹窗/通知里终止共享
                    CallScreenShareBridge.notifyStopped()
                    stopSelf()
                }
            })
        }
        val newCapturer = created.getOrNull()
        if (newCapturer == null) {
            CallScreenShareBridge.notifyStopped()
            stopSelf()
            return START_NOT_STICKY
        }
        capturer = newCapturer
        CallScreenShareBridge.notifyReady(newCapturer)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        capturer?.let {
            runCatching { it.stopCapture() }
            runCatching { it.dispose() }
        }
        capturer = null
        CallScreenShareBridge.notifyStopped()
        super.onDestroy()
    }
}

/**
 * 服务 → 通话引擎的桥：进程内单例，避免为了拿一个 VideoCapturer 去 bindService。
 * 回调必须由 CallManager 在发起共享前设置，不然服务创建完采集器无人接收。
 */
object CallScreenShareBridge {
    @Volatile var onCapturerReady: ((ScreenCapturerAndroid) -> Unit)? = null
    @Volatile var onStopped: (() -> Unit)? = null

    fun notifyReady(capturer: ScreenCapturerAndroid) {
        onCapturerReady?.invoke(capturer)
    }

    fun notifyStopped() {
        onStopped?.invoke()
    }

    fun reset() {
        onCapturerReady = null
        onStopped = null
    }
}