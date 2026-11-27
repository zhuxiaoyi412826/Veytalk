package com.im.nativeapp.ui.remote

import android.content.Context
import android.graphics.Bitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.im.nativeapp.core.config.SessionStore
import com.im.nativeapp.core.network.ApiError
import com.im.nativeapp.core.network.RemoteDeviceVO
import com.im.nativeapp.core.network.RemoteSessionItemVO
import com.im.nativeapp.core.remote.RemoteControlClient
import com.im.nativeapp.data.RemoteRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * 邀请授权进度（控制端视角）。
 *
 * status 与后端一致：inviting / active / rejected / timeout / ended / canceled。
 * active 且 ticket 非空时页面切到控制页；ticket/aesKey 只在 active 的 detail 里出现。
 */
data class RemoteInviteState(
    val sessionId: String = "",
    val deviceName: String = "",
    val permission: String = "operate",
    val status: String = "inviting",
    val grantedPermission: String? = null,
    val ticket: String? = null,
    val aesKey: String? = null,
    val endReason: String? = null
)

/**
 * 远程控制控制端 ViewModel：设备/邀请/画面/会话历史都收在这一层。
 *
 * 控制页是 Home 内部切换出来的，两个页面默认拿到的是同一个 ViewModel 实例，
 * 所以连接、bitmap、toast 状态天然共享；onCleared 时统一关 WS。
 */
