package com.im.nativeapp.core.remote

import android.accessibilityservice.AccessibilityService
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import com.im.nativeapp.MainActivity
import com.im.nativeapp.R
import com.im.nativeapp.core.config.SessionStore
import com.im.nativeapp.core.log.AppLog
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import javax.inject.Inject
import kotlin.math.hypot
import kotlin.math.min
import kotlin.random.Random

/**
 * 远控被控端前台服务。
 *
 * <p>职责链：常驻通知 → 连 Agent WebSocket → ready 后 auth → 收 invite 弹高优先级通知
 * （同意/拒绝）→ accept 后请求 MediaProjection 授权 → screen-start 时推屏 →
 * 收 mouse/key 交给无障碍服务注入 → session-closed/session-end 收尾。
 *
 * <p>「同意」放在通知 Action 里而不是悬浮窗：悬浮窗需要 SYSTEM_ALERT_WINDOW，
 * 对普通用户是更重的权限，且远控本身已经有常驻通知，用户对它的存在是知情的。
 *
 * <p>安全边界：auth 只上报设备名/识别码，不上报账号密码；会话 AES 密钥只在
 * session-start 时进入内存，会话结束立即丢弃；只读会话在本地再挡一道输入。
 */
@AndroidEntryPoint
class RemoteAgentService : Service(), RemoteAgentClient.Listener {

    companion object {
        const val ACTION_START = "com.im.nativeapp.remote.START"
        const val ACTION_STOP = "com.im.nativeapp.remote.STOP"
        const val ACTION_ACCEPT = "com.im.nativeapp.remote.ACCEPT"
        const val ACTION_REJECT = "com.im.nativeapp.remote.REJECT"
        const val ACTION_END_SESSION = "com.im.nativeapp.remote.END_SESSION"
        const val EXTRA_SESSION_ID = "sessionId"

        private const val CHANNEL_ONGOING = "im_remote_assist"
        private const val CHANNEL_INVITE = "im_remote_invite"
        private const val NOTIFICATION_ID = 2101
        private const val INVITE_NOTIFICATION_ID = 2102
        private const val MAX_BACKOFF_MS = 30_000L
    }

    private data class PendingInvite(
        val sessionId: Long,
        val nickname: String,
        val permission: String
    )

    @Inject lateinit var session: SessionStore

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var client: RemoteAgentClient? = null
    private var capture: ScreenCaptureManager? = null
    private var projectionJob: Job? = null
    private var reconnectJob: Job? = null
    private var attempts = 0
    private var stopping = false
    private var foregroundStarted = false

    private var pendingInvite: PendingInvite? = null
    private var sessionId = 0L
    private var permission = RemoteAgentManager.PERMISSION_READONLY
    private var inviter = ""
    private var pendingScreenStart = false

    /* 鼠标按下/抬起之间的坐标，用于把一次拖拽合成一条 swipe */
    private var pressed = false
    private var downX = 0f
    private var downY = 0f

