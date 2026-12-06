package com.im.nativeapp.ui.call

import android.Manifest
import android.app.Activity
import android.content.Context
import android.media.projection.MediaProjectionManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ScreenShare
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.BlurOn
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.VideocamOff
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.im.nativeapp.core.call.CallManager
import com.im.nativeapp.core.call.WebRtcSupport
import org.webrtc.MediaStream
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoTrack
import kotlin.math.roundToInt

/**
 * 全屏通话浮层（对齐微信视频通话的布局与交互）：
 * - 远端铺满 + 本端右上小窗；点小窗互换大小画面
 * - 底部三圆按钮（麦克风/扬声器/摄像头）+ 挂断行（背景虚化 / 挂断 / 摄像头翻转）
 * - 点空白处或左上角图标隐藏/显示控件
 * - 最小化后缩成可拖动的应用内悬浮小窗，点击恢复全屏
 * 挂在 MainActivity 根 Box 上，CallManager.state.visible 时盖在一切路由之上。
 */
@Composable
fun CallOverlay(manager: CallManager) {
    val state by manager.state.collectAsStateWithLifecycle()
    if (!state.visible) return

    val context = LocalContext.current
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        if (grants.values.all { it }) {
            manager.accept()
        } else {
            Toast.makeText(context, "未授予麦克风/摄像头权限，无法接听", Toast.LENGTH_SHORT).show()
            manager.reject()
        }
    }

    // 屏幕共享：系统 MediaProjection 授权弹窗，结果交给 CallManager → 前台服务
    val projectionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            manager.startScreenShare(result.resultCode, data)
        } else {
            Toast.makeText(context, "未授权屏幕共享", Toast.LENGTH_SHORT).show()
        }
    }

    // 最小化：只保留一个可拖动小窗，不遮挡后面的页面
    if (state.minimized && state.mediaType == "video" && state.status == CallManager.Status.ACTIVE) {
        MinimizedCallWindow(manager)
        return
    }

    var controlsVisible by remember { mutableStateOf(true) }
    LaunchedEffect(state.callId) { controlsVisible = true }

    val isVideo = state.mediaType == "video"
    val active = state.status == CallManager.Status.ACTIVE
    val ringing = state.status == CallManager.Status.RINGING

    Box(modifier = Modifier.fillMaxSize().background(Color(0xFF141414))) {
        // ---------------- 画面层 ----------------
        if (isVideo) {
            // 交换后本地占大画面；拨号/来电阶段没有远端流，本地画面铺满
            val localIsBig = state.swapped || !active
            val bigStream = if (localIsBig) state.localStream else state.remoteStream
            VideoSurface(
                stream = bigStream,
                mirror = localIsBig && state.frontCamera,
                modifier = Modifier.fillMaxSize()
            )
            if (active && bigStream == null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("等待对方画面…", color = Color.White.copy(alpha = 0.7f))
                }
            } else if (!active) {
                // 拨号/来电阶段没有远端画面：本地流为空时用头像占位
                if (state.localStream == null) {
                    AvatarPlaceholder(state.peerName, 96.dp)
                }
            }
        } else {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                AvatarPlaceholder(state.peerName, 96.dp)
            }
        }

        // ---------------- 点空白：隐藏/显示控件 ----------------
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTapGestures(onTap = { controlsVisible = !controlsVisible })
                }
        )

        // ---------------- 顶部栏 ----------------
        AnimatedVisibility(
            visible = controlsVisible,
            enter = fadeIn() + slideInVertically { -it / 2 },
            exit = fadeOut() + slideOutVertically { -it / 2 },
            modifier = Modifier.align(Alignment.TopCenter)
        ) {
            Box(modifier = Modifier.fillMaxWidth().padding(top = 24.dp, start = 12.dp, end = 12.dp)) {
                // 左上角：隐藏控件（再次点击空白恢复）
                RoundIconButton(
                    icon = Icons.Default.VisibilityOff,
                    description = "隐藏按钮",
                    modifier = Modifier.align(Alignment.TopStart)
                ) { controlsVisible = false }

                Column(
                    modifier = Modifier.align(Alignment.TopCenter).padding(top = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        if (state.swapped) state.selfName.ifBlank { "我" } else state.peerName,
                        color = Color.White,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        statusText(state),
                        color = Color.White.copy(alpha = 0.75f),
                        style = MaterialTheme.typography.bodySmall
                    )
                }

                if (isVideo && active) {
                    Row(
                        modifier = Modifier.align(Alignment.TopEnd),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RoundIconButton(
                            icon = Icons.AutoMirrored.Filled.ScreenShare,
                            description = if (state.sharingScreen) "停止共享" else "共享屏幕",
                            active = state.sharingScreen
                        ) {
                            if (state.sharingScreen) {
                                manager.stopScreenShare()
                            } else {
                                val mpm = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE)
                                    as? MediaProjectionManager
                                if (mpm == null) {
                                    Toast.makeText(context, "当前设备不支持屏幕共享", Toast.LENGTH_SHORT).show()
                                } else {
                                    runCatching { projectionLauncher.launch(mpm.createScreenCaptureIntent()) }
                                        .onFailure {
                                            Toast.makeText(context, "无法发起屏幕共享：${it.message}", Toast.LENGTH_SHORT).show()
                                        }
                                }
                            }
                        }
                        Spacer(Modifier.width(8.dp))
                        RoundIconButton(
                            icon = Icons.Default.PictureInPictureAlt,
                            description = "最小化"
                        ) { manager.setMinimized(true) }
                    }
                }
            }
        }

        // ---------------- 本端小窗（点击互换） ----------------
        if (isVideo && active) {
            val smallStream = if (state.swapped) state.remoteStream else state.localStream
            val smallIsLocal = !state.swapped
            AnimatedVisibility(
                visible = smallStream != null,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 96.dp, end = 14.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(112.dp, 164.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color.Black)
                        .border(1.dp, Color.White.copy(alpha = 0.25f), RoundedCornerShape(12.dp))
                        .pointerInput(Unit) {
                            detectTapGestures(onTap = { manager.toggleSwapped() })
                        }
                ) {
                    VideoSurface(
                        stream = smallStream,
                        mirror = smallIsLocal && state.frontCamera,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        }

        // ---------------- 底部控件 ----------------
        AnimatedVisibility(
            visible = controlsVisible,
            enter = fadeIn() + slideInVertically { it / 2 },
            exit = fadeOut() + slideOutVertically { it / 2 },
            modifier = Modifier.align(Alignment.BottomCenter)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 28.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                when {
                    ringing -> Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CallCircleButton(Color(0xFF3DD575), Icons.Default.Call, "接听") {
                            val wanted = buildList {
                                add(Manifest.permission.RECORD_AUDIO)
                                if (isVideo) add(Manifest.permission.CAMERA)
                            }
                            permissionLauncher.launch(wanted.toTypedArray())
                        }
                        CallCircleButton(Color(0xFFE5484D), Icons.Default.CallEnd, "拒绝") { manager.reject() }
                    }

                    else -> {
                        // 第一排：麦克风 / 扬声器 / 摄像头（微信白底圆钮）
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            WhiteCircleButton(
                                icon = if (state.muted) Icons.Default.MicOff else Icons.Default.Mic,
                                label = if (state.muted) "麦克风已关" else "麦克风已开",
                                off = state.muted
                            ) { manager.toggleMute() }
                            WhiteCircleButton(
                                icon = if (state.speaker) Icons.AutoMirrored.Filled.VolumeUp else Icons.AutoMirrored.Filled.VolumeOff,
                                label = if (state.speaker) "扬声器已开" else "扬声器已关",
                                off = !state.speaker
                            ) { manager.toggleSpeaker() }
                            if (isVideo) {
                                WhiteCircleButton(
                                    icon = if (state.cameraOff) Icons.Default.VideocamOff else Icons.Default.Videocam,
                                    label = if (state.cameraOff) "摄像头已关" else "摄像头已开",
                                    off = state.cameraOff
                                ) { manager.toggleCamera() }
                            }
                        }

                        Spacer(Modifier.height(20.dp))

                        // 第二排：背景虚化 / 挂断 / 摄像头翻转
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            if (isVideo) {
                                SquareActionButton(
                                    icon = Icons.Default.BlurOn,
                                    label = "背景虚化",
                                    active = false,
                                    enabled = true
                                ) {
                                    Toast.makeText(context, "背景虚化功能暂未开放", Toast.LENGTH_SHORT).show()
                                }

                                Spacer(Modifier.width(28.dp))
                            }

                            CallCircleButton(
                                Color(0xFFE5484D),
                                Icons.Default.CallEnd,
                                if (state.status == CallManager.Status.DIALING) "取消" else "挂断",
                                size = 66.dp
                            ) {
                                if (state.status == CallManager.Status.DIALING) manager.cancel()
                                else manager.hangup()
                            }

                            if (isVideo) {
                                Spacer(Modifier.width(28.dp))

                                SquareActionButton(
                                    icon = Icons.Default.Cameraswitch,
                                    label = if (state.switchingCamera) "切换中" else "翻转",
                                    active = false,
                                    enabled = !state.switchingCamera,
                                    loading = state.switchingCamera
                                ) { manager.switchCamera() }
                            }
                        }
                    }
                }
            }
        }
    }
}

