package com.im.nativeapp.core.remote

import android.os.Build
import android.util.Base64
import android.util.Log
import com.im.nativeapp.core.log.AppLog
import com.im.nativeapp.core.network.TlsCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 被控端 WebSocket 客户端（对齐 im-remote 的 AgentWebSocketHandler / RemoteProtocol）。
 *
 * <p>连接流程：握手（可选 token）→ 服务端 ready → 本端 auth{auth.deviceId,...} →
 * 心跳 ping/pong → 收 invite 由 Service 弹通知 → accept/reject →
 * session-start 拿会话 AES 密钥 → screen-start 推二进制屏幕帧。
 *
 * <p>信封 {@code {v,type,sid,seq,ts,data}} 与二进制帧 {@code [1B type][8B sid][4B metaLen][meta][payload]}
 * 全部在这里组，Service 只处理业务；屏幕载荷在拿到 aesKey 后按
 * {@code 12B IV + AES-256-GCM} 加密（与服务端 im.remote.aes 开关一致）。
 */
class RemoteAgentClient(
    private val wsBase: String,
    private val token: String,
    initialDeviceId: String,
    initialDeviceName: String,
    initialAccessCode: String,
    private val listener: Listener
) {

    interface Listener {
        fun onOpen()
        fun onReady()
        fun onInvite(sessionId: Long, nickname: String, permission: String)
        fun onSessionStart(sessionId: Long, permission: String, aesKeyB64: String?)
        fun onScreenStart(fps: Int, quality: Int)
        fun onScreenStop()
        fun onMouse(sessionId: Long, seq: Long, data: JSONObject)
        fun onKey(sessionId: Long, seq: Long, data: JSONObject)
        fun onSessionClosed(reason: String)
        fun onServerError(code: String, message: String)
        fun onClosed()
    }

    companion object {
        private const val TAG = "RemoteAgentClient"
        private const val FRAME_SCREEN: Byte = 1
        private const val DEFAULT_HEARTBEAT_SECONDS = 30
    }

    @Volatile private var deviceName: String = initialDeviceName
    @Volatile private var accessCode: String = initialAccessCode
    private val deviceId: String = initialDeviceId

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val seq = AtomicLong()
    private val http: OkHttpClient = TlsCompat.install(
        OkHttpClient.Builder().pingInterval(0, TimeUnit.SECONDS)
    ).build()

    @Volatile private var ws: WebSocket? = null
    @Volatile private var heartbeatJob: Job? = null
    @Volatile private var heartbeatSeconds: Int = DEFAULT_HEARTBEAT_SECONDS
    @Volatile private var aesEnabled: Boolean = true

    /** 当前会话（0 表示空闲）；由 session-start 写入、会话结束清空 */
    @Volatile private var sessionId: Long = 0L
    @Volatile private var aesKey: ByteArray? = null
    @Volatile private var closedByUs: Boolean = false

    /** 设备名/识别码在设置页被修改后同步过来，无需断开重连 */
    fun updateIdentity(deviceName: String, accessCode: String) {
        this.deviceName = deviceName
        this.accessCode = accessCode
    }

    fun connect() {
        val base = wsBase.trimEnd('/')
        val url = buildString {
            append(base).append("/ws/remote/agent?deviceId=")
            append(URLEncoder.encode(deviceId, "UTF-8"))
            // 握手只认 token 参数（见 AgentHandshakeInterceptor.resolveParam），
            // 未登录时留空走识别码模式，身份由 auth 帧的 accessCode 确立
            if (token.isNotBlank()) {
                append("&token=").append(URLEncoder.encode(token, "UTF-8"))
            }
        }
        Log.d(TAG, "连接 $url")
        runCatching {
            ws = http.newWebSocket(Request.Builder().url(url).build(), socketListener)
        }.onFailure {
            Log.w(TAG, "建连失败: ${it.message}")
            listener.onClosed()
        }
    }

    fun close() {
        closedByUs = true
        heartbeatJob?.cancel()
        heartbeatJob = null
        sessionId = 0L
        aesKey = null
        runCatching { ws?.close(1000, "agent-stop") }
        ws = null
        scope.cancel()
    }

    /** 手动补发 auth（改设备名/识别码后调用） */
    fun sendAuth() {
        val data = JSONObject()
            .put("deviceId", deviceId)
            .put("deviceName", deviceName)
            .put("os", "Android ${Build.VERSION.RELEASE}")
            .put("accessCode", accessCode)
        sendEnvelope("auth", null, data)
    }

    fun sendAccept(sid: Long, permission: String) {
        val data = JSONObject()
            .put("sessionId", sid.toString())
            .put("permission", permission)
        sendEnvelope("accept", sid, data)
    }

    fun sendReject(sid: Long) {
        sendEnvelope("reject", sid, JSONObject().put("sessionId", sid.toString()))
    }

    fun sendSessionEnd(sid: Long, reason: String) {
        sendEnvelope("session-end", sid, JSONObject().put("reason", reason))
    }

    /** 输入执行失败的本地回执，控制端按 code 展示（NO_ACCESSIBILITY / READONLY） */
    fun sendError(reqSeq: Long, code: String, message: String) {
        val data = JSONObject()
            .put("reqSeq", reqSeq)
            .put("code", code)
            .put("message", message)
        sendEnvelope("error", sessionId.takeIf { it != 0L }, data)
    }

    /**
     * 发一整屏屏幕帧：meta 是 JSON，payload 为 JPEG 字节。
     * 帧头固定 13 字节（类型/sid/元数据长度），sid 与载荷加密都按当前会话走。
     */
    fun sendScreenFrame(metaJson: String, jpeg: ByteArray) {
        val sid = sessionId
        if (sid == 0L) {
            return
        }
        val socket = ws ?: return
        val payload = aesKey?.let { AesGcm.encrypt(it, jpeg) } ?: jpeg
        val metaBytes = metaJson.toByteArray(Charsets.UTF_8)
        val buffer = ByteBuffer.allocate(1 + 8 + 4 + metaBytes.size + payload.size)
        buffer.put(FRAME_SCREEN)
        buffer.putLong(sid)
        buffer.putInt(metaBytes.size)
        buffer.put(metaBytes)
        buffer.put(payload)
        runCatching { socket.send(buffer.array().toByteString()) }
            .onFailure { Log.w(TAG, "屏幕帧发送失败: ${it.message}") }
    }

    // ==================== 内部收发 ====================

    private fun sendEnvelope(type: String, sid: Long?, data: JSONObject?) {
        val socket = ws ?: return
        val env = JSONObject()
            .put("v", 1)
            .put("type", type)
            .put("seq", seq.incrementAndGet())
            .put("ts", System.currentTimeMillis())
        if (sid != null && sid != 0L) {
            env.put("sid", sid)
        }
        if (data != null && data.length() > 0) {
            env.put("data", data)
        }
        runCatching { socket.send(env.toString()) }
            .onFailure { Log.w(TAG, "发送 $type 失败: ${it.message}") }
    }

    private fun sendHeartbeat() {
        val data = JSONObject().put("ts", System.currentTimeMillis())
        sendEnvelope("ping", null, data)
    }

    private fun startHeartbeat() {
        heartbeatJob?.cancel()
        heartbeatJob = scope.launch {
            while (isActive) {
                delay(heartbeatSeconds.coerceAtLeast(5) * 1000L)
                if (ws == null) {
                    break
                }
                sendHeartbeat()
            }
        }
    }

    private val socketListener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            Log.i(TAG, "WS 已连接")
            listener.onOpen()
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            runCatching { handleText(text) }
                .onFailure { Log.w(TAG, "文本帧处理异常: ${it.message}") }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(code, reason)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            Log.w(TAG, "WS 关闭 code=$code reason=$reason")
            heartbeatJob?.cancel()
            ws = null
            if (!closedByUs) {
                listener.onClosed()
            }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            Log.w(TAG, "WS 异常: ${t.message}")
            heartbeatJob?.cancel()
            ws = null
            if (!closedByUs) {
                listener.onClosed()
            }
        }
    }

    private fun handleText(text: String) {
        val env = JSONObject(text)
        val type = env.optString("type", "")
        if (type.isEmpty()) {
            return
        }
        val envSid = env.optLong("sid", 0L)
        val reqSeq = env.optLong("seq", 0L)
        val data = env.optJSONObject("data") ?: JSONObject()

        when (type) {
            "ready" -> {
                heartbeatSeconds = data.optInt("heartbeatSeconds", DEFAULT_HEARTBEAT_SECONDS)
                aesEnabled = data.optBoolean("aes", true)
                // auth 必须是 ready 之后的第一帧：服务端要先用它登记 deviceId/识别码
                sendAuth()
                startHeartbeat()
                listener.onReady()
            }
            "pong" -> Unit
            "invite" -> {
                val sid = parseSessionId(data, envSid)
                if (sid > 0) {
                    listener.onInvite(
                        sid,
                        data.optString("inviterNickname", "对方"),
                        data.optString("permission", RemoteAgentManager.PERMISSION_READONLY)
                    )
                }
            }
            "session-start" -> {
                sessionId = parseSessionId(data, envSid)
                val keyB64 = data.optString("aesKey", "").takeIf { it.isNotBlank() }
                aesKey = if (aesEnabled && keyB64 != null) {
                    runCatching { Base64.decode(keyB64, Base64.DEFAULT) }.getOrNull()
                } else {
                    null
                }
                listener.onSessionStart(
                    sessionId,
                    data.optString("permission", RemoteAgentManager.PERMISSION_READONLY),
                    keyB64
                )
            }
            "session-closed", "session-end" -> {
                val reason = data.optString("reason", "closed")
                clearSession()
                listener.onSessionClosed(reason)
            }
            "screen-start" -> listener.onScreenStart(
                data.optInt("fps", 4),
                data.optInt("quality", 60)
            )
            "screen-stop" -> listener.onScreenStop()
            "mouse" -> listener.onMouse(sessionId, reqSeq, data)
            "key" -> listener.onKey(sessionId, reqSeq, data)
            "error" -> {
                listener.onServerError(
                    data.optString("code", "UNKNOWN"),
                    data.optString("message", "")
                )
            }
            else -> AppLog.i("REMOTE", "忽略帧类型 $type")
        }
    }

    private fun parseSessionId(data: JSONObject, envSid: Long): Long {
        // data.sessionId 是字符串（雪花 ID 防精度丢失），信封 sid 是数字；两者谁在都认
        val fromData = data.optString("sessionId", "").toLongOrNull() ?: 0L
        return if (fromData > 0) fromData else envSid
    }

    private fun clearSession() {
        sessionId = 0L
        aesKey = null
    }
}

/**
 * 会话载荷加密：12 字节随机 IV + AES-256-GCM 密文（tag 拼在尾部）。
 * 与 im-ui/src/utils/remoteCodec.js 完全一致；服务端 im.remote.aes=false 时
 * client 的 aesKey 为 null，载荷原样发送，两端同一口径。
 */
private object AesGcm {
    private const val IV_LENGTH = 12
    private const val TAG_BITS = 128

    fun encrypt(key: ByteArray, plain: ByteArray): ByteArray {
        val iv = ByteArray(IV_LENGTH)
        SecureRandom().nextBytes(iv)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec(key, "AES"),
            GCMParameterSpec(TAG_BITS, iv)
        )
        val encrypted = cipher.doFinal(plain)
        val out = ByteArray(IV_LENGTH + encrypted.size)
        System.arraycopy(iv, 0, out, 0, IV_LENGTH)
        System.arraycopy(encrypted, 0, out, IV_LENGTH, encrypted.size)
        return out
    }
}
