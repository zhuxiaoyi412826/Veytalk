package com.im.nativeapp.core.network

import kotlinx.serialization.Serializable

/**
 * 交友域 DTO（对齐后端 im-user 的 DatingController / im-friend 的 MatchController 等）。
 *
 * 两条硬规则：
 * 1) 所有 ID 字段声明成 String 并挂 [IdAsString]（雪花 ID 后端条件序列化成字符串）；
 * 2) 数量/大小/页码这类字段保持 Long/Int（后端原始类型，恒为数字）。
 * 时间字段是字符串（yyyy-MM-dd 或 yyyy-MM-ddTHH:mm:ss），不要用 Instant 解析。
 */

// ============================== 资料卡 ==============================

@Serializable
data class DatingProfileVO(
    @Serializable(IdAsString::class) val userId: String = "",
    val self: Boolean? = null,
    val birthday: String? = null,
    val age: Int? = null,
    val heightCm: Int? = null,
    val education: Int? = null,
    val educationDesc: String? = null,
    val occupation: String? = null,
    val income: Int? = null,
    val incomeDesc: String? = null,
    val marriage: Int? = null,
    val marriageDesc: String? = null,
    val datingGoal: Int? = null,
    val datingGoalDesc: String? = null,
    val province: String? = null,
    val city: String? = null,
    val district: String? = null,
    val locationText: String? = null,
    val distanceText: String? = null,
    val locationFresh: Boolean? = null,
    val hasLocation: Boolean? = null,
    val momentVisibleDays: Int? = null,
    val showAge: Int? = null,
    val showDistance: Int? = null,
    val showOnline: Int? = null,
    val discoverable: Int? = null,
    val profileScore: Int? = null,
    val missingTips: List<String>? = null
)

/** 对外卡片：隐私收口后的安全视图（推荐流 / 附近 / 访客 / 配对都用它） */
@Serializable
data class DatingCardDTO(
    @Serializable(IdAsString::class) val userId: String = "",
    val nickname: String? = null,
    val avatar: String? = null,
    val gender: Int? = null,
    val signature: String? = null,
    val age: Int? = null,
    val heightCm: Int? = null,
    val occupation: String? = null,
    val educationDesc: String? = null,
    val incomeDesc: String? = null,
    val marriageDesc: String? = null,
    val datingGoalDesc: String? = null,
    val locationText: String? = null,
    val distanceText: String? = null,
    val coverUrl: String? = null,
    val photoCount: Int? = null,
    val tagNames: List<String>? = null,
    val profileScore: Int? = null,
    val online: Boolean? = null,
    val matchReason: String? = null
)

@Serializable
data class UserBriefDTO(
    @Serializable(IdAsString::class) val userId: String = "",
    val username: String? = null,
    val nickname: String? = null,
    val avatar: String? = null,
    val gender: Int? = null,
    val signature: String? = null,
    val online: Boolean? = null
)

// ============================== 照片墙 ==============================

@Serializable
data class UserPhotoVO(
    @Serializable(IdAsString::class) val id: String = "",
    @Serializable(IdAsStringNullable::class) val fileId: String? = null,
    val url: String? = null,
    val sort: Int? = null,
    val isMain: Int? = null,
    val auditStatus: Int? = null,
    val auditStatusDesc: String? = null,
    val rejectReason: String? = null,
    val width: Int? = null,
    val height: Int? = null,
    val size: Long? = null,
    val createTime: String? = null
)

// ============================== 标签 ==============================

@Serializable
data class TagVO(
    @Serializable(IdAsString::class) val tagId: String = "",
    val name: String? = null,
    val category: String? = null,
    val icon: String? = null,
    val useCount: Int? = null,
    val disabled: Boolean? = null
)

@Serializable
data class TagCategoryVO(
    val category: String? = null,
    val tags: List<TagVO>? = null
)

// ============================== 字典 ==============================

@Serializable
data class DatingDictVO(
    val educations: List<DictOption>? = null,
    val incomes: List<DictOption>? = null,
    val marriages: List<DictOption>? = null,
    val datingGoals: List<DictOption>? = null,
    val sorts: List<SortOption>? = null
)

@Serializable
data class DictOption(val code: Int? = null, val desc: String? = null)

/** 排序口径的 code 是字符串（recommend / active / distance / hot / new） */
@Serializable
data class SortOption(val code: String? = null, val desc: String? = null)

// ============================== 破冰 ==============================

