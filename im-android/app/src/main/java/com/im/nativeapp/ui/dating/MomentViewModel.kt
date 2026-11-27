package com.im.nativeapp.ui.dating

import android.content.Context
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.im.nativeapp.core.network.ApiClient
import com.im.nativeapp.core.network.ApiError
import com.im.nativeapp.core.network.ConversationVO
import com.im.nativeapp.core.network.FileApi
import com.im.nativeapp.core.network.FileVO
import com.im.nativeapp.core.network.MomentComment
import com.im.nativeapp.core.network.MomentMediaItem
import com.im.nativeapp.core.network.MomentVO
import com.im.nativeapp.core.network.PageResult
import com.im.nativeapp.core.network.unwrap
import com.im.nativeapp.data.AuthRepository
import com.im.nativeapp.data.ConversationRepository
import com.im.nativeapp.data.DatingRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody
import javax.inject.Inject

/** 发布时本地选中的附件（还没上传，只用于预览与取宽高/时长） */
data class PickedMedia(
    val uri: Uri,
    val video: Boolean,
    val width: Int? = null,
    val height: Int? = null,
    val duration: Int? = null
)

/**
 * 动态（朋友圈式 Feed）ViewModel。
 *
 * 两套分页口径不要混：
 * - feed / userMoments 是游标流：首页不传 cursorId，下一页传上一页最后一条 momentId；
 *   条数不足一页不代表到底，**只有空数组才算到底**（可见范围是后端逐条过滤的）。
 * - myMoments 是页码分页，返回标准 PageResult，含已下架（status=2）的记录与 viewCount。
 *
 * 错误码按对接指南第八节：1010（限流）静默跳过；2050（动态不在了）从列表剔除；
 * 2055（评论不在了）重拉详情；2054/2027（附件失效）清空已选附件让用户重选。
 */
