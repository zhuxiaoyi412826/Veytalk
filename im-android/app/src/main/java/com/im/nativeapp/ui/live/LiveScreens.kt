package com.im.nativeapp.ui.live

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import androidx.media3.common.MediaItem
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.im.nativeapp.core.network.LiveRoomVO
import com.im.nativeapp.core.network.VideoVO
import com.im.nativeapp.ui.components.Avatar

/**
 * 视频页：顶部标签栏 = 「直播」固定入口 + 后端 categories 返回的分类（后台可 CRUD，前端不硬编码）。
 * 选中「直播」展示直播间列表；选中任一分类展示该分类的视频信息流（B 站风格双列网格）。
 * 点视频卡片进全屏播放页，退出返回时停在原分类与原滚动位置。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LiveTab(
    onOpenRoom: (String) -> Unit = {},
    onOpenVideoPlayer: (VideoVO) -> Unit = {},
    uploadRequest: Int = 0,
    onUploadHandled: () -> Unit = {},
    vm: LiveViewModel = hiltViewModel()
) {
    val list by vm.list.collectAsStateWithLifecycle()
    val loading by vm.loading.collectAsStateWithLifecycle()
    val toast by vm.toast.collectAsStateWithLifecycle()
    val videos by vm.videos.collectAsStateWithLifecycle()
    val videoLoading by vm.videoLoading.collectAsStateWithLifecycle()
    val videoTotal by vm.videoTotal.collectAsStateWithLifecycle()
    val categories by vm.categories.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var selectedIndex by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(0) }
    // 标签：直播固定在首项，其余来自后台 categories；若后台也建了「直播」则去重，避免出现两个
    val tabs = remember(categories) { listOf("直播") + categories.filterNot { it == "直播" } }
    // 网格滚动位置：进播放页再返回时保持原位（Composable 未销毁，state 保留）
    val gridState = rememberLazyGridState()
    var uploadDialog by remember { mutableStateOf(false) }
    // 底部「+」直达上传：先系统选片，选完再进发布弹窗
    var seedDrafts by remember { mutableStateOf<List<VideoDraft>>(emptyList()) }
    // 顶部搜索：与抖音一致放在最左侧，输入即筛当前分类的视频
    var searchOpen by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    val searchFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    val shownVideos = remember(videos, query) {
        if (query.isBlank()) videos
        else videos.filter {
            it.title?.contains(query, true) == true || it.uploaderName?.contains(query, true) == true
        }
    }

    val quickVideoPicker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.PickMultipleVisualMedia(maxItems = 9)
    ) { uris ->
        if (uris.isNotEmpty()) {
            seedDrafts = uris.mapNotNull { videoDraftOf(context, it) }
            if (seedDrafts.isNotEmpty()) uploadDialog = true
        }
    }
    // 底部导航「+」触发：直接拉起系统视频选择器（抖音式一步到位）
    LaunchedEffect(uploadRequest) {
        if (uploadRequest > 0) {
            onUploadHandled()
            seedDrafts = emptyList()
            quickVideoPicker.launch(
                androidx.activity.result.PickVisualMediaRequest(
                    androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.VideoOnly
                )
            )
        }
    }

    LaunchedEffect(Unit) {
        vm.refreshList()
        vm.loadCategoriesIfNeeded()
    }
    // 切到非直播分类时拉取该分类视频；相同分类已有数据则不重复请求
    LaunchedEffect(selectedIndex) {
        if (selectedIndex in 1 until tabs.size) vm.selectCategory(tabs[selectedIndex])
    }
    LaunchedEffect(toast) {
        toast?.let {
            Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
            vm.consumeToast()
        }
    }
    // 搜索框展开后自动聚焦
    LaunchedEffect(searchOpen) {
        if (searchOpen) runCatching { searchFocus.requestFocus() }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // 顶部栏：最左侧搜索，其后紧凑标签（抖音式间距）
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, end = 10.dp, top = 6.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (searchOpen) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    placeholder = { Text("搜索视频", style = MaterialTheme.typography.labelMedium) },
                    leadingIcon = {
                        Icon(
                            Icons.Default.Search,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.size(16.dp)
                        )
                    },
                    trailingIcon = {
                        IconButton(onClick = { query = ""; searchOpen = false }) {
                            Icon(Icons.Default.Close, contentDescription = "关闭搜索", modifier = Modifier.size(16.dp))
                        }
                    },
                    textStyle = MaterialTheme.typography.labelMedium,
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier
                        .weight(1f)
                        .focusRequester(searchFocus)
                )
            } else {
                // 搜索框（收起态）：一个紧凑圆角胶囊，点击展开
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(16.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
                        .clickable {
                            // 搜索只作用于视频流：在「直播」页点搜索时先切到首个视频分类
                            if (selectedIndex == 0 && tabs.size > 1) selectedIndex = 1
                            searchOpen = true
                        }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Default.Search,
                        contentDescription = "搜索",
                        tint = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        "搜索",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.secondary
                    )
                }
                Spacer(Modifier.width(10.dp))
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    tabs.forEachIndexed { idx, title ->
                        VideoTabItem(
                            title = title,
                            selected = selectedIndex == idx,
                            onClick = { selectedIndex = idx }
                        )
                    }
                }
            }
        }

        if (selectedIndex == 0) {
            if (loading && list.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            } else if (list.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("暂无直播，去 PC 端开一场吧", color = MaterialTheme.colorScheme.secondary)
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp)
                ) {
                    items(list, key = { it.id ?: it.hashCode().toString() }) { room ->
                        val roomId = room.id
                        if (roomId != null) {
                            LiveRoomCard(room = room, onClick = { onOpenRoom(roomId) })
                        }
                    }
                }
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "共 $videoTotal 个视频",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.secondary,
                    modifier = Modifier.weight(1f)
                )
            }
                if (videoLoading && shownVideos.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                } else if (shownVideos.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            if (query.isNotBlank()) "没有找到相关视频" else "该分类下还没有视频",
                            color = MaterialTheme.colorScheme.secondary
                        )
                    }
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(2),
                        state = gridState,
                        modifier = Modifier.fillMaxSize(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        items(shownVideos, key = { it.id ?: it.hashCode().toString() }) { video ->
                            VideoGridCard(
                                video = video,
                                coverUrl = vm.mediaUrl(video.coverUrl),
                                onClick = { vm.reportPlay(video); onOpenVideoPlayer(video) },
                                onDelete = if (video.mine == true) ({ vm.deleteVideo(video) }) else null
                            )
                        }
                    }
                }
            }
        }

    if (uploadDialog) {
        VideoUploadDialog(
            initialDrafts = seedDrafts,
            onDismiss = {
                uploadDialog = false
                seedDrafts = emptyList()
            },
            onPublish = { drafts, onAllDone ->
                // 批量顺序发布，全部完成后关闭对话框（对话框内已显示「发布中…」）
                vm.uploadVideos(
                    drafts,
                    onProgress = { _, _ -> },
                    onAllDone = { _, _ -> onAllDone() }
                )
            }
        )
    }
}

/** 顶部标签项：文字 + 选中下划线，横向内边距压小（对齐抖音的紧凑间距） */
@Composable
private fun VideoTabItem(title: String, selected: Boolean, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            title,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.secondary,
            maxLines = 1
        )
        Spacer(Modifier.height(2.dp))
        Box(
            Modifier
                .width(16.dp)
                .height(2.dp)
                .clip(RoundedCornerShape(1.dp))
                .background(if (selected) MaterialTheme.colorScheme.primary else Color.Transparent)
        )
    }
}

