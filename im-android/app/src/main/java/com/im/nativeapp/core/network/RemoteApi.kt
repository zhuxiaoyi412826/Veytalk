package com.im.nativeapp.core.network

import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query

/**
 * 远程控制控制面。
 *
 * 数据面是两条 WebSocket：
 * - 控制端：`{wsBase}/ws/remote/control?ticket=..&satoken=..`
 * - 被控端：`{wsBase}/ws/remote/agent?deviceId=..&satoken=..`（握手后首帧发 auth）
 * 协议见 im-remote 的 RemoteProtocol（文本 JSON 信封 + 二进制屏幕块）。
 */
interface RemoteApi {

    /** 我的被控设备（同账号离线/空闲/忙/拒接） */
    @GET("remote/devices")
    suspend fun devices(): ApiEnvelope

    @POST("remote/session/invite")
    suspend fun invite(@Body body: RemoteInviteRequest): ApiEnvelope

    /** 凭识别码跨账号接入（被控端只需装 Agent 并设置识别码） */
    @POST("remote/session/invite-by-code")
    suspend fun inviteByCode(@Body body: RemoteCodeInviteRequest): ApiEnvelope

    /** 轮询授权进度；active 时拿到 ticket + aesKey 才能连控制端 WS */
    @GET("remote/session/{id}")
    suspend fun detail(@Path("id") id: String): ApiEnvelope

    @POST("remote/session/{id}/end")
    suspend fun end(@Path("id") id: String): ApiEnvelope

    /** 我的远控会话历史（作为控制方或被控方） */
    @GET("remote/session/page")
    suspend fun sessions(
        @Query("current") current: Long = 1,
        @Query("size") size: Long = 20,
        @Query("status") status: String? = null
    ): ApiEnvelope
}
