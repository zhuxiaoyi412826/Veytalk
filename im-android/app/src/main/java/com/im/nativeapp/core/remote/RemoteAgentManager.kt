package com.im.nativeapp.core.remote

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull
import java.security.SecureRandom
import java.util.UUID

/**
 * 被控端（本机被远程控制）的配置与运行状态单例。
 *
 * <p>为什么是 object 而不是 @Singleton：服务、透明授权 Activity、Compose 设置页
 * 三处都要读同一份状态，但都不适合互相持有引用；单例 + StateFlow 让「谁改的」
 * 与「谁显示」解耦。持久化只依赖 SharedPreferences，不新增依赖。
 */
object RemoteAgentManager {

    private const val PREFS_NAME = "im_remote_agent"
    private const val KEY_DEVICE_ID = "device_id"
    private const val KEY_DEVICE_NAME = "device_name"
    private const val KEY_ACCESS_CODE = "access_code"
    private const val KEY_ALLOW_CONTROL = "allow_control"

    /** 连接/会话阶段，UI 直接按它展示一句话状态 */
    enum class LinkState {
        /** 开关关闭或服务已停 */
        STOPPED,
        /** 正在连服务器 */
        CONNECTING,
        /** 已注册到中继，等待他人发起邀请 */
        WAITING,
        /** 收到邀请，等待本机用户确认 */
        INVITING,
        /** 已授权，会话进行中 */
        ACTIVE
    }

    /**
     * 运行状态快照。
     *
     * @param enabled       「允许被远程控制」开关的持久化值
     * @param link          连接阶段
     * @param inviter       邀请人昵称
     * @param permission    readonly / operate（服务端确认后的实际权限）
     * @param sessionId     当前会话 ID，0 表示无会话
     * @param projectionReady 是否已拿到 MediaProjection 授权
     * @param streaming     是否正在推画面
     * @param note          最近一条面向用户的提示（授权失败等）
     */
    data class State(
        val enabled: Boolean = false,
        val link: LinkState = LinkState.STOPPED,
        val inviter: String = "",
        val permission: String = PERMISSION_READONLY,
        val sessionId: Long = 0L,
        val projectionReady: Boolean = false,
        val streaming: Boolean = false,
        val note: String = ""
    )

    /** ProjectionConsentActivity 回传的录屏授权结果 */
    data class ProjectionGrant(val resultCode: Int, val data: Intent)

    const val PERMISSION_READONLY = "readonly"
    const val PERMISSION_OPERATE = "operate"

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    @Volatile
    private var prefs: android.content.SharedPreferences? = null

    /** 设备名/识别码变化后由服务重新发 auth 帧（会话中也能改，不必断开重连） */
    @Volatile
    var onIdentityChanged: (() -> Unit)? = null

    /** 录屏授权等待中的协程信号；同一时刻只允许一个 */
    private var projectionDeferred: CompletableDeferred<ProjectionGrant?>? = null

    @Synchronized
    fun init(context: Context): android.content.SharedPreferences {
        prefs?.let { return it }
        val p = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs = p
        return p
    }

    private fun sp(context: Context): android.content.SharedPreferences = init(context)

    // ==================== 持久化配置 ====================

    /** 设备 ID：首启生成，之后保持不变（服务端按它归属设备） */
    fun deviceId(context: Context): String {
        val p = sp(context)
        p.getString(KEY_DEVICE_ID, null)?.takeIf { it.isNotBlank() }?.let { return it }
        val id = UUID.randomUUID().toString().replace("-", "")
        p.edit().putString(KEY_DEVICE_ID, id).apply()
        return id
    }

    fun deviceName(context: Context): String =
        sp(context).getString(KEY_DEVICE_NAME, null)?.takeIf { it.isNotBlank() }
            ?: Build.MODEL?.takeIf { it.isNotBlank() } ?: "Android 设备"

    fun setDeviceName(context: Context, name: String) {
        val value = name.trim().take(64).ifEmpty { return }
        sp(context).edit().putString(KEY_DEVICE_NAME, value).apply()
        onIdentityChanged?.invoke()
    }

    /** 6 位数字识别码（跨账号接入用），首次读取时生成 */
    fun accessCode(context: Context): String {
        val p = sp(context)
        p.getString(KEY_ACCESS_CODE, null)?.takeIf { it.matches(Regex("\\d{6}")) }?.let { return it }
        return generateCode().also { p.edit().putString(KEY_ACCESS_CODE, it).apply() }
    }

