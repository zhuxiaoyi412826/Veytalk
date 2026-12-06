package com.im.nativeapp.data

import com.im.nativeapp.core.network.ApiClient
import com.im.nativeapp.core.network.PageResult
import com.im.nativeapp.core.network.RemoteApi
import com.im.nativeapp.core.network.RemoteCodeInviteRequest
import com.im.nativeapp.core.network.RemoteDeviceVO
import com.im.nativeapp.core.network.RemoteInviteRequest
import com.im.nativeapp.core.network.RemoteInviteVO
import com.im.nativeapp.core.network.RemoteSessionItemVO
import com.im.nativeapp.core.network.RemoteSessionVO
import com.im.nativeapp.core.network.unwrap
import com.im.nativeapp.core.network.unwrapUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 远程控制控制面仓库。
 *
 * 与交友域仓库同一套口径：走 [ApiClient] 的服务缓存 + [unwrap]，
 * 对外只暴露 Result，页面层不需要认识 ApiEnvelope / 错误码。
 *
 * 注意 ticket / aesKey 只存在于会话 active 之后的 detail() 里，
 * 邀请接口（invite / inviteByCode）只回三件套，所以授权进度必须靠轮询 detail。
 */
@Singleton
class RemoteRepository @Inject constructor(
    private val apiClient: ApiClient
) {
    private fun api(): RemoteApi = apiClient.service(RemoteApi::class.java)

    /** 同账号的被控设备列表 */
    suspend fun devices(): Result<List<RemoteDeviceVO>> =
        runCatching { api().devices().unwrap<List<RemoteDeviceVO>>(apiClient.json) }

    /** 向同账号设备发起邀请 */
    suspend fun invite(deviceId: String, permission: String): Result<RemoteInviteVO> =
        runCatching {
            api().invite(RemoteInviteRequest(deviceId = deviceId, permission = permission))
                .unwrap<RemoteInviteVO>(apiClient.json)
        }

    /** 凭被控端识别码跨账号发起邀请 */
    suspend fun inviteByCode(code: String, permission: String): Result<RemoteInviteVO> =
        runCatching {
            api().inviteByCode(RemoteCodeInviteRequest(code = code, permission = permission))
                .unwrap<RemoteInviteVO>(apiClient.json)
        }

    /** 授权进度：status=active 时带 ticket / aesKey，控制端才能连 WS */
    suspend fun detail(sessionId: String): Result<RemoteSessionVO> =
        runCatching { api().detail(sessionId).unwrap<RemoteSessionVO>(apiClient.json) }

    /** 主动结束会话 */
    suspend fun end(sessionId: String): Result<Unit> =
        runCatching { api().end(sessionId).unwrapUnit() }

    /** 我的远控会话历史（作为控制方或被控方） */
    suspend fun sessions(page: Long = 1, size: Long = 20): Result<PageResult<RemoteSessionItemVO>> =
        runCatching { api().sessions(current = page, size = size).unwrap<PageResult<RemoteSessionItemVO>>(apiClient.json) }
}
