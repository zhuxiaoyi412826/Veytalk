package com.im.nativeapp.core.remote

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.util.Base64
import android.util.Log
import com.im.nativeapp.core.config.SessionStore
import com.im.nativeapp.core.network.TlsCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 远程控制「控制端」数据面客户端。
 *
 * 协议事实（与 im-remote 的 RemoteProtocol / RemoteFrame 严格对应，勿凭直觉改）：
 * - 文本帧：JSON 信封 {v:1, type, sid, seq, ts, data}
 * - 二进制帧：[1B 类型][8B 会话ID(大端)][4B 元数据长度(大端)][元数据 JSON][载荷]
 * - 载荷：AES-256-GCM，前 12B 为 IV，Tag 拼在密文尾部；aesKey 为 base64 字符串
 * - 首帧必须是 control-ready（服务端在这里消费一次性 ticket 并双向绑定中继）
 *
 * 画面缓冲：维护两块同尺寸 Bitmap，每块都画同一份增量块，交替通过 [bitmap] 暴露。
 * 这样既不用每帧全量拷贝（15fps 下 1080p 拷贝非常伤内存），又能让 StateFlow
 * 每次拿到不同引用从而触发 Compose 重绘——单块 Bitmap 原地修改不会产生新值。
 */
@Singleton
class RemoteControlClient @Inject constructor(
    private val session: SessionStore
) {
    companion object {
        private const val TAG = "RemoteControl"
        private const val FRAME_HEADER = 13
        private const val FRAME_SCREEN = 1
        private const val DEFAULT_HEARTBEAT_SECONDS = 20L

        /* Swing KeyEvent 常量（被控端用 Robot 注入，两端必须同一套） */
        const val VK_ESCAPE = 27
        const val VK_TAB = 9
        const val VK_ENTER = 10
        const val VK_CONTROL = 17
        const val VK_SHIFT = 16
    }

    enum class Status { CLOSED, CONNECTING, OPEN }

    /** 会话生命周期事件：页面据此弹提示 / 退出控制页 */
    sealed interface Event {
        data class SessionStarted(val sessionId: String, val permission: String, val aesKey: String?) : Event
        data class SessionClosed(val reason: String?) : Event
        data class Error(val code: String?, val message: String?) : Event
        data class ConnectionClosed(val reason: String) : Event
    }

    private val json = Json { ignoreUnknownKeys = true }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val http = TlsCompat.install(
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .pingInterval(0, TimeUnit.SECONDS)
    ).build()

    private val _status = MutableStateFlow(Status.CLOSED)
    val status: StateFlow<Status> = _status

    /** 会话实际权限（被控端可降档：请求 operate 也可能只给 readonly） */
    private val _permission = MutableStateFlow("operate")
    val permission: StateFlow<String> = _permission

    /** 当前画面。每次推流块到达都会切换到另一块缓冲，引用变化即代表有新帧 */
    private val _bitmap = MutableStateFlow<Bitmap?>(null)
    val bitmap: StateFlow<Bitmap?> = _bitmap

    private val _events = MutableSharedFlow<Event>(extraBufferCapacity = 16)
    val events: SharedFlow<Event> = _events

    private val seq = AtomicLong(0)

    @Volatile
    private var ws: WebSocket? = null
    @Volatile
    private var manualClose = false
    @Volatile
    private var enabled = false
    @Volatile
    private var attempts = 0

    @Volatile
    private var sessionId: String = ""
    @Volatile
    private var sidLong: Long? = null
    private var ticket: String = ""

    @Volatile
    private var aesKey: ByteArray? = null
    @Volatile
    private var heartbeatSeconds: Long = DEFAULT_HEARTBEAT_SECONDS
    private var heartbeatJob: Job? = null
    private var reconnectJob: Job? = null

    private var lastFps = 15
    private var lastQuality = 75

    /* 画面缓冲 */
    private val canvasLock = Any()
    private var canvasA: Bitmap? = null
    private var canvasB: Bitmap? = null
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)

    /* ==================== 对外连接控制 ==================== */

    /**
     * 连接控制端 WS。ticket 来自 detail()（一次性，60 秒有效），aesKey 可为空（服务端关闭加密）。
     * 调新会话前会先断开旧连接并清空画面。
     */
    fun connect(sessionId: String, ticket: String, aesKeyB64: String?, permission: String) {
        closeSocket()
        manualClose = false
        enabled = true
        attempts = 0
        this.sessionId = sessionId
        this.sidLong = sessionId.toLongOrNull()
        this.ticket = ticket
        this.aesKey = decodeAesKey(aesKeyB64)
        _permission.value = permission
        heartbeatSeconds = DEFAULT_HEARTBEAT_SECONDS
        resetScreen()
        openSocket()
    }

    /** 主动断开（返回上一页时调用）：不重连、不关服务端会话 */
    fun disconnect() {
        manualClose = true
        enabled = false
        closeSocket()
        _status.value = Status.CLOSED
    }

    /** 结束会话：先发 session-end 再断开；服务端也会关闭对端并收尾落库 */
    fun sessionEnd() {
        manualClose = true
        enabled = false
        send(envelope("session-end", null))
        heartbeatJob?.cancel()
        heartbeatJob = null
        runCatching { ws?.close(1000, "session-end") }
        ws = null
        _status.value = Status.CLOSED
    }

    /* ==================== 业务发送 ==================== */

    /** 请求/重发推流。Agent 收到后开始抓屏，full=2 为自适应（脏块 + 周期整帧） */
    fun startScreen(fps: Int = lastFps, quality: Int = lastQuality) {
        lastFps = fps
        lastQuality = quality
        send(
            envelope(
                "screen-start",
                buildJsonObject {
                    put("fps", fps)
                    put("quality", quality)
                    put("full", 2)
                }
            )
        )
    }

    fun stopScreen() {
        send(envelope("screen-stop", null))
    }

    fun mouseMove(x: Int, y: Int) = sendMouse("move", x, y)

    fun mouseDown(x: Int, y: Int, button: String = "left") = sendMouse("down", x, y, button)

    fun mouseUp(x: Int, y: Int, button: String = "left") = sendMouse("up", x, y, button)

    fun mouseWheel(x: Int, y: Int, deltaY: Int) = sendMouse("wheel", x, y, deltaY = deltaY)

    private fun sendMouse(action: String, x: Int, y: Int, button: String = "left", deltaY: Int = 0) {
        send(
            envelope(
                "mouse",
                buildJsonObject {
                    put("action", action)
                    put("button", button)
                    put("x", x.coerceIn(0, 10000))
                    put("y", y.coerceIn(0, 10000))
                    if (action == "wheel") put("deltaY", deltaY)
                }
            )
        )
    }

    fun keyPress(keyCode: Int) = sendKeyFrame("press", keyCode)

    fun keyRelease(keyCode: Int) = sendKeyFrame("release", keyCode)

    /** 单击键：press + release */
    fun tapKey(keyCode: Int) {
        keyPress(keyCode)
        keyRelease(keyCode)
    }

    /** Ctrl + 字母：先按住 Ctrl，再按字母，最后全部释放（Robot 需要完整序列） */
    fun ctrlCombo(keyCode: Int) {
        keyPress(VK_CONTROL)
        keyPress(keyCode)
        keyRelease(keyCode)
        keyRelease(VK_CONTROL)
    }

    private fun sendKeyFrame(action: String, keyCode: Int) {
        if (keyCode <= 0) return
        send(
            envelope(
                "key",
                buildJsonObject {
                    put("action", action)
                    put("keyCode", keyCode)
                }
            )
        )
    }

    /**
     * 逐字符发送文字：只支持 ASCII，返回 false 表示含非 ASCII 字符（页面提示暂不支持）。
     * 大写字母与上档符号会先发 Shift 的 press/release。
     */
    fun sendText(text: String): Boolean {
        if (text.isEmpty()) return true
        if (text.any { it.code > 127 }) return false
        for (ch in text) {
            val mapped = asciiKey(ch) ?: continue
            val keyCode = mapped.first
            val shift = mapped.second
            if (shift) keyPress(VK_SHIFT)
            keyPress(keyCode)
            keyRelease(keyCode)
            if (shift) keyRelease(VK_SHIFT)
        }
        return true
    }

    /* ==================== WS 建连 ==================== */

    private fun openSocket() {
        if (!session.isLoggedIn()) {
            _status.value = Status.CLOSED
            _events.tryEmit(Event.ConnectionClosed("登录状态已失效，请重新登录"))
            return
        }
        if (ticket.isEmpty()) {
            _status.value = Status.CLOSED
            _events.tryEmit(Event.ConnectionClosed("连接票据为空，请重新发起邀请"))
            return
        }
        val base = session.wsBase().trimEnd('/')
        val url = "$base/ws/remote/control?ticket=${enc(ticket)}&satoken=${enc(session.currentToken())}"
        _status.value = Status.CONNECTING
        val request = Request.Builder().url(url).build()
        ws = http.newWebSocket(request, listener)
    }

    private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")

    private val listener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            if (ws !== webSocket) return
            attempts = 0
            _status.value = Status.OPEN
            // 首帧必须是 control-ready：服务端在这里消费 ticket 并把两端绑到同一个中继
            send(envelope("control-ready", null))
            restartHeartbeat()
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            if (ws !== webSocket) return
            handleText(text)
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            if (ws !== webSocket) return
            handleBinary(bytes.toByteArray())
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            runCatching { webSocket.close(1000, null) }
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            if (ws !== webSocket) return
            ws = null
            onSocketDown(reason.ifBlank { "连接已关闭" })
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            if (ws !== webSocket) return
            ws = null
            onSocketDown(t.message ?: "连接失败")
        }
    }

    /** WS 意外断开：有限次退避重连；票是一次性的，重连失败就提示用户返回重试 */
    private fun onSocketDown(reason: String) {
        heartbeatJob?.cancel()
        heartbeatJob = null
        _status.value = Status.CLOSED
        if (manualClose || !enabled) return
        if (attempts >= 3) {
            enabled = false
            _events.tryEmit(Event.ConnectionClosed("连接已断开（$reason），请返回重试"))
            return
        }
        attempts++
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            delay((1000L shl (attempts - 1)).coerceAtMost(8_000L))
            if (!manualClose && enabled) openSocket()
        }
    }

    private fun closeSocket() {
        heartbeatJob?.cancel()
        heartbeatJob = null
        reconnectJob?.cancel()
        reconnectJob = null
        val socket = ws
        ws = null
        runCatching { socket?.close(1000, "client-close") }
    }

    /* ==================== 文本帧 ==================== */

    private fun handleText(text: String) {
        val obj = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
        val type = obj["type"]?.jsonPrimitive?.contentOrNull ?: return
        val data = obj["data"] as? JsonObject ?: JsonObject(emptyMap())
        when (type) {
            "ready" -> {
                data.intValue("heartbeatSeconds")?.let { heartbeatSeconds = it.toLong() }
                restartHeartbeat()
            }
            "session-start" -> onSessionStart(data)
            "session-closed" -> {
                val reason = data["reason"]?.jsonPrimitive?.contentOrNull
                _events.tryEmit(Event.SessionClosed(reason))
                manualClose = true
                enabled = false
                closeSocket()
                _status.value = Status.CLOSED
            }
            "error" -> {
                _events.tryEmit(
                    Event.Error(
                        data["code"]?.jsonPrimitive?.contentOrNull,
                        data["message"]?.jsonPrimitive?.contentOrNull
                    )
                )
            }
            "pong" -> Unit
            else -> Unit
        }
    }

    private fun onSessionStart(data: JsonObject) {
        data["sessionId"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotEmpty() }?.let {
            sessionId = it
            sidLong = it.toLongOrNull() ?: sidLong
        }
        data["aesKey"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotEmpty() }?.let {
            aesKey = decodeAesKey(it)
        }
        data["permission"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotEmpty() }?.let {
            _permission.value = it
        }
        data.intValue("heartbeatSeconds")?.let { heartbeatSeconds = it.toLong() }
        restartHeartbeat()
        _events.tryEmit(
            Event.SessionStarted(
                sessionId = sessionId,
                permission = _permission.value,
                aesKey = data["aesKey"]?.jsonPrimitive?.contentOrNull
            )
        )
        // 绑定已建立，立刻请求画面（页面上的「请求画面」只是重发同一个帧）
        startScreen(lastFps, lastQuality)
    }

    private fun restartHeartbeat() {
        heartbeatJob?.cancel()
        val interval = heartbeatSeconds.coerceAtLeast(5L)
        heartbeatJob = scope.launch {
            while (isActive) {
                delay(interval * 1000L)
                send(envelope("ping", null))
            }
        }
    }

    /* ==================== 二进制帧 ==================== */

    private fun handleBinary(raw: ByteArray) {
        if (raw.size < FRAME_HEADER) return
        val buffer = ByteBuffer.wrap(raw).order(ByteOrder.BIG_ENDIAN)
        val frameType = buffer.get().toInt()
        buffer.getLong() // sid：中继按它路由，控制端本身不需要
        val metaLen = buffer.getInt()
        if (metaLen < 0 || FRAME_HEADER + metaLen > raw.size) return
        if (frameType != FRAME_SCREEN) return
        val meta = runCatching {
            json.parseToJsonElement(String(raw, FRAME_HEADER, metaLen, Charsets.UTF_8)).jsonObject
        }.getOrNull() ?: return
        val payload = decrypt(raw.copyOfRange(FRAME_HEADER + metaLen, raw.size)) ?: return
        drawScreen(meta, payload)
    }

    /** [12B IV][密文 + Tag] → 明文；无密钥或长度不足时按明文处理（与服务端 aes=false 一致） */
    private fun decrypt(payload: ByteArray): ByteArray? {
        val key = aesKey ?: return payload
        if (payload.size <= 12) return payload
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(key, "AES"),
                GCMParameterSpec(128, payload.copyOfRange(0, 12))
            )
            cipher.doFinal(payload.copyOfRange(12, payload.size))
        } catch (e: Exception) {
            Log.w(TAG, "屏幕块解密失败: ${e.message}")
            null
        }
    }

    private fun drawScreen(meta: JsonObject, payload: ByteArray) {
        val decoded = BitmapFactory.decodeByteArray(payload, 0, payload.size) ?: return
        try {
            val screenW = meta.intValue("screenW") ?: decoded.width
            val screenH = meta.intValue("screenH") ?: decoded.height
            if (screenW <= 0 || screenH <= 0 || screenW > 8192 || screenH > 8192) return
            val x = meta.intValue("x") ?: 0
            val y = meta.intValue("y") ?: 0
            val w = meta.intValue("w") ?: decoded.width
            val h = meta.intValue("h") ?: decoded.height
            val keyFrame = meta.boolValue("key")

            synchronized(canvasLock) {
                var a = canvasA
                var b = canvasB
                if (a == null || b == null || a.width != screenW || a.height != screenH) {
                    // 分辨率变化/切换显示器：旧基准已无意义，重建两块缓冲
                    a = Bitmap.createBitmap(screenW, screenH, Bitmap.Config.ARGB_8888)
                    b = Bitmap.createBitmap(screenW, screenH, Bitmap.Config.ARGB_8888)
                    canvasA = a
                    canvasB = b
                }
                val surfaceA = a ?: return@synchronized
                val surfaceB = b ?: return@synchronized
                if (keyFrame) {
                    // 关键帧是完整画面：先清屏，再整块铺满；脏块随后叠加
                    Canvas(surfaceA).drawColor(Color.BLACK)
                    Canvas(surfaceB).drawColor(Color.BLACK)
                }
                val dst = Rect(x, y, x + w, y + h)
                Canvas(surfaceA).drawBitmap(decoded, null, dst, paint)
                Canvas(surfaceB).drawBitmap(decoded, null, dst, paint)
                // 交替暴露：StateFlow 用引用比较，换成另一块才会真正发射新值
                val next = if (_bitmap.value === surfaceA) surfaceB else surfaceA
                _bitmap.value = next
            }
        } finally {
            decoded.recycle()
        }
    }

    /* ==================== 工具 ==================== */

    private fun resetScreen() {
        synchronized(canvasLock) {
            canvasA = null
            canvasB = null
            _bitmap.value = null
        }
    }

    private fun send(text: String): Boolean {
        val socket = ws ?: return false
        return runCatching { socket.send(text) }.getOrDefault(false)
    }

    private fun envelope(type: String, data: JsonObject?): String = buildJsonObject {
        put("v", 1)
        put("type", type)
        sidLong?.let { put("sid", it) }
        put("seq", seq.incrementAndGet())
        put("ts", System.currentTimeMillis())
        if (data != null) put("data", data)
    }.toString()

    private fun decodeAesKey(base64: String?): ByteArray? {
        if (base64.isNullOrEmpty()) return null
        return runCatching { Base64.decode(base64, Base64.NO_WRAP) }.getOrNull()
    }

    private fun JsonObject.intValue(key: String): Int? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.toIntOrNull()

    private fun JsonObject.boolValue(key: String): Boolean =
        (this[key] as? JsonPrimitive)?.booleanOrNull ?: false

    /**
     * ASCII → Swing KeyEvent 常量。
     * 大写字母与上档符号要配合 Shift；其余返回 null 表示不映射（控制字符等）。
     */
    private fun asciiKey(ch: Char): Pair<Int, Boolean>? = when {
        ch in 'a'..'z' -> ch.uppercaseChar().code to false
        ch in 'A'..'Z' -> ch.code to true
        ch in '0'..'9' -> ch.code to false
        ch == ' ' -> 32 to false
        ch == '\n' || ch == '\r' -> VK_ENTER to false
        ch == '\t' -> VK_TAB to false
        else -> SHIFT_KEYS[ch] ?: PLAIN_KEYS[ch]
    }

    private val PLAIN_KEYS: Map<Char, Pair<Int, Boolean>> = mapOf(
        '`' to (192 to false),
        '-' to (45 to false),
        '=' to (61 to false),
        '[' to (91 to false),
        ']' to (93 to false),
        '\\' to (92 to false),
        ';' to (59 to false),
        '\'' to (222 to false),
        ',' to (44 to false),
        '.' to (46 to false),
        '/' to (47 to false)
    )

    private val SHIFT_KEYS: Map<Char, Pair<Int, Boolean>> = mapOf(
        '~' to (192 to true),
        '!' to (49 to true),
        '@' to (50 to true),
        '#' to (51 to true),
        '$' to (52 to true),
        '%' to (53 to true),
        '^' to (54 to true),
        '&' to (55 to true),
        '*' to (56 to true),
        '(' to (57 to true),
        ')' to (48 to true),
        '_' to (45 to true),
        '+' to (61 to true),
        '{' to (91 to true),
        '}' to (93 to true),
        '|' to (92 to true),
        ':' to (59 to true),
        '"' to (222 to true),
        '<' to (44 to true),
        '>' to (46 to true),
        '?' to (47 to true)
    )
}
