package com.im.nativeapp.ui.dating

import android.graphics.Bitmap
import android.net.Uri
import android.view.SurfaceView
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.im.nativeapp.core.media.VideoPlayerHolder
import com.im.nativeapp.core.media.VideoPosterLoader
import com.im.nativeapp.core.network.ConversationVO
import com.im.nativeapp.core.network.MomentComment
import com.im.nativeapp.core.network.MomentMedia
import com.im.nativeapp.core.network.MomentVO
import com.im.nativeapp.ui.components.Avatar
import com.im.nativeapp.ui.components.formatImTime
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

/* ============================================================================
 * 动态（朋友圈式 Feed）界面。事实源：安卓端交友与动态对接指南 5.9 / 第七节 / 第八节 / 第九节 / 第十二节
 *  - 时间字符串直接展示，不做 Instant 解析
 *  - feed 游标翻页：只有空数组才算到底
 *  - 图片/视频不能混排；bizType 固定 moment_image / moment_video
 * ========================================================================== */

/** 可见范围文案（后端下发 visibilityDesc 时优先用它） */
private fun visibilityLabel(code: Int?): String = when (code) {
    1 -> "公开"
    2 -> "仅好友"
    3 -> "部分人可见"
    4 -> "仅自己"
    else -> "公开"
}

/** 详情页回复目标：parentId 永远是一级评论 id，replyUserId 用来标「回复谁」 */
private data class ReplyTarget(val parentId: String, val userId: String?, val nickname: String)

/**
 * 视频封面 / 播放器都是单例仓库（需要带鉴权头的网络栈）。
 * 用 Hilt EntryPoint 取，避免把播放器塞进 MomentViewModel 的构造器。
 */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface MomentMediaEntryPoint {
    fun videoPosterLoader(): VideoPosterLoader
    fun videoPlayerHolder(): VideoPlayerHolder
}

private fun android.content.Context.momentEntry(): MomentMediaEntryPoint =
    EntryPointAccessors.fromApplication(applicationContext, MomentMediaEntryPoint::class.java)

/** 视频首帧：Coil 不认远端视频，这里用 MediaMetadataRetriever 抽帧（带登录头） */
@Composable
private fun rememberVideoPoster(url: String?): Bitmap? {
    val context = LocalContext.current
    val state = produceState<Bitmap?>(initialValue = null, key1 = url) {
        value = if (url.isNullOrEmpty()) null else runCatching {
            context.momentEntry().videoPosterLoader().load(url)?.bitmap
        }.getOrNull()
    }
    return state.value
}

/* ============================== 1. 好友动态流 ============================== */

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MomentFeedScreen(
    onBack: () -> Unit,
    onOpenPeer: (String) -> Unit,
    onOpenMoment: (String) -> Unit,
    vm: MomentViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    val feed by vm.feed.collectAsStateWithLifecycle()
    val feedLoading by vm.feedLoading.collectAsStateWithLifecycle()
    val feedEnd by vm.feedEnd.collectAsStateWithLifecycle()
    val mine by vm.mineMoments.collectAsStateWithLifecycle()
    val mineLoading by vm.mineLoading.collectAsStateWithLifecycle()
    val mineEnd by vm.mineEnd.collectAsStateWithLifecycle()
    val conversations by vm.conversations.collectAsStateWithLifecycle()

    // 0 好友动态 / 1 我的动态（同一页面切换）
    var tab by rememberSaveable { mutableStateOf(0) }
    var publishOpen by remember { mutableStateOf(false) }
    var shareTarget by remember { mutableStateOf<MomentVO?>(null) }
    var deleteTarget by remember { mutableStateOf<MomentVO?>(null) }

    LaunchedEffect(Unit) {
        vm.toast.collect { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (tab == 0) "动态" else "我的动态") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    TextButton(onClick = { tab = if (tab == 0) 1 else 0 }) {
                        Text(if (tab == 0) "我的动态" else "好友动态")
                    }
                    IconButton(onClick = { if (tab == 0) vm.refreshFeed() else vm.refreshMine() }) {
                        Icon(Icons.Default.Refresh, contentDescription = "刷新")
                    }
                }
            )
        },
        floatingActionButton = {
            if (tab == 0) {
                FloatingActionButton(onClick = {
                    vm.clearPicked()
                    publishOpen = true
                }) {
                    Icon(Icons.Default.Add, contentDescription = "发布动态")
                }
            }
        }
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            if (tab == 0) {
                FeedListContent(
                    vm = vm,
                    moments = feed,
                    loading = feedLoading,
                    end = feedEnd,
                    onOpenPeer = onOpenPeer,
                    onOpenMoment = onOpenMoment,
                    onShare = { shareTarget = it },
                    onDelete = { deleteTarget = it }
                )
            } else {
                MyMomentsListContent(
                    vm = vm,
                    moments = mine,
                    loading = mineLoading,
                    end = mineEnd,
                    onOpenMoment = onOpenMoment,
                    onDelete = { deleteTarget = it }
                )
            }
        }
    }

    if (publishOpen) {
        MomentPublishSheet(
            vm = vm,
            conversations = conversations,
            onDismiss = { publishOpen = false }
        )
    }

    shareTarget?.let { moment ->
        LaunchedEffect(moment.momentId) { vm.ensureConversations() }
        ShareToConversationDialog(
            conversations = conversations,
            resolveAvatar = vm::mediaUrl,
            onDismiss = { shareTarget = null },
            onPick = { cid -> vm.shareMomentTo(moment.momentId, cid) { shareTarget = null } }
        )
    }

    deleteTarget?.let { moment ->
        DeleteMomentDialog(
            onDismiss = { deleteTarget = null },
            onConfirm = {
                vm.deleteMoment(moment.momentId) { deleteTarget = null }
            }
        )
    }
}

