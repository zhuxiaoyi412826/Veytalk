package com.im.nativeapp.ui.remote

import android.graphics.Bitmap
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.im.nativeapp.core.network.RemoteDeviceVO
import com.im.nativeapp.core.network.RemoteSessionItemVO
import com.im.nativeapp.ui.theme.WxColors
import kotlin.math.roundToInt

/** 已建立的远程会话参数：由邀请轮询拿到后交给控制页 */
private data class RemoteControlArgs(
    val sessionId: String,
    val deviceName: String,
    val ticket: String,
    val aesKey: String,
    val permission: String
)

/**
 * 远程控制·控制端首页。
 *
 * 三个视图复用同一个 Composable：设备/识别码入口、等待授权、会话控制页。
 * 控制页不单开导航目的地（MainActivity 只注册了 "remote"），
 * 这样从控制页返回不会把邀请状态遗留在返回栈里。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RemoteHomeScreen(
    onBack: () -> Unit,
    vm: RemoteViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    val devices by vm.devices.collectAsStateWithLifecycle()
    val devicesLoading by vm.devicesLoading.collectAsStateWithLifecycle()
    val invite by vm.invite.collectAsStateWithLifecycle()

    var showRisk by remember { mutableStateOf(vm.shouldShowRiskDialog()) }
    var showHistory by remember { mutableStateOf(false) }
    var control by remember { mutableStateOf<RemoteControlArgs?>(null) }
    var permissionTarget by remember { mutableStateOf<RemoteDeviceVO?>(null) }
    var code by remember { mutableStateOf("") }
    var codePermission by remember { mutableStateOf(RemoteViewModel.PERMISSION_OPERATE) }

    LaunchedEffect(Unit) {
        vm.toast.collect { message ->
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        }
    }
    LaunchedEffect(Unit) { vm.loadDevices() }

    // active 且拿到一次性 ticket：进入控制页（aesKey 可能为空，服务端关加密时就是空）
    LaunchedEffect(invite) {
        val state = invite ?: return@LaunchedEffect
        if (state.status == "active" && !state.ticket.isNullOrEmpty() && control == null) {
            control = RemoteControlArgs(
                sessionId = state.sessionId,
                deviceName = state.deviceName,
                ticket = state.ticket ?: "",
                aesKey = state.aesKey ?: "",
                permission = state.grantedPermission ?: state.permission
            )
        }
    }

    if (showRisk) {
        AlertDialog(
            onDismissRequest = { /* 必须点「我知道了」才关闭 */ },
            title = { Text("风险提示") },
            text = {
                Text(
                    "远程控制可以让您操作另一台电脑或手机：\n\n" +
                        "· 需要对方在设备上主动授权，未经同意的连接不会建立；\n" +
                        "· 权限分「只读观看」与「可操作」两档，由对方决定，可随时降档；\n" +
                        "· 会话期间画面与输入均加密传输，您也可以随时结束会话。\n\n" +
                        "请仅在确有需要且已取得对方许可时使用。"
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    vm.acknowledgeRisk()
                    showRisk = false
                }) { Text("我知道了") }
            }
        )
    }

    if (showHistory) {
        SessionHistoryScreen(onBack = { showHistory = false }, vm = vm)
        return
    }

    val activeControl = control
    if (activeControl != null) {
        RemoteControlScreen(
            sessionId = activeControl.sessionId,
            deviceName = activeControl.deviceName,
            ticket = activeControl.ticket,
            aesKey = activeControl.aesKey,
            permission = activeControl.permission,
            onBack = {
                vm.consumeSessionClosed()
                vm.clearInvite()
                control = null
                vm.loadDevices()
            },
            vm = vm
        )
        return
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("远程控制") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    TextButton(onClick = {
                        showHistory = true
                        vm.loadSessions(reset = true)
                    }) { Text("会话记录") }
                }
            )
        }
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            val waiting = invite
            if (waiting != null) {
                InviteWaitingView(
                    state = waiting,
                    onCancel = { vm.cancelInvite() },
                    onClose = { vm.clearInvite() }
                )
            } else {
                Column(Modifier.fillMaxSize()) {
                    CodeConnectCard(
                        code = code,
                        onCodeChange = { code = it },
                        permission = codePermission,
                        onPermissionChange = { codePermission = it },
                        onConnect = { vm.inviteByCode(code, codePermission) }
                    )
                    Text(
                        "我的设备",
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                    )
                    if (devicesLoading && devices.isEmpty()) {
                        Box(
                            Modifier.fillMaxWidth().padding(24.dp),
                            contentAlignment = Alignment.Center
                        ) { CircularProgressIndicator() }
                    }
                    LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                        items(devices) { device ->
                            DeviceRow(device) { permissionTarget = device }
                            HorizontalDivider(
                                modifier = Modifier.padding(start = 16.dp),
                                color = MaterialTheme.colorScheme.outline
                            )
                        }
                        if (devices.isEmpty() && !devicesLoading) {
                            item {
                                Text(
                                    "暂无同账号在线设备。\n可在电脑上安装远控端后，用识别码连接。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.secondary,
                                    modifier = Modifier.padding(24.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    val target = permissionTarget
    if (target != null) {
        AlertDialog(
            onDismissRequest = { permissionTarget = null },
            title = { Text(target.deviceName?.takeIf { it.isNotBlank() } ?: target.deviceId) },
            text = { Text("请选择本次远程会话的权限：\n\n只读：仅观看对方画面\n可操作：可发送鼠标与键盘") },
            confirmButton = {
                TextButton(onClick = {
                    vm.invite(target, RemoteViewModel.PERMISSION_OPERATE)
                    permissionTarget = null
                }) { Text("可操作") }
            },
            dismissButton = {
                TextButton(onClick = {
                    vm.invite(target, RemoteViewModel.PERMISSION_READONLY)
                    permissionTarget = null
                }) { Text("只读") }
            }
        )
    }
}

/** 等待授权 / 已出结果 */
@Composable
private fun InviteWaitingView(
    state: RemoteInviteState,
    onCancel: () -> Unit,
    onClose: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        when (state.status) {
            "inviting" -> {
                CircularProgressIndicator(color = WxColors.Brand)
                Spacer(Modifier.height(18.dp))
                Text("等待对方同意…", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(6.dp))
                Text(
                    "已向「${state.deviceName}」发起" +
                        (if (state.permission == RemoteViewModel.PERMISSION_READONLY) "只读" else "可操作") +
                        "请求，请让对方在弹出的邀请中确认。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.secondary,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(20.dp))
                OutlinedButton(onClick = onCancel) { Text("取消") }
            }
            "rejected" -> {
                Text("对方拒绝了本次邀请", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(16.dp))
                OutlinedButton(onClick = onClose) { Text("返回") }
            }
            "timeout" -> {
                Text("邀请超时，对方未响应", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(16.dp))
                OutlinedButton(onClick = onClose) { Text("返回") }
            }
            else -> {
                val title = when (state.status) {
                    "ended" -> "会话已结束"
                    "canceled" -> "会话已取消"
                    else -> "当前状态：${state.status}"
                }
                Text(title, style = MaterialTheme.typography.titleMedium)
                val reason = state.endReason
                if (!reason.isNullOrBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "原因：${endReasonText(reason)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.secondary
                    )
                }
                Spacer(Modifier.height(16.dp))
                OutlinedButton(onClick = onClose) { Text("返回") }
            }
        }
    }
}

/** 识别码入口 + 权限分档 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CodeConnectCard(
    code: String,
    onCodeChange: (String) -> Unit,
    permission: String,
    onPermissionChange: (String) -> Unit,
    onConnect: () -> Unit
) {
    Card(Modifier.fillMaxWidth().padding(16.dp)) {
        Column(Modifier.padding(16.dp)) {
            Text("凭识别码连接", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(4.dp))
            Text(
                "在对方设备打开远控端，读取其识别码后填入。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.secondary
            )
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = code,
                onValueChange = onCodeChange,
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("输入被控端识别码") },
                singleLine = true
            )
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("权限", style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.width(8.dp))
                FilterChip(
                    selected = permission == RemoteViewModel.PERMISSION_READONLY,
                    onClick = { onPermissionChange(RemoteViewModel.PERMISSION_READONLY) },
                    label = { Text("只读") }
                )
                Spacer(Modifier.width(8.dp))
                FilterChip(
                    selected = permission == RemoteViewModel.PERMISSION_OPERATE,
                    onClick = { onPermissionChange(RemoteViewModel.PERMISSION_OPERATE) },
                    label = { Text("可操作") }
                )
                Spacer(Modifier.weight(1f))
                Button(onClick = onConnect, enabled = code.isNotBlank()) {
                    Text("连接")
                }
            }
        }
    }
}

/** 同账号设备一行：在线绿点 + 状态文案 */
@Composable
private fun DeviceRow(device: RemoteDeviceVO, onClick: () -> Unit) {
    val online = device.online == true || (device.status ?: 0) != 0
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier
                .size(10.dp)
                .clip(CircleShape)
                .background(if (online) WxColors.Brand else Color(0xFFBDBDBD))
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                device.deviceName?.takeIf { it.isNotBlank() } ?: device.deviceId,
                style = MaterialTheme.typography.bodyLarge
            )
            val subtitle = listOfNotNull(
                device.os?.takeIf { it.isNotBlank() },
                device.accessCode?.takeIf { it.isNotBlank() }?.let { "识别码 $it" }
            ).joinToString(" · ")
            if (subtitle.isNotEmpty()) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.secondary
                )
            }
        }
        Text(
            deviceStatusText(device.status),
            style = MaterialTheme.typography.labelMedium,
            color = deviceStatusColor(device.status)
        )
    }
}