@HiltViewModel
class MomentViewModel @Inject constructor(
    private val repo: DatingRepository,
    private val conv: ConversationRepository,
    private val auth: AuthRepository,
    @ApplicationContext private val context: Context,
    // 上传附件要直接走 FileApi（bizType 硬校验），DatingRepository 未暴露
    private val apiClient: ApiClient
) : ViewModel() {

    companion object {
        private const val PAGE_FEED = 10
        private const val PAGE_MINE = 10L
    }

    // ------------------------------ 好友动态流（游标翻页） ------------------------------

    private val _feed = MutableStateFlow<List<MomentVO>>(emptyList())
    val feed: StateFlow<List<MomentVO>> = _feed

    private val _feedLoading = MutableStateFlow(false)
    val feedLoading: StateFlow<Boolean> = _feedLoading

    /** 只有后端返回空数组才置 true（条数不足一页不算到底） */
    private val _feedEnd = MutableStateFlow(false)
    val feedEnd: StateFlow<Boolean> = _feedEnd

    private var feedCursor: String? = null
    private var feedLoaded = false

    // ------------------------------ 我的动态（页码翻页） ------------------------------

    private val _mineMoments = MutableStateFlow<List<MomentVO>>(emptyList())
    val mineMoments: StateFlow<List<MomentVO>> = _mineMoments

    private val _mineLoading = MutableStateFlow(false)
    val mineLoading: StateFlow<Boolean> = _mineLoading

    private val _mineEnd = MutableStateFlow(false)
    val mineEnd: StateFlow<Boolean> = _mineEnd

    private var minePage = 1L
    private var mineLoaded = false

    // ------------------------------ 详情 ------------------------------

    private val _detail = MutableStateFlow<MomentVO?>(null)
    val detail: StateFlow<MomentVO?> = _detail

    private val _detailLoading = MutableStateFlow(false)
    val detailLoading: StateFlow<Boolean> = _detailLoading

    // ------------------------------ 发布 ------------------------------

    private val _picked = MutableStateFlow<List<PickedMedia>>(emptyList())
    val picked: StateFlow<List<PickedMedia>> = _picked

    private val _publishing = MutableStateFlow(false)
    val publishing: StateFlow<Boolean> = _publishing

    // ------------------------------ 提示 ------------------------------

    /** 一次性提示事件：UI 直接 collect 弹 Toast（SharedFlow 不会因重组重复弹） */
    private val _toast = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val toast: SharedFlow<String> = _toast

    // ------------------------------ 会话（转发 / 部分人可见选人） ------------------------------

    val conversations: StateFlow<List<ConversationVO>> get() = conv.list

    private fun notify(msg: String) {
        _toast.tryEmit(msg)
    }

    /** 权限位：没 friend:apply 就藏点赞/评论入口，不去吃 1003 */
    fun canInteract(): Boolean = auth.hasPerm("friend:apply")

    /** 转发需要 message:send */
    fun canShare(): Boolean = auth.hasPerm("message:send")

    /** 相对地址补全为完整 URL（Coil 全局 ImageLoader 带鉴权头） */
    fun mediaUrl(path: String?): String? = repo.mediaUrl(path)

    // ============================== 好友动态流 ==============================

    fun ensureFeed() {
        if (!feedLoaded) refreshFeed()
    }

    fun refreshFeed() {
        if (_feedLoading.value) return
        _feedLoading.value = true
        _feedEnd.value = false
        viewModelScope.launch {
            try {
                repo.feed(cursorId = null, size = PAGE_FEED).fold(
                    onSuccess = { list ->
                        _feed.value = list
                        feedCursor = list.lastOrNull()?.momentId
                        // 空数组才是真的到底；非空一律允许继续翻
                        _feedEnd.value = list.isEmpty()
                        feedLoaded = true
                    },
                    onFailure = { handleError(it) }
                )
            } finally {
                _feedLoading.value = false
            }
        }
    }

    fun loadMoreFeed() {
        if (_feedLoading.value || _feedEnd.value) return
        val cursor = feedCursor
        if (cursor == null && _feed.value.isEmpty()) {
            refreshFeed()
            return
        }
        _feedLoading.value = true
        viewModelScope.launch {
            try {
                repo.feed(cursorId = cursor, size = PAGE_FEED).fold(
                    onSuccess = { list ->
                        if (list.isEmpty()) {
                            _feedEnd.value = true
                        } else {
                            // 追加时按 momentId 去重，防止后端补位导致重复渲染
                            val existing = _feed.value.map { it.momentId }.toSet()
                            _feed.value = _feed.value + list.filter { it.momentId !in existing }
                            feedCursor = list.last().momentId
                            feedLoaded = true
                        }
                    },
                    onFailure = { handleError(it) }
                )
            } finally {
                _feedLoading.value = false
            }
        }
    }

    // ============================== 我的动态 ==============================

    fun ensureMine() {
        if (!mineLoaded) refreshMine()
    }

    fun refreshMine() {
        if (_mineLoading.value) return
        _mineLoading.value = true
        _mineEnd.value = false
        viewModelScope.launch {
            try {
                repo.myMoments(current = 1, size = PAGE_MINE).fold(
                    onSuccess = { page -> applyMinePage(page, replace = true) },
                    onFailure = { handleError(it) }
                )
            } finally {
                _mineLoading.value = false
            }
        }
    }

    fun loadMoreMine() {
        if (_mineLoading.value || _mineEnd.value) return
        _mineLoading.value = true
        viewModelScope.launch {
            try {
                repo.myMoments(current = minePage + 1, size = PAGE_MINE).fold(
                    onSuccess = { page -> applyMinePage(page, replace = false) },
                    onFailure = { handleError(it) }
                )
            } finally {
                _mineLoading.value = false
            }
        }
    }

    private fun applyMinePage(page: PageResult<MomentVO>, replace: Boolean) {
        _mineMoments.value = if (replace) {
            page.records
        } else {
            val existing = _mineMoments.value.map { it.momentId }.toSet()
            _mineMoments.value + page.records.filter { it.momentId !in existing }
        }
        minePage = page.current
        // 页码型分页：本页为空或已到最后一页就算到底
        _mineEnd.value = page.records.isEmpty() || page.current >= page.pages
        mineLoaded = true
    }

    // ============================== 详情 ==============================

    fun loadDetail(momentId: String) {
        if (_detailLoading.value) return
        // 换了一条动态时先清空旧详情，避免详情页短暂显示上一条
        if (_detail.value?.momentId != momentId) _detail.value = null
        _detailLoading.value = true
        viewModelScope.launch {
            try {
                repo.momentDetail(momentId).fold(
                    onSuccess = { _detail.value = it },
                    onFailure = { handleError(it, momentId) }
                )
            } finally {
                _detailLoading.value = false
            }
        }
    }

    // ============================== 点赞（乐观更新 + 失败回滚） ==============================

    fun toggleLike(momentId: String) {
        val base = _detail.value?.takeIf { it.momentId == momentId }
            ?: _feed.value.firstOrNull { it.momentId == momentId }
            ?: _mineMoments.value.firstOrNull { it.momentId == momentId }
            ?: return
        val targetLiked = !base.liked
        // 先本地加/减一，失败再回滚到 base 的原值
        val optimistic = (base.likeCount + if (targetLiked) 1 else -1).coerceAtLeast(0)
        updateLikeLocally(momentId, targetLiked, optimistic)
        viewModelScope.launch {
            val result = if (targetLiked) repo.likeMoment(momentId) else repo.unlikeMoment(momentId)
            result.fold(
                onSuccess = { total ->
                    // 返回体是操作后的点赞总数，以它为准
                    updateLikeLocally(momentId, targetLiked, total)
                },
                onFailure = { e ->
                    updateLikeLocally(momentId, base.liked, base.likeCount)
                    handleError(e, momentId)
                }
            )
        }
    }

    private fun updateLikeLocally(momentId: String, liked: Boolean, count: Int) {
        _feed.value = _feed.value.map {
            if (it.momentId == momentId) it.copy(liked = liked, likeCount = count) else it
        }
        _mineMoments.value = _mineMoments.value.map {
            if (it.momentId == momentId) it.copy(liked = liked, likeCount = count) else it
        }
        _detail.value = _detail.value?.let {
            if (it.momentId == momentId) it.copy(liked = liked, likeCount = count) else it
        }
    }

    // ============================== 评论 ==============================

    /**
     * 发评论：回复二级评论时 parentId 仍传一级评论 id，另带 replyUserId。
     * 成功后把返回对象直接插入详情列表（不重拉详情）。
     */
    fun comment(
        momentId: String,
        content: String,
        parentId: String?,
        replyUserId: String?,
        onSuccess: () -> Unit
    ) {
        val text = content.trim()
        if (text.isEmpty()) return
        if (text.length > 500) {
            notify("评论最多 500 字")
            return
        }
        viewModelScope.launch {
            repo.commentMoment(momentId, text, parentId, replyUserId).fold(
                onSuccess = { c ->
                    insertComment(c)
                    onSuccess()
                },
                onFailure = { e -> handleError(e, momentId) }
            )
        }
    }

    private fun insertComment(comment: MomentComment) {
        val d = _detail.value ?: return
        val parentId = comment.parentId
        val comments = d.comments ?: emptyList()
        val newComments = if (parentId.isNullOrBlank()) {
            comments + comment
        } else {
            comments.map { c ->
                if (c.commentId == parentId) {
                    c.copy(replies = (c.replies ?: emptyList()) + comment)
                } else {
                    c
                }
            }
        }
        _detail.value = d.copy(comments = newComments, commentCount = d.commentCount + 1)
        bumpCommentCount(d.momentId, 1)
    }

    fun deleteComment(commentId: String) {
        viewModelScope.launch {
            repo.deleteComment(commentId).fold(
                onSuccess = { removeCommentLocally(commentId) },
                onFailure = { e ->
                    if (e is ApiError && e.code == 2055) {
                        // 评论已经不在了：重拉详情对齐服务端
                        _detail.value?.momentId?.let { loadDetail(it) }
                        notify(e.message ?: "这条评论不在了")
                    } else {
                        handleError(e, _detail.value?.momentId)
                    }
                }
            )
        }
    }

    /** 删一级评论会连子树一起删，减量按子树长度算 */
    private fun removeCommentLocally(commentId: String) {
        val d = _detail.value ?: return
        var removed = 0
        val newTops = (d.comments ?: emptyList()).mapNotNull { c ->
            when {
                c.commentId == commentId -> {
                    removed += 1 + (c.replies?.size ?: 0)
                    null
                }
                c.replies?.any { it.commentId == commentId } == true -> {
                    removed += 1
                    c.copy(replies = c.replies.filterNot { it.commentId == commentId })
                }
                else -> c
            }
        }
        if (removed > 0) {
            _detail.value = d.copy(
                comments = newTops,
                commentCount = (d.commentCount - removed).coerceAtLeast(0)
            )
            bumpCommentCount(d.momentId, -removed)
        }
    }

    /** 只同步列表流里的评论数；详情由 insert/remove 单独维护，避免重复计数 */
    private fun bumpCommentCount(momentId: String, delta: Int) {
        _feed.value = _feed.value.map {
            if (it.momentId == momentId) {
                it.copy(commentCount = (it.commentCount + delta).coerceAtLeast(0))
            } else {
                it
            }
        }
        _mineMoments.value = _mineMoments.value.map {
            if (it.momentId == momentId) {
                it.copy(commentCount = (it.commentCount + delta).coerceAtLeast(0))
            } else {
                it
            }
        }
    }

    // ============================== 删除动态 ==============================

    fun deleteMoment(momentId: String, onDone: () -> Unit = {}) {
        viewModelScope.launch {
            repo.deleteMoment(momentId).fold(
                onSuccess = {
                    removeLocally(momentId)
                    notify("已删除")
                    onDone()
                },
                onFailure = { e ->
                    if (e is ApiError && e.code == 2050) {
                        // 本来就不在了，同样当作删除成功处理
                        removeLocally(momentId)
                        onDone()
                    } else {
                        handleError(e, momentId)
                    }
                }
            )
        }
    }

    private fun removeLocally(momentId: String) {
        _feed.value = _feed.value.filterNot { it.momentId == momentId }
        _mineMoments.value = _mineMoments.value.filterNot { it.momentId == momentId }
        if (_detail.value?.momentId == momentId) _detail.value = null
    }

    // ============================== 转发到会话 ==============================

    fun ensureConversations() {
        if (conv.list.value.isNotEmpty() || conv.loading.value) return
        viewModelScope.launch { runCatching { conv.fetchList() } }
    }

    fun shareMomentTo(momentId: String, conversationId: String, onDone: () -> Unit) {
        viewModelScope.launch {
            repo.shareMoment(
                momentId = momentId,
                conversationId = conversationId,
                toUserId = null,
                // 转发卡片的内容由服务端反查覆写，不自己拼
                message = null
            ).fold(
                onSuccess = {
                    notify("已转发")
                    onDone()
                },
                onFailure = { e -> handleError(e, momentId) }
            )
        }
    }

    // ============================== 发布 ==============================

    fun clearPicked() {
        _picked.value = emptyList()
    }

    fun removePicked(index: Int) {
        _picked.value = _picked.value.filterIndexed { i, _ -> i != index }
    }

    /** 选图：与视频互斥（选图会清掉已选视频），最多 9 张 */
    fun addImages(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val images = _picked.value.filterNot { it.video }
        if (images.size + uris.size > 9) {
            notify("一条动态最多 9 张图")
            return
        }
        val added = uris.map { uri ->
            val (w, h) = imageSize(uri)
            PickedMedia(uri = uri, video = false, width = w, height = h)
        }
        _picked.value = images + added
    }

    /** 选视频：与图片互斥，只保留 1 个 */
    fun addVideo(uri: Uri) {
        val (w, h, d) = videoMeta(uri)
        _picked.value = listOf(PickedMedia(uri = uri, video = true, width = w, height = h, duration = d))
    }

    /**
     * 发布：先本地上传附件拿 fileId，再提交动态。
     * 自检口径见第十二节第 25 条：正文与附件至少一样；visibleUserIds 只在 visibility=3 时传。
     */
    fun publish(
        content: String,
        visibility: Int,
        visibleUserIds: List<String>,
        onSuccess: () -> Unit
    ) {
        if (_publishing.value) return
        val text = content.trim()
        val pickedNow = _picked.value
        if (text.isEmpty() && pickedNow.isEmpty()) {
            notify("写点什么，或者至少加一张图")
            return
        }
        if (pickedNow.size > 9) {
            notify("一条动态最多 9 张图，或 1 个视频")
            return
        }
        val ids = if (visibility == 3) {
            visibleUserIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        } else {
            emptyList()
        }
        if (visibility == 3 && ids.isEmpty()) {
            notify("选了「部分人可见」就至少要挑一个人")
            return
        }
        _publishing.value = true
        viewModelScope.launch {
            try {
                val media = pickedNow.map { p ->
                    if (p.video) uploadVideo(p.uri) else uploadImage(p.uri)
                }
                val vo = repo.publishMoment(
                    content = if (text.isEmpty()) null else text,
                    visibility = visibility,
                    media = if (media.isEmpty()) null else media,
                    visibleUserIds = if (visibility == 3) ids else null
                ).getOrThrow()
                // 直接插到列表顶部，不重拉
                _feed.value = listOf(vo) + _feed.value.filterNot { it.momentId == vo.momentId }
                _picked.value = emptyList()
                notify("发布成功")
                onSuccess()
            } catch (e: Exception) {
                // 附件不存在或不属于你（fileId 过期 / bizType 不对）：清掉已选附件重选
                if (e is ApiError && (e.code == 2054 || e.code == 2027)) {
                    _picked.value = emptyList()
                    notify(e.message ?: "附件不存在或不属于你，请重新选择")
                } else {
                    handleError(e)
                }
            } finally {
                _publishing.value = false
            }
        }
    }

    // ============================== 上传 ==============================

    /** 动态图：bizType 必须是 moment_image */
    private suspend fun uploadImage(uri: Uri): MomentMediaItem {
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw ApiError(-1, "无法读取所选图片")
        val name = queryName(uri) ?: "moment_${System.currentTimeMillis()}.jpg"
        val mime = context.contentResolver.getType(uri) ?: "image/jpeg"
        val part = MultipartBody.Part.createFormData(
            "file",
            name,
            bytes.toRequestBody(mime.toMediaTypeOrNull())
        )
        val vo: FileVO = apiClient.service(FileApi::class.java)
            .upload(part, "moment_image", null)
            .unwrap<FileVO>(apiClient.json)
        val fileId = vo.fileId ?: throw ApiError(-1, "上传未返回 fileId")
        val (w, h) = imageSize(uri)
        return MomentMediaItem(fileId = fileId, type = 1, width = w, height = h, duration = null)
    }

    /** 动态视频：bizType 必须是 moment_video；时长读不到就传 null */
    private suspend fun uploadVideo(uri: Uri): MomentMediaItem {
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw ApiError(-1, "无法读取所选视频")
        val name = queryName(uri) ?: "moment_${System.currentTimeMillis()}.mp4"
        val mime = context.contentResolver.getType(uri) ?: "video/mp4"
        val (w, h, d) = videoMeta(uri)
        val part = MultipartBody.Part.createFormData(
            "file",
            name,
            bytes.toRequestBody(mime.toMediaTypeOrNull())
        )
        val vo: FileVO = apiClient.service(FileApi::class.java)
            .upload(part, "moment_video", d)
            .unwrap<FileVO>(apiClient.json)
        val fileId = vo.fileId ?: throw ApiError(-1, "上传未返回 fileId")
        return MomentMediaItem(fileId = fileId, type = 2, width = w, height = h, duration = d)
    }

    /** 只解宽高，不占内存（inJustDecodeBounds） */
    private fun imageSize(uri: Uri): Pair<Int?, Int?> {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching {
            context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, opts)
            }
        }
        val w = opts.outWidth.takeIf { it > 0 }
        val h = opts.outHeight.takeIf { it > 0 }
        return w to h
    }

    /** 视频宽高与时长：失败一律返回 null，不阻塞发布 */
    private fun videoMeta(uri: Uri): Triple<Int?, Int?, Int?> {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            var w = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()
            var h = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()
            val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                ?.toIntOrNull() ?: 0
            if (rotation == 90 || rotation == 270) {
                val t = w
                w = h
                h = t
            }
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()
            Triple(w, h, durationMs?.let { (it / 1000).toInt() })
        } catch (e: Exception) {
            Triple(null, null, null)
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun queryName(uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && c.moveToFirst()) c.getString(idx) else null
        }
    }.getOrNull()

    // ============================== 错误码 ==============================

    /**
     * 统一错误处理（第八节）：
     * 1010 静默跳过；2050 剔除该条；1002/2010 提示重新登录（不吞掉）；其余弹后端文案。
     */
    private fun handleError(e: Throwable, momentId: String? = null) {
        if (e !is ApiError) {
            notify("网络异常，请稍后重试")
            return
        }
        when {
            e.code == 1010 -> Unit
            e.code == 2050 -> {
                if (momentId != null) removeLocally(momentId)
                notify(e.message ?: "这条动态不在了")
            }
            ApiError.isAuthError(e.code) -> notify(e.message ?: "登录状态已失效，请重新登录")
            else -> notify(e.message ?: "操作失败，请稍后重试")
        }
    }
}
