package com.im.nativeapp.ui.dating

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.im.nativeapp.core.network.DatingCardDTO
import com.im.nativeapp.core.network.DatingDictVO
import com.im.nativeapp.core.network.DatingProfileVO
import com.im.nativeapp.core.network.IcebreakerItem
import com.im.nativeapp.core.network.IcebreakerSuggestVO
import com.im.nativeapp.core.network.IntimacyVO
import com.im.nativeapp.core.network.MatchLikeVO
import com.im.nativeapp.core.network.MatchPairVO
import com.im.nativeapp.core.network.NearbyPeerVO
import com.im.nativeapp.core.network.PreferenceRequest
import com.im.nativeapp.core.network.PreferenceVO
import com.im.nativeapp.core.network.TagVO
import com.im.nativeapp.core.network.UserPhotoVO
import com.im.nativeapp.core.network.VisitorVO
import com.im.nativeapp.data.MatchSuccessEvent
import com.im.nativeapp.ui.components.Avatar
import com.im.nativeapp.ui.components.formatImTime
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** 顶部 5 个紧凑标签（不用 ScrollableTabRow 的大间距） */
private val DATING_TABS = listOf("推荐", "附近", "喜欢我的", "配对", "访客")

// ============================== 交友主页 ==============================

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DatingHomeScreen(
    onBack: () -> Unit,
    onOpenPeer: (String) -> Unit,
    onOpenChat: (String) -> Unit,
    onOpenPreferences: () -> Unit,
    onOpenMoments: () -> Unit,
    onOpenMyProfile: () -> Unit,
    /** 作为底部一级 Tab 时不显示返回箭头 */
    showBack: Boolean = true,
    vm: MatchViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    var tab by rememberSaveable { mutableStateOf(0) }
    val canLike by vm.canLike.collectAsStateWithLifecycle()
    val matchEvent by vm.matchDialog.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        vm.toast.collect { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() }
    }
    LaunchedEffect(tab) {
        when (tab) {
            0 -> vm.ensureDeck()
            1 -> Unit // 附近页自己负责定位与拉取
            2 -> vm.ensureLikes()
            3 -> vm.ensurePairs()
            4 -> vm.ensureVisits()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("交友") },
                // 作为一级 Tab 时外层 Scaffold 已经让过状态栏，这里不再重复加内边距，
                // 否则标题上方会多出一条与状态栏等高的空白
                windowInsets = if (showBack) TopAppBarDefaults.windowInsets else WindowInsets(0, 0, 0, 0),
                navigationIcon = {
                    if (showBack) {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                        }
                    }
                },
                actions = {
                    IconButton(onClick = onOpenMoments) {
                        Icon(Icons.Default.PhotoLibrary, contentDescription = "动态")
                    }
                    IconButton(onClick = onOpenPreferences) {
                        Icon(Icons.Default.Tune, contentDescription = "筛选/偏好")
                    }
                    IconButton(onClick = onOpenMyProfile) {
                        Icon(Icons.Default.Person, contentDescription = "我的资料")
                    }
                }
            )
        }
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            CompactTabs(selected = tab, onSelect = { tab = it })
            HorizontalDivider()
            Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
                when (tab) {
                    0 -> DeckPanel(vm = vm, canLike = canLike, onOpenPeer = onOpenPeer)
                    1 -> NearbyPanel(vm = vm, canLike = canLike, onOpenPeer = onOpenPeer, onOpenChat = onOpenChat)
                    2 -> LikesPanel(vm = vm, canLike = canLike, onOpenPeer = onOpenPeer, onOpenChat = onOpenChat)
                    3 -> PairsPanel(vm = vm, canLike = canLike, onOpenPeer = onOpenPeer, onOpenChat = onOpenChat)
                    else -> VisitsPanel(vm = vm, canLike = canLike, onOpenPeer = onOpenPeer, onOpenChat = onOpenChat)
                }
            }
        }
    }

    MatchSuccessDialog(
        event = matchEvent,
        onDismiss = { vm.dismissMatchDialog() },
        onOpenChat = { cid ->
            vm.dismissMatchDialog()
            onOpenChat(cid)
        }
    )
}

@Composable
private fun CompactTabs(selected: Int, onSelect: (Int) -> Unit) {
    Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 2.dp)) {
        DATING_TABS.forEachIndexed { index, label ->
            val active = index == selected
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { onSelect(index) }
                    .padding(vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = label,
                    fontSize = 14.sp,
                    maxLines = 1,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(3.dp))
                Box(
                    modifier = Modifier
                        .height(2.dp)
                        .width(if (active) 18.dp else 0.dp)
                        .background(
                            if (active) MaterialTheme.colorScheme.primary else Color.Transparent,
                            CircleShape
                        )
                )
            }
        }
    }
}

/** 配对成功弹层：HTTP matched=true 与 WS 被动推送共用；只展示一种形态 */
@Composable
private fun MatchSuccessDialog(
    event: MatchSuccessEvent?,
    onDismiss: () -> Unit,
    onOpenChat: (String) -> Unit
) {
    if (event == null) return
    val conversationId = event.conversationId
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("配对成功") },
        text = {
            Text(
                "你和 ${event.nickname.ifBlank { "TA" }} 互相喜欢了，聊两句吧。",
                style = MaterialTheme.typography.bodyMedium
            )
        },
        confirmButton = {
            if (!conversationId.isNullOrBlank()) {
                Button(onClick = { onOpenChat(conversationId) }) { Text("去聊天") }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("继续刷") }
        }
    )
}