    override fun onCreate() {
        super.onCreate()
        RemoteAgentManager.init(applicationContext)
        ensureChannels()
        // Android 14 起 MediaProjection 必须由 mediaProjection 类型的前台服务持有；
        // 但未拿到录屏授权时系统不允许以该类型进入前台，先在通知栏露脸，授权后升级
        ensureForeground()
        RemoteAgentManager.updateState { it.copy(enabled = RemoteAgentManager.isAllowControl(this)) }
        // 设备名/识别码被修改：会话中重发 auth 即可，不必断开重连
        RemoteAgentManager.onIdentityChanged = {
            client?.let { c ->
                c.updateIdentity(
                    RemoteAgentManager.deviceName(this),
                    RemoteAgentManager.accessCode(this)
                )
                c.sendAuth()
            }
        }
        if (RemoteAgentManager.isAllowControl(this)) {
            connect()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopAll()
                return START_NOT_STICKY
            }
            ACTION_ACCEPT -> acceptInvite(intent.getLongExtra(EXTRA_SESSION_ID, 0L))
            ACTION_REJECT -> rejectInvite(intent.getLongExtra(EXTRA_SESSION_ID, 0L))
            ACTION_END_SESSION -> endSessionInternal("invitee-end")
            else -> {
                if (client == null && RemoteAgentManager.isAllowControl(this)) {
                    connect()
                }
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        stopping = true
        cleanupSession("service-destroyed")
        client?.close()
        client = null
        RemoteAgentManager.onIdentityChanged = null
        scope.cancel()
        RemoteAgentManager.updateState {
            it.copy(
                enabled = RemoteAgentManager.isAllowControl(this),
                link = RemoteAgentManager.LinkState.STOPPED,
                inviter = "",
                sessionId = 0L,
                projectionReady = false,
                streaming = false
            )
        }
        // 服务被系统回收时也要摘掉「远程协助已开启」，避免留下一条永远点不动的常驻通知
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        runCatching { NotificationManagerCompat.from(this).cancel(NOTIFICATION_ID) }
        super.onDestroy()
    }

    // ==================== 连接与重连 ====================

    private fun connect() {
        if (stopping) {
            return
        }
        client?.close()
        val c = RemoteAgentClient(
            wsBase = session.wsBase(),
            token = session.currentToken(),
            initialDeviceId = RemoteAgentManager.deviceId(this),
            initialDeviceName = RemoteAgentManager.deviceName(this),
            initialAccessCode = RemoteAgentManager.accessCode(this),
            listener = this
        )
        client = c
        RemoteAgentManager.updateState {
            it.copy(enabled = true, link = RemoteAgentManager.LinkState.CONNECTING, note = "")
        }
        c.connect()
    }

    private fun scheduleReconnect() {
        if (stopping || !RemoteAgentManager.isAllowControl(this)) {
            return
        }
        reconnectJob?.cancel()
        attempts += 1
        val base = min(MAX_BACKOFF_MS, 1000L shl min(attempts - 1, 15))
        val jitter = Random.nextLong(0, 500)
        RemoteAgentManager.updateState { it.copy(link = RemoteAgentManager.LinkState.CONNECTING) }
        reconnectJob = scope.launch {
            delay(base + jitter)
            if (!stopping) {
                connect()
            }
        }
    }

    // ==================== RemoteAgentClient.Listener ====================

    override fun onOpen() {
        attempts = 0
        reconnectJob?.cancel()
        AppLog.i("REMOTE", "已连接远程协助服务器")
    }

    override fun onReady() {
        attempts = 0
        RemoteAgentManager.updateState {
            it.copy(link = RemoteAgentManager.LinkState.WAITING, note = "")
        }
        refreshOngoing()
    }

    override fun onInvite(sessionId: Long, nickname: String, permission: String) {
        // 同一时刻只服务一个控制端：会话中收到新邀请直接拒绝，避免两个控制端抢输入
        if (this.sessionId != 0L || pendingInvite != null) {
            client?.sendReject(sessionId)
            AppLog.w("REMOTE", "已有会话/待确认邀请，自动拒绝 $nickname")
            return
        }
        pendingInvite = PendingInvite(sessionId, nickname, permission)
        RemoteAgentManager.updateState {
            it.copy(link = RemoteAgentManager.LinkState.INVITING, inviter = nickname)
        }
        showInviteNotification(pendingInvite!!)
        AppLog.i("REMOTE", "收到远程邀请: $nickname ($permission)")
    }

    override fun onSessionStart(sessionId: Long, permission: String, aesKeyB64: String?) {
        this.sessionId = sessionId
        this.permission = permission
        cancelInviteNotification()
        pendingInvite = null
        RemoteAgentManager.updateState {
            it.copy(
                link = RemoteAgentManager.LinkState.ACTIVE,
                sessionId = sessionId,
                permission = permission,
                inviter = inviter.ifEmpty { "对方" },
                note = if (capture == null) "等待录屏授权" else ""
            )
        }
        refreshOngoing()
        if (capture == null) {
            requestProjection()
        }
    }

    override fun onScreenStart(fps: Int, quality: Int) {
        pendingScreenStart = true
        val cap = capture
        if (cap == null) {
            requestProjection()
            return
        }
        if (!cap.start(fps)) {
            onProjectionFailed("无法开始屏幕采集")
            return
        }
        RemoteAgentManager.updateState {
            it.copy(streaming = true, link = RemoteAgentManager.LinkState.ACTIVE, note = "")
        }
        refreshOngoing()
        AppLog.i("REMOTE", "开始推流 fps=${min(fps, ScreenCaptureManager.MAX_FPS)}")
    }

    override fun onScreenStop() {
        pendingScreenStart = false
        capture?.pause()
        RemoteAgentManager.updateState { it.copy(streaming = false) }
        refreshOngoing()
    }

    override fun onMouse(sessionId: Long, seq: Long, data: JSONObject) {
        if (sessionId != 0L && this.sessionId != 0L && sessionId != this.sessionId) {
            return
        }
        if (permission != RemoteAgentManager.PERMISSION_OPERATE) {
            client?.sendError(seq, "READONLY", "只读会话不接受输入")
            return
        }
        val (screenW, screenH) = captureSize()
        val x = toPixel(data.optDouble("x", 0.0), screenW)
        val y = toPixel(data.optDouble("y", 0.0), screenH)
        when (data.optString("action", "")) {
            "down" -> {
                pressed = true
                downX = x
                downY = y
            }
            // 触摸屏没有「悬停移动」：只有按下状态下的移动才有意义，抬起时合成一条滑动
            "move" -> Unit
            "up" -> {
                if (!pressed) {
                    return
                }
                pressed = false
                val distance = hypot((x - downX).toDouble(), (y - downY).toDouble())
                val ok = if (distance < 12.0) {
                    // 位移很小按点按处理：控制端一次轻点不应该变成一次滑动
                    ScreenAccessibilityService.tap(downX, downY)
                } else {
                    ScreenAccessibilityService.swipe(downX, downY, x, y, 160)
                }
                if (!ok) {
                    client?.sendError(seq, "NO_ACCESSIBILITY", "无障碍服务未开启，无法注入手势")
                }
            }
            "click" -> {
                if (!ScreenAccessibilityService.tap(x, y)) {
                    client?.sendError(seq, "NO_ACCESSIBILITY", "无障碍服务未开启，无法注入手势")
                }
            }
            // 无障碍没有「滚轮」原语；不假装支持，静默忽略避免控制端误判链路故障
            "wheel" -> Unit
        }
    }

    override fun onKey(sessionId: Long, seq: Long, data: JSONObject) {
        if (permission != RemoteAgentManager.PERMISSION_OPERATE) {
            client?.sendError(seq, "READONLY", "只读会话不接受输入")
            return
        }
        if (data.optString("action") != "press") {
            return
        }
        // Android 只能模拟系统级动作；Swing 的 keyCode 没有通用映射，只认最常用的两个
        val action = when (data.optInt("keyCode", 0)) {
            27 -> AccessibilityService.GLOBAL_ACTION_BACK
            36 -> AccessibilityService.GLOBAL_ACTION_HOME
            else -> {
                client?.sendError(seq, "INPUT_UNSUPPORTED", "Android 被控端仅支持返回/主页按键")
                return
            }
        }
        if (!ScreenAccessibilityService.globalAction(action)) {
            client?.sendError(seq, "NO_ACCESSIBILITY", "无障碍服务未开启，无法执行按键")
        }
    }

    override fun onSessionClosed(reason: String) {
        cleanupSession(reason)
        RemoteAgentManager.updateState { it.copy(note = "会话已结束：$reason") }
    }

    override fun onServerError(code: String, message: String) {
        AppLog.w("REMOTE", "服务端拒绝: $code $message")
        if (code == "ACCEPT" || code == "AUTH") {
            // 邀请被顶掉/识别码冲突：本地把已建立的半会话收干净，回到等待状态
            cleanupSession("server-$code")
            RemoteAgentManager.updateState {
                it.copy(link = RemoteAgentManager.LinkState.WAITING, note = message.ifBlank { code })
            }
        }
    }

    override fun onClosed() {
        if (stopping) {
            return
        }
        cleanupSession("connection-lost")
        RemoteAgentManager.updateState { it.copy(link = RemoteAgentManager.LinkState.CONNECTING) }
        scheduleReconnect()
    }

    // ==================== 会话生命周期 ====================

    private fun acceptInvite(sid: Long) {
        val invite = pendingInvite
        if (invite == null || invite.sessionId != sid || sessionId != 0L) {
            return
        }
        pendingInvite = null
        cancelInviteNotification()
        // 没有无障碍就只能看不能点：如实降档为只读，别让控制端以为点不动是网络问题；
        // 对方本来只要只读时也不能擅自升级成可操作
        val granted = if (invite.permission == RemoteAgentManager.PERMISSION_READONLY ||
            !ScreenAccessibilityService.isEnabled(this)
        ) {
            RemoteAgentManager.PERMISSION_READONLY
        } else {
            RemoteAgentManager.PERMISSION_OPERATE
        }
        permission = granted
        inviter = invite.nickname
        sessionId = sid
        client?.sendAccept(sid, granted)
        RemoteAgentManager.updateState {
            it.copy(
                link = RemoteAgentManager.LinkState.ACTIVE,
                inviter = invite.nickname,
                permission = granted,
                sessionId = sid,
                note = if (granted == RemoteAgentManager.PERMISSION_READONLY) {
                    "无障碍服务未开启，已按只读授权"
                } else {
                    "等待录屏授权"
                }
            )
        }
        refreshOngoing()
        requestProjection()
    }

    private fun rejectInvite(sid: Long) {
        val invite = pendingInvite ?: return
        if (invite.sessionId != sid) {
            return
        }
        client?.sendReject(sid)
        pendingInvite = null
        cancelInviteNotification()
        RemoteAgentManager.updateState {
            it.copy(
                link = RemoteAgentManager.LinkState.WAITING,
                inviter = "",
                note = "已拒绝本次远程协助"
            )
        }
        AppLog.i("REMOTE", "已拒绝 ${invite.nickname} 的邀请")
    }

    private fun endSessionInternal(reason: String) {
        val sid = sessionId
        if (sid != 0L) {
            client?.sendSessionEnd(sid, reason)
        }
        cleanupSession(reason)
    }

    /**
     * 收尾：停采集/停投影、清会话字段与邀请通知，回到「等待连接」。
     * stopProjection 是硬要求——不调用系统状态栏会一直挂着录屏提示。
     */
    private fun cleanupSession(reason: String) {
        pendingScreenStart = false
        pressed = false
        capture?.stopProjection()
        capture = null
        projectionJob?.cancel()
        projectionJob = null
        sessionId = 0L
        permission = RemoteAgentManager.PERMISSION_READONLY
        inviter = ""
        pendingInvite = null
        cancelInviteNotification()
        RemoteAgentManager.updateState {
            it.copy(
                link = if (client != null) RemoteAgentManager.LinkState.WAITING
                else RemoteAgentManager.LinkState.CONNECTING,
                inviter = "",
                permission = RemoteAgentManager.PERMISSION_READONLY,
                sessionId = 0L,
                projectionReady = false,
                streaming = false,
                note = ""
            )
        }
        refreshOngoing()
        AppLog.i("REMOTE", "会话收尾: $reason")
    }

    private fun stopAll() {
        if (stopping) {
            return
        }
        stopping = true
        val sid = sessionId
        if (sid != 0L) {
            client?.sendSessionEnd(sid, "invitee-end")
        }
        cleanupSession("service-stop")
        client?.close()
        client = null
        reconnectJob?.cancel()
        RemoteAgentManager.onIdentityChanged = null
        RemoteAgentManager.setAllowControl(this, false)
        RemoteAgentManager.updateState { RemoteAgentManager.State() }
        cancelInviteNotification()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        runCatching { NotificationManagerCompat.from(this).cancel(NOTIFICATION_ID) }
        stopSelf()
    }

    // ==================== 录屏授权 ====================

    private fun requestProjection() {
        if (stopping || capture != null || projectionJob?.isActive == true) {
            return
        }
        projectionJob = scope.launch(Dispatchers.Main) {
            val grant = RemoteAgentManager.requestProjection(this@RemoteAgentService)
            if (grant == null) {
                onProjectionFailed("未获得录屏授权")
                return@launch
            }
            // 系统要求「先有 mediaProjection 前台服务，再 getMediaProjection」；
            // 此时用户已授权，startForeground 才能真正成功
            ensureForeground()
            if (!foregroundStarted) {
                onProjectionFailed("无法启动录屏前台服务")
                return@launch
            }
            val manager = getSystemService(MediaProjectionManager::class.java)
            val projection = manager?.let {
                runCatching { it.getMediaProjection(grant.resultCode, grant.data) }.getOrNull()
            }
            if (projection == null) {
                onProjectionFailed("录屏授权已失效")
                return@launch
            }
            val cap = ScreenCaptureManager(
                context = this@RemoteAgentService,
                projection = projection,
                onFrame = { meta, jpeg -> client?.sendScreenFrame(meta, jpeg) },
                onProjectionStopped = {
                    // 用户在系统里中止录屏：没有画面来源，会话只能结束
                    scope.launch { endSessionInternal("projection-stopped") }
                }
            )
            capture = cap
            RemoteAgentManager.updateState { it.copy(projectionReady = true, note = "") }
            refreshOngoing()
            if (pendingScreenStart) {
                startCaptureInternal()
            }
        }
    }

    private fun startCaptureInternal() {
        val cap = capture ?: return
        if (sessionId == 0L) {
            return
        }
        if (!cap.start(ScreenCaptureManager.MAX_FPS)) {
            onProjectionFailed("无法开始屏幕采集")
            return
        }
        RemoteAgentManager.updateState {
            it.copy(streaming = true, link = RemoteAgentManager.LinkState.ACTIVE, note = "")
        }
        refreshOngoing()
    }

    private fun onProjectionFailed(reason: String) {
        AppLog.w("REMOTE", "录屏未授权: $reason")
        val sid = sessionId
        if (sid != 0L) {
            client?.sendSessionEnd(sid, "projection-denied")
        }
        cleanupSession("projection-denied")
        RemoteAgentManager.updateState { it.copy(note = "录屏未授权，会话已结束") }
        refreshOngoing()
    }

    // ==================== 通知 ====================

    private fun ensureChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return
        }
        val nm = getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ONGOING,
                "远程协助",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "远程协助运行状态与一键结束入口"
                setShowBadge(false)
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_INVITE,
                "远程协助请求",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "他人请求远程协助时的高优先级提醒"
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
        )
    }

    private fun ensureForeground() {
        if (foregroundStarted) {
            return
        }
        val ok = runCatching {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                buildOngoingNotification(),
                foregroundServiceType()
            )
        }.isSuccess
        if (ok) {
            foregroundStarted = true
        } else {
            // Android 14+ 在尚未获得录屏授权时不允许 mediaProjection 类型前台服务；
            // 先用普通通知维持用户可见性，等用户同意录屏后再升级为前台服务
            runCatching {
                NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, buildOngoingNotification())
            }
        }
    }

    private fun buildOngoingNotification(): Notification {
        val active = sessionId != 0L
        val text = when {
            active && RemoteAgentManager.state.value.streaming -> "正在向对方传输屏幕，可随时结束"
            active -> "对方已接入，等待录屏授权或画面传输"
            else -> "等待他人连接，识别码 ${RemoteAgentManager.accessCode(this)}"
        }
        return NotificationCompat.Builder(this, CHANNEL_ONGOING)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle(if (active) "正在被远程控制" else "远程协助已开启")
            .setContentText(text)
            .setContentIntent(openAppIntent())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .addAction(0, "立即结束", serviceAction(ACTION_STOP, 0L, 1))
            .build()
    }

    private fun refreshOngoing() {
        runCatching {
            NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, buildOngoingNotification())
        }
    }

    private fun showInviteNotification(invite: PendingInvite) {
        val mode = if (invite.permission == RemoteAgentManager.PERMISSION_READONLY) {
            "查看你的屏幕"
        } else {
            "查看并操作你的屏幕"
        }
        val requestBase = (invite.sessionId xor (invite.sessionId ushr 32)).toInt()
        val notification = NotificationCompat.Builder(this, CHANNEL_INVITE)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("${invite.nickname} 请求远程协助")
            .setContentText(mode)
            .setStyle(NotificationCompat.BigTextStyle().bigText("${invite.nickname} 请求$mode。同意后将弹出系统录屏授权。"))
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .setContentIntent(openAppIntent())
            .addAction(
                0,
                "拒绝",
                serviceAction(ACTION_REJECT, invite.sessionId, requestBase or 0x11)
            )
            .addAction(
                0,
                "同意",
                serviceAction(ACTION_ACCEPT, invite.sessionId, requestBase or 0x22)
            )
            .build()
        runCatching { NotificationManagerCompat.from(this).notify(INVITE_NOTIFICATION_ID, notification) }
    }

    private fun cancelInviteNotification() {
        runCatching { NotificationManagerCompat.from(this).cancel(INVITE_NOTIFICATION_ID) }
    }

    private fun openAppIntent(): PendingIntent = PendingIntent.getActivity(
        this,
        0,
        Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private fun serviceAction(action: String, sid: Long, requestCode: Int): PendingIntent {
        val intent = Intent(this, RemoteAgentService::class.java)
            .setAction(action)
            .putExtra(EXTRA_SESSION_ID, sid)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        // 用 getService 而不是 getForegroundService：等待授权阶段服务未必已经是前台服务，
        // 后者会额外施加「5 秒内必须 startForeground」义务，反而可能把自己判成 ANR
        return PendingIntent.getService(this, requestCode, intent, flags)
    }

    private fun foregroundServiceType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        } else {
            0
        }

    // ==================== 输入坐标换算 ====================

    private fun captureSize(): Pair<Int, Int> {
        capture?.let { return it.screenWidth to it.screenHeight }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                val wm = getSystemService(WindowManager::class.java)
                val bounds = wm.maximumWindowMetrics.bounds
                if (bounds.width() > 0 && bounds.height() > 0) {
                    return bounds.width() to bounds.height()
                }
            }
        }
        val dm = resources.displayMetrics
        return dm.widthPixels to dm.heightPixels
    }

    private fun toPixel(normalized: Double, size: Int): Float =
        (normalized.coerceIn(0.0, 10_000.0) / 10_000.0 * size).toFloat()
}