/* ------------------------------ 小窗（最小化） ------------------------------ */

@Composable
private fun MinimizedCallWindow(manager: CallManager) {
    val state by manager.state.collectAsStateWithLifecycle()
    val density = LocalDensity.current
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val widthPx = with(density) { 118.dp.toPx() }
        val heightPx = with(density) { 172.dp.toPx() }
        val maxW = with(density) { maxWidth.toPx() }
        val maxH = with(density) { maxHeight.toPx() }
        val margin = with(density) { 16.dp.toPx() }

        var position by remember(maxW, maxH) {
            mutableStateOf(Offset(maxW - widthPx - margin, 120f))
        }

        Box(
            modifier = Modifier
                .offset { IntOffset(position.x.roundToInt(), position.y.roundToInt()) }
                .size(118.dp, 172.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(Color.Black)
                .border(1.dp, Color.White.copy(alpha = 0.2f), RoundedCornerShape(14.dp))
                .pointerInput(Unit) {
                    detectTapGestures { manager.setMinimized(false) }
                }
                .pointerInput(maxW, maxH) {
                    detectDragGestures { change, dragAmount ->
                        change.consume()
                        position = Offset(
                            (position.x + dragAmount.x).coerceIn(0f, (maxW - widthPx).coerceAtLeast(0f)),
                            (position.y + dragAmount.y).coerceIn(0f, (maxH - heightPx).coerceAtLeast(0f))
                        )
                    }
                }
        ) {
            // 最小化小窗里同时保留两路画面：大画面 + 右上画中画（交换后大画面变成本地）
            val bigIsLocal = state.swapped || state.remoteStream == null
            VideoSurface(
                stream = if (bigIsLocal) state.localStream else state.remoteStream,
                mirror = bigIsLocal && state.frontCamera,
                modifier = Modifier.fillMaxSize()
            )
            val smallStream = if (bigIsLocal) state.remoteStream else state.localStream
            if (smallStream != null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                        .size(42.dp, 60.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color.Black)
                        .border(1.dp, Color.White.copy(alpha = 0.25f), RoundedCornerShape(8.dp))
                ) {
                    VideoSurface(
                        stream = smallStream,
                        mirror = !bigIsLocal && state.frontCamera,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }

            Text(
                statusText(state),
                color = Color.White.copy(alpha = 0.85f),
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.align(Alignment.BottomStart).padding(start = 6.dp, bottom = 8.dp)
            )

            // 右下角挂断
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(6.dp)
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(Color(0xFFE5484D))
                    .pointerInput(Unit) {
                        detectTapGestures { manager.hangup() }
                    },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Default.CallEnd,
                    contentDescription = "挂断",
                    tint = Color.White,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

/* ------------------------------ 组件 ------------------------------ */

@Composable
private fun RoundIconButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    description: String,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    onClick: () -> Unit
) {
    Box(
        modifier = modifier
            .size(40.dp)
            .clip(CircleShape)
            .background(if (active) Color.White else Color.White.copy(alpha = 0.18f))
            .pointerInput(Unit) { detectTapGestures { onClick() } },
        contentAlignment = Alignment.Center
    ) {
        Icon(
            icon,
            contentDescription = description,
            tint = if (active) Color(0xFF1A1A1A) else Color.White,
            modifier = Modifier.size(22.dp)
        )
    }
}

/** 微信风格的白色圆按钮（图标黑色 + 下方浅色文字） */
@Composable
private fun WhiteCircleButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    off: Boolean,
    onClick: () -> Unit
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            modifier = Modifier
                .size(64.dp)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = if (off) 0.35f else 0.92f))
                .pointerInput(Unit) { detectTapGestures { onClick() } },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                icon,
                contentDescription = label,
                tint = Color(0xFF1A1A1A),
                modifier = Modifier.size(28.dp)
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(label, color = Color.White.copy(alpha = 0.85f), style = MaterialTheme.typography.labelSmall)
    }
}