@Composable
private fun LoadingBox(modifier: Modifier = Modifier) {
    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        CircularProgressIndicator()
    }
}

@Composable
private fun CenterHint(
    text: String,
    actionText: String? = null,
    onAction: (() -> Unit)? = null
) {
    Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            if (actionText != null && onAction != null) {
                OutlinedButton(onClick = onAction) { Text(actionText) }
            }
        }
    }
}

// ============================== 推荐：卡片堆叠 + 拖动 ==============================

@Composable
private fun DeckPanel(
    vm: MatchViewModel,
    canLike: Boolean,
    onOpenPeer: (String) -> Unit
) {
    val cards by vm.deck.collectAsStateWithLifecycle()
    val loading by vm.deckLoading.collectAsStateWithLifecycle()
    val exhausted by vm.deckExhausted.collectAsStateWithLifecycle()
    val top = cards.firstOrNull()

    // 剩余 ≤3 张自动补一批；长度 < size 也可能还有，继续拉
    LaunchedEffect(cards.size, loading, exhausted) {
        if (cards.isNotEmpty() && cards.size <= 3 && !loading && !exhausted) vm.loadMoreDeck()
    }

    Column(modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
            when {
                top == null && loading -> LoadingBox()
                top == null && exhausted -> CenterHint("暂时没有更多推荐", "重新刷新", vm::refreshDeck)
                top == null -> CenterHint("正在为你找人…", "重新刷新", vm::refreshDeck)
                else -> {
                    // 下一张：垫在下面，做出堆叠层次
                    cards.getOrNull(1)?.let { next ->
                        CardFace(
                            card = next,
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(top = 12.dp, start = 10.dp, end = 10.dp),
                            resolveUrl = vm::mediaUrl
                        )
                    }
                    SwipeCard(
                        card = top,
                        canLike = canLike,
                        resolveUrl = vm::mediaUrl,
                        onSwipe = { card, action -> vm.swipe(card, action, 1) },
                        onOpenPeer = onOpenPeer
                    )
                }
            }
            if (loading && top != null) {
                CircularProgressIndicator(
                    modifier = Modifier.align(Alignment.TopCenter).padding(top = 8.dp).size(20.dp),
                    strokeWidth = 2.dp
                )
            }
        }
        if (top != null) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(40.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (canLike) {
                    // 跳过：圆形按钮
                    Box(
                        modifier = Modifier
                            .size(56.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .clickable { vm.swipe(top, 2, 1) },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Default.Close,
                            contentDescription = "跳过",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(26.dp)
                        )
                    }
                    // 喜欢：圆形按钮
                    Box(
                        modifier = Modifier
                            .size(56.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary)
                            .clickable { vm.swipe(top, 1, 1) },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Default.Favorite,
                            contentDescription = "喜欢",
                            tint = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(26.dp)
                        )
                    }
                } else {
                    Text(
                        "当前账号没有喜欢权限",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth(),
                        textAlign = TextAlign.Center
                    )
                }
            }
        } else {
            Spacer(Modifier.height(8.dp))
        }
    }
}

/**
 * 可拖动的顶卡：拖动跟手，松手超过阈值飞卡并回调 [onSwipe]（1 喜欢 / 2 跳过），否则回弹。
 * 点击卡片空白处进他人主页。
 */
@Composable
private fun SwipeCard(
    card: DatingCardDTO,
    canLike: Boolean,
    resolveUrl: (String?) -> String?,
    onSwipe: (DatingCardDTO, Int) -> Unit,
    onOpenPeer: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val screenWidth = LocalConfiguration.current.screenWidthDp.dp
    val threshold = with(density) { 110.dp.toPx() }
    val flyAway = with(density) { (screenWidth + 220.dp).toPx() }
    val offsetX = remember(card.userId) { Animatable(0f) }
    var flying by remember(card.userId) { mutableStateOf(false) }

    // 回弹
    fun springBack() {
        if (flying) return
        flying = true
        scope.launch {
            offsetX.animateTo(0f, animationSpec = tween(180))
            flying = false
        }
    }

    // 飞卡：动画结束后再通知 ViewModel 真正发请求
    fun flyAwayTo(target: Float, action: Int) {
        if (flying) return
        flying = true
        scope.launch {
            offsetX.animateTo(target, animationSpec = tween(220))
            onSwipe(card, action)
            flying = false
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .offset { IntOffset(offsetX.value.roundToInt(), 0) }
            .graphicsLayer { rotationZ = offsetX.value / 70f }
            .pointerInput(card.userId, canLike) {
                detectDragGestures(
                    onDragEnd = {
                        if (!canLike) {
                            springBack()
                        } else {
                            when {
                                offsetX.value > threshold -> flyAwayTo(flyAway, 1)
                                offsetX.value < -threshold -> flyAwayTo(-flyAway, 2)
                                else -> springBack()
                            }
                        }
                    },
                    onDragCancel = { springBack() },
                    onDrag = { change, amount ->
                        change.consume()
                        if (!flying) {
                            scope.launch { offsetX.snapTo(offsetX.value + amount.x) }
                        }
                    }
                )
            }
    ) {
        CardFace(card = card, modifier = Modifier.fillMaxSize(), resolveUrl = resolveUrl)
        // 整卡点击进主页；拖动由外层 pointerInput 处理，点击不会吞掉拖动
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clickable { if (card.userId.isNotBlank()) onOpenPeer(card.userId) }
        )
        // 拖动方向提示
        if (!flying && offsetX.value > 24f) {
            DragBadge("喜欢", Color(0xFF2E7D32), Modifier.align(Alignment.TopStart).padding(18.dp))
        } else if (!flying && offsetX.value < -24f) {
            DragBadge("跳过", Color(0xFFC62828), Modifier.align(Alignment.TopEnd).padding(18.dp))
        }
    }
}

