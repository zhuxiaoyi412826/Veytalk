package com.im.nativeapp.core.live

import android.content.Context
import com.im.nativeapp.core.call.WebRtcSupport
import com.im.nativeapp.core.log.AppLog
import com.im.nativeapp.core.network.ApiClient
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.Camera2Enumerator
import org.webrtc.CameraVideoCapturer
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.RtpSender
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceTextureHelper
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * 手机开播（方案 B）：WHIP / WebRTC over HTTPS 推流管理器。
 *
 * 与 [LiveStreamManager]（RTMP）对外行为保持一致，页面与 ViewModel 只按开关选择其一：
 * 采集（Camera2 + 麦克风）→ PeerConnection(sendonly) → POST SDP 到 SRS 的 `/rtc/v1/whip/`
 * → 设置 answer → 媒体走 DTLS-SRTP（UDP）。观看端仍用现有 HLS（SRS `rtc_to_rtmp` 转封装）。
 *
 * 说明：
 * - 复用 [WebRtcSupport] 的全局 PeerConnectionFactory 与 EGL 上下文（通话在用，不要重复 initialize）；
 * - SRS 支持非 trickle，这里等 ICE gathering 完成（最长 3s）再发 offer，避免还要单独传 candidate；
 * - 网络封 UDP 时 WebRTC 连不上，需要 TURN/TCP 兜底，当前不处理，失败原因会写进日志与错误弹窗。
 */
