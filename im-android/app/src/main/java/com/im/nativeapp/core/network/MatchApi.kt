package com.im.nativeapp.core.network

import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query

/** 滑动匹配：卡池 / 喜欢与跳过 / 喜欢我的 / 我的配对 / 解除配对 */
interface MatchApi {

    /** 返回数组不是分页；sort 只对本次生效，不写回偏好 */
    @GET("dating/match/deck")
    suspend fun deck(
        @Query("size") size: Int = 10,
        @Query("sort") sort: String? = null
    ): ApiEnvelope

    @POST("dating/match/action")
    suspend fun action(@Body body: MatchActionRequest): ApiEnvelope

    @GET("dating/match/likes")
    suspend fun likes(
        @Query("current") current: Long = 1,
        @Query("size") size: Long = 10,
        @Query("keyword") keyword: String? = null
    ): ApiEnvelope

    @GET("dating/match/pairs")
    suspend fun pairs(
        @Query("current") current: Long = 1,
        @Query("size") size: Long = 10,
        @Query("keyword") keyword: String? = null
    ): ApiEnvelope

    @DELETE("dating/match/pairs/{pairId}")
    suspend fun unmatch(@Path("pairId") pairId: String): ApiEnvelope
}