/** 挂断两侧的方形功能按钮（背景虚化 / 翻转） */
@Composable
private fun SquareActionButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    active: Boolean,
    enabled: Boolean,
    loading: Boolean = false,
    onClick: () -> Unit
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(
                    when {
                        !enabled -> Color.White.copy(alpha = if (loading) 0.24f else 0.08f)
                        active -> Color.White
                        else -> Color.White.copy(alpha = 0.16f)
                    }
                )
                .border(
                    1.dp,
                    Color.White.copy(alpha = if (active) 0f else 0.35f),
                    RoundedCornerShape(12.dp)
                )
                .pointerInput(Unit) {
                    detectTapGestures { if (enabled) onClick() }
                },
            contentAlignment = Alignment.Center
        ) {
            if (loading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.dp,
                    color = Color.White
                )
            } else {
                Icon(
                    icon,
                    contentDescription = label,
                    tint = when {
                        !enabled -> Color.White.copy(alpha = 0.3f)
                        active -> Color(0xFF1A1A1A)
                        else -> Color.White
                    },
                    modifier = Modifier.size(24.dp)
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            label,
            color = Color.White.copy(alpha = if (enabled || loading) 0.8f else 0.35f),
            style = MaterialTheme.typography.labelSmall
        )
    }
}

@Composable
private fun CallCircleButton(
    bg: Color,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    size: androidx.compose.ui.unit.Dp = 64.dp,
    onClick: () -> Unit
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            modifier = Modifier
                .size(size)
                .clip(CircleShape)
                .background(bg)
                .pointerInput(Unit) { detectTapGestures { onClick() } },
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = label, tint = Color.White, modifier = Modifier.size(28.dp))
        }
        Spacer(Modifier.height(4.dp))
        Text(label, color = Color.White.copy(alpha = 0.7f), style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun AvatarPlaceholder(name: String, size: androidx.compose.ui.unit.Dp) {
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(Color.White.copy(alpha = 0.16f)),
        contentAlignment = Alignment.Center
    ) {
        Text(
            name.take(1).ifBlank { "?" },
            color = Color.White,
            style = MaterialTheme.typography.headlineMedium
        )
    }
}

