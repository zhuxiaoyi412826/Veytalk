package com.im.nativeapp.data

import com.im.nativeapp.core.config.SessionStore
import com.im.nativeapp.core.network.ApiClient
import com.im.nativeapp.core.network.DatingApi
import com.im.nativeapp.core.network.DatingDictVO
import com.im.nativeapp.core.network.DatingPrivacyRequest
import com.im.nativeapp.core.network.DatingProfileRequest
import com.im.nativeapp.core.network.DatingProfileVO
import com.im.nativeapp.core.network.IcebreakerSuggestVO
import com.im.nativeapp.core.network.IntimacyVO
import com.im.nativeapp.core.network.MatchActionRequest
import com.im.nativeapp.core.network.MatchActionVO
import com.im.nativeapp.core.network.MatchApi
import com.im.nativeapp.core.network.MatchLikeVO
import com.im.nativeapp.core.network.MatchPairVO
import com.im.nativeapp.core.network.MomentApi
import com.im.nativeapp.core.network.MomentComment
import com.im.nativeapp.core.network.MomentCommentRequest
import com.im.nativeapp.core.network.MomentMediaItem
import com.im.nativeapp.core.network.MomentPublishRequest
import com.im.nativeapp.core.network.MomentShareRequest
import com.im.nativeapp.core.network.MomentShareVO
import com.im.nativeapp.core.network.MomentVO
import com.im.nativeapp.core.network.NearbyPeerVO
import com.im.nativeapp.core.network.PageResult
import com.im.nativeapp.core.network.PhotoAddRequest
import com.im.nativeapp.core.network.PhotoSortRequest
import com.im.nativeapp.core.network.PreferenceRequest
import com.im.nativeapp.core.network.PreferenceVO
import com.im.nativeapp.core.network.TagCategoryVO
import com.im.nativeapp.core.network.TagSaveRequest
import com.im.nativeapp.core.network.TagVO
import com.im.nativeapp.core.network.DatingCardDTO
import com.im.nativeapp.core.network.UserPhotoVO
import com.im.nativeapp.core.network.VisitorVO
import com.im.nativeapp.core.network.unwrap
import com.im.nativeapp.core.network.unwrapUnit
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import javax.inject.Inject
import javax.inject.Singleton

/** 配对成功事件（HTTP 响应或 WS 推送各触发一次，页面按来源自行决定是否弹层） */
data class MatchSuccessEvent(
    val peerUserId: String,
    val nickname: String,
    val avatar: String?,
    val conversationId: String?
)

/**
 * 交友域数据仓库：统一走 [ApiClient] 的服务缓存 + `unwrap`，对外只暴露 Result。
 * 页面层不需要认识 ApiEnvelope / 错误码，失败拿 Result.exceptionOrNull() 取 ApiError。
 */