@HiltViewModel
class RemoteViewModel @Inject constructor(
    private val repo: RemoteRepository,
    private val client: RemoteControlClient,
    private val session: SessionStore,
    @ApplicationContext private val context: Context
) : ViewModel() {

    companion object {
        private const val PREFS = "remote_control"
        private const val KEY_RISK_ACK = "risk_ack"
        const val PERMISSION_READONLY = "readonly"
        const val PERMISSION_OPERATE = "operate"

        /** 授权轮询节奏：后端邀请超时 60s，这里留出余量 */
        private const val POLL_INTERVAL_MS = 1_500L
        private const val POLL_DEADLINE_MS = 75_000L
    }

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private val _devices = MutableStateFlow<List<RemoteDeviceVO>>(emptyList())
    val devices: StateFlow<List<RemoteDeviceVO>> = _devices

    private val _devicesLoading = MutableStateFlow(false)
    val devicesLoading: StateFlow<Boolean> = _devicesLoading

    private val _invite = MutableStateFlow<RemoteInviteState?>(null)
    val invite: StateFlow<RemoteInviteState?> = _invite

    private val _toast = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val toast: SharedFlow<String> = _toast

    /** 画面与控制端连接状态直接来自单例客户端 */
    val bitmap: StateFlow<Bitmap?> = client.bitmap
    val status: StateFlow<RemoteControlClient.Status> = client.status
    val clientPermission: StateFlow<String> = client.permission

    /** 远程端关闭会话（或被踢下线）后置 true，控制页据此自动返回 */
    private val _sessionClosed = MutableStateFlow(false)
    val sessionClosed: StateFlow<Boolean> = _sessionClosed

    private val _sessions = MutableStateFlow<List<RemoteSessionItemVO>>(emptyList())
    val sessions: StateFlow<List<RemoteSessionItemVO>> = _sessions

    private val _sessionsLoading = MutableStateFlow(false)
    val sessionsLoading: StateFlow<Boolean> = _sessionsLoading

    private val _hasMoreSessions = MutableStateFlow(false)
    val hasMoreSessions: StateFlow<Boolean> = _hasMoreSessions

    private var sessionPage = 1L
    private var pollJob: Job? = null
    private var inviteSessionId: String? = null

    init {
        // 客户端事件转页面提示；会话关闭时置标志让控制页退出
        viewModelScope.launch {
            client.events.collect { event ->
                when (event) {
                    is RemoteControlClient.Event.SessionStarted -> Unit
                    is RemoteControlClient.Event.SessionClosed -> {
                        _sessionClosed.value = true
                        _toast.emit("会话已结束" + (event.reason?.let { "：${reasonText(it)}" } ?: ""))
                    }
                    is RemoteControlClient.Event.Error -> {
                        _toast.emit(event.message?.takeIf { it.isNotBlank() } ?: "远程控制出错")
                    }
                    is RemoteControlClient.Event.ConnectionClosed -> {
                        _sessionClosed.value = true
                        _toast.emit(event.reason)
                    }
                }
            }
        }
    }

    /* ==================== 风险提示 ==================== */

    fun shouldShowRiskDialog(): Boolean = !prefs.getBoolean(KEY_RISK_ACK, false)

    fun acknowledgeRisk() {
        prefs.edit().putBoolean(KEY_RISK_ACK, true).apply()
    }

    /* ==================== 设备与邀请 ==================== */

    fun loadDevices() {
        if (_devicesLoading.value) return
        viewModelScope.launch {
            _devicesLoading.value = true
            repo.devices()
                .onSuccess { _devices.value = it }
                .onFailure { _toast.emit(errorText(it)) }
            _devicesLoading.value = false
        }
    }

    /** 邀请同账号设备。permission 取 readonly / operate */
    fun invite(device: RemoteDeviceVO, permission: String) {
        val deviceId = device.deviceId
        if (deviceId.isBlank()) {
            _toast.tryEmit("设备标识为空，无法发起邀请")
            return
        }
        val name = device.deviceName?.takeIf { it.isNotBlank() } ?: deviceId
        viewModelScope.launch {
            repo.invite(deviceId, permission)
                .onSuccess { beginWaiting(it.sessionId, it.deviceName ?: name, it.permission ?: permission) }
                .onFailure { _toast.emit(errorText(it)) }
        }
    }

    /** 凭识别码跨账号邀请 */
    fun inviteByCode(code: String, permission: String) {
        val trimmed = code.trim()
        if (trimmed.isEmpty()) {
            _toast.tryEmit("请输入被控端识别码")
            return
        }
        viewModelScope.launch {
            repo.inviteByCode(trimmed, permission)
                .onSuccess { beginWaiting(it.sessionId, it.deviceName ?: "识别码设备", it.permission ?: permission) }
                .onFailure { _toast.emit(errorText(it)) }
        }
    }

    private fun beginWaiting(sessionId: String, deviceName: String, permission: String) {
        if (sessionId.isBlank()) {
            _toast.tryEmit("邀请失败：会话 ID 为空")
            return
        }
        inviteSessionId = sessionId
        _sessionClosed.value = false
        _invite.value = RemoteInviteState(
            sessionId = sessionId,
            deviceName = deviceName,
            permission = permission,
            status = "inviting"
        )
        startPolling()
    }

    /** 轮询 detail：active 且拿到 ticket 时把会话信息交给控制页 */
    private fun startPolling() {
        pollJob?.cancel()
        pollJob = viewModelScope.launch {
            val sid = inviteSessionId ?: return@launch
            val deadline = System.currentTimeMillis() + POLL_DEADLINE_MS
            while (isActive && System.currentTimeMillis() < deadline) {
                delay(POLL_INTERVAL_MS)
                val current = _invite.value ?: return@launch
                if (current.status != "inviting") return@launch
                val detail = repo.detail(sid).getOrNull() ?: continue
                val status = detail.status ?: continue
                if (status == "active") {
                    if (!detail.ticket.isNullOrEmpty()) {
                        _invite.value = current.copy(
                            status = "active",
                            grantedPermission = detail.permission ?: current.permission,
                            ticket = detail.ticket,
                            aesKey = detail.aesKey,
                            endReason = detail.endReason
                        )
                        _toast.emit("对方已同意，正在建立控制通道…")
                        return@launch
                    }
                } else if (status != "inviting") {
                    _invite.value = current.copy(
                        status = status,
                        grantedPermission = detail.permission ?: current.grantedPermission,
                        endReason = detail.endReason
                    )
                    return@launch
                }
            }
            val current = _invite.value
            if (current != null && current.status == "inviting") {
                _invite.value = current.copy(status = "timeout")
            }
        }
    }

    /** 取消邀请（等待授权页的「取消」） */
    fun cancelInvite() {
        pollJob?.cancel()
        val sid = inviteSessionId
        inviteSessionId = null
        _invite.value = null
        if (!sid.isNullOrEmpty()) {
            viewModelScope.launch { repo.end(sid) }
        }
    }

    /** 控制页返回 / 结果页关闭：只清本地状态 */
    fun clearInvite() {
        pollJob?.cancel()
        pollJob = null
        inviteSessionId = null
        _invite.value = null
    }

    /* ==================== 会话（控制页） ==================== */

    fun connectSession(sessionId: String, ticket: String, aesKey: String?, permission: String) {
        if (!session.isLoggedIn()) {
            _toast.tryEmit("登录状态已失效，请重新登录")
            return
        }
        _sessionClosed.value = false
        client.connect(sessionId, ticket, aesKey, permission)
    }

    /** 主动结束：WS 发 session-end，REST 再兜一次，确保库里状态收尾 */
    fun endSession(sessionId: String) {
        client.sessionEnd()
        clearInvite()
        viewModelScope.launch {
            repo.end(sessionId).onFailure { _toast.emit(errorText(it)) }
        }
    }

    fun consumeSessionClosed() {
        _sessionClosed.value = false
    }

    /** 「请求画面」：重发 screen-start（session-start 后客户端已自动请求一次） */
    fun requestScreen() = client.startScreen(15, 75)

    fun mouseMove(x: Int, y: Int) = client.mouseMove(x, y)

    fun mouseDown(x: Int, y: Int) = client.mouseDown(x, y)

    fun mouseUp(x: Int, y: Int) = client.mouseUp(x, y)

    fun mouseWheel(x: Int, y: Int, deltaY: Int) = client.mouseWheel(x, y, deltaY)

    fun sendKey(keyCode: Int) = client.tapKey(keyCode)

    fun sendCtrlCombo(letterKeyCode: Int) = client.ctrlCombo(letterKeyCode)

    fun sendText(text: String) {
        if (text.isEmpty()) return
        if (!client.sendText(text)) {
            _toast.tryEmit("暂不支持非 ASCII 字符，请使用英文/数字/符号")
        }
    }

    /* ==================== 会话历史 ==================== */

    fun loadSessions(reset: Boolean = false) {
        if (_sessionsLoading.value) return
        if (reset) {
            sessionPage = 1L
            _sessions.value = emptyList()
            _hasMoreSessions.value = false
        }
        viewModelScope.launch {
            _sessionsLoading.value = true
            repo.sessions(sessionPage)
                .onSuccess { page ->
                    _sessions.value = if (sessionPage == 1L) page.records else _sessions.value + page.records
                    _hasMoreSessions.value = sessionPage < page.pages
                    if (sessionPage < page.pages) sessionPage += 1
                }
                .onFailure { _toast.emit(errorText(it)) }
            _sessionsLoading.value = false
        }
    }

    /* ==================== 工具 ==================== */

    private fun errorText(e: Throwable): String = when (e) {
        is ApiError -> e.message ?: "请求失败"
        else -> e.message?.takeIf { it.isNotBlank() } ?: "网络异常，请稍后重试"
    }

    private fun reasonText(reason: String): String = when (reason) {
        "inviter-end" -> "控制端结束"
        "invitee-end" -> "被控端结束"
        "control-offline" -> "控制端离线"
        "agent-offline" -> "被控端离线"
        "timeout" -> "超时"
        else -> reason
    }

    override fun onCleared() {
        pollJob?.cancel()
        client.disconnect()
        super.onCleared()
    }
}