/** 会话记录：简单分页列表 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SessionHistoryScreen(
    onBack: () -> Unit,
    vm: RemoteViewModel
) {
    val sessions by vm.sessions.collectAsStateWithLifecycle()
    val loading by vm.sessionsLoading.collectAsStateWithLifecycle()
    val hasMore by vm.hasMoreSessions.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) { vm.loadSessions(reset = true) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("会话记录") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                }
            )
        }
    ) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize()) {
            items(sessions) { item ->
                SessionRow(item)
                HorizontalDivider(
                    modifier = Modifier.padding(start = 16.dp),
                    color = MaterialTheme.colorScheme.outline
                )
            }
            item {
                when {
                    loading -> Box(
                        Modifier.fillMaxWidth().padding(16.dp),
                        contentAlignment = Alignment.Center
                    ) { CircularProgressIndicator() }
                    hasMore -> TextButton(
                        onClick = { vm.loadSessions() },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("加载更多") }
                    sessions.isEmpty() -> Text(
                        "暂无会话记录",
                        modifier = Modifier.fillMaxWidth().padding(24.dp),
                        textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.secondary
                    )
                }
            }
        }
    }
}

@Composable
private fun SessionRow(item: RemoteSessionItemVO) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                item.deviceName?.takeIf { it.isNotBlank() }
                    ?: item.peerNickname?.takeIf { it.isNotBlank() }
                    ?: "远程会话",
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                sessionStatusText(item.status),
                style = MaterialTheme.typography.labelMedium,
                color = sessionStatusColor(item.status)
            )
        }
        val meta = listOfNotNull(
            item.startTime?.takeIf { it.isNotBlank() },
            item.durationSeconds?.takeIf { it > 0 }?.let { formatDuration(it) },
            item.bytes?.takeIf { it > 0 }?.let { formatBytes(it) }
        ).joinToString(" · ")
        if (meta.isNotEmpty()) {
            Text(
                meta,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.secondary
            )
        }
    }
}

/* ==================== 控制页 ==================== */