@Serializable
data class IcebreakerSuggestVO(
    @Serializable(IdAsStringNullable::class) val targetUserId: String? = null,
    val nickname: String? = null,
    val commonTags: List<String>? = null,
    val greetings: List<IcebreakerItem>? = null,
    val topics: List<IcebreakerItem>? = null,
    val tagOpeners: List<IcebreakerItem>? = null
)

@Serializable
data class IcebreakerItem(
    @Serializable(IdAsStringNullable::class) val id: String? = null,
    val content: String? = null,
    val tagName: String? = null
)

// ============================== 匹配 ==============================

@Serializable
data class MatchActionVO(
    val action: Int? = null,
    val actionDesc: String? = null,
    val matched: Boolean = false,
    @Serializable(IdAsStringNullable::class) val pairId: String? = null,
    @Serializable(IdAsStringNullable::class) val conversationId: String? = null,
    val peer: DatingCardDTO? = null,
    val message: String? = null
)

@Serializable
data class MatchLikeVO(
    @Serializable(IdAsString::class) val likeId: String = "",
    @Serializable(IdAsString::class) val peerUserId: String = "",
    val card: DatingCardDTO? = null,
    val likeTime: String? = null,
    val source: Int? = null,
    val sourceDesc: String? = null,
    val likedBack: Boolean? = null,
    val paired: Boolean? = null,
    @Serializable(IdAsStringNullable::class) val conversationId: String? = null
)

@Serializable
data class MatchPairVO(
    @Serializable(IdAsString::class) val pairId: String = "",
    @Serializable(IdAsString::class) val peerUserId: String = "",
    val card: DatingCardDTO? = null,
    @Serializable(IdAsStringNullable::class) val conversationId: String? = null,
    val status: Int? = null,
    val pairTime: String? = null,
    val likeSource: Int? = null,
    val likeSourceDesc: String? = null,
    val msgCount: Int? = null,
    val lastMsgTime: String? = null
)

// ============================== 偏好 / 附近 / 访客 / 亲密度 ==============================

@Serializable
data class PreferenceVO(
    val saved: Boolean = false,
    val targetGender: Int? = null,
    val ageMin: Int? = null,
    val ageMax: Int? = null,
    val distanceKm: Int? = null,
    val targetCity: String? = null,
    val heightMin: Int? = null,
    val heightMax: Int? = null,
    val targetEducation: Int? = null,
    val targetEducationDesc: String? = null,
    val targetMarriage: Int? = null,
    val targetMarriageDesc: String? = null,
    val onlineFirst: Int? = null,
    val sortBy: String? = null,
    val sortByDesc: String? = null,
    val excludePassed: Int? = null
)

@Serializable
data class NearbyPeerVO(
    @Serializable(IdAsString::class) val peerUserId: String = "",
    val card: DatingCardDTO? = null,
    val liked: Boolean? = null,
    val paired: Boolean? = null,
    @Serializable(IdAsStringNullable::class) val conversationId: String? = null
)

@Serializable
data class IntimacyVO(
    @Serializable(IdAsString::class) val targetUserId: String = "",
    val score: Int = 0,
    val level: Int? = null,
    val levelDesc: String? = null,
    val nextLevelScore: Int? = null,
    val progress: Int? = null,
    val streakDays: Int = 0,
    val maxStreak: Int? = null,
    val sparkAlive: Boolean = false,
    val lastChatDate: String? = null,
    val msgCount: Int? = null,
    val interactCount: Int? = null,
    val commonFriendCount: Int? = null,
    val commonGroupCount: Int? = null
)

@Serializable
data class VisitorVO(
    @Serializable(IdAsString::class) val visitorId: String = "",
    val card: DatingCardDTO? = null,
    val lastTime: String? = null,
    val visitDays: Int? = null,
    val visitTimes: Int? = null,
    val viewType: Int? = null,
    val viewDesc: String? = null,
    val liked: Boolean? = null,
    val paired: Boolean? = null,
    @Serializable(IdAsStringNullable::class) val conversationId: String? = null
)

// ============================== 动态 ==============================

@Serializable
data class MomentVO(
    @Serializable(IdAsString::class) val momentId: String = "",
    val author: UserBriefDTO? = null,
    val content: String? = null,
    val visibility: Int? = null,
    val visibilityDesc: String? = null,
    val mediaCount: Int? = null,
    val media: List<MomentMedia>? = null,
    val likeCount: Int = 0,
    val commentCount: Int = 0,
    val viewCount: Int? = null,
    val liked: Boolean = false,
    val comments: List<MomentComment>? = null,
    val createTime: String? = null,
    val status: Int? = null,
    val statusDesc: String? = null,
    val mine: Boolean = false
)

