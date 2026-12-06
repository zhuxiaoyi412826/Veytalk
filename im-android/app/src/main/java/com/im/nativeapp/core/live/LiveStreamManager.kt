package com.im.nativeapp.core.live

import android.app.Activity
import android.os.Handler
import android.os.Looper
import com.im.nativeapp.core.log.AppLog
import com.pedro.common.ConnectChecker
import com.pedro.encoder.input.video.CameraHelper
import com.pedro.encoder.utils.gl.AspectRatioMode
import com.pedro.library.rtmp.RtmpCamera2
import com.pedro.library.view.OpenGlView
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * 手机开播推流管理器（进程内单例）。
 *
 * 持有 RootEncoder 2.8.0 的 RtmpCamera2（相机 + 麦克风采集、H.264/AAC 编码、RTMP 打包），
 * 页面只负责提供 OpenGlView 预览与申请权限，相机/推流的生命周期全部收口在这里：
 * attach（绑定预览）→ prepare（分辨率/码率/音频参数）→ start（RTMP 地址）→ stop/release。
 *
 * 说明：RtmpCamera2 的相机接口要求在主线程调用，这里统一用 [onMain] 兜底，
 * 因此页面与前台服务（心跳线程）都可以直接调用。
 */
object LiveStreamManager {

    /** 推流状态机：ERROR 携带给 UI 直接展示的原因 */
    sealed interface State {
        data object Idle : State
        data object Preparing : State
        data object Streaming : State
        data class Error(val message: String) : State
    }

    /** 编码参数：分辨率、码率与帧率（音频固定 128kbps AAC / 44.1kHz） */
    data class Config(
        val width: Int,
        val height: Int,
        /** 视频码率，单位 bit/s */
        val bitrateBps: Int,
        val fps: Int = 30,
        val audioBitrateBps: Int = 128 * 1024,
        val audioSampleRate: Int = 44100
    )

    private val mainHandler = Handler(Looper.getMainLooper())

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state

    /** 当前直播间 ID 与观看地址（开播成功后由 ViewModel 写入） */
    @Volatile
    var roomId: String? = null
        private set

    @Volatile
    var playUrl: String? = null
        private set

    private var camera: RtmpCamera2? = null
    private var attachedView: OpenGlView? = null
    private var hostActivity: Activity? = null

    val isStreaming: Boolean
        get() = _state.value == State.Streaming

    /**
     * RootEncoder 的连接回调。RtmpClient 在 IO 线程回调，
     * StateFlow 本身线程安全，直接赋值即可。
     */
    private val connectChecker = object : ConnectChecker {
        override fun onConnectionStarted(url: String) {
            AppLog.i("LIVE", "RTMP 连接开始 url=$url")
            _state.value = State.Preparing
        }

        override fun onConnectionSuccess() {
            AppLog.i("LIVE", "RTMP 推流成功")
            _state.value = State.Streaming
        }

        override fun onConnectionFailed(reason: String) {
            AppLog.w("LIVE", "RTMP 连接失败：${reason.ifBlank { "（服务端未返回原因）" }}")
            _state.value = State.Error(reason.ifBlank { "RTMP 连接失败" })
        }

        override fun onDisconnect() {
            AppLog.i("LIVE", "RTMP 已断开（此前状态=${_state.value::class.simpleName}）")
            // 只有「正常推流中被断开」才回 Idle；ERROR 状态要保留给 UI 提示
            if (_state.value == State.Streaming) _state.value = State.Idle
        }

        override fun onAuthError() {
            AppLog.w("LIVE", "RTMP 鉴权失败（服务端拒绝推流）")
            _state.value = State.Error("RTMP 鉴权失败，请检查推流地址与密钥")
        }

        override fun onAuthSuccess() {
            // 鉴权通过后仍等待 onConnectionSuccess（真正开始推流）
        }
    }

    /**
     * 绑定预览并创建推流器。
     * 页面在 OpenGlView 的 Surface 创建完成后调用（此时 SurfaceTexture 可用）。
     */
    fun attach(activity: Activity, previewView: OpenGlView) {
        onMain {
            // 同一个预览 View 重复 attach 时只补一次预览，避免重复创建相机
            if (camera != null && attachedView === previewView) {
                if (!isStreaming && camera?.isOnPreview == false) {
                    runCatching { camera?.startPreview() }
                }
                return@onMain
            }
            releaseCamera()
            hostActivity = activity
            attachedView = previewView
            // 预览按控件尺寸自适应，避免画面被拉伸
            runCatching { previewView.setAspectRatioMode(AspectRatioMode.Adjust) }
            val c = RtmpCamera2(previewView, connectChecker)
            camera = c
            runCatching { c.startPreview() }
                .onFailure {
                    AppLog.w("LIVE", "相机预览启动失败：${it.message}")
                    _state.value = State.Error(it.message ?: "相机启动失败")
                }
        }
    }

