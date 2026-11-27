package com.im.nativeapp.ui.live

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.im.nativeapp.core.config.SessionStore
import com.im.nativeapp.core.live.LiveStreamManager
import com.im.nativeapp.core.live.RtmpStreamService
import com.im.nativeapp.core.network.ApiClient
import com.im.nativeapp.core.network.ApiError
import com.im.nativeapp.core.network.LiveApi
import com.im.nativeapp.core.network.LiveStartRequest
import com.im.nativeapp.core.network.LiveStartVO
import com.im.nativeapp.core.network.unwrap
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.decodeFromJsonElement
import javax.inject.Inject

/**
 * 手机开播 ViewModel：负责开播下单、推流地址决策、心跳续期与关播收尾。
 *
 * 推流器本体的相机/编码状态在 [LiveStreamManager]（单例），这里只调度业务：
 * startRoom（拿 roomId/rtmpPushUrl/playUrl/心跳间隔）→ prepare/start 推流 →
 * 连接成功后拉起 [RtmpStreamService] → 按心跳间隔调 roomHeartbeat。
 */
@HiltViewModel
class GoLiveViewModel @Inject constructor(
    private val apiClient: ApiClient,
    private val session: SessionStore,
    @ApplicationContext private val appContext: Context
) : ViewModel() {

    companion object {
        /** 与设置页共用同一个 SharedPreferences：用户手填的 RTMP 服务器地址 */
        private const val PREFS = "im_live"
        private const val KEY_RTMP_BASE = "rtmp_base"
    }

    private val api get() = apiClient.service(LiveApi::class.java)
    private val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * 关播请求要在页面销毁后仍能发出去：viewModelScope 会在 onCleared 被取消，
     * 这里用独立的 IO scope 收尾（只发一次幂等的 stopRoom，不持有 ViewModel 引用）。
     */
    private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _starting = MutableStateFlow(false)
    val starting: StateFlow<Boolean> = _starting

    private val _streaming = MutableStateFlow(false)
    val streaming: StateFlow<Boolean> = _streaming

    private val _playUrl = MutableStateFlow<String?>(null)
    val playUrl: StateFlow<String?> = _playUrl

    /** 上次 start 没拿到 rtmpPushUrl 时置 true，页面据此展示「RTMP 服务器地址」输入框 */
    private val _needRtmpBase = MutableStateFlow(false)
    val needRtmpBase: StateFlow<Boolean> = _needRtmpBase

    private val _rtmpBase = MutableStateFlow(prefs.getString(KEY_RTMP_BASE, "").orEmpty())
    val rtmpBase: StateFlow<String> = _rtmpBase

    private val _toast = MutableStateFlow<String?>(null)
    val toast: StateFlow<String?> = _toast

    private var currentRoomId: String? = null
    private var heartbeatSeconds = 20
    private var heartbeatJob: Job? = null
    private var serviceStarted = false

    init {
        // 推流器状态是唯一事实源：连接成功后才拉起服务与心跳，出错时统一收尾
        viewModelScope.launch {
            LiveStreamManager.state.collect { state ->
                when (state) {
                    LiveStreamManager.State.Streaming -> {
                        if (currentRoomId == null) return@collect
                        _starting.value = false
                        _streaming.value = true
                        ensureService()
                        startHeartbeat()
                    }

                    LiveStreamManager.State.Preparing -> {
                        if (currentRoomId != null) _starting.value = true
                    }

                    LiveStreamManager.State.Idle -> {
                        val wasLive = _streaming.value
                        _streaming.value = false
                        _starting.value = false
                        // 推流中被意外断开（网络中断等）：停心跳/服务并关房，避免留下僵尸直播间
                        if (wasLive) {
                            stopHeartbeat()
                            stopService()
                            val rid = currentRoomId
                            currentRoomId = null
                            if (rid != null) cleanupScope.launch { runCatching { api.stopRoom(rid) } }
                            _toast.value = "推流连接已断开"
                        }
                    }

                    is LiveStreamManager.State.Error -> {
                        _starting.value = false
                        _streaming.value = false
                        _toast.value = state.message
                        stopHeartbeat()
                        stopService()
                        LiveStreamManager.stop()
                        val rid = currentRoomId
                        currentRoomId = null
                        if (rid != null) cleanupScope.launch { runCatching { api.stopRoom(rid) } }
                        LiveStreamManager.resetState()
                    }
                }
            }
        }
    }

    fun setRtmpBase(value: String) {
        _rtmpBase.value = value
        prefs.edit().putString(KEY_RTMP_BASE, value.trim()).apply()
    }

    /**
     * 开播：先向后端下单，再用返回的 rtmpPushUrl 推流；
     * 后端未下发时按「rtmp_base/live/{roomId}?token={streamKey}」本地兜底。
     */
    fun startLive(title: String, resolution: String, bitrateKbps: Int) {
        if (_starting.value || _streaming.value) return
        val cleanTitle = title.trim()
        if (cleanTitle.isEmpty()) {
            _toast.value = "请填写直播标题"
            return
        }
        if (cleanTitle.length > 40) {
            _toast.value = "标题不能超过 40 个字"
            return
        }

        _starting.value = true
        _needRtmpBase.value = false
        viewModelScope.launch {
            try {
                val vo: LiveStartVO = api.startRoom(
                    LiveStartRequest(
                        title = cleanTitle,
                        cover = null,
                        notice = null,
                        sourceType = "camera",
                        resolution = resolution,
                        bitrateKbps = bitrateKbps
                    )
                ).unwrap(apiClient.json)

                val rid = vo.roomId
                if (rid.isBlank()) throw ApiError(-1, "开播接口未返回 roomId")

                val pushUrl = vo.rtmpPushUrl?.trim()?.takeIf { it.isNotEmpty() }
                    ?: buildLocalPushUrl(rid, vo.streamKey)

                if (pushUrl == null) {
                    // 后端没下发、本地也没填：提示用户先配服务器地址，并关掉刚创建的僵尸房间
                    _needRtmpBase.value = true
                    _toast.value = "后端未下发 rtmpPushUrl，请先在设置里填 RTMP 服务器地址"
                    _starting.value = false
                    cleanupScope.launch { runCatching { api.stopRoom(rid) } }
                    return@launch
                }

                currentRoomId = rid
                heartbeatSeconds = vo.heartbeatSeconds.coerceAtLeast(10)
                _playUrl.value = resolvePlayUrl(vo.playUrl)

                val (width, height) = resolutionSize(resolution)
                val prepared = LiveStreamManager.prepare(
                    LiveStreamManager.Config(
                        width = width,
                        height = height,
                        bitrateBps = bitrateKbps * 1024
                    )
                )
                if (!prepared) {
                    // prepare 失败已把状态置为 ERROR，由状态收集器统一收尾
                    return@launch
                }
                LiveStreamManager.bindRoom(rid, _playUrl.value)
                LiveStreamManager.start(pushUrl)
            } catch (e: Exception) {
                _starting.value = false
                _streaming.value = false
                _toast.value = if (e is ApiError) e.message else "开播失败：${e.message ?: "网络异常"}"
                val rid = currentRoomId
                currentRoomId = null
                if (rid != null) cleanupScope.launch { runCatching { api.stopRoom(rid) } }
            }
        }
    }

    /** 主动结束直播：停推流、停服务、通知后端关房 */
    fun stopLive(showToast: Boolean = true) {
        val rid = currentRoomId
        currentRoomId = null
        stopHeartbeat()
        stopService()
        _starting.value = false
        _streaming.value = false
        LiveStreamManager.stop()
        if (rid != null) cleanupScope.launch { runCatching { api.stopRoom(rid) } }
        if (showToast) _toast.value = "已结束直播"
    }

    /** 离开页面：推流中则按结束直播处理，否则释放相机并关掉可能已下单的房间 */
    fun onLeavePage() {
        if (_streaming.value || LiveStreamManager.isStreaming) {
            stopLive(showToast = false)
        } else {
            stopHeartbeat()
            stopService()
            val rid = currentRoomId
            currentRoomId = null
            if (rid != null) cleanupScope.launch { runCatching { api.stopRoom(rid) } }
            LiveStreamManager.release()
        }
    }

    fun switchCamera() {
        val front = LiveStreamManager.switchCamera()
        if (front == null) _toast.value = "切换摄像头失败"
    }

    fun consumeToast() {
        _toast.value = null
    }

    private fun resolutionSize(resolution: String): Pair<Int, Int> =
        if (resolution == "1080p") 1920 to 1080 else 1280 to 720

    /**
     * 观看地址可能是相对路径（/hls/{roomId}/...）：与观看端一致，
     * https 域名同源 443，局域网 http 走 mediaBase() 的 8088 流媒体口。
     */
    private fun resolvePlayUrl(path: String?): String? {
        if (path.isNullOrEmpty()) return null
        if (path.startsWith("http://") || path.startsWith("https://")) return path
        val base = session.mediaBase()
        return if (path.startsWith("/")) "$base$path" else "$base/$path"
    }

    /** 本地兜底推流地址：{rtmp_base}/live/{roomId}?token={streamKey} */
    private fun buildLocalPushUrl(roomId: String, streamKey: String?): String? {
        val base = _rtmpBase.value.trim().trimEnd('/')
        val key = streamKey?.trim().orEmpty()
        if (base.isEmpty() || key.isEmpty()) return null
        return "$base/live/$roomId?token=$key"
    }

    /** 心跳续期：返回 false 或请求失败都视为房间已被关闭 */
    private fun startHeartbeat() {
        val rid = currentRoomId ?: return
        val periodMs = heartbeatSeconds.coerceAtLeast(10) * 1000L
        heartbeatJob?.cancel()
        heartbeatJob = viewModelScope.launch {
            while (isActive) {
                delay(periodMs)
                val alive = runCatching {
                    val envelope = api.roomHeartbeat(rid)
                    envelope.code == 200 &&
                        (envelope.data?.let { apiClient.json.decodeFromJsonElement<Boolean>(it) } ?: true)
                }.getOrDefault(false)
                if (!alive) {
                    LiveStreamManager.stopWithError("直播已被结束")
                    break
                }
            }
        }
    }

    private fun stopHeartbeat() {
        heartbeatJob?.cancel()
        heartbeatJob = null
    }

    /** 推流连接成功后启动前台服务（房号/观看地址/心跳间隔一起带过去） */
    private fun ensureService() {
        val rid = currentRoomId ?: return
        if (serviceStarted) return
        serviceStarted = true
        val intent = Intent(appContext, RtmpStreamService::class.java).apply {
            putExtra(RtmpStreamService.EXTRA_ROOM_ID, rid)
            putExtra(RtmpStreamService.EXTRA_PLAY_URL, _playUrl.value ?: "")
            putExtra(RtmpStreamService.EXTRA_HEARTBEAT_SECONDS, heartbeatSeconds)
        }
        runCatching { ContextCompat.startForegroundService(appContext, intent) }
            .onFailure { _toast.value = "前台服务启动失败：${it.message ?: ""}" }
    }

    private fun stopService() {
        serviceStarted = false
        runCatching { appContext.stopService(Intent(appContext, RtmpStreamService::class.java)) }
    }

    override fun onCleared() {
        stopHeartbeat()
        LiveStreamManager.stop()
        super.onCleared()
    }
}
