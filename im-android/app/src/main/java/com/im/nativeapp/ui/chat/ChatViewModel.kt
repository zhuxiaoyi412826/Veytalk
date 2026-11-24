package com.im.nativeapp.ui.chat

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.im.nativeapp.core.call.CallManager
import com.im.nativeapp.core.config.SessionStore
import com.im.nativeapp.core.media.ImageOcr
import com.im.nativeapp.core.media.VideoPoster
import com.im.nativeapp.core.media.VideoPosterLoader
import com.im.nativeapp.core.media.VoicePlayer
import com.im.nativeapp.core.media.VoiceRecorder
import com.im.nativeapp.core.network.ApiClient
import com.im.nativeapp.core.network.ApiError
import com.im.nativeapp.core.network.FileApi
import com.im.nativeapp.core.network.MessageVO
import com.im.nativeapp.core.network.unwrap
import com.im.nativeapp.data.AuthRepository
import com.im.nativeapp.data.ConversationRepository
import com.im.nativeapp.data.MessageRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.decodeFromJsonElement
import javax.inject.Inject

@HiltViewModel
class ChatViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    savedStateHandle: SavedStateHandle,
    private val conversations: ConversationRepository,
    private val messages: MessageRepository,
    private val session: SessionStore,
    private val apiClient: ApiClient,
    private val callManager: CallManager,
    private val imageOcr: ImageOcr,
    private val auth: AuthRepository,
    val recorder: VoiceRecorder,
    private val voicePlayer: VoicePlayer,
    private val posterLoader: VideoPosterLoader
) : ViewModel() {

    val conversationId: String = checkNotNull(savedStateHandle["conversationId"])

    /** 复制图片的大小上限：超大图会吃流量和内存，超过直接拒绝 */
    private val maxCopyImageBytes = 20L * 1024 * 1024

    /** 撤回时限（毫秒）：与后端 recallLimitSeconds 默认值一致 */
    private val recallWindowMs = 120_000L

    /**
     * 消息「本地首次出现」时刻（elapsedRealtime，单调时钟）。
     * 值为 0 表示历史消息（不参与撤回时限判断）；用单调时钟可避免设备时钟不准导致刚发的消息被误判超时。
     */
    private val firstSeen = mutableMapOf<String, Long>()

    /** 历史分页加载中：这期间出现的消息属于历史，不登记本地到达时间 */
    @Volatile
    private var historySyncing = false

    /** 正在播放的语音消息 ID，气泡据此高亮播放按钮 */
    val voicePlayingId = voicePlayer.playingId

    /**
     * 语音播放：优先用 extra.fileUrl；老数据/WS 精简数据里只有 fileId 时换票据直链；
     * 直链播放失败（票据过期/鉴权 401）再用 fileId 换签重试一次。再点同一条 = 停止。
     */
    fun playVoice(msg: MessageVO) {
        val key = msg.messageId ?: msg.clientMsgId ?: return
        if (voicePlayer.playingId.value == key) {
            voicePlayer.stop()
            return
        }
        val fileId = msg.extra?.fileId ?: msg.content
        val direct = session.resolveUrl(msg.extra?.fileUrl)
        if (direct != null) {
            playVoiceUrl(key, direct, fileId, allowRetry = true)
        } else if (!fileId.isNullOrBlank()) {
            playVoiceUrl(key, null, fileId, allowRetry = false)
        } else {
            _toast.tryEmit("语音地址缺失，无法播放")
        }
    }

    private fun playVoiceUrl(key: String, url: String?, fileId: String?, allowRetry: Boolean) {
        if (url == null) {
            // 先换票据直链再播
            if (fileId.isNullOrBlank()) return
            viewModelScope.launch {
                runCatching {
                    val signed: String = apiClient.service(FileApi::class.java).signedUrl(fileId).unwrap(apiClient.json)
                    val resolved = session.resolveUrl(signed) ?: error("语音地址为空")
                    voicePlayer.play(key, resolved) { err -> _toast.tryEmit(err) }
                }.onFailure { e -> _toast.tryEmit("语音播放失败：${e.message ?: ""}") }
            }
            return
        }
        voicePlayer.play(key, url) { err ->
            if (allowRetry && !fileId.isNullOrBlank()) {
                playVoiceUrl(key, null, fileId, allowRetry = false)
            } else {
                _toast.tryEmit(err)
            }
        }
    }

    // ------------------------------ 语音转文字（本端展示，不落库） ------------------------------

    /** { messageId: 转写文本 }：只在本端会话内保留，切会话重进即失效（对齐 Web 端语义） */
    private val _transcripts = kotlinx.coroutines.flow.MutableStateFlow<Map<String, String>>(emptyMap())
    val transcripts: kotlinx.coroutines.flow.StateFlow<Map<String, String>> = _transcripts

    fun transcribeVoice(msg: MessageVO) {
        val mid = msg.messageId ?: run { _toast.tryEmit("消息还未发送成功，暂不能转文字"); return }
        if (_transcripts.value.containsKey(mid)) return
        viewModelScope.launch {
            messages.toText(mid)
                .onSuccess { text ->
                    if (text.isBlank()) _toast.tryEmit("没有识别到内容")
                    else _transcripts.value = _transcripts.value + (mid to text)
                }
                .onFailure { e -> _toast.tryEmit(e.message ?: "转文字失败，请稍后重试") }
        }
    }

    // ------------------------------ 视频封面帧 ------------------------------

    suspend fun loadPoster(url: String): VideoPoster? = posterLoader.load(url)

    // ------------------------------ 收藏 / 转发 / 撤回时限 ------------------------------

    /** 转发到目标会话（附件复用原文件，不重传） */
    fun forward(msg: MessageVO, targetCid: String) {
        val mid = msg.messageId ?: run { _toast.tryEmit("消息还未发送成功，无法转发"); return }
        viewModelScope.launch {
            messages.forward(targetCid, mid)
                .onSuccess { _toast.tryEmit("已转发") }
                .onFailure { e -> _toast.tryEmit(e.message ?: "转发失败") }
        }
    }

    /** 收藏 / 取消收藏（仅图片与文本开放入口） */
    fun toggleFavorite(msg: MessageVO) {
        val mid = msg.messageId ?: run { _toast.tryEmit("消息还未发送成功，无法收藏"); return }
        val favorite = msg.favorite != true
        viewModelScope.launch {
            messages.markFavorite(conversationId, mid, favorite)
                .onSuccess { _toast.tryEmit(if (favorite) "已收藏" else "已取消收藏") }
                .onFailure { e -> _toast.tryEmit(e.message ?: "收藏失败") }
        }
    }

    // ------------------------------ 复制（长按菜单） ------------------------------

    /** 长按文本消息 → 复制文本到剪贴板 */
    fun copyText(msg: MessageVO) {
        val text = msg.content.orEmpty()
        if (text.isBlank()) {
            _toast.tryEmit("没有可复制的内容")
            return
        }
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("消息", text))
        _toast.tryEmit("已复制")
    }

    /**
     * 长按图片 → 复制图片到剪贴板。
     * 剪贴板只认 content:// 且要给目标应用读权限，所以先把原图下载到 cache/clip，
     * 再经 FileProvider 暴露成可临时授权的 URI。
     */
    fun copyImage(msg: MessageVO) {
        viewModelScope.launch {
            try {
                val fileId = msg.extra?.fileId ?: msg.content
                if (fileId.isNullOrBlank()) {
                    _toast.tryEmit("复制失败：图片地址缺失")
                    return@launch
                }
                val signed: String = apiClient.service(FileApi::class.java)
                    .signedUrl(fileId)
                    .unwrap(apiClient.json)
                val url = session.resolveUrl(signed) ?: throw ApiError(-1, "图片地址为空")
                val name = msg.extra?.fileName?.takeIf { it.isNotBlank() }
                    ?: "IMG-${System.currentTimeMillis()}.jpg"
                val dir = java.io.File(context.cacheDir, "clip").apply { mkdirs() }
                // 只保留最近一次复制的图片，避免缓存堆积
                dir.listFiles()?.forEach { runCatching { it.delete() } }
                val out = java.io.File(dir, name)
                val req = okhttp3.Request.Builder().url(url).build()
                apiClient.mediaHttpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) throw ApiError(resp.code, "图片下载失败")
                    val body = resp.body ?: throw ApiError(-1, "图片内容为空")
                    if (body.contentLength() > maxCopyImageBytes) {
                        throw ApiError(-1, "图片超过 20MB，无法复制")
                    }
                    var total = 0L
                    body.byteStream().use { input ->
                        out.outputStream().use { fos ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                val n = input.read(buf)
                                if (n < 0) break
                                total += n
                                if (total > maxCopyImageBytes) {
                                    throw ApiError(-1, "图片超过 20MB，无法复制")
                                }
                                fos.write(buf, 0, n)
                            }
                        }
                    }
                }
                val uri = androidx.core.content.FileProvider.getUriForFile(
                    context, "${context.packageName}.fileprovider", out
                )
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newUri(context.contentResolver, "图片", uri))
                _toast.tryEmit("图片已复制")
            } catch (e: Exception) {
                _toast.tryEmit(
                    if (e is ApiError) e.message ?: "复制失败" else "复制失败：${e.message ?: ""}"
                )
            }
        }
    }

    /**
     * 撤回时限 2 分钟（与后端 recallLimitSeconds 默认值一致），超时不给入口。
     *
     * 基准优先用「消息本地首次出现」的单调时钟：设备时间被调快/调慢都不会误判。
     * 历史消息（firstSeen=0）用服务端 sendTime 兜底；解析失败按可撤回处理，最终由后端裁决。
     */
    fun withinRecallWindow(msg: MessageVO): Boolean {
        val key = msg.messageId ?: msg.clientMsgId
        val seen = key?.let { firstSeen[it] }
        if (seen != null) {
            // 0 = 进会话时已存在（历史消息），不再给撤回入口
            if (seen <= 0L) return false
            return SystemClock.elapsedRealtime() - seen <= recallWindowMs
        }
        val t = msg.sendTime ?: return true
        return runCatching {
            val sent = java.time.LocalDateTime.parse(t)
            java.time.Duration.between(sent, java.time.LocalDateTime.now()).seconds <= 120
        }.getOrDefault(true)
    }

    /** 转发目标会话列表（转发弹窗直接用） */
    val conversationList: kotlinx.coroutines.flow.StateFlow<List<com.im.nativeapp.core.network.ConversationVO>> =
        conversations.list

    /** 发起 1:1 通话（单聊才有入口）：对端用户 ID 取会话的 targetId */
    fun dialCall(mediaType: String) {
        val conv = conversation.value ?: return
        val peer = conv.targetId ?: return
        callManager.dial(peer, mediaType, conversationId, conv.name ?: "对方")
    }

    /** 会话资料跟随仓库列表实时更新（在线状态/未读变化会反映到顶栏） */
    val conversation: StateFlow<com.im.nativeapp.core.network.ConversationVO?> =
        conversations.list
            .map { list -> list.find { it.conversationId == conversationId } }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val messageList: StateFlow<List<MessageVO>> = messages.messagesOf(conversationId)
    val hasMore: StateFlow<Boolean> = messages.hasMoreOf(conversationId)

    private val _toast = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val toast: SharedFlow<String> = _toast

    /** 上传中的附件占位提示（简单 toast 即可，上传链路失败由气泡标红呈现） */
    private val _sendingAttachment = MutableStateFlow(false)
    val sendingAttachment: StateFlow<Boolean> = _sendingAttachment

    init {
        conversations.setActive(conversationId)
        viewModelScope.launch {
            // 本地优先渲染，再拉服务端最新一页合并（对齐 chat.js loadHistory(reset)）
            historySyncing = true
            runCatching { messages.loadHistory(conversationId, reset = true) }
            historySyncing = false
            // 进会话即已读：用当前最大 seq 上报（对齐 ChatWindow 的 markRead 时机）
            val maxSeq = messageList.value.mapNotNull { it.seq?.toLongOrNull() }.maxOrNull()?.toString()
            conversations.markRead(conversationId, maxSeq)
            if (maxSeq != null) runCatching { messages.reportRead(conversationId, maxSeq) }
            startArrivalTracking()
        }
    }

    /**
     * 记录消息进入本地的单调时钟时刻，供撤回时限判断。
     * 先给已加载的历史消息打 0 标记，之后新出现的（自己发的、WS 推来的）才登记。
     */
    private fun startArrivalTracking() {
        messageList.value.forEach { m -> keyOf(m)?.let { firstSeen[it] = 0L } }
        viewModelScope.launch {
            messageList.collect { list ->
                if (historySyncing) return@collect
                val now = SystemClock.elapsedRealtime()
                list.forEach { m ->
                    val key = keyOf(m) ?: return@forEach
                    if (!firstSeen.containsKey(key)) firstSeen[key] = now
                }
                // 清理 10 分钟前的记录（历史标记 0 保留，避免被重新登记成“刚出现”）
                if (firstSeen.size > 600) {
                    firstSeen.entries.removeAll { it.value > 0 && now - it.value > 10 * 60_000 }
                }
            }
        }
    }

    private fun keyOf(msg: MessageVO): String? = msg.messageId ?: msg.clientMsgId

    override fun onCleared() {
        conversations.setActive(null)
        voicePlayer.stop()
        recorder.cancel()
    }

    fun resolveUrl(path: String?): String? = session.resolveUrl(path)

    /** 水印文案：账号 + 当天日期（设置里打开后叠在聊天页右上角） */
    fun watermarkText(): String {
        val who = session.currentTokenName() ?: ""
        val day = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.getDefault())
            .format(java.util.Date())
        return "$who · $day"
    }

    /**
     * 下载文件消息。
     * Android 10+ 走 MediaStore 直接写公共「下载/相册」目录（免存储权限，相册/文件管理器可见）；
     * Android 10 以下继续交给系统 DownloadManager（公共目录写入需要旧存储权限）。
     */
    fun downloadFile(msg: MessageVO) {
        val fileId = msg.extra?.fileId ?: msg.content
        if (fileId.isNullOrBlank()) return
        enqueueDownload(
            fileId = fileId,
            fileName = msg.extra?.fileName ?: "file-$fileId",
            publicDir = android.os.Environment.DIRECTORY_DOWNLOADS,
            mime = msg.extra?.contentType,
            done = "已保存到 Downloads"
        )
    }

    /** 长按图片 → 保存到相册（走同一条票据直链，只是落到 Pictures 目录） */
    fun saveImage(msg: MessageVO) {
        val fileId = msg.extra?.fileId ?: msg.content
        if (fileId.isNullOrBlank()) {
            _toast.tryEmit("保存失败：图片地址缺失")
            return
        }
        val fallbackName = "IMG-${System.currentTimeMillis()}.jpg"
        val name = msg.extra?.fileName?.takeIf { it.isNotBlank() && it.contains('.') }
            ?: msg.extra?.fileUrl?.substringAfterLast('/')?.takeIf { it.contains('.') }
            ?: fallbackName
        enqueueDownload(
            fileId = fileId,
            fileName = name,
            publicDir = android.os.Environment.DIRECTORY_PICTURES,
            mime = msg.extra?.contentType ?: guessMime(name),
            done = "已保存到相册"
        )
    }

    private fun enqueueDownload(
        fileId: String,
        fileName: String,
        publicDir: String,
        mime: String?,
        done: String
    ) {
        viewModelScope.launch {
            try {
                val signed: String = apiClient.service(FileApi::class.java)
                    .signedUrl(fileId)
                    .unwrap(apiClient.json)
                // 后端票据直链是受控相对地址（/api/file/download/{id}?ticket=…），
                // DownloadManager 跑在系统进程里只认 http(s) 绝对地址，先补全
                val url = session.resolveUrl(signed) ?: throw ApiError(-1, "下载地址为空")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    withContext(Dispatchers.IO) { saveToMediaStore(url, fileName, publicDir, mime) }
                    _toast.tryEmit("$done：$fileName")
                } else {
                    val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as android.app.DownloadManager
                    val request = android.app.DownloadManager.Request(Uri.parse(url))
                        .setTitle(fileName)
                        .setDescription("IM 文件下载")
                        .setNotificationVisibility(android.app.DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                        .setDestinationInExternalPublicDir(publicDir, fileName)
                    mime?.takeIf { it.isNotBlank() }?.let { request.setMimeType(it) }
                    dm.enqueue(request)
                    _toast.tryEmit("$done：$fileName")
                }
            } catch (e: Exception) {
                _toast.tryEmit(if (e is ApiError) e.message ?: "下载失败" else "下载失败：${e.message ?: ""}")
            }
        }
    }

    /**
     * 把直链内容写进 MediaStore 公共目录。
     * IS_PENDING=1 → 写入 → IS_PENDING=0，避免半成品文件被相册/文件管理器扫到；
     * 中途失败删除已插入的记录。
     */
    @androidx.annotation.RequiresApi(Build.VERSION_CODES.Q)
    private fun saveToMediaStore(url: String, fileName: String, publicDir: String, mime: String?) {
        val resolver = context.contentResolver
        val isImage = publicDir == android.os.Environment.DIRECTORY_PICTURES
        val collection = if (isImage) {
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        } else {
            MediaStore.Downloads.EXTERNAL_CONTENT_URI
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, mime?.takeIf { it.isNotBlank() } ?: guessMime(fileName))
            put(MediaStore.MediaColumns.RELATIVE_PATH, publicDir)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, values) ?: throw ApiError(-1, "无法创建下载文件")
        try {
            val req = okhttp3.Request.Builder().url(url).build()
            apiClient.mediaHttpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) throw ApiError(resp.code, "下载失败")
                val body = resp.body ?: throw ApiError(-1, "下载内容为空")
                resolver.openOutputStream(uri)?.use { os ->
                    body.byteStream().use { it.copyTo(os) }
                } ?: throw ApiError(-1, "无法写入下载文件")
            }
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
    }

    /** 粗略的 MIME 推断：只覆盖聊天里常见的几种，其余按二进制流 */
    private fun guessMime(fileName: String): String = when (fileName.substringAfterLast('.', "").lowercase()) {
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "gif" -> "image/gif"
        "webp" -> "image/webp"
        "mp4" -> "video/mp4"
        "mov" -> "video/quicktime"
        "pdf" -> "application/pdf"
        "txt" -> "text/plain"
        "zip" -> "application/zip"
        else -> "application/octet-stream"
    }

    fun loadMore() {
        viewModelScope.launch {
            val before = messageList.value.mapNotNull { keyOf(it) }.toSet()
            historySyncing = true
            try {
                runCatching { messages.loadHistory(conversationId, reset = false) }
                // 分页拉出来的都是历史消息：显式标记为不可撤回，
                // 避免与追踪协程抢跑被当成「刚出现」
                messageList.value.forEach { m ->
                    val k = keyOf(m) ?: return@forEach
                    if (k !in before) firstSeen[k] = 0L
                }
            } finally {
                historySyncing = false
            }
        }
    }

    // ------------------------------ 引用回复（对齐 ChatWindow replyTarget） ------------------------------

    /** 正在回复的消息：不为空时输入框上方展示回复横幅，发送后清空 */
    private val _replyTarget = MutableStateFlow<MessageVO?>(null)
    val replyTarget: StateFlow<MessageVO?> = _replyTarget

    fun setReply(msg: MessageVO) { _replyTarget.value = msg }
    fun cancelReply() { _replyTarget.value = null }

    /** 引用块摘要的唯一口径（对齐 ChatWindow.quoteSummaryText）：附件 content 是文件 ID，必须转占位文案 */
    fun quoteSummaryText(msg: MessageVO?): String {
        if (msg == null) return ""
        if (msg.recalled == true) return "[引用内容已撤回]"
        return when (msg.msgType) {
            2 -> if (msg.extra?.flash == true) "[闪照]" else "[图片]"
            3 -> "[文件]"
            4 -> "[语音]"
            6 -> "[通话]"
            else -> msg.content ?: ""
        }
    }

    /** 本地即时拼一份 QuotePreview（与服务端同形），回包来了服务端权威内容覆盖（对齐 buildQuotePreview） */
    private fun buildQuotePreview(msg: MessageVO): kotlinx.serialization.json.JsonObject =
        kotlinx.serialization.json.buildJsonObject {
            msg.messageId?.let { put("messageId", kotlinx.serialization.json.JsonPrimitive(it)) }
            msg.fromUserId?.let { put("fromUserId", kotlinx.serialization.json.JsonPrimitive(it)) }
            msg.fromNickname?.let { put("fromNickname", kotlinx.serialization.json.JsonPrimitive(it)) }
            put("msgType", kotlinx.serialization.json.JsonPrimitive(msg.msgType))
            put("content", kotlinx.serialization.json.JsonPrimitive(quoteSummaryText(msg)))
            put("recalled", kotlinx.serialization.json.JsonPrimitive(msg.recalled == true))
        }

    // ------------------------------ 群成员与 @ 提及（对齐 parseMentions） ------------------------------

    /** 群成员列表：仅群聊加载，@ 选人与提及解析共用 */
    private val _members = MutableStateFlow<List<com.im.nativeapp.core.network.GroupMemberVO>>(emptyList())
    val members: StateFlow<List<com.im.nativeapp.core.network.GroupMemberVO>> = _members

    private var membersLoaded = false

    /** 本人用户 ID：@ 选人面板与提及解析都要排除自己（对齐 mentionMembers 的 sameId 过滤） */
    val myUserId: String get() = auth.currentUser.value.id

    /** 群聊才拉成员（type=2 时 targetId 是 groupId） */
    fun loadMembersIfGroup() {
        val conv = conversation.value ?: return
        if (conv.type != 2 || membersLoaded) return
        val gid = conv.targetId ?: return
        membersLoaded = true
        viewModelScope.launch {
            runCatching {
                val envelope = apiClient.service(com.im.nativeapp.core.network.GroupApi::class.java)
                    .members(gid, current = 1, size = 200)
                if (envelope.code == 200) {
                    val obj = envelope.data as? kotlinx.serialization.json.JsonObject
                    val records = obj?.get("records") as? kotlinx.serialization.json.JsonArray
                    _members.value = records?.mapNotNull {
                        runCatching {
                            apiClient.json.decodeFromJsonElement<com.im.nativeapp.core.network.GroupMemberVO>(it)
                        }.getOrNull()
                    } ?: emptyList()
                }
            }
        }
    }

    /** 解析草稿中的 @提及（对齐 parseMentions）：@所有人→atAll；匹配成员展示名→atUserIds；匹配不到保留原文 */
    private fun parseMentions(text: String): Pair<Boolean, List<String>> {
        var atAll = false
        val atUserIds = mutableListOf<String>()
        val myId = auth.currentUser.value.id
        for (match in Regex("@(\\S+)").findAll(text)) {
            val name = match.groupValues[1]
            if (name == "所有人") { atAll = true; continue }
            val found = _members.value.find { m ->
                (m.nicknameInGroup ?: m.displayName ?: m.nickname ?: "") == name
            }
            if (found?.userId != null && found.userId != myId) atUserIds.add(found.userId)
        }
        return atAll to atUserIds
    }

    fun sendText(text: String) {
        if (text.isBlank()) return
        val reply = _replyTarget.value
        _replyTarget.value = null
        // 群聊解析 @；单聊没有提及语义
        val (atAll, atUserIds) = if (conversation.value?.type == 2) parseMentions(text) else (false to emptyList())
        viewModelScope.launch {
            messages.sendText(
                conversationId, text.trim(),
                quoteMsgId = reply?.messageId,
                quote = reply?.let { buildQuotePreview(it) },
                atAll = if (atAll) true else null,
                atUserIds = atUserIds.ifEmpty { null }
            )
                .onFailure { e -> _toast.tryEmit(e.message ?: "发送失败") }
        }
    }

    fun sendImage(uri: Uri) {
        viewModelScope.launch {
            _sendingAttachment.value = true
            try {
                // width/height 服务端不回填，客户端自己读（对齐 message.js 的注释，否则气泡缩略图跳动）
                val size = readImageSize(uri)
                // 发送端本地 OCR（对齐 Web 端 ChatWindow：识别结果随消息上传，服务端过敏感词后存 extra.ocrText）。
                // 任何异常返回 null 照常发送，不阻断主流程。
                val ocrText = imageOcr.recognize(uri)
                messages.uploadFile(uri, "chat_image")
                    .onSuccess { file ->
                        messages.sendAttachment(conversationId, 2, file, width = size?.first, height = size?.second, ocrText = ocrText)
                            .onFailure { e -> _toast.tryEmit(e.message ?: "发送失败") }
                    }
                    .onFailure { e -> _toast.tryEmit("图片上传失败：${e.message ?: ""}") }
            } finally {
                _sendingAttachment.value = false
            }
        }
    }

    fun sendFile(uri: Uri) {
        viewModelScope.launch {
            _sendingAttachment.value = true
            try {
                messages.uploadFile(uri, "chat_file")
                    .onSuccess { file ->
                        messages.sendAttachment(conversationId, 3, file)
                            .onFailure { e -> _toast.tryEmit(e.message ?: "发送失败") }
                    }
                    .onFailure { e -> _toast.tryEmit("文件上传失败：${e.message ?: ""}") }
            } finally {
                _sendingAttachment.value = false
            }
        }
    }

    /** 读取视频元信息（宽, 高, 时长秒）；按旋转角修正宽高，失败返回 null 不阻断发送 */
    private fun readVideoMeta(uri: Uri): Triple<Int, Int, Int>? = runCatching {
        val r = android.media.MediaMetadataRetriever()
        r.setDataSource(context, uri)
        var w = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
        var h = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
        val rot = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
        if (rot == 90 || rot == 270) {
            val t = w; w = h; h = t
        }
        val ms = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
        runCatching { r.release() }
        Triple(w, h, ((ms ?: 0L) / 1000).toInt())
    }.getOrNull()

    /** uri 是否为视频（按 MIME 前缀判断） */
    private fun isVideoUri(uri: Uri): Boolean = runCatching {
        context.contentResolver.getType(uri)?.startsWith("video/") == true
    }.getOrDefault(false)

    /**
     * 发送视频：聊天消息无独立视频类型，走文件通道（type=3, bizType=chat_file，白名单含 mp4 等），
     * extra.contentType 带 video 前缀，供接收端渲染为可播放视频卡片。
     */
    fun sendVideo(uri: Uri) {
        viewModelScope.launch {
            _sendingAttachment.value = true
            try {
                val meta = readVideoMeta(uri)
                // duration 走上传参数落库：服务端会用文件记录的 duration 覆盖 extra，这里不传就会被抹成 null
                messages.uploadFile(uri, "chat_file", duration = meta?.third?.takeIf { it > 0 })
                    .onSuccess { file ->
                        messages.sendAttachment(
                            conversationId, 3, file,
                            width = meta?.first?.takeIf { it > 0 },
                            height = meta?.second?.takeIf { it > 0 },
                            duration = meta?.third?.takeIf { it > 0 }
                        )
                            .onFailure { e -> _toast.tryEmit(e.message ?: "发送失败") }
                    }
                    .onFailure { e -> _toast.tryEmit("视频上传失败：${e.message ?: ""}") }
            } finally {
                _sendingAttachment.value = false
            }
        }
    }

    /**
     * 批量发送媒体（相册一次最多选 9 个，图片+视频混合）：顺序发送，共享一个 loading，
     * 避免并发 toggle _sendingAttachment 导致状态抖动。图片走 type=2，视频走 type=3。
     */
    fun sendMedia(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            _sendingAttachment.value = true
            try {
                uris.forEach { uri ->
                    if (isVideoUri(uri)) {
                        val meta = readVideoMeta(uri)
                        messages.uploadFile(uri, "chat_file", duration = meta?.third?.takeIf { it > 0 })
                            .onSuccess { file ->
                                messages.sendAttachment(
                                    conversationId, 3, file,
                                    width = meta?.first?.takeIf { it > 0 },
                                    height = meta?.second?.takeIf { it > 0 },
                                    duration = meta?.third?.takeIf { it > 0 }
                                )
                                    .onFailure { e -> _toast.tryEmit(e.message ?: "发送失败") }
                            }
                            .onFailure { e -> _toast.tryEmit("视频上传失败：${e.message ?: ""}") }
                    } else {
                        val size = readImageSize(uri)
                        val ocrText = imageOcr.recognize(uri)
                        messages.uploadFile(uri, "chat_image")
                            .onSuccess { file ->
                                messages.sendAttachment(conversationId, 2, file, width = size?.first, height = size?.second, ocrText = ocrText)
                                    .onFailure { e -> _toast.tryEmit(e.message ?: "发送失败") }
                            }
                            .onFailure { e -> _toast.tryEmit("图片上传失败：${e.message ?: ""}") }
                    }
                }
            } finally {
                _sendingAttachment.value = false
            }
        }
    }

    fun sendVoice(path: String, duration: Int) {
        viewModelScope.launch {
            _sendingAttachment.value = true
            try {
                messages.uploadVoiceFile(path, duration)
                    .onSuccess { file ->
                        messages.sendAttachment(conversationId, 4, file, duration = duration)
                            .onFailure { e -> _toast.tryEmit(e.message ?: "发送失败") }
                        runCatching { java.io.File(path).delete() }
                    }
                    .onFailure { e -> _toast.tryEmit("语音上传失败：${e.message ?: ""}") }
            } finally {
                _sendingAttachment.value = false
            }
        }
    }

    private fun readImageSize(uri: Uri): Pair<Int, Int>? = runCatching {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
        if (opts.outWidth > 0 && opts.outHeight > 0) opts.outWidth to opts.outHeight else null
    }.getOrNull()

    fun recall(message: MessageVO) {
        val mid = message.messageId ?: return
        if (!withinRecallWindow(message)) {
            _toast.tryEmit("超过 2 分钟，无法撤回")
            return
        }
        viewModelScope.launch {
            messages.recall(conversationId, mid)
                .onSuccess { _toast.tryEmit("已撤回") }
                .onFailure { e -> _toast.tryEmit(e.message ?: "撤回失败") }
        }
    }

    fun resend(message: MessageVO) {
        viewModelScope.launch {
            messages.resend(conversationId, message)
                .onFailure { e -> _toast.tryEmit(e.message ?: "重发失败") }
        }
    }

    fun discard(message: MessageVO) {
        message.clientMsgId?.let { messages.discard(conversationId, it) }
    }

    fun deleteMessage(message: MessageVO) {
        val mid = message.messageId ?: return
        viewModelScope.launch {
            messages.deleteLocal(conversationId, mid)
                .onFailure { e -> _toast.tryEmit(e.message ?: "删除失败") }
        }
    }
}