@Singleton
class DatingRepository @Inject constructor(
    private val apiClient: ApiClient,
    private val session: SessionStore
) {
    private fun dating(): DatingApi = apiClient.service(DatingApi::class.java)
    private fun matchApi(): MatchApi = apiClient.service(MatchApi::class.java)
    private fun momentApi(): MomentApi = apiClient.service(MomentApi::class.java)

    private val _matched = MutableSharedFlow<MatchSuccessEvent>(extraBufferCapacity = 4)
    val matched: SharedFlow<MatchSuccessEvent> = _matched

    /** WS 的 match-success 帧转成事件（由 WsDispatcher 调） */
    fun onMatched(peerUserId: String, nickname: String, avatar: String?, conversationId: String?) {
        if (peerUserId.isBlank()) return
        _matched.tryEmit(MatchSuccessEvent(peerUserId, nickname, avatar, conversationId))
    }

    /** 后端返回的相对地址补成完整 URL（Coil 走全局鉴权 ImageLoader） */
    fun mediaUrl(path: String?): String? = session.resolveUrl(path)

    // ------------------------------ 资料 ------------------------------

    suspend fun profile(): Result<DatingProfileVO> =
        runCatching { dating().profile().unwrap<DatingProfileVO>(apiClient.json) }

    suspend fun saveProfile(req: DatingProfileRequest): Result<DatingProfileVO> =
        runCatching { dating().saveProfile(req).unwrap<DatingProfileVO>(apiClient.json) }

    suspend fun savePrivacy(req: DatingPrivacyRequest): Result<DatingProfileVO> =
        runCatching { dating().savePrivacy(req).unwrap<DatingProfileVO>(apiClient.json) }

    /** 他人资料卡（会顺带记一条访客；从未填过资料时返回空卡而不是报错） */
    suspend fun peerProfile(userId: String): Result<DatingProfileVO> =
        runCatching { dating().peerProfile(userId).unwrap<DatingProfileVO>(apiClient.json) }

    suspend fun dict(): Result<DatingDictVO> =
        runCatching { dating().dict().unwrap<DatingDictVO>(apiClient.json) }

    // ------------------------------ 照片墙 ------------------------------

    suspend fun photos(userId: String? = null): Result<List<UserPhotoVO>> =
        runCatching { dating().photos(userId).unwrap<List<UserPhotoVO>>(apiClient.json) }

    /** 写侧接口都返回重排后的全量列表，直接用返回值覆盖本地 */
    suspend fun addPhoto(fileId: String, width: Int?, height: Int?): Result<List<UserPhotoVO>> =
        runCatching {
            dating().addPhoto(PhotoAddRequest(fileId = fileId, machineChecked = false, width = width, height = height))
                .unwrap<List<UserPhotoVO>>(apiClient.json)
        }

    suspend fun deletePhoto(id: String): Result<List<UserPhotoVO>> =
        runCatching { dating().deletePhoto(id).unwrap<List<UserPhotoVO>>(apiClient.json) }

    suspend fun setMainPhoto(id: String): Result<List<UserPhotoVO>> =
        runCatching { dating().setMainPhoto(id).unwrap<List<UserPhotoVO>>(apiClient.json) }

    suspend fun sortPhotos(ids: List<String>): Result<List<UserPhotoVO>> =
        runCatching {
            dating().sortPhotos(PhotoSortRequest(ids)).unwrap<List<UserPhotoVO>>(apiClient.json)
        }

    // ------------------------------ 标签 ------------------------------

    suspend fun tagLibrary(): Result<List<TagCategoryVO>> =
        runCatching { dating().tagLibrary().unwrap<List<TagCategoryVO>>(apiClient.json) }

    suspend fun tags(userId: String? = null): Result<List<TagVO>> =
        runCatching { dating().tags(userId).unwrap<List<TagVO>>(apiClient.json) }

    suspend fun saveTags(ids: List<String>): Result<List<TagVO>> =
        runCatching { dating().saveTags(TagSaveRequest(ids)).unwrap<List<TagVO>>(apiClient.json) }

    // ------------------------------ 破冰 ------------------------------

    suspend fun icebreakers(userId: String? = null): Result<IcebreakerSuggestVO> =
        runCatching { dating().icebreakers(userId).unwrap<IcebreakerSuggestVO>(apiClient.json) }

    /** 埋点接口：失败完全静默 */
    suspend fun useIcebreaker(id: String) {
        runCatching { dating().useIcebreaker(id).unwrapUnit() }
    }

    // ------------------------------ 匹配 ------------------------------

    suspend fun deck(size: Int = 10, sort: String? = null): Result<List<DatingCardDTO>> =
        runCatching { matchApi().deck(size, sort).unwrap<List<DatingCardDTO>>(apiClient.json) }

    suspend fun act(targetUserId: String, action: Int, source: Int? = null): Result<MatchActionVO> =
        runCatching {
            matchApi().action(MatchActionRequest(targetUserId, action, source))
                .unwrap<MatchActionVO>(apiClient.json)
        }

    suspend fun likes(current: Long = 1, size: Long = 10, keyword: String? = null): Result<PageResult<MatchLikeVO>> =
        runCatching { matchApi().likes(current, size, keyword).unwrap<PageResult<MatchLikeVO>>(apiClient.json) }

    suspend fun pairs(current: Long = 1, size: Long = 10, keyword: String? = null): Result<PageResult<MatchPairVO>> =
        runCatching { matchApi().pairs(current, size, keyword).unwrap<PageResult<MatchPairVO>>(apiClient.json) }

    suspend fun unmatch(pairId: String): Result<Unit> =
        runCatching { matchApi().unmatch(pairId).unwrapUnit() }

    // ------------------------------ 偏好 ------------------------------

    suspend fun preference(): Result<PreferenceVO> =
        runCatching { dating().preference().unwrap<PreferenceVO>(apiClient.json) }

    /** 整组替换：必须把表单里所有字段一起提交 */
    suspend fun savePreference(req: PreferenceRequest): Result<PreferenceVO> =
        runCatching { dating().savePreference(req).unwrap<PreferenceVO>(apiClient.json) }

    // ------------------------------ 附近 / 访客 / 亲密度 ------------------------------

    suspend fun nearby(radius: Int = 3000, size: Int = 20): Result<List<NearbyPeerVO>> =
        runCatching { dating().nearby(radius, size).unwrap<List<NearbyPeerVO>>(apiClient.json) }

    suspend fun visits(): Result<List<VisitorVO>> =
        runCatching { dating().visits().unwrap<List<VisitorVO>>(apiClient.json) }

    suspend fun intimacy(userId: String): Result<IntimacyVO> =
        runCatching { dating().intimacy(userId).unwrap<IntimacyVO>(apiClient.json) }

    // ------------------------------ 动态 ------------------------------

    suspend fun publishMoment(
        content: String?,
        visibility: Int,
        media: List<MomentMediaItem>?,
        visibleUserIds: List<String>? = null
    ): Result<MomentVO> = runCatching {
        momentApi().publish(MomentPublishRequest(content, visibility, media, visibleUserIds))
            .unwrap<MomentVO>(apiClient.json)
    }

    suspend fun feed(cursorId: String? = null, size: Int = 10): Result<List<MomentVO>> =
        runCatching { momentApi().feed(cursorId, size).unwrap<List<MomentVO>>(apiClient.json) }

    suspend fun userMoments(userId: String, cursorId: String? = null, size: Int = 10): Result<List<MomentVO>> =
        runCatching { momentApi().userMoments(userId, cursorId, size).unwrap<List<MomentVO>>(apiClient.json) }

    suspend fun myMoments(current: Long = 1, size: Long = 10, keyword: String? = null): Result<PageResult<MomentVO>> =
        runCatching { momentApi().myMoments(current, size, keyword).unwrap<PageResult<MomentVO>>(apiClient.json) }

    suspend fun momentDetail(momentId: String): Result<MomentVO> =
        runCatching { momentApi().detail(momentId).unwrap<MomentVO>(apiClient.json) }

    suspend fun deleteMoment(momentId: String): Result<Unit> =
        runCatching { momentApi().delete(momentId).unwrapUnit() }

    suspend fun likeMoment(momentId: String): Result<Int> =
        runCatching { momentApi().like(momentId).unwrap<Int>(apiClient.json) }

    suspend fun unlikeMoment(momentId: String): Result<Int> =
        runCatching { momentApi().unlike(momentId).unwrap<Int>(apiClient.json) }

    suspend fun commentMoment(momentId: String, content: String, parentId: String?, replyUserId: String?): Result<MomentComment> =
        runCatching {
            momentApi().comment(momentId, MomentCommentRequest(content, parentId, replyUserId))
                .unwrap<MomentComment>(apiClient.json)
        }

    suspend fun deleteComment(commentId: String): Result<Unit> =
        runCatching { momentApi().deleteComment(commentId).unwrapUnit() }

    suspend fun shareMoment(
        momentId: String,
        conversationId: String?,
        toUserId: String?,
        message: String?
    ): Result<MomentShareVO> = runCatching {
        momentApi().share(
            momentId,
            MomentShareRequest(
                conversationId = conversationId,
                toUserId = toUserId,
                message = message,
                clientMsgId = "m" + System.currentTimeMillis().toString(36)
            )
        ).unwrap<MomentShareVO>(apiClient.json)
    }
}