/**
 * WebRTC 视频渲染：SurfaceViewRenderer 常驻 remember，流变化只做 addSink/removeSink，
 * 避免 AndroidView.update 高频重绑导致画面叠加；镜像随朝向实时更新。
 */
@Composable
private fun VideoSurface(stream: MediaStream?, mirror: Boolean, modifier: Modifier) {
    val context = LocalContext.current
    val renderer = remember {
        SurfaceViewRenderer(context).apply {
            init(WebRtcSupport.eglBaseContext, null)
            setMirror(mirror)
            setEnableHardwareScaler(true)
        }
    }
    LaunchedEffect(mirror) { renderer.setMirror(mirror) }
    DisposableEffect(Unit) {
        onDispose {
            renderer.clearImage()
            renderer.release()
        }
    }
    DisposableEffect(stream) {
        val track = stream?.videoTracks?.firstOrNull() as? VideoTrack
        track?.addSink(renderer)
        onDispose { track?.removeSink(renderer) }
    }
    AndroidView(factory = { renderer }, modifier = modifier)
}

private fun statusText(state: CallManager.CallUiState): String = when (state.status) {
    CallManager.Status.DIALING -> state.hint.ifEmpty { "正在呼叫…" }
    CallManager.Status.RINGING -> state.hint.ifEmpty { "来电邀请" }
    CallManager.Status.ACTIVE ->
        if (state.remoteStream == null && state.mediaType == "video")
            state.hint.ifEmpty { "等待对方画面…" }
        else state.hint.ifEmpty { formatDuration(state.seconds) }
    else -> state.hint
}

private fun formatDuration(seconds: Int): String {
    val m = seconds / 60
    val s = seconds % 60
    return "%02d:%02d".format(m, s)
}