/** 从相册选中的 uri 构造发布草稿：标题默认取文件名（去扩展名） */
private fun videoDraftOf(context: android.content.Context, uri: android.net.Uri): VideoDraft? {
    val name = runCatching {
        context.contentResolver.query(uri, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && c.moveToFirst()) c.getString(idx) else null
        }
    }.getOrNull()
    val title = (name ?: "video").replace(Regex("\\.[^.]+$"), "").take(60)
    return VideoDraft(uri, title, null)
}

/** B 站风格双列视频卡片：封面（播放数/时长角标） + 标题两行 + UP 主 */
@Composable
private fun VideoGridCard(
    video: VideoVO,
    coverUrl: String,
    onClick: () -> Unit,
    onDelete: (() -> Unit)? = null
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(4f / 3f)
                .clip(RoundedCornerShape(8.dp))
                .background(Color(0xFF1B1B1F))
        ) {
            if (coverUrl.isNotEmpty()) {
                AsyncImage(
                    model = coverUrl,
                    contentDescription = video.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Icon(
                    Icons.Default.Videocam,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.4f),
                    modifier = Modifier.align(Alignment.Center).size(30.dp)
                )
            }
            // 播放数（左下角）
            Text(
                formatPlayCount(video.playCount ?: 0),
                color = Color.White,
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(6.dp)
                    .background(Color.Black.copy(alpha = 0.5f), RoundedCornerShape(4.dp))
                    .padding(horizontal = 4.dp)
            )
            // 时长（右下角）
            video.duration?.let { dur ->
                val m = dur / 60
                val s = dur % 60
                Text(
                    "%d:%02d".format(m, s),
                    color = Color.White,
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(6.dp)
                        .background(Color.Black.copy(alpha = 0.5f), RoundedCornerShape(4.dp))
                        .padding(horizontal = 4.dp)
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            video.title ?: "未命名视频",
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(3.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Avatar(
                url = video.uploaderAvatar,
                name = video.uploaderName ?: "?",
                size = 16.dp
            )
            Spacer(Modifier.width(4.dp))
            Text(
                video.uploaderName ?: "",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.secondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            if (onDelete != null) {
                Text(
                    "删除",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .clickable(onClick = onDelete)
                        .padding(horizontal = 4.dp, vertical = 1.dp)
                )
            }
        }
    }
}

/** 播放数展示：≥10000 显示 x.x 万，否则原值 */
private fun formatPlayCount(count: Int): String = when {
    count >= 10000 -> "%.1f万".format(count / 10000.0)
    else -> count.toString()
}

@Composable
private fun VideoCard(
    video: VideoVO,
    coverUrl: String,
    onClick: () -> Unit,
    onDelete: (() -> Unit)?
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        tonalElevation = 1.dp,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick)
    ) {
        Column {
            Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(Color(0xFF1B1B1F))) {
                if (coverUrl.isNotEmpty()) {
                    AsyncImage(
                        model = coverUrl,
                        contentDescription = video.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Icon(
                        Icons.Default.Videocam,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.4f),
                        modifier = Modifier.align(Alignment.Center).size(34.dp)
                    )
                }
                Text(
                    "▶ ${video.playCount ?: 0}",
                    color = Color.White,
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(8.dp)
                        .background(Color.Black.copy(alpha = 0.5f), RoundedCornerShape(4.dp))
                        .padding(horizontal = 4.dp)
                )
                video.duration?.let { dur ->
                    val m = dur / 60
                    val s = dur % 60
                    Text(
                        "%d:%02d".format(m, s),
                        color = Color.White,
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(8.dp)
                            .background(Color.Black.copy(alpha = 0.5f), RoundedCornerShape(4.dp))
                            .padding(horizontal = 4.dp)
                    )
                }
                if (onDelete != null) {
                    Text(
                        "删除",
                        color = Color.White,
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(8.dp)
                            .background(Color(0xFFE5484D), RoundedCornerShape(4.dp))
                            .clickable(onClick = onDelete)
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }
            Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        video.title ?: "未命名视频",
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        video.uploaderName ?: "",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.secondary,
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}


@Composable
private fun VideoUploadDialog(
    onDismiss: () -> Unit,
    onPublish: (List<VideoDraft>, onAllDone: () -> Unit) -> Unit,
    initialDrafts: List<VideoDraft> = emptyList()
) {
    val context = LocalContext.current
    val drafts = remember {
        mutableStateListOf<VideoDraft>().apply { addAll(initialDrafts.take(9)) }
    }
    var pendingCoverIndex by remember { mutableStateOf<Int?>(null) }
    var uploading by remember { mutableStateOf(false) }

    // 视频多选：一次最多 9 个，仅视频（Photo Picker）
    val videoPicker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.PickMultipleVisualMedia(maxItems = 9)
    ) { uris ->
        uris.forEach { uri ->
            if (drafts.size >= 9) return@forEach
            if (drafts.any { it.uri == uri }) return@forEach
            videoDraftOf(context, uri)?.let { drafts.add(it) }
        }
    }
    val coverPicker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.GetContent()
    ) { uri ->
        val idx = pendingCoverIndex
        if (uri != null && idx != null && idx in drafts.indices) {
            drafts[idx] = drafts[idx].copy(coverUri = uri)
        }
        pendingCoverIndex = null
    }

    AlertDialog(
        onDismissRequest = { if (!uploading) onDismiss() },
        title = { Text("上传视频（最多 9 个）") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "已选 ${drafts.size}/9",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.secondary
                )
                OutlinedButton(
                    onClick = {
                        videoPicker.launch(
                            androidx.activity.result.PickVisualMediaRequest(
                                androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.VideoOnly
                            )
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = drafts.size < 9
                ) { Text("添加视频") }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    drafts.forEachIndexed { index, draft ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = draft.title,
                                onValueChange = { t ->
                                    if (t.length <= 60 && index in drafts.indices) {
                                        drafts[index] = drafts[index].copy(title = t)
                                    }
                                },
                                label = { Text("标题 ${index + 1}") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedButton(onClick = { pendingCoverIndex = index; coverPicker.launch("image/*") }) {
                                Text(if (draft.coverUri != null) "封面✓" else "封面")
                            }
                            TextButton(onClick = { if (index in drafts.indices) drafts.removeAt(index) }) {
                                Text("移除")
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = drafts.isNotEmpty() && !uploading,
                onClick = {
                    uploading = true
                    onPublish(drafts.toList()) { uploading = false; onDismiss() }
                }
            ) { Text(if (uploading) "发布中…" else "发布 ${drafts.size} 个") }
        },
        dismissButton = {
            TextButton(onClick = { if (!uploading) onDismiss() }) { Text("取消") }
        }
    )
}

@Composable
private fun LiveRoomCard(room: LiveRoomVO, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        tonalElevation = 1.dp,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick)
    ) {
        Column {
            Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f)) {
                AsyncImage(
                    model = room.cover,
                    contentDescription = room.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
                Surface(
                    color = if ((room.status ?: 0) == 1) Color(0xFFE5484D) else MaterialTheme.colorScheme.surfaceVariant,
                    contentColor = Color.White,
                    shape = RoundedCornerShape(4.dp),
                    modifier = Modifier.align(Alignment.TopStart).padding(8.dp)
                ) {
                    Text(
                        if ((room.status ?: 0) == 1) "直播中" else "已结束",
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        style = MaterialTheme.typography.labelSmall
                    )
                }
                Text(
                    "${room.onlineCount ?: 0} 人在看",
                    color = Color.White,
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp)
                )
            }
            Row(
                modifier = Modifier.padding(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Avatar(url = room.anchorAvatar, name = room.anchorName ?: "主", size = 36.dp)
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        room.title ?: "未命名直播",
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        "${room.anchorName ?: ""} · 累计 ${room.viewerTotal ?: 0} 次观看",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.secondary,
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

/**
 * 直播间：Media3 播放器 + 弹幕收发 + 密码/付费解锁。
 * playUrl 是已签名 m3u8，进房现取现用；弹幕走独立 danmakuWs。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LiveRoomScreen(
    roomId: String,
    onBack: () -> Unit,
    vm: LiveViewModel = hiltViewModel()
) {
    val room by vm.room.collectAsStateWithLifecycle()
    val danmaku by vm.danmaku.collectAsStateWithLifecycle()
    val online by vm.online.collectAsStateWithLifecycle()
    val ended by vm.ended.collectAsStateWithLifecycle()
    val toast by vm.toast.collectAsStateWithLifecycle()
    val context = LocalContext.current

    var input by remember { mutableStateOf("") }

    LaunchedEffect(roomId) { vm.enterRoom(roomId) }
    LaunchedEffect(toast) {
        toast?.let {
            Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
            vm.consumeToast()
        }
    }

    // 播放器生命周期与界面绑定；playUrl 就位才建 MediaItem（签名地址不能缓存复用）
    // 鉴权数据源 + HLS 支持：直播/回放是 m3u8，回放地址同样需要 satoken 头
    val player = remember {
        val dsFactory = OkHttpDataSource.Factory(vm.authedHttpClient())
        ExoPlayer.Builder(context)
            .setMediaSourceFactory(DefaultMediaSourceFactory(context).setDataSourceFactory(dsFactory))
            .build().apply { playWhenReady = true }
    }
    val playUrl = room?.playUrl
    LaunchedEffect(playUrl) {
        // playUrl 是后端下发的相对路径（/hls/...），必须按当前环境拼成合法流地址（见 SessionStore.mediaBase）
        val src = vm.resolvePlayUrl(playUrl)
        if (!src.isNullOrEmpty()) {
            player.setMediaItem(MediaItem.fromUri(src))
            player.prepare()
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            player.release()
            vm.leaveRoom()
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        Column(Modifier.fillMaxSize()) {
            // 顶部信息条
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xEE141414))
                    .padding(horizontal = 4.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回", tint = Color.White)
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        room?.title ?: "直播间",
                        color = Color.White,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        "${room?.anchorName ?: ""} · $online 人在看",
                        color = Color.White.copy(alpha = 0.7f),
                        style = MaterialTheme.typography.labelSmall
                    )
                }
            }

            // 视频区 16:9
            Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(Color.Black)) {
                if (!playUrl.isNullOrEmpty()) {
                    AndroidView(
                        factory = { ctx ->
                            android.view.SurfaceView(ctx).also { player.setVideoSurfaceView(it) }
                        },
                        modifier = Modifier.fillMaxSize(),
                        update = { view -> player.setVideoSurfaceView(view as android.view.SurfaceView) }
                    )
                } else {
                    Column(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            when {
                                ended -> "直播已结束"
                                room?.gate?.type == "password" -> "密码直播，解锁后观看"
                                room?.gate?.type == "paid" -> "付费直播，解锁后观看"
                                room == null -> "加载中…"
                                else -> "主播离线"
                            },
                            color = Color.White.copy(alpha = 0.85f)
                        )
                        if (room?.gate?.type == "paid") {
                            Spacer(Modifier.height(8.dp))
                            Button(onClick = { vm.pay() }) {
                                Text("支付 ${room?.gate?.price ?: 0} 积分解锁")
                            }
                        }
                    }
                }
            }

            // 弹幕列表（最新在底部）
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                items(danmaku, key = { it.key }) { item ->
                    DanmakuRow(item)
                }
            }

            // 弹幕输入 + 点赞
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xEE141414))
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = input,
                    onValueChange = { if (it.length <= 50) input = it },
                    placeholder = { Text("发个弹幕…", color = Color.White.copy(alpha = 0.4f)) },
                    textStyle = MaterialTheme.typography.bodyMedium.copy(color = Color.White),
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(20.dp),
                    singleLine = true
                )
                IconButton(onClick = {
                    vm.sendDanmaku(input)
                    input = ""
                }) {
                    Icon(Icons.AutoMirrored.Filled.Send, "发送", tint = Color.White)
                }
                IconButton(onClick = { vm.sendLike() }) {
                    Icon(Icons.Default.Favorite, "点赞", tint = Color(0xFFE5484D))
                }
            }
        }
    }

    // 密码解锁弹窗
    if (room?.gate?.type == "password" && room?.unlocked != true && room?.mine != true) {
        PasswordUnlockDialog(
            error = room?.playUrl.isNullOrEmpty(),
            onConfirm = { vm.unlock(it) },
            onDismiss = onBack
        )
    }
}

@Composable
private fun PasswordUnlockDialog(onConfirm: (String) -> Unit, onDismiss: () -> Unit, error: Boolean) {
    var pwd by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("密码直播") },
        text = {
            Column {
                Text("请输入房间密码后观看")
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = pwd,
                    onValueChange = { pwd = it },
                    placeholder = { Text("房间密码") },
                    singleLine = true
                )
                if (error && pwd.isNotEmpty()) {
                    Spacer(Modifier.height(4.dp))
                    Text("密码不正确或已失效", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { if (pwd.isNotEmpty()) onConfirm(pwd) }) { Text("解锁") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("离开") }
        }
    )
}

@Composable
private fun DanmakuRow(item: LiveViewModel.DanmakuItem) {
    when (item.type) {
        "danmaku" -> Row(verticalAlignment = Alignment.CenterVertically) {
            Avatar(url = item.avatar, name = item.nickname ?: "观", size = 22.dp)
            Spacer(Modifier.width(6.dp))
            Text(
                "${item.nickname ?: "观众"}：",
                color = Color(0xFF9FD5FF),
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium
            )
            Text(item.content ?: "", color = Color.White, style = MaterialTheme.typography.bodySmall)
        }
        "ended" -> Text(
            item.content ?: "直播已结束",
            color = Color(0xFFFFC66D),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(vertical = 4.dp)
        )
        else -> Text(
            item.content ?: "",
            color = Color.White.copy(alpha = 0.55f),
            style = MaterialTheme.typography.labelSmall
        )
    }
}