    /**
     * 配置编码参数并启动预览。
     *
     * 注意 RootEncoder 2.8.0 的 Camera2Base 重载顺序是
     * prepareVideo(width, height, fps, bitrateBps, iFrameInterval, rotation)，
     * 码率是第 4 个参数（单位 bit/s），别写成 StreamBase 的 (w,h,bitrate,fps) 顺序。
     */
    fun prepare(config: Config): Boolean {
        val c = camera ?: run {
            _state.value = State.Error("相机未就绪，请退出后重新进入本页")
            return false
        }
        val context = attachedView?.context ?: hostActivity ?: run {
            _state.value = State.Error("相机未就绪，请退出后重新进入本页")
            return false
        }
        return runCatching {
            val rotation = CameraHelper.getCameraOrientation(context)
            _state.value = State.Preparing
            AppLog.i(
                "LIVE",
                "准备编码：${config.width}x${config.height} ${config.fps}fps " +
                    "视频码率=${config.bitrateBps / 1024}kbps 音频码率=${config.audioBitrateBps / 1024}kbps rotation=$rotation"
            )
            val videoOk = c.prepareVideo(config.width, config.height, config.fps, config.bitrateBps, 2, rotation)
            val audioOk = c.prepareAudio(config.audioBitrateBps, config.audioSampleRate, true)
            AppLog.i("LIVE", "编码器初始化：video=$videoOk audio=$audioOk")
            if (!videoOk || !audioOk) {
                _state.value = State.Error("编码器初始化失败，请降低分辨率或码率后重试")
                return@runCatching false
            }
            // prepareVideo 在预览参数变化时会先停预览，这里恢复预览
            if (!c.isOnPreview) c.startPreview()
            true
        }.getOrElse {
            AppLog.w("LIVE", "推流参数准备异常：${it.stackTraceToString()}")
            _state.value = State.Error(it.message ?: "推流参数准备失败")
            false
        }
    }

    /** 开始推流：地址优先使用后端下发的 rtmpPushUrl，失败原因走 ConnectChecker 回传 */
    fun start(rtmpUrl: String) {
        val c = camera ?: run {
            _state.value = State.Error("相机未就绪，无法推流")
            return
        }
        if (isStreaming) return
        _state.value = State.Preparing
        AppLog.i("LIVE", "开始推流 url=$rtmpUrl")
        runCatching { c.startStream(rtmpUrl) }
            .onFailure {
                AppLog.w("LIVE", "startStream 抛异常：${it.stackTraceToString()}")
                _state.value = State.Error(it.message ?: "推流启动失败")
            }
    }

    /** 主动结束推流（保留预览，方便页面上再次开播） */
    fun stop() {
        onMain {
            val c = camera
            AppLog.i("LIVE", "主动停止推流（isStreaming=${c?.isStreaming}）")
            runCatching { if (c?.isStreaming == true) c.stopStream() }
            // 主动停止立刻回 Idle（onDisconnect 异步回来时状态已不是 Streaming，不会覆盖）
            if (_state.value !is State.Error) _state.value = State.Idle
        }
    }

    /**
     * 停止推流并切到 ERROR 状态（心跳发现房间被关、服务被系统回收等场景），
     * UI 收到该状态后统一提示并做关房/停服务收尾。
     */
    fun stopWithError(message: String) {
        onMain {
            AppLog.w("LIVE", "推流因错误停止：$message")
            // 先置 ERROR，避免 stopStream 触发的 onDisconnect 把它覆盖成 Idle
            _state.value = State.Error(message)
            val c = camera
            runCatching { if (c?.isStreaming == true) c.stopStream() }
        }
    }

    /** ERROR 消费完后回到 Idle，恢复「可再次开播」的界面 */
    fun resetState() {
        onMain {
            if (_state.value is State.Error) _state.value = State.Idle
        }
    }

    /** 释放相机与预览（离开页面 / 服务销毁时调用） */
    fun release() {
        onMain {
            releaseCamera()
            roomId = null
            playUrl = null
            _state.value = State.Idle
        }
    }

    /** 前后摄像头切换；返回切换后是否前置，失败返回 null（不改变状态机，避免误触发关房） */
    fun switchCamera(): Boolean? {
        val c = camera ?: return null
        return runCatching {
            c.switchCamera()
            c.isFrontCamera
        }.getOrNull()
    }

    /** 记录当前直播间信息（供服务/状态展示使用） */
    fun bindRoom(roomId: String?, playUrl: String?) {
        this.roomId = roomId
        this.playUrl = playUrl
    }

    private fun releaseCamera() {
        val c = camera
        runCatching { if (c?.isStreaming == true) c.stopStream() }
        runCatching { c?.stopPreview() }
        camera = null
        attachedView = null
        hostActivity = null
    }

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else mainHandler.post(block)
    }
}
