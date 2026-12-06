package com.im.nativeapp.ui.live

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.im.nativeapp.core.config.SessionStore
import com.im.nativeapp.core.live.LiveStreamManager
import com.im.nativeapp.core.live.RtmpStreamService
import com.im.nativeapp.core.live.WhipStreamManager
import com.im.nativeapp.core.log.AppLog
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
    private val whip: WhipStreamManager,
    @ApplicationContext private val appContext: Context
) : ViewModel() {

    companion object {
        /** 与设置页共用同一个 SharedPreferences：用户手填的 RTMP / WHIP 地址与推流方式 */
        private const val PREFS = "im_live"
        private const val KEY_RTMP_BASE = "rtmp_base"
        private const val KEY_WHIP_BASE = "whip_base"
        private const val KEY_UPLINK = "uplink"
        private const val MODE_WHIP = "whip"

        /**
         * 默认 WHIP 地址（MediaMTX）：设置里留空时直接用它。
         * `{stream}` 会在开播时替换为 `{roomId}_{streamKey}`，即
         * http://10.84.51.197:8889/live/123_abcd/whip
         */
        private const val DEFAULT_WHIP_BASE = "http://10.84.51.197:8889/live/{stream}/whip"
    }

    private val api get() = apiClient.service(LiveApi::class.java)
    private val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 推流方式：默认 WHIP（只走 443/8088，适配只开 Web 端口的服务器）；设置里可切回 RTMP */
    val whipMode: Boolean = prefs.getString(KEY_UPLINK, MODE_WHIP) != "rtmp"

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

    /**
     * 失败详情：不只是吐司里那一句，而是把原始错误、推流地址、房间号、排查步骤一起给出来。
     * 页面用弹窗完整展示并支持一键复制，同时写入 AppLog（我的 → 开发调试 可看/导出）。
     */
    private val _errorDetail = MutableStateFlow<String?>(null)
    val errorDetail: StateFlow<String?> = _errorDetail

    /** RTMP 推到常见 Web 端口失败时置 true：页面给出「改用 WHIP」的快捷入口 */
    private val _suggestWhip = MutableStateFlow(false)
    val suggestWhip: StateFlow<Boolean> = _suggestWhip

    fun dismissErrorDetail() {
        _errorDetail.value = null
        _suggestWhip.value = false
    }

    /** 一键切到 WHIP 模式：写设置后需重新进入开播页（模式在页面创建时读取） */
    fun switchToWhipMode() {
        prefs.edit().putString(KEY_UPLINK, MODE_WHIP).apply()
        _errorDetail.value = null
        _suggestWhip.value = false
        _toast.value = "已切换为 WHIP，请检查「WHIP 服务地址」后返回重新进入「手机开播」"
    }

    private var currentRoomId: String? = null
    private var heartbeatSeconds = 20
    private var heartbeatJob: Job? = null
    private var serviceStarted = false
    /** 是否真正推流成功过：决定收尾用 abort（删掉空房间）还是 stop（保留一场已结束记录） */
    private var hasStreamed = false
    /** 最近一次开播参数与地址，仅用于把错误详情写全 */
    private var lastPushUrl: String? = null
    private var lastResolution = ""
    private var lastBitrateKbps = 0
    /** 推流地址拼不出来时的具体原因（设置里填了 HTTP、缺端口等），用于错误弹窗 */
    private var urlBuildError: String? = null

    init {
        // 推流器状态是唯一事实源：连接成功后才拉起服务与心跳，出错时统一收尾。
        // 两种推流方式各自上报状态，只处理当前模式的那一路，避免互相干扰。
        viewModelScope.launch {
            LiveStreamManager.state.collect { if (!whipMode) handleUplinkState(it) }
        }
        viewModelScope.launch {
            whip.state.collect { if (whipMode) handleUplinkState(it) }
        }
    }

    private fun handleUplinkState(state: LiveStreamManager.State) {
        when (state) {
            LiveStreamManager.State.Streaming -> {
                if (currentRoomId == null) return
                hasStreamed = true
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
                    if (rid != null) endRoomQuietly(rid)
                    _toast.value = "推流连接已断开"
                }
            }

            is LiveStreamManager.State.Error -> {
                _starting.value = false
                _streaming.value = false
                reportError("推流失败", state.message, lastPushUrl, currentRoomId)
                stopHeartbeat()
                stopService()
                activeStop()
                val rid = currentRoomId
                currentRoomId = null
                if (rid != null) endRoomQuietly(rid)
                activeResetState()
            }
        }
    }

    private fun activeStop() {
        if (whipMode) whip.stop() else LiveStreamManager.stop()
    }

    private fun activeResetState() {
        if (whipMode) whip.resetState() else LiveStreamManager.resetState()
    }

    private fun activeIsStreaming(): Boolean =
        if (whipMode) whip.isStreaming else LiveStreamManager.isStreaming

    // ---------------- WHIP 预览（libwebrtc 的 SurfaceViewRenderer） ----------------

    fun attachWhipPreview(view: org.webrtc.SurfaceViewRenderer) = whip.attachPreview(view)

    fun detachWhipPreview() = whip.detachPreview()

    fun startWhipPreview() = whip.startPreview()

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
        lastResolution = resolution
        lastBitrateKbps = bitrateKbps
        lastPushUrl = null
        AppLog.i("LIVE", "开播请求 title=$cleanTitle resolution=$resolution bitrate=${bitrateKbps}kbps source=camera")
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
                currentRoomId = rid
                hasStreamed = false
                AppLog.i(
                    "LIVE",
                    "start 响应 roomId=$rid streamKeyLen=${vo.streamKey?.length ?: 0} " +
                        "rtmpPushUrl=${vo.rtmpPushUrl ?: "（空）"} whipUrl=${vo.whipUrl ?: "（空）"} " +
                        "playUrl=${vo.playUrl ?: "（空）"} heartbeat=${vo.heartbeatSeconds}s"
                )

                // 推流地址：WHIP 模式优先原样使用后端下发的 whipUrl（roomId/streamKey 已代入），
                // 后端没下发时才用设置里的本地 WHIP 地址兜底；RTMP 模式同理。
                // 两处都不可用才报错。WHIP 不再拼 SRS 的 ?app=&stream=&token= 查询串。
                val pushUrl = if (whipMode) {
                    resolveWhipUrl(vo.whipUrl?.trim().orEmpty(), rid, vo.streamKey)
                } else {
                    val backendUrl = vo.rtmpPushUrl?.trim().orEmpty()
                    when {
                        backendUrl.isNotEmpty() && isValidRtmpUrl(sanitizeRtmpUrl(backendUrl)) ->
                            sanitizeRtmpUrl(backendUrl)
                        else -> buildLocalPushUrl(rid, vo.streamKey)
                    }
                }

                if (pushUrl == null) {
                    _needRtmpBase.value = !whipMode
                    val reason = urlBuildError
                        ?: if (whipMode) "后端未下发可用的 whipUrl，且本地 WHIP 服务地址不可用"
                        else if (vo.rtmpPushUrl.isNullOrBlank()) "后端未下发 rtmpPushUrl，且本地未配置可用的 RTMP 服务器地址"
                        else "后端下发的 rtmpPushUrl 不合法：${vo.rtmpPushUrl}"
                    _starting.value = false
                    currentRoomId = null
                    reportError("推流地址不可用", reason, null, rid)
                    endRoomQuietly(rid)
                    return@launch
                }
                lastPushUrl = pushUrl
                AppLog.i("LIVE", "选用推流地址（${if (whipMode) "WHIP" else "RTMP"}）url=$pushUrl")

                heartbeatSeconds = vo.heartbeatSeconds.coerceAtLeast(10)
                _playUrl.value = resolvePlayUrl(vo.playUrl)

                val (width, height) = resolutionSize(resolution)
                val config = LiveStreamManager.Config(
                    width = width,
                    height = height,
                    bitrateBps = bitrateKbps * 1024
                )
                val prepared = if (whipMode) whip.prepare(config) else LiveStreamManager.prepare(config)
                if (!prepared) {
                    // prepare 失败已把状态置为 ERROR，由状态收集器统一收尾
                    return@launch
                }
                if (whipMode) {
                    whip.start(pushUrl)
                } else {
                    LiveStreamManager.bindRoom(rid, _playUrl.value)
                    LiveStreamManager.start(pushUrl)
                }
            } catch (e: Exception) {
                _starting.value = false
                _streaming.value = false
                reportError("开播异常", e.stackTraceToString(), lastPushUrl, currentRoomId)
                val rid = currentRoomId
                currentRoomId = null
                if (rid != null) endRoomQuietly(rid)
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
        activeStop()
        // 注意顺序：endRoomQuietly 依据 hasStreamed 决定 stop/abort，
        // 真播过再点结束时必须走 stop（保留记录），不能在这里提前清零
        if (rid != null) endRoomQuietly(rid)
        if (showToast) _toast.value = "已结束直播"
    }

    /** 离开页面：推流中则按结束直播处理，否则释放相机并关掉可能已下单的房间 */
    fun onLeavePage() {
        if (_streaming.value || activeIsStreaming()) {
            stopLive(showToast = false)
        } else {
            stopHeartbeat()
            stopService()
            val rid = currentRoomId
            currentRoomId = null
            if (rid != null) endRoomQuietly(rid)
            if (whipMode) whip.release() else LiveStreamManager.release()
        }
    }

    fun switchCamera() {
        val front = if (whipMode) whip.switchCamera() else LiveStreamManager.switchCamera()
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

    /**
     * 本地兜底推流地址：`{rtmp_base}/live/{roomId}_{streamKey}?token={streamKey}`。
     *
     * 用户很容易把基址填成「到 app 层」（`rtmp://ip:1935/live`）甚至漏掉 scheme，
     * 直接拼会得到 `.../live/live/{roomId}`（SRS 报 Endpoint malformed）或非法 URL，
     * 这里统一做规范化：补 scheme、去尾部斜杠、去掉重复的 `/live`、多余路径段判非法。
     */
    private fun buildLocalPushUrl(roomId: String, streamKey: String?): String? {
        urlBuildError = null
        val key = streamKey?.trim().orEmpty()
        if (key.isEmpty()) {
            urlBuildError = "后端未返回 streamKey，无法生成推流地址（房间可能创建失败）"
            return null
        }
        var base = _rtmpBase.value.trim().trimEnd('/')
        if (base.isEmpty()) {
            urlBuildError = "未配置 RTMP 服务器地址。请到「设置 → 高级设置 → RTMP 服务器地址」填写 rtmp://IP:1935"
            return null
        }
        // 明确拦截 Web 地址：把 http(s)://host:8088 当成 RTMP 会拼出 rtmp://http:...，
        // 服务端直接回 Endpoint malformed；8088/443 是 Web/媒体口，不是推流口
        if (base.startsWith("http://", true) || base.startsWith("https://", true)) {
            val host = base.substringAfter("://").substringBefore('/')
            urlBuildError = "RTMP 服务器地址填成了 HTTP 地址：$base\n" +
                "RTMP 推流应填 rtmp://主机:端口（SRS 默认 1935），$host 是 Web/媒体端口，不是推流端口。\n" +
                "如果服务器只开放了 Web 端口，说明还没部署 RTMP 服务（SRS），或需要改用 WebRTC(WHIP) 推流。"
            return null
        }
        if (!base.startsWith("rtmp://", true) && !base.startsWith("rtmps://", true)) {
            base = "rtmp://" + base.trimStart('/')
        }
        val scheme = base.substringBefore("://").lowercase()
        val host = base.substringAfter("://").substringBefore('/')
        if (host.isBlank() || host == "http:" || host == "https:") {
            urlBuildError = "RTMP 地址缺少主机：$base"
            return null
        }
        val port = host.substringAfterLast(':', "")
        // 常见 Web 端口不禁止（有人可能把 SRS 映射到别的端口），但日志里必须留下提醒
        if (port in setOf("80", "443", "8080", "8088", "8443")) {
            AppLog.w("LIVE", "注意：RTMP 端口填的是 $port（常见 Web 端口），RTMP 默认是 1935，请确认 SRS 监听在该端口")
        }
        val url = "$scheme://$host/live/${roomId}_$key"
        if (!isValidRtmpUrl(url)) {
            urlBuildError = "拼接后的推流地址不合法：$url"
            return null
        }
        return url
    }

    /** 收敛多余斜杠、缺 scheme 等常见手填错误 */
    private fun sanitizeRtmpUrl(raw: String): String {
        var s = raw.trim()
        if (!s.startsWith("rtmp://", true) && !s.startsWith("rtmps://", true)) {
            s = "rtmp://" + s.removePrefix("//").trimStart('/')
        }
        val scheme = s.substringBefore("://").lowercase()
        val rest = s.substringAfter("://").replace(Regex("/{2,}"), "/")
        return "$scheme://${rest.trimStart('/')}"
    }

    /**
     * RTMP 地址合法性：`rtmps?://host/app/stream[?query]`。
     * 少于两段（只有 app、没有 stream）就是 SRS 说的 Endpoint malformed，必须提前拦住，
     * 否则要等连接建立后才在服务端报错，房间已经建出来了。
     */
    private fun isValidRtmpUrl(url: String): Boolean {
        if (url.any { it.isWhitespace() }) return false
        if (!url.startsWith("rtmp://", true) && !url.startsWith("rtmps://", true)) return false
        val rest = url.substringAfter("://")
        if (rest.isBlank()) return false
        val path = rest.substringAfter('/', "")
            .substringBefore('?')
            .substringBefore('#')
        val segments = path.split('/').filter { it.isNotBlank() }
        return segments.size >= 2
    }

    /**
     * WHIP 推流地址：后端下发的 whipUrl 优先（必须是 http(s) 且带 stream 参数），
     * 否则用设置里的 WHIP 服务地址拼 `?app=live&stream={roomId}_{streamKey}&token={streamKey}`。
     */
    private fun resolveWhipUrl(backend: String, roomId: String, streamKey: String?): String? {
        urlBuildError = null

        // 1) 后端下发的 whipUrl 优先：MediaMTX 是路径式端点（/live/{roomId}_{streamKey}/whip），
        //    roomId/streamKey 已由后端代入，前端原样使用，绝不追加 ?app=&stream=&token= 之类的 query。
        if (backend.isNotEmpty()) {
            val cleaned = sanitizeWhipEndpoint(backend)
            when {
                cleaned == null ->
                    urlBuildError = "后端下发的 whipUrl 不是 http(s) 地址：$backend"
                cleaned.contains('{') || cleaned.contains('}') ->
                    urlBuildError = "后端下发的 whipUrl 占位符未替换：$backend"
                else -> return cleaned
            }
            // 后端地址有问题时不直接失败，继续尝试本地兜底；原因保留，兜底也失败时一并展示
            AppLog.w("LIVE", "后端 whipUrl 不可用，尝试本地兜底：$backend")
        }

        // 2) 本地兜底：设置 → 高级设置 → WHIP 服务地址（支持 {stream}/{token} 占位符）
        val key = streamKey?.trim().orEmpty()
        if (key.isEmpty()) {
            urlBuildError = listOfNotNull(
                urlBuildError,
                "后端未返回 streamKey，无法替换本地 WHIP 地址里的 {stream}"
            ).joinToString("\n")
            return null
        }
        val rawBase = prefs.getString(KEY_WHIP_BASE, "").orEmpty()
            .ifBlank { DEFAULT_WHIP_BASE }
        val base = normalizeWhipBase(rawBase)
        if (base == null) {
            urlBuildError = listOfNotNull(
                urlBuildError,
                "WHIP 服务地址不合法：设置 → 高级设置 → WHIP 服务地址（留空默认 $DEFAULT_WHIP_BASE）"
            ).joinToString("\n")
            return null
        }
        AppLog.i("LIVE", "后端未下发可用 whipUrl，使用本地地址兜底 raw=$rawBase")
        // {stream} → 房间号_密钥；{token} → 密钥。无占位符时原样使用（不再拼 SRS 查询串）
        return base
            .replace("{stream}", "${roomId}_$key")
            .replace("{token}", key)
            .trimEnd('/')
    }

    /**
     * 清洗后端下发的 WHIP 地址：去掉首尾空白/引号，兜底剥离 SRS 时代的查询串
     * （`?app=live&stream=...&token=...`），并去掉结尾多余的 `/`。
     * MediaMTX 只认 `http://{host}:8889/{path}/whip`，任何 query 都会 404。
     */
    private fun sanitizeWhipEndpoint(url: String): String? {
        var s = url.trim().trim('`', '"', '\'', ' ', '\n', '\r')
        if (!s.startsWith("http://", true) && !s.startsWith("https://", true)) return null
        val q = s.indexOf('?')
        if (q >= 0) {
            val query = s.substring(q + 1)
            if (query.contains("app=") || query.contains("stream=") || query.contains("token=")) {
                s = s.substring(0, q)
            }
        }
        return s.trimEnd('/')
    }

    /**
     * 规范化 WHIP 地址：
     * - 去掉首尾空格、反引号、引号（从聊天/文档复制常带这些字符）；
     * - 只填 host 时自动补 `/whip`；
     * - 末尾是 `/whip` 时补 `/`，因为 SRS 端点与 Nginx location 都按 `/whip/` 匹配。
     */
    private fun normalizeWhipBase(raw: String): String? {
        var s = raw.trim().trim('`', '"', '\'', ' ', '\n', '\r')
        if (s.isEmpty()) return null
        if (!s.startsWith("http://", true) && !s.startsWith("https://", true)) return null
        s = s.trimEnd('/')
        val path = s.substringAfter("://").substringAfter('/', "")
        if (path.isBlank()) s = "$s/whip"
        return if (s.endsWith("/whip", true)) "$s/" else s
    }

    /** 从 rtmp(s)://host:port/... 里取端口；缺省时按 scheme 给默认值 */
    private fun extractPort(url: String): String {
        val host = url.substringAfter("://", "").substringBefore('/')
        if (host.contains(':')) return host.substringAfterLast(':').
            substringBefore('?').
            takeIf { it.all(Char::isDigit) } ?: ""
        return if (url.startsWith("rtmps", true)) "443" else "1935"
    }

    private fun isWebPort(port: String): Boolean = port in setOf("80", "443", "8080", "8088", "8443")

    /** 把 RootEncoder/SRS 的英文错误转成能指导用户的中文 */
    private fun friendlyError(raw: String): String = when {
        // 登录态失效（satoken 过期 / 服务端重启 / 被踢下线）
        raw.contains("登录凭证无效") || raw.contains("未登录", ignoreCase = true) ||
            raw.contains("HTTP 401", ignoreCase = true) ->
            "登录已失效：请返回「我的」退出登录后重新登录，再尝试开播"
        raw.contains("Endpoint malformed", ignoreCase = true) ||
            raw.contains("malformed", ignoreCase = true) ->
            "推流地址不合法（服务端拒绝）：$raw\n请检查「设置 → RTMP 服务器地址」，应形如 rtmp://IP:1935"
        raw.contains("auth", ignoreCase = true) ->
            "RTMP 鉴权失败，请检查推流地址与推流密钥是否匹配"
        // 对端不是 RTMP 服务（常见于把 RTMP 指到了 Nginx/后端的 HTTP 端口）：握手后连接被直接关闭
        raw.contains("Channel is already closed", ignoreCase = true) ||
            raw.contains("configure stream", ignoreCase = true) ->
            "推流端口上没有 RTMP 服务（连接被对端关闭）。8088/443 通常是 Web 端口，RTMP 默认是 1935；" +
                "若服务器只开放 Web 端口，请在「设置 → 推流方式」切换为 WHIP"
        // 用 https:// 连了明文 HTTP 端口（Conscrypt 收到非 TLS 记录）
        raw.contains("Unable to parse TLS packet header", ignoreCase = true) ||
            raw.contains("SSLException", ignoreCase = true) ||
            raw.contains("SSLHandshake", ignoreCase = true) ->
            "HTTPS 握手失败：该端口不是 HTTPS（很可能是明文 HTTP）。" +
                "请把 WHIP 地址改成 http://（内网调试）或改用真正的 HTTPS 入口（如 443）"
        raw.contains("CLEARTEXT", ignoreCase = true) ->
            "系统禁止明文 HTTP 请求，请改用 HTTPS 地址"
        // WHIP 端点不存在：地址少了 /whip，或填成了 8088 这类 Web/媒体端口而不是 SRS
        raw.contains("WHIP 信令失败 HTTP 404", ignoreCase = true) ->
            "该地址没有 WHIP 服务：确认路径是 /whip（如 http://IP:1985/rtc/v1/whip），" +
                "并且填的是 SRS 端口（1985），不是 8088 媒体端口"
        raw.contains("WHIP 信令失败 HTTP 5", ignoreCase = true) ->
            "WHIP 服务端异常：检查 SRS 是否正常运行、Nginx 反代是否指向 SRS 1985"
        // 异常栈只把第一行放进吐司，完整内容在弹窗与日志里
        else -> raw.lineSequence().firstOrNull()?.take(160)?.ifBlank { "未知错误" } ?: "未知错误"
    }

    /**
     * 房间收尾：真推流过 → stop（保留一场已结束记录）；从未推流 → abort（直接删房）。
     * 后者是为了避免「点一次开播失败就多一条已结束直播」，别人和后台都还在列表里看到它。
     */
    private fun endRoomQuietly(roomId: String) {
        val streamed = hasStreamed
        cleanupScope.launch {
            runCatching {
                val action = if (streamed) "stop" else "abort"
                val resp = if (streamed) api.stopRoom(roomId) else api.abortRoom(roomId)
                AppLog.i("LIVE", "收尾 $action roomId=$roomId code=${resp.code}")
            }.onFailure {
                AppLog.w("LIVE", "收尾请求失败 roomId=$roomId：${it.stackTraceToString()}")
            }
        }
    }

    /**
     * 统一错误出口：吐司只放一句人话，弹窗与 AppLog 放全部细节。
     * @param raw 原始错误（HTTP 报文 / 推流器回调 / 异常栈）
     */
    private fun reportError(title: String, raw: String, pushUrl: String?, roomId: String?) {
        _toast.value = friendlyError(raw)
        // 端口嗅探：把 RTMP 推到 8088/443 这类 Web 端口时，错误通常是「对端不是 RTMP 服务」，
        // 与其让用户反复试端口，不如直接提示切 WHIP（只开 Web 端口时的正确方案）
        val webPort = !whipMode && pushUrl != null && isWebPort(extractPort(pushUrl))
        _suggestWhip.value = webPort
        val detail = buildString {
            appendLine("【$title】")
            appendLine("时间：${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US).format(java.util.Date())}")
            appendLine("原始信息：")
            appendLine(raw.ifBlank { "（空）" })
            appendLine()
            appendLine("房间号：${roomId ?: "（未创建）"}")
            appendLine("推流方式：${if (whipMode) "WHIP / WebRTC over HTTPS" else "RTMP"}")
            appendLine("推流地址：${pushUrl ?: "（未生成）"}")
            appendLine("开播参数：${lastResolution.ifBlank { "?" }} / ${lastBitrateKbps} kbps / source=camera")
            if (webPort) {
                appendLine()
                appendLine("★ 检测到推流端口 ${extractPort(pushUrl ?: "")} 是常见 Web 端口（不是 RTMP 默认的 1935）。")
                appendLine("  当前错误多半是「该端口上没有 RTMP 服务」，把 RTMP 指向 Nginx/后端 HTTP 端口就会这样。")
                appendLine("  两种解法：① SRS 部署在 1935 并改地址；② 设置里把「推流方式」切成 WHIP（只走 Web 端口）。")
            }
            appendLine()
            appendLine("排查顺序：")
            if (whipMode) {
                appendLine("1. 设置 → 推流方式是否选的是 WHIP；WHIP 服务地址形如 https://IP:8088/whip")
                appendLine("2. SRS 是否开启 rtc（listen 8000/udp 放通，rtc_server.candidate 必须是手机可达的 IP）")
                appendLine("3. 后端 start 是否返回 whipUrl；Nginx /whip/ 反代是否带 proxy_buffering off")
                appendLine("4. 信令 4xx/5xx：看响应体（弹窗已附原文），多为 secret/token 校验或反代路径不对")
                appendLine("5. 信令成功但一直连不上：可能网络封 UDP，换 Wi-Fi/4G 再试，或给 SRS 配 TURN/TCP 兜底")
            } else {
                appendLine("1. 设置 → 高级设置 → RTMP 服务器地址，填 rtmp://IP:1935（带不带 /live 都会自动纠正）")
                appendLine("2. 服务器 1935 端口是否放通、SRS 进程是否在运行、安全组是否放行")
                appendLine("3. 后端 start 是否返回 rtmpPushUrl；SRS on_publish 回调是否返回 code=0")
                appendLine("4. 该 streamKey 是否已被占用（同房间只允许一路推流），或房间已被结束")
                appendLine("5. 若服务端返回 Endpoint malformed，说明地址不是 rtmp://host/app/stream 三段式")
            }
            appendLine()
            appendLine("完整日志：我的 → 开发调试 开启后，右上角浮层可实时查看/导出，复制这段一并贴给我即可")
        }
        _errorDetail.value = detail
        AppLog.w("LIVE", detail)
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
                    AppLog.i("LIVE", "心跳 roomId=$rid code=${envelope.code}")
                    envelope.code == 200 &&
                        (envelope.data?.let { apiClient.json.decodeFromJsonElement<Boolean>(it) } ?: true)
                }.getOrElse {
                    AppLog.w("LIVE", "心跳请求失败 roomId=$rid：${it.stackTraceToString()}")
                    false
                }
                if (!alive) {
                    AppLog.w("LIVE", "心跳判定房间已结束 roomId=$rid")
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