@Composable
private fun DragBadge(text: String, color: Color, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(color.copy(alpha = 0.85f))
            .padding(horizontal = 10.dp, vertical = 4.dp)
    ) {
        Text(text, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
    }
}

/** 统一卡面：封面 / 昵称 / 年龄 / 城市 / 距离 / 学历 / 职业 / 标签 / 推荐理由 / 在线点 */
@Composable
private fun CardFace(
    card: DatingCardDTO,
    modifier: Modifier = Modifier,
    resolveUrl: (String?) -> String?
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(18.dp),
        tonalElevation = 2.dp,
        shadowElevation = 4.dp
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
                val image = resolveUrl(card.coverUrl) ?: resolveUrl(card.avatar)
                if (!image.isNullOrBlank()) {
                    AsyncImage(
                        model = image,
                        contentDescription = card.nickname,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop
                    )
                } else {
                    Box(
                        modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            card.nickname?.take(1).orEmpty().ifEmpty { "?" },
                            style = MaterialTheme.typography.displayMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                if (card.online == true) {
                    Row(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(10.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color.Black.copy(alpha = 0.45f))
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(Modifier.size(8.dp).background(Color(0xFF4CAF50), CircleShape))
                        Spacer(Modifier.width(4.dp))
                        Text("在线", fontSize = 11.sp, color = Color.White)
                    }
                }
                card.matchReason?.takeIf { it.isNotBlank() }?.let { reason ->
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(10.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color.Black.copy(alpha = 0.45f))
                            .padding(horizontal = 8.dp, vertical = 3.dp)
                    ) {
                        Text(reason, fontSize = 11.sp, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            Column(
                modifier = Modifier.fillMaxWidth().padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        text = card.nickname?.ifBlank { "未命名" } ?: "未命名",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    card.age?.let {
                        Text("${it}岁", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                val meta = listOfNotNull(
                    card.locationText?.takeIf { it.isNotBlank() },
                    card.distanceText?.takeIf { it.isNotBlank() },
                    card.educationDesc?.takeIf { it.isNotBlank() },
                    card.occupation?.takeIf { it.isNotBlank() }
                )
                if (meta.isNotEmpty()) {
                    Text(
                        meta.joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                val tags = card.tagNames?.filter { it.isNotBlank() }?.take(3).orEmpty()
                if (tags.isNotEmpty()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        tags.forEach { tag -> TagChip(tag) }
                    }
                }
                Text("点击卡片查看主页", fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

@Composable
private fun TagChip(text: String) {
    Surface(shape = RoundedCornerShape(6.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            fontSize = 11.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

// ============================== 附近的人 ==============================

@Composable
private fun NearbyPanel(
    vm: MatchViewModel,
    canLike: Boolean,
    onOpenPeer: (String) -> Unit,
    onOpenChat: (String) -> Unit
) {
    val peers by vm.nearby.collectAsStateWithLifecycle()
    val loading by vm.nearbyLoading.collectAsStateWithLifecycle()
    val needLocation by vm.nearbyNeedLocation.collectAsStateWithLifecycle()

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        if (result.values.any { it }) locateAndUpload(vm) else vm.markNeedLocation()
    }

    // 进入附近页：有权限就取一次坐标上传；没权限按需申请一次
    LaunchedEffect(Unit) {
        when {
            vm.hasLocationPermission() -> locateAndUpload(vm)
            !vm.locationAsked -> {
                vm.markLocationAsked()
                permissionLauncher.launch(
                    arrayOf(
                        Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION
                    )
                )
            }
            else -> vm.markNeedLocation()
        }
    }

    when {
        needLocation -> CenterHint("需要先更新位置", "更新位置") {
            if (vm.hasLocationPermission()) {
                locateAndUpload(vm)
            } else {
                permissionLauncher.launch(
                    arrayOf(
                        Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION
                    )
                )
            }
        }
        loading && peers.isEmpty() -> LoadingBox()
        peers.isEmpty() -> CenterHint("附近暂时没有人", "重新获取", vm::loadNearby)
        else -> LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("3 公里内 · 距离为模糊距离", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    TextButton(onClick = { vm.loadNearby() }, enabled = !loading) { Text("刷新") }
                }
            }
            items(peers, key = { it.peerUserId }) { peer ->
                Surface(shape = RoundedCornerShape(12.dp), tonalElevation = 1.dp, modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(10.dp)) {
                        PeerSummaryRow(
                            card = peer.card,
                            subtitle = null,
                            resolveUrl = vm::mediaUrl,
                            onClick = { onOpenPeer(peer.peerUserId) }
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            when {
                                peer.paired == true -> {
                                    StateChip("已配对")
                                    Spacer(Modifier.width(8.dp))
                                    peer.conversationId?.takeIf { it.isNotBlank() }?.let { cid ->
                                        Button(onClick = { onOpenChat(cid) }, modifier = Modifier.height(36.dp)) { Text("去聊天") }
                                    }
                                }
                                peer.liked == true -> StateChip("已喜欢")
                                canLike -> Button(onClick = { vm.likeNearby(peer) }, modifier = Modifier.height(36.dp)) { Text("喜欢") }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 取一次当前坐标并上传（lng/lat 必须成对），随后 ViewModel 自动拉附近的人 */
private fun locateAndUpload(vm: MatchViewModel) {
    vm.currentLocation { ll ->
        if (ll == null) vm.markNeedLocation() else vm.uploadLocation(ll.lat, ll.lng)
    }
}

/** 列表行通用卡头：头像 / 昵称 / 年龄 / 城市 / 模糊距离 / 学历 / 职业 / 在线点 */
@Composable
private fun PeerSummaryRow(
    card: DatingCardDTO?,
    subtitle: String?,
    resolveUrl: (String?) -> String?,
    onClick: () -> Unit
) {
    val name = card?.nickname?.ifBlank { "用户" } ?: "用户"
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Avatar(url = resolveUrl(card?.avatar), name = name, size = 52.dp)
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = name,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                card?.age?.let {
                    Spacer(Modifier.width(6.dp))
                    Text("${it}岁", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (card?.online == true) {
                    Spacer(Modifier.width(6.dp))
                    Box(Modifier.size(7.dp).background(Color(0xFF4CAF50), CircleShape))
                }
            }
            val meta = listOfNotNull(
                card?.locationText?.takeIf { it.isNotBlank() },
                card?.distanceText?.takeIf { it.isNotBlank() },
                card?.educationDesc?.takeIf { it.isNotBlank() },
                card?.occupation?.takeIf { it.isNotBlank() }
            )
            if (meta.isNotEmpty()) {
                Text(
                    meta.joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            card?.tagNames?.filter { it.isNotBlank() }?.take(3)?.takeIf { it.isNotEmpty() }?.let { tags ->
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    tags.forEach { TagChip(it) }
                }
            }
            if (!subtitle.isNullOrBlank()) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

@Composable
private fun StateChip(text: String) {
    Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSecondaryContainer
        )
    }
}

// ============================== 喜欢我的（分页） ==============================

@Composable
private fun LikesPanel(
    vm: MatchViewModel,
    canLike: Boolean,
    onOpenPeer: (String) -> Unit,
    onOpenChat: (String) -> Unit
) {
    val likes by vm.likes.collectAsStateWithLifecycle()
    val loading by vm.likesLoading.collectAsStateWithLifecycle()
    val end by vm.likesEnd.collectAsStateWithLifecycle()

    when {
        loading && likes.isEmpty() -> LoadingBox()
        likes.isEmpty() && end -> CenterHint("还没有人喜欢你", "刷新", vm::refreshLikes)
        likes.isEmpty() -> LoadingBox()
        else -> LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("喜欢我的", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    TextButton(onClick = { vm.refreshLikes() }, enabled = !loading) { Text("刷新") }
                }
            }
            items(likes, key = { it.likeId }) { like ->
                Surface(shape = RoundedCornerShape(12.dp), tonalElevation = 1.dp, modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(10.dp)) {
                        val subtitle = listOfNotNull(
                            like.sourceDesc?.takeIf { it.isNotBlank() },
                            like.likeTime?.takeIf { it.isNotBlank() }?.let { formatImTime(it) }
                        ).joinToString(" · ")
                        PeerSummaryRow(
                            card = like.card,
                            subtitle = subtitle.ifBlank { null },
                            resolveUrl = vm::mediaUrl,
                            onClick = { onOpenPeer(like.peerUserId) }
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            when {
                                like.paired == true -> {
                                    StateChip("已配对")
                                    like.conversationId?.takeIf { it.isNotBlank() }?.let { cid ->
                                        Spacer(Modifier.width(8.dp))
                                        Button(onClick = { onOpenChat(cid) }, modifier = Modifier.height(36.dp)) { Text("去聊天") }
                                    }
                                }
                                like.likedBack == true -> StateChip("已回喜欢")
                                canLike -> Button(onClick = { vm.likeBack(like) }, modifier = Modifier.height(36.dp)) { Text("回喜欢") }
                            }
                        }
                    }
                }
            }
            if (!end) {
                item {
                    // 列表底部进入组合即加载下一页（total 会偏大，不拿它算页数）
                    LaunchedEffect(likes.size) { vm.loadLikes(false) }
                    Box(modifier = Modifier.fillMaxWidth().padding(12.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                    }
                }
            }
        }
    }
}

// ============================== 配对（分页 + 解除） ==============================

@Composable
private fun PairsPanel(
    vm: MatchViewModel,
    canLike: Boolean,
    onOpenPeer: (String) -> Unit,
    onOpenChat: (String) -> Unit
) {
    val pairs by vm.pairs.collectAsStateWithLifecycle()
    val loading by vm.pairsLoading.collectAsStateWithLifecycle()
    val end by vm.pairsEnd.collectAsStateWithLifecycle()
    var confirmTarget by remember { mutableStateOf<MatchPairVO?>(null) }

    when {
        loading && pairs.isEmpty() -> LoadingBox()
        pairs.isEmpty() && end -> CenterHint("还没有配对，去推荐页滑一滑", "刷新", vm::refreshPairs)
        pairs.isEmpty() -> LoadingBox()
        else -> LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("我的配对", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    TextButton(onClick = { vm.refreshPairs() }, enabled = !loading) { Text("刷新") }
                }
            }
            items(pairs, key = { it.pairId }) { pair ->
                Surface(shape = RoundedCornerShape(12.dp), tonalElevation = 1.dp, modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(10.dp)) {
                        val subtitle = listOfNotNull(
                            pair.pairTime?.takeIf { it.isNotBlank() }?.let { "配对于 ${formatImTime(it)}" },
                            pair.msgCount?.let { "$it 条消息" },
                            pair.lastMsgTime?.takeIf { it.isNotBlank() }?.let { "最近 ${formatImTime(it)}" }
                        ).joinToString(" · ")
                        PeerSummaryRow(
                            card = pair.card,
                            subtitle = subtitle.ifBlank { null },
                            resolveUrl = vm::mediaUrl,
                            onClick = { onOpenPeer(pair.peerUserId) }
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            pair.conversationId?.takeIf { it.isNotBlank() }?.let { cid ->
                                Button(onClick = { onOpenChat(cid) }, modifier = Modifier.height(36.dp)) { Text("去聊天") }
                            }
                            if (canLike) {
                                Spacer(Modifier.width(8.dp))
                                OutlinedButton(onClick = { confirmTarget = pair }, modifier = Modifier.height(36.dp)) {
                                    Text("解除")
                                }
                            }
                        }
                    }
                }
            }
            if (!end) {
                item {
                    LaunchedEffect(pairs.size) { vm.loadPairs(false) }
                    Box(modifier = Modifier.fillMaxWidth().padding(12.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                    }
                }
            }
        }
    }

    val target = confirmTarget
    if (target != null) {
        AlertDialog(
            onDismissRequest = { confirmTarget = null },
            title = { Text("解除配对") },
            text = { Text("解除后对方不会自动回到卡池，确定解除吗？") },
            confirmButton = {
                Button(onClick = {
                    confirmTarget = null
                    vm.unmatch(target)
                }) { Text("解除") }
            },
            dismissButton = {
                TextButton(onClick = { confirmTarget = null }) { Text("取消") }
            }
        )
    }
}

// ============================== 访客（一次性列表，无分页，上限 50） ==============================

@Composable
private fun VisitsPanel(
    vm: MatchViewModel,
    canLike: Boolean,
    onOpenPeer: (String) -> Unit,
    onOpenChat: (String) -> Unit
) {
    val visits by vm.visits.collectAsStateWithLifecycle()
    val loading by vm.visitsLoading.collectAsStateWithLifecycle()

    when {
        loading && visits.isEmpty() -> LoadingBox()
        visits.isEmpty() -> CenterHint("还没有人看过你", "刷新", vm::loadVisits)
        else -> LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("访客 ${visits.size}", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    TextButton(onClick = { vm.loadVisits() }, enabled = !loading) { Text("刷新") }
                }
            }
            items(visits, key = { it.visitorId }) { visitor ->
                Surface(shape = RoundedCornerShape(12.dp), tonalElevation = 1.dp, modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(10.dp)) {
                        val subtitle = listOfNotNull(
                            visitor.viewDesc?.takeIf { it.isNotBlank() },
                            visitor.visitDays?.let { "来访 $it 天" },
                            visitor.visitTimes?.let { "共 $it 次" },
                            visitor.lastTime?.takeIf { it.isNotBlank() }?.let { formatImTime(it) }
                        ).joinToString(" · ")
                        PeerSummaryRow(
                            card = visitor.card,
                            subtitle = subtitle.ifBlank { null },
                            resolveUrl = vm::mediaUrl,
                            onClick = { onOpenPeer(visitor.visitorId) }
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedButton(onClick = { onOpenPeer(visitor.visitorId) }, modifier = Modifier.height(36.dp)) {
                                Text("去主页")
                            }
                            Spacer(Modifier.width(8.dp))
                            when {
                                visitor.paired == true -> {
                                    StateChip("已配对")
                                    visitor.conversationId?.takeIf { it.isNotBlank() }?.let { cid ->
                                        Spacer(Modifier.width(8.dp))
                                        Button(onClick = { onOpenChat(cid) }, modifier = Modifier.height(36.dp)) { Text("去聊天") }
                                    }
                                }
                                visitor.liked == true -> StateChip("已喜欢")
                                canLike -> Button(onClick = { vm.likeVisitor(visitor) }, modifier = Modifier.height(36.dp)) {
                                    Text("喜欢")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

// ============================== 他人资料卡 ==============================

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DatingPeerScreen(
    userId: String,
    onBack: () -> Unit,
    onOpenChat: (String) -> Unit,
    vm: MatchViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    val profile by vm.peerProfile.collectAsStateWithLifecycle()
    val photos by vm.peerPhotos.collectAsStateWithLifecycle()
    val tags by vm.peerTags.collectAsStateWithLifecycle()
    val intimacy by vm.peerIntimacy.collectAsStateWithLifecycle()
    val icebreakers by vm.peerIcebreakers.collectAsStateWithLifecycle()
    val loading by vm.peerLoading.collectAsStateWithLifecycle()
    val canLike by vm.canLike.collectAsStateWithLifecycle()
    val matchEvent by vm.matchDialog.collectAsStateWithLifecycle()
    var likeSent by remember(userId) { mutableStateOf(false) }

    LaunchedEffect(userId) { vm.loadPeer(userId) }
    LaunchedEffect(Unit) {
        vm.toast.collect { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("TA 的资料") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                }
            )
        }
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            if (loading && profile == null) {
                LoadingBox()
            } else {
                Column(modifier = Modifier.fillMaxSize()) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .verticalScroll(rememberScrollState())
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        ProfileSection(profile = profile)
                        PhotoSection(photos = photos, resolveUrl = vm::mediaUrl)
                        TagSection(tags = tags)
                        IntimacySection(intimacy = intimacy)
                        IcebreakerSection(
                            data = icebreakers,
                            context = context,
                            onUse = { vm.useIcebreaker(it) }
                        )
                    }
                    if (canLike) {
                        Surface(tonalElevation = 3.dp, shadowElevation = 6.dp) {
                            Box(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                                Button(
                                    onClick = {
                                        likeSent = true
                                        vm.likeUser(userId)
                                    },
                                    enabled = !likeSent,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Icon(Icons.Default.Favorite, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(if (likeSent) "已喜欢" else "喜欢 TA")
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    MatchSuccessDialog(
        event = matchEvent,
        onDismiss = { vm.dismissMatchDialog() },
        onOpenChat = { cid ->
            vm.dismissMatchDialog()
            onOpenChat(cid)
        }
    )
}

/** 空卡也要能渲染：所有字段为空时给一句「还没填写交友资料」，不崩 */
@Composable
private fun ProfileSection(profile: DatingProfileVO?) {
    val empty = profile == null || (
        profile.age == null &&
            profile.heightCm == null &&
            profile.educationDesc.isNullOrBlank() &&
            profile.occupation.isNullOrBlank() &&
            profile.incomeDesc.isNullOrBlank() &&
            profile.marriageDesc.isNullOrBlank() &&
            profile.datingGoalDesc.isNullOrBlank() &&
            profile.locationText.isNullOrBlank()
        )
    Surface(shape = RoundedCornerShape(14.dp), tonalElevation = 1.dp, modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("交友资料", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            val p = profile
            if (p == null || empty) {
                Text(
                    "TA 还没填写交友资料",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                val basics = listOfNotNull(
                    p.age?.let { "${it} 岁" },
                    p.heightCm?.let { "${it} cm" },
                    p.educationDesc?.takeIf { it.isNotBlank() },
                    p.occupation?.takeIf { it.isNotBlank() }
                )
                if (basics.isNotEmpty()) {
                    Text(basics.joinToString(" · "), style = MaterialTheme.typography.bodyLarge)
                }
                val extra = listOfNotNull(
                    p.incomeDesc?.takeIf { it.isNotBlank() },
                    p.marriageDesc?.takeIf { it.isNotBlank() },
                    p.datingGoalDesc?.takeIf { it.isNotBlank() }
                )
                if (extra.isNotEmpty()) {
                    Text(
                        extra.joinToString(" · "),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                val place = listOfNotNull(
                    p.province?.takeIf { it.isNotBlank() },
                    p.city?.takeIf { it.isNotBlank() },
                    p.district?.takeIf { it.isNotBlank() }
                ).joinToString(" ")
                val location = listOfNotNull(
                    place.ifBlank { null },
                    p.locationText?.takeIf { it.isNotBlank() },
                    p.distanceText?.takeIf { it.isNotBlank() }
                ).joinToString(" · ")
                if (location.isNotBlank()) {
                    Text(location, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (p.locationFresh == false) {
                    Text("位置信息可能已过期", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

@Composable
private fun PhotoSection(photos: List<UserPhotoVO>, resolveUrl: (String?) -> String?) {
    val urls = photos.sortedBy { it.sort ?: 0 }.mapNotNull { resolveUrl(it.url)?.takeIf { url -> url.isNotBlank() } }
    if (urls.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("照片墙", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(urls) { url ->
                AsyncImage(
                    model = url,
                    contentDescription = "照片",
                    modifier = Modifier
                        .width(170.dp)
                        .height(220.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                    contentScale = ContentScale.Crop
                )
            }
        }
    }
}

@Composable
private fun TagSection(tags: List<TagVO>) {
    val names = tags.mapNotNull { it.name?.takeIf { name -> name.isNotBlank() } }
    if (names.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("兴趣标签", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(names) { name -> TagChip(name) }
        }
    }
}

@Composable
private fun IntimacySection(intimacy: IntimacyVO?) {
    if (intimacy == null) return
    val percent = ((intimacy.progress ?: 0).coerceIn(0, 100)) / 100f
    Surface(shape = RoundedCornerShape(14.dp), tonalElevation = 1.dp, modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("亲密度", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(
                    intimacy.levelDesc ?: "Lv.${intimacy.level ?: 1}",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Text("亲密度分数 ${intimacy.score}", style = MaterialTheme.typography.bodyMedium)
            LinearProgressIndicator(progress = { percent }, modifier = Modifier.fillMaxWidth())
            // nextLevelScore == null 表示顶档，不要画「还差 N 分」
            val next = intimacy.nextLevelScore
            Text(
                if (next == null) "已经是最高等级" else "距离下一级还差 ${(next - intimacy.score).coerceAtLeast(0)} 分",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                StateChip("连续聊天 ${intimacy.streakDays} 天")
                StateChip("共同好友 ${intimacy.commonFriendCount ?: 0}")
                StateChip("共同群 ${intimacy.commonGroupCount ?: 0}")
            }
        }
    }
}

/** 破冰三组：打招呼 / 话题卡 / 标签开场白；点一条 → 埋点 + 复制 + 提示 */
@Composable
private fun IcebreakerSection(
    data: IcebreakerSuggestVO?,
    context: Context,
    onUse: (String?) -> Unit
) {
    if (data == null) return
    val groups = listOf(
        "打招呼" to data.greetings.orEmpty(),
        "话题卡" to data.topics.orEmpty(),
        "标签开场白" to data.tagOpeners.orEmpty()
    ).filter { it.second.isNotEmpty() }
    if (groups.isEmpty()) return
    Surface(shape = RoundedCornerShape(14.dp), tonalElevation = 1.dp, modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("破冰参考", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            data.commonTags?.filter { it.isNotBlank() }?.takeIf { it.isNotEmpty() }?.let { common ->
                Text("共同标签：${common.joinToString("、")}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            groups.forEach { (title, items) ->
                Text(title, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                items.forEach { item ->
                    IcebreakerRow(
                        item = item,
                        context = context,
                        onClick = { content -> onUse(item.id); copyToClipboard(context, content) }
                    )
                }
            }
        }
    }
}

@Composable
private fun IcebreakerRow(item: IcebreakerItem, context: Context, onClick: (String) -> Unit) {
    val content = item.content?.takeIf { it.isNotBlank() } ?: return
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .clickable {
                onClick(content)
                Toast.makeText(context, "已复制，去聊天发送", Toast.LENGTH_SHORT).show()
            }
            .padding(vertical = 6.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = content,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        item.tagName?.takeIf { it.isNotBlank() }?.let { TagChip(it) }
    }
}

private fun copyToClipboard(context: Context, text: String) {
    val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    manager.setPrimaryClip(ClipData.newPlainText("icebreaker", text))
}

// ============================== 筛选偏好 ==============================

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DatingPreferenceScreen(
    onBack: () -> Unit,
    vm: MatchViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    val pref by vm.preference.collectAsStateWithLifecycle()
    val dict by vm.dict.collectAsStateWithLifecycle()
    val loading by vm.preferenceLoading.collectAsStateWithLifecycle()
    val saving by vm.preferenceSaving.collectAsStateWithLifecycle()
    val canEdit by vm.canEditProfile.collectAsStateWithLifecycle()

    // 表单状态：先 GET 回填，保存时整组 PUT
    var gender by remember { mutableIntStateOf(0) }
    var ageMin by remember { mutableStateOf("18") }
    var ageMax by remember { mutableStateOf("80") }
    var distanceKm by remember { mutableStateOf("0") }
    var city by remember { mutableStateOf("") }
    var heightMin by remember { mutableStateOf("0") }
    var heightMax by remember { mutableStateOf("0") }
    var education by remember { mutableStateOf<Int?>(null) }
    var marriage by remember { mutableStateOf<Int?>(null) }
    var onlineFirst by remember { mutableIntStateOf(0) }
    var sortBy by remember { mutableStateOf<String?>(null) }
    var excludePassed by remember { mutableIntStateOf(0) }
    var initialized by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { vm.ensurePreference() }
    LaunchedEffect(Unit) {
        vm.toast.collect { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() }
    }
    LaunchedEffect(pref) {
        val p = pref ?: return@LaunchedEffect
        if (initialized) return@LaunchedEffect
        gender = p.targetGender ?: 0
        ageMin = (p.ageMin ?: 18).toString()
        ageMax = (p.ageMax ?: 80).toString()
        distanceKm = (p.distanceKm ?: 0).toString()
        city = p.targetCity.orEmpty()
        heightMin = (p.heightMin ?: 0).toString()
        heightMax = (p.heightMax ?: 0).toString()
        education = p.targetEducation
        marriage = p.targetMarriage
        onlineFirst = p.onlineFirst ?: 0
        sortBy = p.sortBy
        excludePassed = p.excludePassed ?: 0
        initialized = true
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("筛选偏好") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                }
            )
        }
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            if (loading && pref == null) {
                LoadingBox()
            } else {
                Column(modifier = Modifier.fillMaxSize()) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .verticalScroll(rememberScrollState())
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        // saved=false 时后端没用默认值筛人，必须提示
                        if (pref?.saved == false) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.errorContainer,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    "尚未保存偏好，当前按默认推荐",
                                    modifier = Modifier.padding(12.dp),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                            }
                        }

                        FormLabel("性别偏好")
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(0 to "不限", 1 to "男", 2 to "女").forEach { (code, label) ->
                                FilterChip(
                                    selected = gender == code,
                                    onClick = { gender = code },
                                    label = { Text(label) }
                                )
                            }
                        }

                        FormLabel("年龄区间（18-80）")
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = ageMin,
                                onValueChange = { ageMin = it },
                                singleLine = true,
                                label = { Text("最小") },
                                modifier = Modifier.weight(1f)
                            )
                            Text("—")
                            OutlinedTextField(
                                value = ageMax,
                                onValueChange = { ageMax = it },
                                singleLine = true,
                                label = { Text("最大") },
                                modifier = Modifier.weight(1f)
                            )
                        }

                        FormLabel("距离（km，0 不限，最大 20）")
                        OutlinedTextField(
                            value = distanceKm,
                            onValueChange = { distanceKm = it },
                            singleLine = true,
                            label = { Text("公里数") },
                            modifier = Modifier.fillMaxWidth()
                        )

                        FormLabel("目标城市（≤32 字）")
                        OutlinedTextField(
                            value = city,
                            onValueChange = { if (it.length <= 32) city = it },
                            singleLine = true,
                            label = { Text("不限则留空") },
                            modifier = Modifier.fillMaxWidth()
                        )

                        FormLabel("身高区间（cm，0 或 100-250）")
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = heightMin,
                                onValueChange = { heightMin = it },
                                singleLine = true,
                                label = { Text("最矮") },
                                modifier = Modifier.weight(1f)
                            )
                            Text("—")
                            OutlinedTextField(
                                value = heightMax,
                                onValueChange = { heightMax = it },
                                singleLine = true,
                                label = { Text("最高") },
                                modifier = Modifier.weight(1f)
                            )
                        }

                        FormLabel("学历")
                        DictDropdown(
                            options = dict?.educations.orEmpty().mapNotNull { opt ->
                                val code = opt.code ?: return@mapNotNull null
                                code to (opt.desc ?: code.toString())
                            },
                            selected = education,
                            onSelect = { education = it }
                        )

                        FormLabel("婚恋状态")
                        DictDropdown(
                            options = dict?.marriages.orEmpty().mapNotNull { opt ->
                                val code = opt.code ?: return@mapNotNull null
                                code to (opt.desc ?: code.toString())
                            },
                            selected = marriage,
                            onSelect = { marriage = it }
                        )

                        FormLabel("在线优先")
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(0 to "不优先", 1 to "优先").forEach { (code, label) ->
                                FilterChip(
                                    selected = onlineFirst == code,
                                    onClick = { onlineFirst = code },
                                    label = { Text(label) }
                                )
                            }
                        }

                        FormLabel("排序口径")
                        SortDropdown(
                            options = dict?.sorts.orEmpty().mapNotNull { opt ->
                                val code = opt.code ?: return@mapNotNull null
                                code to (opt.desc ?: code)
                            },
                            selected = sortBy,
                            onSelect = { sortBy = it }
                        )

                        FormLabel("排除划过的人")
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(0 to "否", 1 to "是").forEach { (code, label) ->
                                FilterChip(
                                    selected = excludePassed == code,
                                    onClick = { excludePassed = code },
                                    label = { Text(label) }
                                )
                            }
                        }
                    }

                    if (canEdit) {
                        Surface(tonalElevation = 3.dp, shadowElevation = 6.dp) {
                            Box(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                                Button(
                                    onClick = {
                                        vm.savePreference(
                                            PreferenceRequest(
                                                targetGender = gender,
                                                ageMin = ageMin.trim().toIntOrNull() ?: 18,
                                                ageMax = ageMax.trim().toIntOrNull() ?: 80,
                                                distanceKm = distanceKm.trim().toIntOrNull() ?: 0,
                                                targetCity = city.trim().ifBlank { null },
                                                heightMin = heightMin.trim().toIntOrNull() ?: 0,
                                                heightMax = heightMax.trim().toIntOrNull() ?: 0,
                                                targetEducation = education,
                                                targetMarriage = marriage,
                                                onlineFirst = onlineFirst,
                                                sortBy = sortBy,
                                                excludePassed = excludePassed
                                            )
                                        )
                                    },
                                    enabled = !saving,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(if (saving) "保存中…" else "保存偏好")
                                }
                            }
                        }
                    } else {
                        Box(modifier = Modifier.fillMaxWidth().padding(12.dp), contentAlignment = Alignment.Center) {
                            Text(
                                "当前账号没有编辑偏好的权限",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FormLabel(text: String) {
    Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** 字典单选下拉（code 为 Int 的学历/婚恋） */
@Composable
private fun DictDropdown(
    options: List<Pair<Int, String>>,
    selected: Int?,
    onSelect: (Int?) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    val selectedText = options.firstOrNull { it.first == selected }?.second ?: "不限"
    Box(modifier = Modifier.fillMaxWidth()) {
        OutlinedButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth()) {
            Text(selectedText, modifier = Modifier.weight(1f), textAlign = TextAlign.Start, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("▾")
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(text = { Text("不限") }, onClick = { expanded = false; onSelect(null) })
            options.forEach { (code, desc) ->
                DropdownMenuItem(
                    text = { Text(desc) },
                    onClick = { expanded = false; onSelect(code) }
                )
            }
        }
    }
}

/** 排序口径下拉（code 为字符串，如 recommend / active / distance / hot / new） */
@Composable
private fun SortDropdown(
    options: List<Pair<String, String>>,
    selected: String?,
    onSelect: (String?) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    val selectedText = options.firstOrNull { it.first == selected }?.second ?: "跟随偏好"
    Box(modifier = Modifier.fillMaxWidth()) {
        OutlinedButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth()) {
            Text(selectedText, modifier = Modifier.weight(1f), textAlign = TextAlign.Start, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("▾")
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(text = { Text("跟随偏好") }, onClick = { expanded = false; onSelect(null) })
            options.forEach { (code, desc) ->
                DropdownMenuItem(
                    text = { Text(desc) },
                    onClick = { expanded = false; onSelect(code) }
                )
            }
        }
    }
}