/**
 * 全屏控制页：黑底画面 + 顶部工具条 + 底部虚拟键/文字输入。
 *
 * 手势分三层：
 * 1. detectTransformGestures：双指缩放、放大后单指拖动画面；
 * 2. detectTapGestures：单击 = 鼠标左键 down + up；
 * 3. detectDragGesturesAfterLongPress：长按后拖动 = down → move… → up。
 * 只读会话直接跳过这三层，只允许观看。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RemoteControlScreen(
    sessionId: String,
    deviceName: String,
    ticket: String,
    aesKey: String,
    permission: String,
    onBack: () -> Unit,
    vm: RemoteViewModel = hiltViewModel()
) {
    val bitmap by vm.bitmap.collectAsStateWithLifecycle()
    val grantedPermission by vm.clientPermission.collectAsStateWithLifecycle()
    val closed by vm.sessionClosed.collectAsStateWithLifecycle()
    // 只读是可降档的：请求只读必为只读；服务端也可能把 operate 降成 readonly
    val readonly = permission == RemoteViewModel.PERMISSION_READONLY ||
        grantedPermission == RemoteViewModel.PERMISSION_READONLY

    var scale by remember { mutableStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    val containerState = remember { mutableStateOf(IntSize.Zero) }
    // pointerInput 的协程不能以 bitmap 为 key（15fps 会不断重启手势），用 State 读最新值
    val latestBitmap = rememberUpdatedState(bitmap)
    var confirmEnd by remember { mutableStateOf(false) }
    var dragLast by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var lastMoveAt by remember { mutableStateOf(0L) }
    var text by remember { mutableStateOf("") }

    LaunchedEffect(sessionId) {
        vm.connectSession(sessionId, ticket, aesKey.ifEmpty { null }, permission)
    }
    LaunchedEffect(closed) {
        if (closed) {
            vm.consumeSessionClosed()
            onBack()
        }
    }
    BackHandler { confirmEnd = true }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .onGloballyPositioned { containerState.value = it.size }
            .pointerInput(readonly) {
                if (readonly) return@pointerInput
                detectTransformGestures { _, pan, zoom, _ ->
                    val next = (scale * zoom).coerceIn(1f, 4f)
                    scale = next
                    offset = if (next <= 1f) Offset.Zero else offset + pan
                }
            }
            .pointerInput(readonly) {
                if (readonly) return@pointerInput
                detectTapGestures(onTap = { position ->
                    val point = normalizedPoint(position, containerState.value, latestBitmap.value)
                    if (point != null) {
                        vm.mouseDown(point.first, point.second)
                        vm.mouseUp(point.first, point.second)
                    }
                })
            }
            .pointerInput(readonly) {
                if (readonly) return@pointerInput
                detectDragGesturesAfterLongPress(
                    onDragStart = { position ->
                        val point = normalizedPoint(position, containerState.value, latestBitmap.value)
                        dragLast = point
                        point?.let { vm.mouseDown(it.first, it.second) }
                    },
                    onDrag = { change, _ ->
                        val point = normalizedPoint(change.position, containerState.value, latestBitmap.value)
                        if (point != null) {
                            dragLast = point
                            val now = System.currentTimeMillis()
                            if (now - lastMoveAt >= 30L) {
                                lastMoveAt = now
                                vm.mouseMove(point.first, point.second)
                            }
                        }
                        change.consume()
                    },
                    onDragEnd = {
                        dragLast?.let { vm.mouseUp(it.first, it.second) }
                        dragLast = null
                    },
                    onDragCancel = {
                        dragLast?.let { vm.mouseUp(it.first, it.second) }
                        dragLast = null
                    }
                )
            }
    ) {
        val frame = bitmap
        if (frame != null) {
            Image(
                bitmap = frame.asImageBitmap(),
                contentDescription = "远程画面",
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer(
                        scaleX = scale,
                        scaleY = scale,
                        translationX = offset.x,
                        translationY = offset.y
                    )
            )
        } else {
            CircularProgressIndicator(
                color = WxColors.Brand,
                modifier = Modifier.align(Alignment.Center)
            )
        }

        // 顶部工具条：返回 / 设备名 / 权限标识
        Row(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .background(Color.Black.copy(alpha = 0.55f))
                .statusBarsPadding()
                .padding(horizontal = 4.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = { confirmEnd = true }) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "返回",
                    tint = Color.White
                )
            }
            Text(
                deviceName.ifBlank { "远程设备" },
                color = Color.White,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Text(
                if (readonly) "只读模式" else "可操作",
                color = if (readonly) Color(0xFFFFC107) else WxColors.Brand,
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.padding(end = 12.dp)
            )
        }

        // 底部虚拟键与文字输入
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(Color.Black.copy(alpha = 0.6f))
                .navigationBarsPadding()
                .padding(horizontal = 8.dp, vertical = 6.dp)
        ) {
            if (readonly) {
                Text(
                    "只读模式：当前会话仅可观看画面",
                    color = Color(0xFFFFC107),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(4.dp)
                )
            } else {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    KeyButton("Esc") { vm.sendKey(27) }
                    KeyButton("Tab") { vm.sendKey(9) }
                    KeyButton("Enter") { vm.sendKey(10) }
                    KeyButton("Ctrl+C") { vm.sendCtrlCombo(67) }
                    KeyButton("Ctrl+V") { vm.sendCtrlCombo(86) }
                    KeyButton("↑") { vm.sendKey(38) }
                    KeyButton("↓") { vm.sendKey(40) }
                    KeyButton("←") { vm.sendKey(37) }
                    KeyButton("→") { vm.sendKey(39) }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = text,
                        onValueChange = { text = it },
                        modifier = Modifier.weight(1f),
                        placeholder = {
                            Text(
                                "发送文字（仅 ASCII）",
                                color = Color.White.copy(alpha = 0.5f)
                            )
                        },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(color = Color.White),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White,
                            focusedBorderColor = WxColors.Brand,
                            unfocusedBorderColor = Color.White.copy(alpha = 0.35f),
                            cursorColor = WxColors.Brand
                        )
                    )
                    TextButton(onClick = {
                        vm.sendText(text)
                        text = ""
                    }) { Text("发送") }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = { vm.requestScreen() },
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.4f))
                ) {
                    Text("请求画面", color = Color.White)
                }
            }
        }
    }

    if (confirmEnd) {
        AlertDialog(
            onDismissRequest = { confirmEnd = false },
            title = { Text("结束远程会话") },
            text = { Text("确定要结束与「${deviceName.ifBlank { "该设备" }}」的远程会话吗？") },
            confirmButton = {
                TextButton(onClick = {
                    confirmEnd = false
                    vm.endSession(sessionId)
                    onBack()
                }) { Text("结束") }
            },
            dismissButton = {
                TextButton(onClick = { confirmEnd = false }) { Text("取消") }
            }
        )
    }
}

@Composable
private fun KeyButton(label: String, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.35f)),
        modifier = Modifier.height(34.dp)
    ) {
        Text(label, color = Color.White, style = MaterialTheme.typography.labelSmall)
    }
}

/**
 * 屏幕坐标 → 被控端归一化坐标 0~10000。
 *
 * 画面以 ContentScale.Fit 铺在容器里，先算出实际绘制矩形再按比例换算；
 * 缩放/平移只影响观看，不改变映射基准（与被控端「画面始终整屏」的语义一致）。
 */
