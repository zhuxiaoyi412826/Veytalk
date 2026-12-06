package com.im.nativeapp.ui.profile

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import coil.compose.AsyncImage
import com.im.nativeapp.core.config.SessionStore
import com.im.nativeapp.core.network.MessageVO
import com.im.nativeapp.data.AuthRepository
import com.im.nativeapp.data.MessageRepository
import com.im.nativeapp.ui.components.Avatar
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import android.widget.Toast
import javax.inject.Inject

@HiltViewModel
class ProfileViewModel @Inject constructor(
    private val auth: AuthRepository,
    private val session: SessionStore
) : ViewModel() {
    val user = auth.currentUser
    fun resolveUrl(path: String?): String? = session.resolveUrl(path)
}

/**
 * 「我」页（对齐微信）：资料卡 + 设置入口。
 * 所有具体设置在独立的 Settings 页里，按微信的分组列表组织。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfileTab(
    onOpenSettings: () -> Unit = {},
    onOpenProfile: () -> Unit = {},
    onOpenFavorites: () -> Unit = {},
    onOpenAi: () -> Unit = {},
    // 远控与开播：控制端、被控端、手机开播三个入口都收在「我的」
    onOpenRemote: () -> Unit = {},
    onOpenRemoteAgent: () -> Unit = {},
    onOpenGoLive: () -> Unit = {},
    vm: ProfileViewModel = hiltViewModel()
) {
    val user by vm.user.collectAsStateWithLifecycle()
    var aboutDialog by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val versionName = remember {
        runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull() ?: "1.0"
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier.fillMaxSize().padding(top = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.surface
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onOpenProfile)
                        .padding(horizontal = 16.dp, vertical = 18.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Avatar(
                        url = vm.resolveUrl(user.avatar),
                        name = user.nickname.ifEmpty { user.username },
                        size = 58.dp
                    )
                    Spacer(Modifier.width(14.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            user.nickname.ifEmpty { user.username },
                            style = MaterialTheme.typography.titleLarge
                        )
                        Text(
                            "@${user.username}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.secondary
                        )
                    }
                    Text("›", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.secondary)
                }
            }

            Card(modifier = Modifier.fillMaxWidth()) {
                Column {
                    ProfileRow("AI", onClick = onOpenAi)
                    HorizontalDivider()
                    ProfileRow("远程控制", onClick = onOpenRemote)
                    HorizontalDivider()
                    ProfileRow("远程协助（被控）", onClick = onOpenRemoteAgent)
                    HorizontalDivider()
                    ProfileRow("手机开播", onClick = onOpenGoLive)
                    HorizontalDivider()
                    ProfileRow("收藏", onClick = onOpenFavorites)
                    HorizontalDivider()
                    ProfileRow("设置", onClick = onOpenSettings)
                    HorizontalDivider()
                    ProfileRow("关于 IM", onClick = { aboutDialog = true })
                    HorizontalDivider()
                    // 开发调试：开启后全局右上角实时显示日志，结束后询问是否导出
                    ProfileRow("开发调试", onClick = {
                        if (com.im.nativeapp.core.log.AppLog.running.value) {
                            android.widget.Toast.makeText(context, "调试日志正在运行，右上角点「结束」可停止", android.widget.Toast.LENGTH_SHORT).show()
                        } else {
                            com.im.nativeapp.core.log.AppLog.start()
                            android.widget.Toast.makeText(context, "已开启，右上角实时显示日志", android.widget.Toast.LENGTH_SHORT).show()
                        }
                    })
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }

    if (aboutDialog) {
        AlertDialog(
            onDismissRequest = { aboutDialog = false },
            title = { Text("关于 IM") },
            text = {
                Text("版本 $versionName\n局域网即时通讯 · 文件传输 · 音视频通话")
            },
            confirmButton = { TextButton(onClick = { aboutDialog = false }) { Text("知道了") } }
        )
    }
}

/** 设置列表行（微信风：白底、16dp 左右内边距、右侧箭头） */
@Composable
private fun ProfileRow(title: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Text("›", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.secondary)
    }
}

// ============================== 我的收藏 ==============================

