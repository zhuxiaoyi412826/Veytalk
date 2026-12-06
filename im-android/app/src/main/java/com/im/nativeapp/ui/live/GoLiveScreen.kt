package com.im.nativeapp.ui.live

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.view.SurfaceHolder
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.SwitchCamera
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.im.nativeapp.core.call.WebRtcSupport
import com.im.nativeapp.core.live.LiveStreamManager
import com.pedro.library.view.OpenGlView
import kotlinx.coroutines.delay
import org.webrtc.RendererCommon
import org.webrtc.SurfaceViewRenderer
import java.util.Locale

/**
 * 手机开播页（主播端）：相机预览 + 开播参数 + 推流状态 + 结束直播。
 *
 * 推流期间离开本页会停止推流（页面销毁时统一收口），
 * 因此顶部返回与系统返回都会先弹确认框，由主播选择「结束直播」或「留在本页」。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GoLiveScreen(
    onBack: () -> Unit,
    vm: GoLiveViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }

    val starting by vm.starting.collectAsStateWithLifecycle()
    val streaming by vm.streaming.collectAsStateWithLifecycle()
    val playUrl by vm.playUrl.collectAsStateWithLifecycle()
    val needRtmpBase by vm.needRtmpBase.collectAsStateWithLifecycle()
    val rtmpBase by vm.rtmpBase.collectAsStateWithLifecycle()
    val toast by vm.toast.collectAsStateWithLifecycle()
    val errorDetail by vm.errorDetail.collectAsStateWithLifecycle()
    val suggestWhip by vm.suggestWhip.collectAsStateWithLifecycle()

    var title by rememberSaveable { mutableStateOf("") }
    var resolution by rememberSaveable { mutableStateOf("720p") }
    var bitrateKbps by rememberSaveable { mutableStateOf(2000) }
    var showExitDialog by remember { mutableStateOf(false) }
    var hasPermission by remember { mutableStateOf(hasAvPermission(context)) }

    // 进入页面后保持常亮（推流时屏幕熄灭会被系统限制相机）
    val rootView = LocalView.current
    DisposableEffect(Unit) {
        rootView.keepScreenOn = true
        onDispose { rootView.keepScreenOn = false }
    }

    val notificationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* 通知权限可选：拒绝只影响状态栏通知，不影响推流 */ }

    val askNotificationIfNeeded: () -> Unit = {
        if (Build.VERSION.SDK_INT >= 33) {
            val granted = ContextCompat.checkSelfPermission(
                context, Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) runCatching { notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }
        }
    }

    // 相机 + 麦克风是开播硬前提，拒绝就给提示且不放行
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        hasPermission = result[Manifest.permission.CAMERA] == true &&
            result[Manifest.permission.RECORD_AUDIO] == true
        if (hasPermission) {
            askNotificationIfNeeded()
        } else {
            Toast.makeText(context, "需要相机与麦克风权限才能开播", Toast.LENGTH_LONG).show()
        }
    }

    LaunchedEffect(Unit) {
        if (hasPermission) {
            askNotificationIfNeeded()
        } else {
            permissionLauncher.launch(
                arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
            )
        }
    }

    LaunchedEffect(toast) {
        toast?.let {
            Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
            vm.consumeToast()
        }
    }

    // 离开页面即停推：先收尾业务（关房/停服务），再释放相机
    DisposableEffect(Unit) {
        onDispose {
            vm.onLeavePage()
            LiveStreamManager.release()
        }
    }

    // 推流中返回：先确认，避免误触把直播关掉
    BackHandler {
        if (streaming) showExitDialog = true else onBack()
    }

    val previewView = remember { OpenGlView(context) }
    val surfaceReady = remember { mutableStateOf(false) }
    val streamingState = rememberUpdatedState(streaming)

    // 已推流时长（mm:ss）
    var elapsedSec by remember { mutableIntStateOf(0) }
    LaunchedEffect(streaming) {
        if (!streaming) {
            elapsedSec = 0
            return@LaunchedEffect
        }
        val startAt = SystemClock.elapsedRealtime()
        while (true) {
            elapsedSec = ((SystemClock.elapsedRealtime() - startAt) / 1000L).toInt()
            delay(1000)
        }
    }

    Scaffold(
        containerColor = Color.Black,
        topBar = {
            TopAppBar(
                title = { Text("手机开播", color = Color.White) },
                navigationIcon = {
                    IconButton(onClick = { if (streaming) showExitDialog = true else onBack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回", tint = Color.White)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Black)
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            // ---------------- 相机预览 ----------------
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .background(Color.Black)
            ) {
                if (vm.whipMode) {
                    // 方案 B：WebRTC 预览用 libwebrtc 的 SurfaceViewRenderer（OpenGlView 只适用于 RTMP 采集）
                    val whipPreview = remember {
                        SurfaceViewRenderer(context).apply {
                            init(WebRtcSupport.eglBaseContext, null)
                            setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FILL)
                            setMirror(true)
                        }
                    }
                    AndroidView(factory = { whipPreview }, modifier = Modifier.fillMaxSize())
                    LaunchedEffect(hasPermission) {
                        if (hasPermission) {
                            vm.attachWhipPreview(whipPreview)
                            vm.startWhipPreview()
                        }
                    }
                    DisposableEffect(Unit) {
                        onDispose {
                            vm.detachWhipPreview()
                            runCatching { whipPreview.release() }
                        }
                    }
                } else {
                    AndroidView(
                        factory = {
                            previewView.holder.addCallback(object : SurfaceHolder.Callback {
                                override fun surfaceCreated(holder: SurfaceHolder) {
                                    surfaceReady.value = true
                                }

                                override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                                }

                                override fun surfaceDestroyed(holder: SurfaceHolder) {
                                    surfaceReady.value = false
                                    // Surface 销毁（退出/旋转）时相机已不可用；推流中交给业务层收尾
                                    if (!streamingState.value) LiveStreamManager.release()
                                }
                            })
                            previewView
                        },
                        modifier = Modifier.fillMaxSize()
                    )

                    // Surface 就绪且拿到权限后绑定推流器（RootEncoder 要求预览视图先可用）
                    LaunchedEffect(hasPermission, surfaceReady.value, activity) {
                        if (hasPermission && surfaceReady.value && activity != null) {
                            LiveStreamManager.attach(activity, previewView)
                        }
                    }
                }

                if (!hasPermission) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.Black.copy(alpha = 0.7f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            "需要相机与麦克风权限\n授权后才能预览与开播",
                            color = Color.White,
                            textAlign = TextAlign.Center,
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }

                if (streaming) {
                    Row(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(12.dp)
                            .background(Color(0xCC000000), RoundedCornerShape(50))
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .background(Color(0xFFE64340), CircleShape)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            "直播中 · 已推流 ${formatElapsed(elapsedSec)}",
                            color = Color.White,
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                    Text(
                        "离开此页会结束直播",
                        color = Color.White,
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(12.dp)
                            .background(Color(0x99000000), RoundedCornerShape(6.dp))
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }

                IconButton(
                    onClick = { if (hasPermission) vm.switchCamera() },
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(12.dp)
                        .background(Color.Black.copy(alpha = 0.35f), CircleShape)
                ) {
                    Icon(
                        Icons.Default.SwitchCamera,
                        contentDescription = "切换前后摄像头",
                        tint = Color.White
                    )
                }
            }

            // ---------------- 参数面板 / 直播中信息 ----------------
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (!streaming) {
                        OutlinedTextField(
                            value = title,
                            onValueChange = { if (it.length <= 40) title = it },
                            label = { Text("直播标题") },
                            singleLine = true,
                            supportingText = { Text("${title.length}/40") },
                            modifier = Modifier.fillMaxWidth()
                        )

                        Text("分辨率", style = MaterialTheme.typography.labelLarge)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("720p", "1080p").forEach { item ->
                                FilterChip(
                                    selected = resolution == item,
                                    onClick = { resolution = item },
                                    label = { Text(item) }
                                )
                            }
                        }

                        Text("码率", style = MaterialTheme.typography.labelLarge)
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            listOf(1500, 2500, 4000).forEach { item ->
                                FilterChip(
                                    selected = bitrateKbps == item,
                                    onClick = { bitrateKbps = item },
                                    label = { Text("$item kbps") }
                                )
                            }
                        }

                        // 仅在上次开播没拿到后端 rtmpPushUrl 时出现，允许主播手填后重试
                        if (needRtmpBase) {
                            OutlinedTextField(
                                value = rtmpBase,
                                onValueChange = vm::setRtmpBase,
                                label = { Text("RTMP 服务器地址") },
                                placeholder = { Text("rtmp://192.168.1.2:1935") },
                                singleLine = true,
                                supportingText = {
                                    Text("将拼接为 地址/live/{roomId}?token={streamKey}")
                                },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }

                        if (!hasPermission) {
                            Text(
                                "请先授予相机与麦克风权限",
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }

                        Button(
                            onClick = { vm.startLive(title, resolution, bitrateKbps) },
                            enabled = hasPermission && title.isNotBlank() && !starting,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                        ) {
                            if (starting) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary
                                )
                                Spacer(Modifier.width(8.dp))
                                Text("正在开播…")
                            } else {
                                Text("开始直播")
                            }
                        }

                        Text(
                            "提示：推流期间离开此页会结束直播。",
                            color = MaterialTheme.colorScheme.secondary,
                            style = MaterialTheme.typography.bodySmall
                        )
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    "观看地址",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.secondary
                                )
                                Text(
                                    playUrl?.takeIf { it.isNotBlank() } ?: "后端未返回观看地址",
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            IconButton(onClick = {
                                val url = playUrl
                                if (url.isNullOrBlank()) {
                                    Toast.makeText(context, "暂无观看地址", Toast.LENGTH_SHORT).show()
                                } else {
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    cm.setPrimaryClip(ClipData.newPlainText("playUrl", url))
                                    Toast.makeText(context, "观看地址已复制", Toast.LENGTH_SHORT).show()
                                }
                            }) {
                                Icon(Icons.Default.ContentCopy, contentDescription = "复制观看地址")
                            }
                        }

                        Text(
                            "弹幕提示：观众可在直播间实时观看并发送弹幕，本页只展示推流状态。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.secondary
                        )

                        Button(
                            onClick = { vm.stopLive() },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color(0xFFE64340),
                                contentColor = Color.White
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                        ) {
                            Text("结束直播", fontWeight = FontWeight.Medium)
                        }
                    }
                }
            }
        }
    }

    if (showExitDialog) {
        AlertDialog(
            onDismissRequest = { showExitDialog = false },
            title = { Text("结束直播？") },
            text = { Text("离开此页会结束当前直播，观众将无法继续观看。") },
            confirmButton = {
                TextButton(onClick = {
                    showExitDialog = false
                    vm.stopLive()
                    onBack()
                }) {
                    Text("结束直播", color = Color(0xFFE64340))
                }
            },
            dismissButton = {
                TextButton(onClick = { showExitDialog = false }) {
                    Text("留在本页")
                }
            }
        )
    }

    // 失败详情：吐司只给一句结论，这里给完整原始错误 + 地址 + 排查步骤，可整段复制
    errorDetail?.let { detail ->
        AlertDialog(
            onDismissRequest = { vm.dismissErrorDetail() },
            title = { Text("开播失败") },
            text = {
                SelectionContainer {
                    Text(
                        detail,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier
                            .heightIn(max = 360.dp)
                            .verticalScroll(rememberScrollState())
                    )
                }
            },
            confirmButton = {
                Row {
                    if (suggestWhip) {
                        TextButton(onClick = { vm.switchToWhipMode() }) { Text("改用 WHIP") }
                    }
                    TextButton(onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("live-error", detail))
                        Toast.makeText(context, "已复制全部错误信息", Toast.LENGTH_SHORT).show()
                    }) {
                        Text("复制全部")
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { vm.dismissErrorDetail() }) { Text("关闭") }
            }
        )
    }
}

/** 是否已拿到相机 + 麦克风权限（未授权时页面只展示遮罩，不启动预览） */
private fun hasAvPermission(context: Context): Boolean {
    val camera = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA)
    val audio = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
    return camera == PackageManager.PERMISSION_GRANTED && audio == PackageManager.PERMISSION_GRANTED
}

/** Compose 的 LocalContext 通常是 Activity，但被 ContextWrapper 包一层时逐层解包 */
private fun Context.findActivity(): Activity? {
    var ctx: Context? = this
    while (ctx is ContextWrapper) {
        if (ctx is Activity) return ctx
        ctx = ctx.baseContext
    }
    return ctx as? Activity
}

private fun formatElapsed(seconds: Int): String {
    val m = seconds / 60
    val s = seconds % 60
    return String.format(Locale.US, "%02d:%02d", m, s)
}
