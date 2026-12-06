package com.im.nativeapp.core.network

import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query

/** 交友动态（短动态 Feed：发布 / 游标流 / 详情 / 点赞 / 评论 / 转发） */
interface MomentApi {

    @POST("dating/moments")
    suspend fun publish(@Body body: MomentPublishRequest): ApiEnvelope

    /** 游标流：下一页 cursorId 传返回列表最后一条的 momentId；空数组才算到底 */
    @GET("dating/moments/feed")
    suspend fun feed(
        @Query("cursorId") cursorId: String? = null,
        @Query("size") size: Int = 10
    ): ApiEnvelope

    @GET("dating/moments/user/{userId}")
    suspend fun userMoments(
        @Path("userId") userId: String,
        @Query("cursorId") cursorId: String? = null,
        @Query("size") size: Int = 10
    ): ApiEnvelope

    /** 我的动态：页码分页 + 标准 PageResult（不过可见范围，含已下架） */
    @GET("dating/moments/mine/page")
    suspend fun myMoments(
        @Query("current") current: Long = 1,
        @Query("size") size: Long = 10,
        @Query("keyword") keyword: String? = null,
        @Query("contentType") contentType: Int? = null,
        @Query("status") status: Int? = null
    ): ApiEnvelope

    @GET("dating/moments/{momentId}")
    suspend fun detail(@Path("momentId") momentId: String): ApiEnvelope

    @DELETE("dating/moments/{momentId}")
    suspend fun delete(@Path("momentId") momentId: String): ApiEnvelope

    /** 返回操作后的点赞总数（Int） */
    @POST("dating/moments/{momentId}/like")
    suspend fun like(@Path("momentId") momentId: String): ApiEnvelope

    @DELETE("dating/moments/{momentId}/like")
    suspend fun unlike(@Path("momentId") momentId: String): ApiEnvelope

    @POST("dating/moments/{momentId}/comments")
    suspend fun comment(
        @Path("momentId") momentId: String,
        @Body body: MomentCommentRequest
    ): ApiEnvelope

    @DELETE("dating/moments/comments/{commentId}")
    suspend fun deleteComment(@Path("commentId") commentId: String): ApiEnvelope

    @POST("dating/moments/{momentId}/share")
    suspend fun share(
        @Path("momentId") momentId: String,
        @Body body: MomentShareRequest
    ): ApiEnvelope
}