@HiltViewModel
class FavoritesViewModel @Inject constructor(
    private val messages: MessageRepository,
    private val session: SessionStore
) : ViewModel() {
    private val _items = MutableStateFlow<List<MessageVO>>(emptyList())
    val items: StateFlow<List<MessageVO>> = _items

    private val _loading = MutableStateFlow(false)
    val loading: StateFlow<Boolean> = _loading

    private val _toast = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val toast: SharedFlow<String> = _toast

    /** 当前已加载到第几页 */
    private var page = 1
    private val _hasMore = MutableStateFlow(true)
    val hasMore: StateFlow<Boolean> = _hasMore
    private val _loadingMore = MutableStateFlow(false)
    val loadingMore: StateFlow<Boolean> = _loadingMore

    private var loaded = false

    /** 收藏接口不返回总数，用「本页条数 == 页大小」判断是否还有下一页 */
    private val pageSize = 20L

    fun load() {
        if (loaded) return
        loaded = true
        viewModelScope.launch {
            _loading.value = true
            messages.favorites(conversationId = null, current = 1, size = pageSize)
                .onSuccess {
                    page = 1
                    _items.value = it
                    _hasMore.value = it.size >= pageSize
                }
                .onFailure { e -> _toast.tryEmit(e.message ?: "加载收藏失败") }
            _loading.value = false
        }
    }

    /** 上拉加载下一页：按 messageId 去重后追加 */
    fun loadMore() {
        if (_loading.value || _loadingMore.value || !_hasMore.value) return
        viewModelScope.launch {
            _loadingMore.value = true
            val next = page + 1
            messages.favorites(conversationId = null, current = next.toLong(), size = pageSize)
                .onSuccess { list ->
                    page = next
                    val seen = _items.value.mapNotNull { it.messageId }.toHashSet()
                    _items.value = _items.value + list.filter { m ->
                        val mid = m.messageId
                        mid == null || seen.add(mid)
                    }
                    _hasMore.value = list.size >= pageSize
                }
                .onFailure { e -> _toast.tryEmit(e.message ?: "加载更多失败") }
            _loadingMore.value = false
        }
    }

    fun remove(msg: MessageVO) {
        val mid = msg.messageId ?: return
        viewModelScope.launch {
            messages.markFavorite(msg.conversationId ?: "", mid, false)
                .onSuccess {
                    _items.value = _items.value.filterNot { it.messageId == mid }
                    _toast.tryEmit("已取消收藏")
                }
                .onFailure { e -> _toast.tryEmit(e.message ?: "操作失败") }
        }
    }

    fun resolveUrl(path: String?): String? = session.resolveUrl(path)

    /** 一行摘要：文本直接展示，图片/视频/文件/语音给类型占位 */
    fun summary(msg: MessageVO): String = when (msg.msgType) {
        1 -> msg.content ?: ""
        2 -> "[图片]"
        3 -> if (msg.extra?.contentType?.startsWith("video/") == true) "[视频] ${msg.extra?.fileName ?: ""}" else "[文件] ${msg.extra?.fileName ?: ""}"
        4 -> "[语音] ${msg.extra?.duration ?: 0}″"
        else -> msg.content ?: "[消息]"
    }
}

/** 收藏列表页：用户维度私有，可逐条取消收藏 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FavoritesScreen(onBack: () -> Unit, vm: FavoritesViewModel = hiltViewModel()) {
    val items by vm.items.collectAsStateWithLifecycle()
    val loading by vm.loading.collectAsStateWithLifecycle()
    val hasMore by vm.hasMore.collectAsStateWithLifecycle()
    val loadingMore by vm.loadingMore.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    val context = LocalContext.current

    LaunchedEffect(Unit) { vm.load() }
    LaunchedEffect(Unit) {
        vm.toast.collect { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() }
    }

    // 滚到倒数第 3 项附近时预加载下一页（参考 ChatScreen 的历史加载写法）
    LaunchedEffect(listState, hasMore) {
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index }
            .collect { lastIndex ->
                if (hasMore && lastIndex != null && lastIndex >= listState.layoutInfo.totalItemsCount - 3) {
                    vm.loadMore()
                }
            }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                title = { Text("我的收藏") }
            )
        }
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            when {
                loading && items.isEmpty() -> CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                items.isEmpty() -> Text(
                    "还没有收藏内容\n长按图片或文字消息即可收藏",
                    modifier = Modifier.align(Alignment.Center),
                    color = MaterialTheme.colorScheme.secondary,
                    style = MaterialTheme.typography.bodyMedium
                )
                else -> LazyColumn(modifier = Modifier.fillMaxSize(), state = listState) {
                    items(items, key = { it.messageId ?: it.hashCode().toString() }) { msg ->
                        FavoriteRow(msg, vm)
                        HorizontalDivider()
                    }
                    if (loadingMore) {
                        item {
                            Box(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FavoriteRow(msg: MessageVO, vm: FavoritesViewModel) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (msg.msgType == 2) {
            AsyncImage(
                model = vm.resolveUrl(msg.extra?.fileUrl),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(44.dp).clip(RoundedCornerShape(6.dp))
            )
            Spacer(Modifier.width(10.dp))
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                vm.summary(msg),
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                buildString {
                    if (!msg.fromNickname.isNullOrBlank()) append("${msg.fromNickname} · ")
                    append(msg.sendTime ?: "")
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.secondary
            )
        }
        TextButton(onClick = { vm.remove(msg) }) { Text("取消收藏") }
    }
}