private fun normalizedPoint(position: Offset, container: IntSize, bitmap: Bitmap?): Pair<Int, Int>? {
    if (container.width <= 0 || container.height <= 0) return null
    val boxW = container.width.toFloat()
    val boxH = container.height.toFloat()
    var drawW = boxW
    var drawH = boxH
    if (bitmap != null && bitmap.width > 0 && bitmap.height > 0) {
        val ratio = bitmap.width.toFloat() / bitmap.height.toFloat()
        if (ratio > boxW / boxH) {
            drawW = boxW
            drawH = boxW / ratio
        } else {
            drawH = boxH
            drawW = boxH * ratio
        }
    }
    if (drawW <= 0f || drawH <= 0f) return null
    val left = (boxW - drawW) / 2f
    val top = (boxH - drawH) / 2f
    val x = ((position.x - left) / drawW * 10000f).roundToInt().coerceIn(0, 10000)
    val y = ((position.y - top) / drawH * 10000f).roundToInt().coerceIn(0, 10000)
    return x to y
}

/* ==================== 文案与格式化 ==================== */

private fun deviceStatusText(status: Int?): String = when (status) {
    0 -> "离线"
    1 -> "空闲"
    2 -> "忙"
    3 -> "拒接"
    else -> "未知"
}

private fun deviceStatusColor(status: Int?): Color = when (status) {
    1 -> WxColors.Brand
    2 -> Color(0xFFFF9800)
    3 -> Color(0xFFE64340)
    else -> Color(0xFF9E9E9E)
}