@Composable
private fun FeedListContent(
    vm: MomentViewModel,
    moments: List<MomentVO>,
    loading: Boolean,
    end: Boolean,
    onOpenPeer: (String) -> Unit,
    onOpenMoment: (String) -> Unit,
    onShare: (MomentVO) -> Unit,
    onDelete: (MomentVO) -> Unit
) {
    val listState = rememberLazyListState()
    val currentSize by rememberUpdatedState(moments.size)
    val canInteract = vm.canInteract()
    val canShare = vm.canShare()

    LaunchedEffect(Unit) { vm.ensureFeed() }
    // 滚到接近底部自动加载下一页
    LaunchedEffect(listState) {
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
            .collect { last -> if (last >= currentSize - 2) vm.loadMoreFeed() }
    }

    when {
        moments.isEmpty() && loading -> {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        }
        moments.isEmpty() -> {
            EmptyState(text = "还没有好友动态，去发布第一条吧", actionText = "刷新", onAction = { vm.refreshFeed() })
        }
        else -> {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(top = 4.dp, bottom = 80.dp)
            ) {
                items(moments, key = { it.momentId }) { moment ->
                    MomentCard(
                        moment = moment,
                        mediaUrl = vm::mediaUrl,
                        canInteract = canInteract,
                        canShare = canShare,
                        onOpenPeer = onOpenPeer,
                        onOpen = { onOpenMoment(moment.momentId) },
                        onLike = { vm.toggleLike(moment.momentId) },
                        onShare = { onShare(moment) },
                        onDelete = { onDelete(moment) }
                    )
                }
                item { LoadMoreFooter(loading = loading, end = end, endText = "没有更多动态了") }
            }
        }
    }
}

/* ------------------------------ 动态卡片 ------------------------------ */

@Composable
private fun MomentCard(
    moment: MomentVO,
    mediaUrl: (String?) -> String?,
    canInteract: Boolean,
    canShare: Boolean,
    onOpenPeer: (String) -> Unit,
    onOpen: () -> Unit,
    onLike: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit
) {
    var menuOpen by remember { mutableStateOf(false) }
    val nickname = moment.author?.nickname?.takeIf { it.isNotBlank() } ?: "用户"
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 6.dp)
            .clickable { onOpen() }
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            // 作者行：头像/昵称点击进对方主页
            Row(verticalAlignment = Alignment.CenterVertically) {
                Avatar(
                    url = mediaUrl(moment.author?.avatar),
                    name = nickname,
                    size = 40.dp,
                    modifier = Modifier.clickable {
                        moment.author?.userId?.takeIf { it.isNotBlank() }?.let(onOpenPeer)
                    }
                )
                Spacer(Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = nickname,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        // 时间字符串直接展示（后端 yyyy-MM-ddTHH:mm:ss / yyyy-MM-dd，不做 Instant 解析）
                        text = buildString {
                            append(formatImTime(moment.createTime))
                            val vd = moment.visibilityDesc ?: visibilityLabel(moment.visibility)
                            if (vd.isNotEmpty()) append(" · ").append(vd)
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.secondary
                    )
                }
                if (moment.mine || canShare) {
                    Box {
                        IconButton(onClick = { menuOpen = true }, modifier = Modifier.size(28.dp)) {
                            Icon(
                                Icons.Default.MoreVert,
                                contentDescription = "更多",
                                tint = MaterialTheme.colorScheme.secondary
                            )
                        }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            if (canShare) {
                                DropdownMenuItem(
                                    text = { Text("转发到会话") },
                                    onClick = { menuOpen = false; onShare() }
                                )
                            }
                            if (moment.mine) {
                                DropdownMenuItem(
                                    text = { Text("删除", color = MaterialTheme.colorScheme.error) },
                                    onClick = { menuOpen = false; onDelete() }
                                )
                            }
                        }
                    }
                }
            }

            moment.content?.takeIf { it.isNotBlank() }?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }

            moment.media?.takeIf { it.isNotEmpty() }?.let {
                MomentMediaSection(media = it, mediaUrl = mediaUrl)
            }

            // 点赞 / 评论数：没有 friend:apply 权限时整块入口都不画
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (canInteract) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable { onLike() }
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = if (moment.liked) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                            contentDescription = "点赞",
                            tint = if (moment.liked) Color(0xFFE53935) else MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text("${moment.likeCount}", style = MaterialTheme.typography.labelMedium)
                    }
                }
                Row(
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Default.ChatBubbleOutline,
                        contentDescription = "评论",
                        tint = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text("${moment.commentCount}", style = MaterialTheme.typography.labelMedium)
                }
            }

            // 底部前 3 条评论预览（列表接口只给前 3 条）
            val previews = moment.comments?.take(3)
            if (!previews.isNullOrEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp)
                        .background(
                            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                            RoundedCornerShape(6.dp)
                        )
                        .padding(horizontal = 8.dp, vertical = 6.dp)
                ) {
                    previews.forEach { c ->
                        Text(
                            text = "${c.user?.nickname ?: "用户"}：${c.content ?: ""}",
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(vertical = 1.dp)
                        )
                    }
                    if (moment.commentCount > previews.size) {
                        Text(
                            text = "共 ${moment.commentCount} 条评论",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.padding(top = 2.dp)
                        )
                    }
                }
            }
        }
    }
}

