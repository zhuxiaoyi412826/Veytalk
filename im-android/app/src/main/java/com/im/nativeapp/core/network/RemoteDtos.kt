package com.im.nativeapp.core.network

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/**
 * 远控域 DTO（对齐 im-remote 的 RemoteController / RemoteSessionService）。
 *
 * 会话 ID 是雪花 ID，按字符串兼容；status 是字符串枚举：
 * inviting / active / ended / rejected / timeout / canceled。
 */

/** GET /remote/devices 的一项 */
@Serializable
data class RemoteDeviceVO(
    val deviceId: String = "",
    val deviceName: String? = null,
    val os: String? = null,
    /** 识别码：被控端本地设置并上报，可为空（只走同账号设备路径） */
    val accessCode: String? = null,
    val status: Int? = null,
    val online: Boolean? = null,
    val lastOnlineTime: String? = null
)

@Serializable
data class RemoteInviteRequest(
    val deviceId: String,
    /** readonly / operate */
    val permission: String = "operate"
)

@Serializable
data class RemoteCodeInviteRequest(
    val code: String,
    val permission: String = "operate"
)

/** POST /remote/session/invite 的返回（只有三件套，ticket 要轮询 detail 取） */
@Serializable
data class RemoteInviteVO(
    @Serializable(IdAsString::class) val sessionId: String = "",
    val deviceName: String? = null,
    val permission: String? = null
)

/** GET /remote/session/{id}：active 时才有 ticket / aesKey */
@Serializable
data class RemoteSessionVO(
    @Serializable(IdAsString::class) val sessionId: String = "",
    val status: String? = null,
    val permission: String? = null,
    val deviceId: String? = null,
    val deviceName: String? = null,
    val endReason: String? = null,
    val bytes: Long? = null,
    /** 一次性票据：拿它连 /ws/remote/control，60 秒内有效 */
    val ticket: String? = null,
    /** base64 编码的 AES-256 会话密钥 */
    val aesKey: String? = null,
    /** 直连协商信息，Android 端暂时只走中继，保留原始 JSON 备查 */
    val direct: JsonElement? = null
)

/** GET /remote/session/page 的一项（展示用，字段按需取） */
@Serializable
data class RemoteSessionItemVO(
    @Serializable(IdAsString::class) val id: String = "",
    val sessionId: String? = null,
    val deviceName: String? = null,
    val peerNickname: String? = null,
    val status: String? = null,
    val permission: String? = null,
    val startTime: String? = null,
    val endTime: String? = null,
    val durationSeconds: Long? = null,
    val bytes: Long? = null
)