private fun sessionStatusText(status: String?): String = when (status) {
    "inviting" -> "等待授权"
    "active" -> "进行中"
    "rejected" -> "已拒绝"
    "ended" -> "已结束"
    "timeout" -> "已超时"
    "canceled" -> "已取消"
    else -> status ?: "未知"
}

private fun sessionStatusColor(status: String?): Color = when (status) {
    "active" -> WxColors.Brand
    "inviting" -> Color(0xFFFF9800)
    "rejected" -> Color(0xFFE64340)
    else -> Color(0xFF9E9E9E)
}

private fun endReasonText(reason: String): String = when (reason) {
    "inviter-end" -> "控制端主动结束"
    "invitee-end" -> "被控端主动结束"
    "control-offline" -> "控制端离线"
    "agent-offline" -> "被控端离线"
    "timeout" -> "超时"
    "superseded" -> "被新的邀请取代"
    else -> reason
}

private fun formatDuration(seconds: Long): String = when {
    seconds >= 3600 -> "${seconds / 3600}小时${(seconds % 3600) / 60}分"
    seconds >= 60 -> "${seconds / 60}分${seconds % 60}秒"
    else -> "${seconds}秒"
}

private fun formatBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024L * 1024L -> String.format("%.1f GB", bytes / 1024.0 / 1024.0 / 1024.0)
    bytes >= 1024L * 1024L -> String.format("%.1f MB", bytes / 1024.0 / 1024.0)
    bytes >= 1024L -> String.format("%.0f KB", bytes / 1024.0)
    else -> "$bytes B"
}