@Singleton
class WhipStreamManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val apiClient: ApiClient
) {

    private val _state = MutableStateFlow<LiveStreamManager.State>(LiveStreamManager.State.Idle)
    val state: StateFlow<LiveStreamManager.State> = _state

    val isStreaming: Boolean
        get() = _state.value == LiveStreamManager.State.Streaming

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val factory by lazy { WebRtcSupport.factory(context) }

    private var capturer: CameraVideoCapturer? = null
    private var surfaceHelper: SurfaceTextureHelper? = null
    private var videoSource: VideoSource? = null
    private var videoTrack: VideoTrack? = null
    private var audioSource: AudioSource? = null
    private var audioTrack: AudioTrack? = null
    private var pc: PeerConnection? = null
    private var renderer: SurfaceViewRenderer? = null

    private var config = LiveStreamManager.Config(width = 1280, height = 720, bitrateBps = 2500 * 1024)
    private var publishing = false
    private val iceComplete = MutableStateFlow(false)

    /** 绑定预览视图（libwebrtc 的 SurfaceViewRenderer），已采集时立即挂上本地帧 */
    fun attachPreview(view: SurfaceViewRenderer) {
        renderer = view
        videoTrack?.addSink(view)
    }

    fun detachPreview() {
        val r = renderer ?: return
        runCatching { videoTrack?.removeSink(r) }
        renderer = null
    }

    /** 未开播时也展示预览：先按默认 720p 起采集 */
    fun startPreview() {
        scope.launch {
            runCatching { ensureMedia() }
                .onFailure { AppLog.w("LIVE", "WHIP 预览启动失败：${it.stackTraceToString()}") }
        }
    }

    /** 编码参数（与 RTMP 同一套 Config），失败返回 false 并进入 Error */
    fun prepare(cfg: LiveStreamManager.Config): Boolean = runCatching {
        ensureMedia(cfg)
        true
    }.getOrElse {
        AppLog.w("LIVE", "WHIP 采集准备失败：${it.stackTraceToString()}")
        _state.value = LiveStreamManager.State.Error(it.message ?: "摄像头/麦克风初始化失败")
        false
    }

    /** 发布：whipUrl 形如 https://host:8088/whip/?app=live&stream={roomId}_{streamKey}&token=... */
    fun start(whipUrl: String) {
        if (publishing) return
        _state.value = LiveStreamManager.State.Preparing
        AppLog.i("LIVE", "WHIP 开始推流 url=$whipUrl")
        scope.launch {
            try {
                ensureMedia()
                val conn = createPeerConnection()
                pc = conn

                val vTrack = videoTrack ?: error("视频轨未创建")
                val aTrack = audioTrack ?: error("音频轨未创建")
                val vSender = conn.addTrack(vTrack, listOf("live"))
                conn.addTrack(aTrack, listOf("live"))
                applyBitrate(vSender)

                val offer = awaitOffer(conn)
                AppLog.i("LIVE", "WHIP createOffer 成功，等待 ICE 收集")
                // MediaMTX 的 HLS 封装器不支持 VP8，协商成 VP8 会导致观众只有声音、黑屏；
                // 这里把 offer 的视频编码限制为 H264（+ 其 rtx），保证能封进 HLS
                val localOffer = sdpPreferH264(offer)
                awaitSetLocal(conn, localOffer)

                val gathered = withTimeoutOrNull(3_000L) { iceComplete.first { it } }
                if (gathered == null) AppLog.w("LIVE", "WHIP ICE 收集 3s 未完成，使用当前 SDP 继续")
                val localSdp = conn.localDescription?.description ?: localOffer.description

                val answer = postSdp(whipUrl, localSdp)
                AppLog.i("LIVE", "WHIP 收到 answer（${answer.length} 字节），设置远端描述")
                awaitSetRemote(conn, SessionDescription(SessionDescription.Type.ANSWER, answer))
                publishing = true
            } catch (e: Exception) {
                AppLog.w("LIVE", "WHIP 推流失败：${e.stackTraceToString()}")
                _state.value = LiveStreamManager.State.Error(describe(e))
                cleanupPeer()
            }
        }
    }

    fun stop() {
        publishing = false
        cleanupPeer()
        _state.value = LiveStreamManager.State.Idle
    }

    fun stopWithError(message: String) {
        AppLog.w("LIVE", "WHIP 因错误停止：$message")
        publishing = false
        cleanupPeer()
        _state.value = LiveStreamManager.State.Error(message)
    }

    fun resetState() {
        if (!publishing) _state.value = LiveStreamManager.State.Idle
    }

    /** 释放相机/麦克风（离开页面时调用；预览渲染器由页面自己 release） */
    fun release() {
        publishing = false
        cleanupPeer()
        detachPreview()
        runCatching { capturer?.stopCapture() }
        runCatching { capturer?.dispose() }
        capturer = null
        surfaceHelper?.dispose()
        surfaceHelper = null
        videoTrack?.dispose()
        videoTrack = null
        videoSource?.dispose()
        videoSource = null
        audioTrack?.dispose()
        audioTrack = null
        audioSource?.dispose()
        audioSource = null
        _state.value = LiveStreamManager.State.Idle
        AppLog.i("LIVE", "WHIP 资源已释放")
    }

    /** 前后摄像头切换：返回是否成功（该版本 libwebrtc 的 switchCamera 无返回值） */
    fun switchCamera(): Boolean? {
        val c = capturer ?: return null
        return runCatching {
            c.switchCamera(null)
            true
        }.getOrDefault(false)
    }

    // ---------------- 内部实现 ----------------

    private fun ensureMedia(cfg: LiveStreamManager.Config = config) {
        if (capturer != null) {
            if (cfg != config) {
                config = cfg
                runCatching { capturer?.stopCapture() }
                capturer?.startCapture(cfg.width, cfg.height, cfg.fps)
                AppLog.i("LIVE", "WHIP 采集参数更新：${cfg.width}x${cfg.height}@${cfg.fps} ${cfg.bitrateBps / 1024}kbps")
            }
            return
        }
        config = cfg
        val enumerator = Camera2Enumerator(context)
        val name = enumerator.deviceNames.firstOrNull { enumerator.isFrontFacing(it) }
            ?: enumerator.deviceNames.firstOrNull()
            ?: error("没有可用摄像头")
        val cam = enumerator.createCapturer(name, null) ?: error("摄像头打开失败")

        val source = factory.createVideoSource(false)
        val helper = SurfaceTextureHelper.create("WhipCaptureThread", WebRtcSupport.eglBaseContext)
        cam.initialize(helper, context, source.capturerObserver)
        cam.startCapture(cfg.width, cfg.height, cfg.fps)

        val vTrack = factory.createVideoTrack("whip-video", source)
        renderer?.let { vTrack.addSink(it) }

        val audioConstraints = MediaConstraints().apply {
            mandatory.add(MediaConstraints.KeyValuePair("echoCancellation", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("noiseSuppression", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("autoGainControl", "true"))
        }
        val aSource = factory.createAudioSource(audioConstraints)
        val aTrack = factory.createAudioTrack("whip-audio", aSource)

        capturer = cam
        surfaceHelper = helper
        videoSource = source
        videoTrack = vTrack
        audioSource = aSource
        audioTrack = aTrack
        AppLog.i("LIVE", "WHIP 采集就绪：${cfg.width}x${cfg.height}@${cfg.fps} 摄像头=$name")
    }

    private fun createPeerConnection(): PeerConnection {
        iceComplete.value = false
        val cfg = PeerConnection.RTCConfiguration(emptyList()).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_ONCE
        }
        return factory.createPeerConnection(cfg, pcObserver)
            ?: error("PeerConnection 创建失败")
    }

    private val pcObserver = object : PeerConnection.Observer {
        override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) {
            AppLog.i("LIVE", "WHIP ICE gathering=$state")
            if (state == PeerConnection.IceGatheringState.COMPLETE) iceComplete.value = true
        }

        override fun onConnectionChange(newState: PeerConnection.PeerConnectionState) {
            AppLog.i("LIVE", "WHIP 连接状态=$newState")
            when (newState) {
                PeerConnection.PeerConnectionState.CONNECTED -> _state.value = LiveStreamManager.State.Streaming
                PeerConnection.PeerConnectionState.FAILED ->
                    _state.value = LiveStreamManager.State.Error("WebRTC 连接失败（检查 UDP 8000 是否放通、SRS candidate 是否可达）")
                PeerConnection.PeerConnectionState.DISCONNECTED -> {
                    // 先保留状态，ICE 有 30s 恢复窗口；彻底关闭时由 CLOSED 兜底
                }
                else -> Unit
            }
        }

        override fun onIceCandidate(candidate: IceCandidate?) {
            // SRS 侧候选由服务端自处理；本端只发 offer，无需再发 candidate
        }

        override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) = Unit
        override fun onSignalingChange(state: PeerConnection.SignalingState?) = Unit
        override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) = Unit
        override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
        override fun onAddStream(stream: MediaStream?) = Unit
        override fun onRemoveStream(stream: MediaStream?) = Unit
        override fun onDataChannel(channel: org.webrtc.DataChannel?) = Unit
        override fun onRenegotiationNeeded() = Unit
        override fun onAddTrack(receiver: org.webrtc.RtpReceiver?, streams: Array<out MediaStream>?) = Unit
    }

    private fun cleanupPeer() {
        pc?.let { conn ->
            runCatching { conn.close() }
            runCatching { conn.dispose() }
        }
        pc = null
        iceComplete.value = false
    }

    private fun applyBitrate(sender: RtpSender) {
        runCatching {
            val params = sender.parameters
            params.encodings.forEach { it.maxBitrateBps = config.bitrateBps }
            sender.parameters = params
        }.onFailure { AppLog.w("LIVE", "WHIP 设置码率失败：${it.message}") }
    }

    /**
     * 把 offer 的视频编码限制为 H264（及其 rtx）：
     * MediaMTX 的 HLS 封装器只支持 H264/H265/VP9/AV1，不支持 VP8；
     * 一旦协商到 VP8，流虽然在线但 HLS 里没有视频轨，观众会黑屏。
     *
     * 做法是 SDP munge（RtpTransceiver.setCodecPreferences 在部分 Android 版本是 no-op）：
     * 重写 m=video 的 payload 列表，并删掉被丢弃编码的 rtpmap/fmtp/rtcp-fb。
     * 只处理 m=video 段，音频（Opus）保持不动。
     */
    private fun sdpPreferH264(sdp: SessionDescription): SessionDescription {
        val text = sdp.description
        val h264 = Regex("a=rtpmap:(\\d+) H264/").findAll(text).map { it.groupValues[1] }.toHashSet()
        if (h264.isEmpty()) {
            AppLog.w("LIVE", "WHIP offer 里没有 H264，保持原 SDP（可能协商成 VP8，HLS 将没有画面）")
            return sdp
        }
        // H264 对应的 rtx（a=fmtp:{pt} apt={h264Pt}）也要保留，否则重传失效
        val rtx = Regex("a=fmtp:(\\d+) apt=(\\d+)").findAll(text)
            .filter { h264.contains(it.groupValues[2]) }.map { it.groupValues[1] }.toHashSet()
        val keep = h264 + rtx
        // 只针对 m=video 里列出的 payload 计算要丢弃的编码，避免误删音频的 opus
        val videoPts = text.lineSequence()
            .firstOrNull { it.startsWith("m=video") }
            ?.split(" ")?.drop(3)?.toSet().orEmpty()
        val drop = videoPts - keep

        var inVideo = false
        val out = text.split("\r\n").mapNotNull { line ->
            when {
                line.startsWith("m=video") -> {
                    inVideo = true
                    val p = line.split(" ")
                    val pts = p.subList(3, p.size).filter { keep.contains(it) }
                    (p.subList(0, 3) + pts).joinToString(" ")
                }
                line.startsWith("m=") -> {
                    inVideo = false
                    line
                }
                inVideo && drop.any { pt ->
                    line.startsWith("a=rtpmap:$pt ") ||
                        line.startsWith("a=fmtp:$pt ") ||
                        line.startsWith("a=rtcp-fb:$pt ")
                } -> null
                else -> line
            }
        }
        AppLog.i(
            "LIVE",
            "WHIP offer SDP 已限制为 H264 pt=${h264.joinToString("/")}，移除 ${drop.size} 个非 H264 视频编码"
        )
        return SessionDescription(sdp.type, out.joinToString("\r\n"))
    }

    private suspend fun awaitOffer(conn: PeerConnection): SessionDescription =
        suspendCancellableCoroutine { cont ->
            conn.createOffer(object : SdpObserver {
                override fun onCreateSuccess(desc: SessionDescription) {
                    if (cont.isActive) cont.resume(desc)
                }

                override fun onCreateFailure(error: String?) {
                    if (cont.isActive) cont.resumeWithException(IllegalStateException("createOffer 失败：$error"))
                }

                override fun onSetSuccess() = Unit
                override fun onSetFailure(error: String?) = Unit
            }, MediaConstraints())
        }

    private suspend fun awaitSetLocal(conn: PeerConnection, desc: SessionDescription) =
        suspendCancellableCoroutine<Unit> { cont ->
            conn.setLocalDescription(object : SdpObserver {
                override fun onSetSuccess() {
                    if (cont.isActive) cont.resume(Unit)
                }

                override fun onSetFailure(error: String?) {
                    if (cont.isActive) cont.resumeWithException(IllegalStateException("setLocalDescription 失败：$error"))
                }

                override fun onCreateSuccess(desc: SessionDescription?) = Unit
                override fun onCreateFailure(error: String?) = Unit
            }, desc)
        }

    private suspend fun awaitSetRemote(conn: PeerConnection, desc: SessionDescription) =
        suspendCancellableCoroutine<Unit> { cont ->
            conn.setRemoteDescription(object : SdpObserver {
                override fun onSetSuccess() {
                    if (cont.isActive) cont.resume(Unit)
                }

                override fun onSetFailure(error: String?) {
                    if (cont.isActive) cont.resumeWithException(IllegalStateException("setRemoteDescription 失败：$error"))
                }

                override fun onCreateSuccess(desc: SessionDescription?) = Unit
                override fun onCreateFailure(error: String?) = Unit
            }, desc)
        }

    /** POST SDP offer 到 WHIP 端点，返回 answer SDP（兼容个别实现返回 JSON） */
    private suspend fun postSdp(url: String, sdp: String): String = withContext(Dispatchers.IO) {
        val body = sdp.toRequestBody("application/sdp".toMediaType())
        val request = Request.Builder()
            .url(url)
            .post(body)
            .header("Accept", "application/sdp")
            .build()
        apiClient.mediaHttpClient.newCall(request).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            AppLog.i("LIVE", "WHIP 信令响应 http=${resp.code} bytes=${text.length}")
            if (!resp.isSuccessful) {
                throw IllegalStateException("WHIP 信令失败 HTTP ${resp.code}：${text.take(300)}")
            }
            if (text.trimStart().startsWith("{")) {
                runCatching {
                    apiClient.json.parseToJsonElement(text).jsonObject["sdp"]?.jsonPrimitive?.contentOrNull
                }.getOrNull() ?: throw IllegalStateException("WHIP 响应不是 SDP：${text.take(300)}")
            } else {
                text
            }
        }
    }

    private fun describe(e: Exception): String =
        (e.message ?: e.javaClass.simpleName).ifBlank { "WHIP 推流失败" }
}