/* ------------------------------ 媒体区 ------------------------------ */

@Composable
private fun MomentMediaSection(
    media: List<MomentMedia>,
    mediaUrl: (String?) -> String?,
    playable: Boolean = false
) {
    val video = media.firstOrNull { it.type == 2 }
    if (video != null) {
        // 视频：封面 + 播放角标（图与视频不混排，这里只画第一个视频）
        if (playable) {
            MomentVideoPreview(media = video, mediaUrl = mediaUrl)
            return
        }
        val ratio = videoAspect(video)
        val poster = rememberVideoPoster(mediaUrl(video.url))
        Box(
            modifier = Modifier
                .padding(top = 8.dp)
                .width(220.dp)
                .aspectRatio(ratio)
                .clip(RoundedCornerShape(6.dp))
                .background(Color(0xFF2A2A2E))
        ) {
            // 后端只下发视频文件地址，没有封面图，抽首帧当封面；抽帧失败就留深色底
            if (poster != null) {
                Image(
                    bitmap = poster.asImageBitmap(),
                    contentDescription = "视频封面",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(40.dp)
                    .background(Color.Black.copy(alpha = 0.42f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Default.PlayArrow,
                    contentDescription = "播放",
                    tint = Color.White,
                    modifier = Modifier.size(26.dp)
                )
            }
            video.duration?.takeIf { it > 0 }?.let {
                Text(
                    formatSeconds(it),
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(4.dp)
                        .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(3.dp))
                        .padding(horizontal = 4.dp, vertical = 1.dp)
                )
            }
        }
        return
    }

    val images = media.filter { it.type != 2 }
    if (images.isEmpty()) return
    if (images.size == 1) {
        // 单图：按真实宽高比展示，1 张时给大图
        val m = images.first()
        AsyncImage(
            model = mediaUrl(m.url),
            contentDescription = "图片",
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .padding(top = 8.dp)
                .width(210.dp)
                .aspectRatio(imageAspect(m))
                .clip(RoundedCornerShape(6.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
        )
    } else {
        // 2~9 张：3 列方格（外层是 LazyColumn，不能嵌套 LazyVerticalGrid）
        Column(
            modifier = Modifier.padding(top = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            images.chunked(3).forEach { rowItems ->
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    rowItems.forEach { m ->
                        AsyncImage(
                            model = mediaUrl(m.url),
                            contentDescription = "图片",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .weight(1f)
                                .aspectRatio(1f)
                                .clip(RoundedCornerShape(4.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant)
                        )
                    }
                    // 补空格子，保证最后一行左对齐
                    repeat(3 - rowItems.size) {
                        Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

/** 单图宽高比（宽/高），无元数据或异常值给 4:3 */
private fun imageAspect(m: MomentMedia): Float {
    val w = m.width ?: 0
    val h = m.height ?: 0
    if (w <= 0 || h <= 0) return 4f / 3f
    return (w.toFloat() / h.toFloat()).coerceIn(0.6f, 1.8f)
}

/** 视频宽高比（宽/高），无元数据给 16:9 */
private fun videoAspect(m: MomentMedia): Float {
    val w = m.width ?: 0
    val h = m.height ?: 0
    if (w <= 0 || h <= 0) return 16f / 9f
    return (w.toFloat() / h.toFloat()).coerceIn(0.75f, 1.8f)
}

/** 时长角标：145 → 2:25 */
private fun formatSeconds(seconds: Int): String = "%d:%02d".format(seconds / 60, seconds % 60)

/**
 * 详情页视频预览：先显示首帧封面，点一下用 ExoPlayer 原地播放/暂停。
 * 播放器来自 VideoPlayerHolder（数据源带登录头，受控地址才拉得到）。
 */
@Composable
private fun MomentVideoPreview(media: MomentMedia, mediaUrl: (String?) -> String?) {
    val context = LocalContext.current
    val holder = remember { context.momentEntry().videoPlayerHolder() }
    var playing by remember { mutableStateOf(false) }
    val poster = rememberVideoPoster(mediaUrl(media.url))

    DisposableEffect(Unit) {
        onDispose { runCatching { holder.release() } }
    }

    Box(
        modifier = Modifier
            .padding(top = 8.dp)
            .fillMaxWidth()
            .aspectRatio(videoAspect(media))
            .clip(RoundedCornerShape(6.dp))
            .background(Color(0xFF2A2A2E)),
        contentAlignment = Alignment.Center
    ) {
        if (playing) {
            AndroidView(
                factory = { ctx ->
                    SurfaceView(ctx).also { sv -> holder.player?.setVideoSurfaceView(sv) }
                },
                modifier = Modifier.fillMaxSize()
            )
        } else {
            if (poster != null) {
                Image(
                    bitmap = poster.asImageBitmap(),
                    contentDescription = "视频封面",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .background(Color.Black.copy(alpha = 0.42f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Default.PlayArrow,
                    contentDescription = "播放",
                    tint = Color.White,
                    modifier = Modifier.size(30.dp)
                )
            }
        }
        // 整块点击：播放 / 暂停
        Box(
            modifier = Modifier
                .matchParentSize()
                .clickable {
                    if (playing) {
                        holder.player?.pause()
                        playing = false
                    } else {
                        holder.prepare(media.url, autoPlay = true)
                        playing = true
                    }
                }
        )
        if (!playing) {
            media.duration?.takeIf { it > 0 }?.let {
                Text(
                    formatSeconds(it),
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(6.dp)
                        .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(3.dp))
                        .padding(horizontal = 5.dp, vertical = 2.dp)
                )
            }
        }
    }
}

/* ============================== 2. 动态详情 ============================== */

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MomentDetailScreen(
    momentId: String,
    onBack: () -> Unit,
    onOpenPeer: (String) -> Unit,
    vm: MomentViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    val moment by vm.detail.collectAsStateWithLifecycle()
    val loading by vm.detailLoading.collectAsStateWithLifecycle()
    val canInteract = vm.canInteract()
    val conversations by vm.conversations.collectAsStateWithLifecycle()

    var text by remember { mutableStateOf("") }
    var replyTarget by remember { mutableStateOf<ReplyTarget?>(null) }
    var confirmDeleteMoment by remember { mutableStateOf(false) }
    var shareOpen by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        vm.toast.collect { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() }
    }
    LaunchedEffect(momentId) { vm.loadDetail(momentId) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("动态详情") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    // 转发需要 message:send，无权限直接藏按钮
                    if (vm.canShare()) {
                        IconButton(onClick = { shareOpen = true }) {
                            Icon(Icons.Default.Share, contentDescription = "转发")
                        }
                    }
                    IconButton(onClick = { vm.loadDetail(momentId) }, enabled = !loading) {
                        Icon(Icons.Default.Refresh, contentDescription = "刷新")
                    }
                    if (moment?.mine == true) {
                        IconButton(onClick = { confirmDeleteMoment = true }) {
                            Icon(Icons.Default.Delete, contentDescription = "删除动态")
                        }
                    }
                }
            )
        },
        bottomBar = {
            // 无 friend:apply 权限时不画评论输入框（避免吃 1003）
            if (moment != null && canInteract) {
                CommentInputBar(
                    text = text,
                    onTextChange = { text = it.take(500) },
                    replyName = replyTarget?.nickname,
                    onCancelReply = { replyTarget = null; text = "" },
                    onSend = {
                        vm.comment(
                            momentId = momentId,
                            content = text,
                            parentId = replyTarget?.parentId,
                            replyUserId = replyTarget?.userId
                        ) {
                            text = ""
                            replyTarget = null
                        }
                    }
                )
            }
        }
    ) { padding ->
        val m = moment
        when {
            m == null && loading -> {
                Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            }
            m == null -> {
                Box(Modifier.fillMaxSize().padding(padding)) {
                    EmptyState(text = "动态不存在或已删除", actionText = "刷新", onAction = { vm.loadDetail(momentId) })
                }
            }
            else -> {
                val comments = m.comments ?: emptyList()
                LazyColumn(
                    modifier = Modifier.fillMaxSize().padding(padding),
                    contentPadding = PaddingValues(bottom = 12.dp)
                ) {
                    item {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Avatar(
                                    url = vm.mediaUrl(m.author?.avatar),
                                    name = m.author?.nickname ?: "用户",
                                    size = 42.dp,
                                    modifier = Modifier.clickable {
                                        m.author?.userId?.takeIf { it.isNotBlank() }?.let(onOpenPeer)
                                    }
                                )
                                Spacer(Modifier.width(8.dp))
                                Column {
                                    Text(
                                        m.author?.nickname ?: "用户",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = buildString {
                                            append(formatImTime(m.createTime))
                                            val vd = m.visibilityDesc ?: visibilityLabel(m.visibility)
                                            if (vd.isNotEmpty()) append(" · ").append(vd)
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.secondary
                                    )
                                }
                            }
                            m.content?.takeIf { it.isNotBlank() }?.let {
                                Text(
                                    it,
                                    style = MaterialTheme.typography.bodyLarge,
                                    modifier = Modifier.padding(top = 10.dp)
                                )
                            }
                            m.media?.takeIf { it.isNotEmpty() }?.let {
                                // 详情页视频可原地播放
                                MomentMediaSection(media = it, mediaUrl = vm::mediaUrl, playable = true)
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (canInteract) {
                                    Row(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .clickable { vm.toggleLike(momentId) }
                                            .padding(horizontal = 6.dp, vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            if (m.liked) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                                            contentDescription = "点赞",
                                            tint = if (m.liked) Color(0xFFE53935) else MaterialTheme.colorScheme.secondary,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        Text("${m.likeCount}", style = MaterialTheme.typography.labelMedium)
                                    }
                                }
                                Row(
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        Icons.Default.ChatBubbleOutline,
                                        contentDescription = "评论",
                                        tint = MaterialTheme.colorScheme.secondary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text("${m.commentCount}", style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        }
                    }
                    item { HorizontalDivider() }
                    item {
                        Text(
                            "评论 ${m.commentCount}",
                            style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                        )
                    }
                    if (comments.isEmpty()) {
                        item {
                            Text(
                                "还没有评论，来说两句吧",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.secondary,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
                            )
                        }
                    } else {
                        items(comments, key = { it.commentId }) { c ->
                            CommentItem(
                                comment = c,
                                mediaUrl = vm::mediaUrl,
                                canInteract = canInteract,
                                onReply = { target ->
                                    replyTarget = ReplyTarget(
                                        parentId = target.parentId?.takeIf { it.isNotBlank() } ?: target.commentId,
                                        userId = target.user?.userId,
                                        nickname = target.user?.nickname ?: "用户"
                                    )
                                },
                                onDelete = { target -> vm.deleteComment(target.commentId) }
                            )
                        }
                    }
                }
            }
        }
    }

    if (confirmDeleteMoment) {
        DeleteMomentDialog(
            onDismiss = { confirmDeleteMoment = false },
            onConfirm = {
                confirmDeleteMoment = false
                vm.deleteMoment(momentId) { onBack() }
            }
        )
    }

    if (shareOpen) {
        LaunchedEffect(Unit) { vm.ensureConversations() }
        ShareToConversationDialog(
            conversations = conversations,
            resolveAvatar = vm::mediaUrl,
            onDismiss = { shareOpen = false },
            onPick = { cid -> vm.shareMomentTo(momentId, cid) { shareOpen = false } }
        )
    }
}

@Composable
private fun CommentItem(
    comment: MomentComment,
    mediaUrl: (String?) -> String?,
    canInteract: Boolean,
    onReply: (MomentComment) -> Unit,
    onDelete: (MomentComment) -> Unit
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row {
            Avatar(
                url = mediaUrl(comment.user?.avatar),
                name = comment.user?.nickname ?: "用户",
                size = 30.dp
            )
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        comment.user?.nickname ?: "用户",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f)
                    )
                    CommentActions(
                        comment = comment,
                        canInteract = canInteract,
                        onReply = { onReply(comment) },
                        onDelete = { onDelete(comment) }
                    )
                }
                Text(
                    comment.content ?: "",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(top = 2.dp)
                )
                Text(
                    formatImTime(comment.createTime),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.secondary,
                    modifier = Modifier.padding(top = 2.dp)
                )
                // 只有一层子评论，直接缩进平铺
                comment.replies?.forEach { r ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 6.dp)
                            .background(
                                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                                RoundedCornerShape(6.dp)
                            )
                            .padding(horizontal = 8.dp, vertical = 6.dp)
                    ) {
                        Avatar(
                            url = mediaUrl(r.user?.avatar),
                            name = r.user?.nickname ?: "用户",
                            size = 22.dp
                        )
                        Spacer(Modifier.width(6.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = if (r.replyUser != null) {
                                    "${r.user?.nickname ?: "用户"} 回复 ${r.replyUser?.nickname ?: ""}：${r.content ?: ""}"
                                } else {
                                    "${r.user?.nickname ?: "用户"}：${r.content ?: ""}"
                                },
                                style = MaterialTheme.typography.bodySmall
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    formatImTime(r.createTime),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.secondary,
                                    modifier = Modifier.weight(1f)
                                )
                                CommentActions(
                                    comment = r,
                                    canInteract = canInteract,
                                    onReply = { onReply(r) },
                                    onDelete = { onDelete(r) }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 评论行右侧的「回复」「删除」小入口 */
@Composable
private fun CommentActions(
    comment: MomentComment,
    canInteract: Boolean,
    onReply: () -> Unit,
    onDelete: () -> Unit
) {
    if (!canInteract && !comment.mine) return
    Row {
        if (canInteract) {
            Text(
                "回复",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.clickable { onReply() }.padding(horizontal = 4.dp, vertical = 2.dp)
            )
        }
        if (comment.mine) {
            Text(
                "删除",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.clickable { onDelete() }.padding(horizontal = 4.dp, vertical = 2.dp)
            )
        }
    }
}

@Composable
private fun CommentInputBar(
    text: String,
    onTextChange: (String) -> Unit,
    replyName: String?,
    onCancelReply: () -> Unit,
    onSend: () -> Unit
) {
    Surface(tonalElevation = 3.dp, modifier = Modifier.fillMaxWidth().imePadding()) {
        Column(Modifier.fillMaxWidth()) {
            if (replyName != null) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "回复 $replyName",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.secondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Icon(
                        Icons.Default.Close,
                        contentDescription = "取消回复",
                        tint = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.size(16.dp).clickable { onCancelReply() }
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = text,
                    onValueChange = onTextChange,
                    modifier = Modifier.weight(1f),
                    placeholder = { Text("写评论…") },
                    maxLines = 3,
                    textStyle = MaterialTheme.typography.bodyMedium,
                    shape = RoundedCornerShape(20.dp)
                )
                IconButton(onClick = onSend, enabled = text.isNotBlank()) {
                    Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "发送")
                }
            }
        }
    }
}

/* ============================== 3. 我的动态 ============================== */

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MyMomentsScreen(
    onBack: () -> Unit,
    onOpenMoment: (String) -> Unit,
    vm: MomentViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    val list by vm.mineMoments.collectAsStateWithLifecycle()
    val loading by vm.mineLoading.collectAsStateWithLifecycle()
    val end by vm.mineEnd.collectAsStateWithLifecycle()
    var deleteTarget by remember { mutableStateOf<MomentVO?>(null) }

    LaunchedEffect(Unit) {
        vm.toast.collect { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("我的动态") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    IconButton(onClick = { vm.refreshMine() }, enabled = !loading) {
                        Icon(Icons.Default.Refresh, contentDescription = "刷新")
                    }
                }
            )
        }
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            MyMomentsListContent(
                vm = vm,
                moments = list,
                loading = loading,
                end = end,
                onOpenMoment = onOpenMoment,
                onDelete = { deleteTarget = it }
            )
        }
    }

    deleteTarget?.let { moment ->
        DeleteMomentDialog(
            onDismiss = { deleteTarget = null },
            onConfirm = {
                vm.deleteMoment(moment.momentId) { deleteTarget = null }
            }
        )
    }
}

/**
 * 我的动态列表内容（feed 页的「我的」tab 与独立页面共用）。
 * 页码翻页：滚到接近底部自动 loadMoreMine。
 */
@Composable
private fun MyMomentsListContent(
    vm: MomentViewModel,
    moments: List<MomentVO>,
    loading: Boolean,
    end: Boolean,
    onOpenMoment: (String) -> Unit,
    onDelete: (MomentVO) -> Unit
) {
    val listState = rememberLazyListState()
    val currentSize by rememberUpdatedState(moments.size)

    LaunchedEffect(Unit) { vm.ensureMine() }
    LaunchedEffect(listState) {
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
            .collect { last -> if (last >= currentSize - 2) vm.loadMoreMine() }
    }

    when {
        moments.isEmpty() && loading -> {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        }
        moments.isEmpty() -> {
            EmptyState(text = "你还没有发布过动态", actionText = "刷新", onAction = { vm.refreshMine() })
        }
        else -> {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(top = 4.dp, bottom = 12.dp)
            ) {
                items(moments, key = { it.momentId }) { moment ->
                    MyMomentRow(
                        moment = moment,
                        mediaUrl = vm::mediaUrl,
                        onOpen = { onOpenMoment(moment.momentId) },
                        onDelete = { onDelete(moment) }
                    )
                }
                item { LoadMoreFooter(loading = loading, end = end, endText = "没有更多了") }
            }
        }
    }
}

@Composable
private fun MyMomentRow(
    moment: MomentVO,
    mediaUrl: (String?) -> String?,
    onOpen: () -> Unit,
    onDelete: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 6.dp)
            .clickable { onOpen() }
    ) {
        Column(Modifier.padding(12.dp)) {
            // 已下架角标（status=2）
            if (moment.status != null && moment.status != 1) {
                // 已下架：灰标（不做红错提示，下架不是错误）
                Text(
                    text = moment.statusDesc ?: "已下架",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .background(
                            MaterialTheme.colorScheme.surfaceVariant,
                            RoundedCornerShape(4.dp)
                        )
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
                Spacer(Modifier.height(6.dp))
            }
            Text(
                text = moment.content?.takeIf { it.isNotBlank() } ?: "（无正文）",
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )
            moment.media?.takeIf { it.isNotEmpty() }?.let { media ->
                Row(
                    modifier = Modifier.padding(top = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    val video = media.firstOrNull { it.type == 2 }
                    if (video != null) {
                        MediaThumb(url = mediaUrl(video.url), isVideo = true)
                    } else {
                        media.filter { it.type == 1 }.take(3).forEach { m ->
                            MediaThumb(url = mediaUrl(m.url), isVideo = false)
                        }
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    formatImTime(moment.createTime),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.secondary
                )
                Spacer(Modifier.width(8.dp))
                Icon(
                    Icons.Default.Visibility,
                    contentDescription = "浏览",
                    tint = MaterialTheme.colorScheme.secondary,
                    modifier = Modifier.size(14.dp)
                )
                Text(
                    " ${moment.viewCount ?: 0}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.secondary
                )
                Spacer(Modifier.weight(1f))
                Text(
                    "赞 ${moment.likeCount} · 评 ${moment.commentCount}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.secondary
                )
                Text(
                    "删除",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.clickable { onDelete() }.padding(start = 10.dp)
                )
            }
        }
    }
}

@Composable
private fun MediaThumb(url: String?, isVideo: Boolean) {
    Box(
        modifier = Modifier
            .size(60.dp)
            .clip(RoundedCornerShape(4.dp))
            .background(if (isVideo) Color(0xFF2A2A2E) else MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center
    ) {
        if (isVideo) {
            Icon(Icons.Default.PlayArrow, contentDescription = "视频", tint = Color.White, modifier = Modifier.size(24.dp))
        } else {
            AsyncImage(
                model = url,
                contentDescription = "图片",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

/* ============================== 发布面板 ============================== */

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun MomentPublishSheet(
    vm: MomentViewModel,
    conversations: List<ConversationVO>,
    onDismiss: () -> Unit
) {
    val picked by vm.picked.collectAsStateWithLifecycle()
    val publishing by vm.publishing.collectAsStateWithLifecycle()
    var content by remember { mutableStateOf("") }
    var visibility by remember { mutableIntStateOf(1) }
    val selectedIds = remember { mutableStateListOf<String>() }
    var manualIds by remember { mutableStateOf("") }

    // 部分人可见的候选：拿会话里的单聊当好友列表；一个都没有时退化成手填 userId
    val friends = remember(conversations) {
        conversations.filter { it.type == 1 && !it.targetId.isNullOrBlank() }
    }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    LaunchedEffect(Unit) { vm.ensureConversations() }

    val imagePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(maxItems = 9)
    ) { uris ->
        if (uris.isNotEmpty()) vm.addImages(uris)
    }
    val videoPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        uri?.let { vm.addVideo(it) }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "发布动态",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = "关闭")
                }
            }

            OutlinedTextField(
                value = content,
                onValueChange = { content = it.take(500) },
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("这一刻的想法…") },
                minLines = 3,
                maxLines = 6,
                textStyle = MaterialTheme.typography.bodyMedium
            )
            Text(
                "${content.length}/500",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.secondary,
                modifier = Modifier.fillMaxWidth().padding(top = 2.dp)
            )

            // 附件：图最多 9 张，视频 1 个，二者互斥
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(onClick = {
                    imagePicker.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                    )
                }) { Text("选择图片") }
                OutlinedButton(onClick = {
                    videoPicker.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)
                    )
                }) { Text("选择视频") }
            }
            Text(
                "最多 9 张图片或 1 个视频，图片与视频不能混排",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.secondary,
                modifier = Modifier.padding(top = 4.dp)
            )

            if (picked.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    picked.forEachIndexed { index, p ->
                        Box(Modifier.size(72.dp)) {
                            if (p.video) {
                                Box(
                                    Modifier
                                        .fillMaxSize()
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(Color(0xFF2A2A2E)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(Icons.Default.PlayArrow, contentDescription = "视频", tint = Color.White)
                                }
                            } else {
                                AsyncImage(
                                    model = p.uri,
                                    contentDescription = "已选图片",
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(MaterialTheme.colorScheme.surfaceVariant)
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .size(20.dp)
                                    .background(Color.Black.copy(alpha = 0.55f), CircleShape)
                                    .clickable { vm.removePicked(index) },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    Icons.Default.Close,
                                    contentDescription = "移除",
                                    tint = Color.White,
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                        }
                    }
                }
            }

            HorizontalDivider(Modifier.padding(vertical = 12.dp))

            Text("谁可以看", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            listOf(
                1 to "公开（好友+配对）",
                2 to "仅好友",
                3 to "部分人可见",
                4 to "仅自己"
            ).forEach { (code, label) ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { visibility = code }
                        .padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(selected = visibility == code, onClick = { visibility = code })
                    Text(label, style = MaterialTheme.typography.bodyMedium)
                }
            }

            if (visibility == 3) {
                if (friends.isNotEmpty()) {
                    Text(
                        "选择可见的好友",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                    FlowRow(
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        friends.forEach { c ->
                            val uid = c.targetId ?: return@forEach
                            val selected = selectedIds.contains(uid)
                            FilterChip(
                                selected = selected,
                                onClick = {
                                    if (selected) selectedIds.remove(uid) else selectedIds.add(uid)
                                },
                                label = { Text(c.name.ifBlank { uid }) }
                            )
                        }
                    }
                } else {
                    // 拿不到好友列表：提示至少填一个 userId
                    Text(
                        "暂未取到好友列表，请至少填写一个好友 userId（逗号分隔）",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                    OutlinedTextField(
                        value = manualIds,
                        onValueChange = { manualIds = it },
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                        placeholder = { Text("好友 userId，多个用逗号分隔") },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodySmall
                    )
                }
            }

            Button(
                onClick = {
                    val ids = if (visibility == 3) {
                        if (friends.isNotEmpty()) {
                            selectedIds.toList()
                        } else {
                            manualIds.split(',', '，', ' ', '\n')
                                .map { it.trim() }
                                .filter { it.isNotEmpty() }
                        }
                    } else {
                        emptyList()
                    }
                    vm.publish(
                        content = content,
                        visibility = visibility,
                        visibleUserIds = ids
                    ) { onDismiss() }
                },
                enabled = !publishing,
                modifier = Modifier.fillMaxWidth().padding(top = 16.dp)
            ) {
                if (publishing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("发布中…")
                } else {
                    Text("发布")
                }
            }
        }
    }
}

/* ============================== 转发 / 删除 弹窗 ============================== */

@Composable
private fun ShareToConversationDialog(
    conversations: List<ConversationVO>,
    resolveAvatar: (String?) -> String?,
    onDismiss: () -> Unit,
    onPick: (String) -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("转发到会话") },
        text = {
            if (conversations.isEmpty()) {
                Text("暂无可转发会话")
            } else {
                Column(
                    modifier = Modifier
                        .heightIn(max = 360.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    conversations.forEach { c ->
                        val cid = c.conversationId ?: return@forEach
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onPick(cid) }
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Avatar(
                                url = resolveAvatar(c.avatar),
                                name = c.name.ifBlank { "会话" },
                                size = 36.dp
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                c.name.ifBlank { cid },
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

@Composable
private fun DeleteMomentDialog(onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("删除动态") },
        text = { Text("删除后不可恢复，确定删除这条动态吗？") },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text("删除", color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

/* ============================== 通用小部件 ============================== */

@Composable
private fun LoadMoreFooter(loading: Boolean, end: Boolean, endText: String) {
    Box(
        modifier = Modifier.fillMaxWidth().padding(vertical = 14.dp),
        contentAlignment = Alignment.Center
    ) {
        when {
            loading -> Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(6.dp))
                Text("加载中…", style = MaterialTheme.typography.labelSmall)
            }
            end -> Text(
                endText,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.secondary
            )
        }
    }
}

@Composable
private fun EmptyState(text: String, actionText: String? = null, onAction: (() -> Unit)? = null) {
    Column(
        modifier = Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.secondary
        )
        if (actionText != null && onAction != null) {
            TextButton(onClick = onAction, modifier = Modifier.padding(top = 8.dp)) {
                Text(actionText)
            }
        }
    }
}
