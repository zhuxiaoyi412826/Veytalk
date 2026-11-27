package com.im.nativeapp.core.network

import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Path
import retrofit2.http.Query

/**
 * 交友域：资料 / 隐私 / 字典 / 照片墙 / 标签 / 破冰 / 偏好 / 附近 / 访客 / 亲密度。
 * 路径不带前导斜杠也不带 /api（baseUrl 已含 /api/）。
 */
interface DatingApi {

    // ---------- 资料 ----------
    @GET("dating/profile")
    suspend fun profile(): ApiEnvelope

    @PUT("dating/profile")
    suspend fun saveProfile(@Body body: DatingProfileRequest): ApiEnvelope

    @PUT("dating/profile/privacy")
    suspend fun savePrivacy(@Body body: DatingPrivacyRequest): ApiEnvelope

    /** 他人视角；顺带记一条访客 */
    @GET("dating/profile/{userId}")
    suspend fun peerProfile(@Path("userId") userId: String): ApiEnvelope

    // ---------- 字典 ----------
    @GET("dating/dict")
    suspend fun dict(): ApiEnvelope

    // ---------- 照片墙 ----------
    @GET("dating/photos")
    suspend fun photos(@Query("userId") userId: String? = null): ApiEnvelope

    @POST("dating/photos")
    suspend fun addPhoto(@Body body: PhotoAddRequest): ApiEnvelope

    @DELETE("dating/photos/{id}")
    suspend fun deletePhoto(@Path("id") id: String): ApiEnvelope

    @PUT("dating/photos/{id}/main")
    suspend fun setMainPhoto(@Path("id") id: String): ApiEnvelope

    @PUT("dating/photos/sort")
    suspend fun sortPhotos(@Body body: PhotoSortRequest): ApiEnvelope

    // ---------- 标签 ----------
    @GET("dating/tags/library")
    suspend fun tagLibrary(): ApiEnvelope

    @GET("dating/tags")
    suspend fun tags(@Query("userId") userId: String? = null): ApiEnvelope

    @PUT("dating/tags")
    suspend fun saveTags(@Body body: TagSaveRequest): ApiEnvelope

    // ---------- 破冰 ----------
    @GET("dating/icebreakers")
    suspend fun icebreakers(@Query("userId") userId: String? = null): ApiEnvelope

    @POST("dating/icebreakers/{id}/use")
    suspend fun useIcebreaker(@Path("id") id: String): ApiEnvelope

    // ---------- 偏好 ----------
    @GET("dating/preference")
    suspend fun preference(): ApiEnvelope

    @PUT("dating/preference")
    suspend fun savePreference(@Body body: PreferenceRequest): ApiEnvelope

    // ---------- 附近 / 访客 / 亲密度 ----------
    @GET("dating/nearby")
    suspend fun nearby(
        @Query("radius") radius: Int = 3000,
        @Query("size") size: Int = 20
    ): ApiEnvelope

    @GET("dating/visits")
    suspend fun visits(): ApiEnvelope

    @GET("dating/intimacy")
    suspend fun intimacy(@Query("userId") userId: String): ApiEnvelope
}