    /** 刷新识别码：旧码立即失效，服务会重新 auth 一次让中继换成新码 */
    fun refreshAccessCode(context: Context): String {
        val code = generateCode()
        sp(context).edit().putString(KEY_ACCESS_CODE, code).apply()
        onIdentityChanged?.invoke()
        return code
    }

    private fun generateCode(): String {
        // SecureRandom 而不是 Random：识别码是跨账号接入的凭据，可预测就等于没有
        return "%06d".format(SecureRandom().nextInt(1_000_000))
    }

    fun isAllowControl(context: Context): Boolean = sp(context).getBoolean(KEY_ALLOW_CONTROL, false)

    fun setAllowControl(context: Context, value: Boolean) {
        sp(context).edit().putBoolean(KEY_ALLOW_CONTROL, value).apply()
        _state.update { it.copy(enabled = value) }
    }

    // ==================== 服务生命周期 ====================

    /** 打开开关并拉起前台服务 */
    fun start(context: Context) {
        setAllowControl(context, true)
        _state.update { it.copy(enabled = true, link = LinkState.CONNECTING, note = "") }
        val intent = Intent(context, RemoteAgentService::class.java)
            .setAction(RemoteAgentService.ACTION_START)
        // Android 14+ 在尚未获得录屏授权时不允许以 mediaProjection 类型进入前台，
        // 此时先用普通 startService 起服务（由设置页在前台触发），等授权通过后
        // 服务再自行升级为前台服务；低版本没有这个限制，直接按前台服务启动。
        runCatching {
            if (Build.VERSION.SDK_INT >= 34) {
                context.applicationContext.startService(intent)
            } else {
                ContextCompat.startForegroundService(context.applicationContext, intent)
            }
        }
    }

    /** 关闭开关并让服务自行收尾退出 */
    fun stop(context: Context) {
        setAllowControl(context, false)
        _state.update { State(enabled = false) }
        val intent = Intent(context, RemoteAgentService::class.java)
            .setAction(RemoteAgentService.ACTION_STOP)
        // 用 startService 而不是 startForegroundService：停止动作不需要前台服务义务，
        // 否则服务若已不在运行，5 秒内没 startForeground 会被系统判成 ANR
        runCatching { context.applicationContext.startService(intent) }
    }

    // ==================== 状态更新（服务调用） ====================

    fun updateState(transform: (State) -> State) {
        _state.update(transform)
    }

    // ==================== 录屏授权交接 ====================

    /**
     * 拉起透明授权 Activity 并等待结果。
     *
     * <p>必须在主线程调用（Activity 启动）。返回 null 表示用户拒绝或超时，
     * 调用方据此结束会话，避免「会话在、画面永远黑」。
     */
    suspend fun requestProjection(context: Context): ProjectionGrant? = withTimeoutOrNull(60_000) {
        val deferred = CompletableDeferred<ProjectionGrant?>()
        synchronized(this@RemoteAgentManager) {
            // 前一次请求若还挂着，先以「拒绝」收尾，防止两处 await 永远悬空
            projectionDeferred?.complete(null)
            projectionDeferred = deferred
        }
        // 后台启动 Activity 可能被系统拦截（Android 10+）；失败就直接按拒绝处理，
        // 不要让会话停在「等待授权」里直到超时
        val launched = runCatching {
            context.startActivity(
                Intent(context, ProjectionConsentActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
            )
        }.isSuccess
        if (!launched) {
            synchronized(this@RemoteAgentManager) {
                if (projectionDeferred === deferred) {
                    projectionDeferred = null
                }
            }
            deferred.complete(null)
        }
        try {
            deferred.await()
        } finally {
            synchronized(this@RemoteAgentManager) {
                if (projectionDeferred === deferred) {
                    projectionDeferred = null
                }
            }
        }
    }

    /** ProjectionConsentActivity 回传结果；data 为空或取消都按拒绝处理 */
    fun onProjectionResult(resultCode: Int, data: Intent?) {
        val grant = if (resultCode == Activity.RESULT_OK && data != null) {
            ProjectionGrant(resultCode, data)
        } else {
            null
        }
        synchronized(this) {
            projectionDeferred?.complete(grant)
            projectionDeferred = null
        }
    }
}