@Serializable
data class MomentMedia(
    @Serializable(IdAsString::class) val mediaId: String = "",
    val url: String? = null,
    val type: Int? = null,
    val sort: Int? = null,
    val width: Int? = null,
    val height: Int? = null,
    val duration: Int? = null
)

@Serializable
data class MomentComment(
    @Serializable(IdAsString::class) val commentId: String = "",
    @Serializable(IdAsString::class) val momentId: String = "",
    val user: UserBriefDTO? = null,
    @Serializable(IdAsStringNullable::class) val parentId: String? = null,
    @Serializable(IdAsStringNullable::class) val replyUserId: String? = null,
    val replyUser: UserBriefDTO? = null,
    val content: String? = null,
    val createTime: String? = null,
    val mine: Boolean = false,
    val replies: List<MomentComment>? = null
)

@Serializable
data class MomentShareVO(
    @Serializable(IdAsStringNullable::class) val conversationId: String? = null,
    @Serializable(IdAsStringNullable::class) val messageId: String? = null
)

// ============================== 入参 ==============================

/** 资料保存：null 字段不修改；要清空必须把字段名放进 clears */
@Serializable
data class DatingProfileRequest(
    val birthday: String? = null,
    val heightCm: Int? = null,
    val education: Int? = null,
    val occupation: String? = null,
    val income: Int? = null,
    val marriage: Int? = null,
    val datingGoal: Int? = null,
    val province: String? = null,
    val city: String? = null,
    val district: String? = null,
    val lng: Double? = null,
    val lat: Double? = null,
    val clears: List<String>? = null
)

@Serializable
data class DatingPrivacyRequest(
    val showAge: Int? = null,
    val showDistance: Int? = null,
    val showOnline: Int? = null,
    val discoverable: Int? = null,
    val momentVisibleDays: Int? = null
)

@Serializable
data class PhotoAddRequest(
    @Serializable(IdAsString::class) val fileId: String,
    val machineChecked: Boolean? = null,
    val width: Int? = null,
    val height: Int? = null
)

@Serializable
data class PhotoSortRequest(val ids: List<String> = emptyList())

@Serializable
data class TagSaveRequest(val ids: List<String> = emptyList())

@Serializable
data class MatchActionRequest(
    @Serializable(IdAsString::class) val targetUserId: String,
    val action: Int,
    val source: Int? = null
)

/** 偏好是整组替换：所有字段都要带上 */
@Serializable
data class PreferenceRequest(
    val targetGender: Int? = null,
    val ageMin: Int? = null,
    val ageMax: Int? = null,
    val distanceKm: Int? = null,
    val targetCity: String? = null,
    val heightMin: Int? = null,
    val heightMax: Int? = null,
    val targetEducation: Int? = null,
    val targetMarriage: Int? = null,
    val onlineFirst: Int? = null,
    val sortBy: String? = null,
    val excludePassed: Int? = null
)

@Serializable
data class MomentPublishRequest(
    val content: String? = null,
    val visibility: Int,
    val media: List<MomentMediaItem>? = null,
    val visibleUserIds: List<String>? = null
)

@Serializable
data class MomentMediaItem(
    @Serializable(IdAsString::class) val fileId: String,
    val type: Int,
    val width: Int? = null,
    val height: Int? = null,
    val duration: Int? = null
)

@Serializable
data class MomentCommentRequest(
    val content: String,
    @Serializable(IdAsStringNullable::class) val parentId: String? = null,
    @Serializable(IdAsStringNullable::class) val replyUserId: String? = null
)

@Serializable
data class MomentShareRequest(
    @Serializable(IdAsStringNullable::class) val conversationId: String? = null,
    @Serializable(IdAsStringNullable::class) val toUserId: String? = null,
    val message: String? = null,
    val clientMsgId: String? = null
)

/** 分页查询：current、size 是真数字，不是 ID */
@Serializable
data class PageQuery(val current: Long = 1, val size: Long = 10, val keyword: String? = null)

/** 我的动态分页，比 PageQuery 多一组筛选条件 */
@Serializable
data class MomentMineQuery(
    val current: Long = 1,
    val size: Long = 10,
    val keyword: String? = null,
    val contentType: Int? = null,
    val status: Int? = null,
    val startDate: String? = null,
    val endDate: String? = null,
    val sortBy: String? = null,
    val sortOrder: String? = null,
    val minCommentCount: Int? = null,
    val minViewCount: Int? = null,
    val minLikeCount: Int? = null
)
