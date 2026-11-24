package com.im.nativeapp.ui.live

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.os.Handler
import android.os.Looper
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.im.nativeapp.core.config.SessionStore
import com.im.nativeapp.core.config.UiPrefs
import com.im.nativeapp.core.log.AppLog
import com.im.nativeapp.core.media.VideoPlayerHolder
import com.im.nativeapp.core.network.ApiClient
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

@HiltViewModel
class VideoPlayerViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val session: SessionStore,
    private val apiClient: ApiClient,
    val holder: VideoPlayerHolder
) : ViewModel() {
    // 路由 query 参数，Navigation 已做过 URL decode
    val fileUrl: String = savedStateHandle.get<String>("url") ?: ""
    val title: String = savedStateHandle.get<String>("title") ?: ""
    val coverUrl: String = savedStateHandle.get<String>("cover") ?: ""
    val width: Int = savedStateHandle.get<Int>("w") ?: 16
    val height: Int = savedStateHandle.get<Int>("h") ?: 9

    /** 列表页点击时已预建缓冲；兜底（深链接/异常路径）现场建 */
    fun player(): ExoPlayer? {
        holder.player?.let { return it }
        holder.prepare(fileUrl, UiPrefs.autoPlayVideo)
        return holder.player
    }

    fun coverFull(): String = session.resolveUrl(coverUrl) ?: ""
}

/**
 * 全屏视频播放页：
 * - 横版（宽≥高）真横屏全屏；竖版竖屏全屏
 * - ROTATION_ANIMATION_JUMPCUT：进/出的屏幕旋转直接跳切，无旋转动画
 * - 隐藏系统栏沉浸播放，退出恢复竖屏并回到视频列表原位置
 * - 竖屏：点画面暂停 / 再点播放，右上角「⋮」里选倍速
 * - 横屏：保持原样式（点画面显隐控制层，底部控制条含倍速）
 * - 长按画面 2 倍速，松手恢复所选倍速（两种方向都支持）
 */
@Suppress("DEPRECATION") // API 29- 的 legacy 沉浸标记必须保留
@Composable
fun VideoPlayerScreen(onBack: () -> Unit, vm: VideoPlayerViewModel = hiltViewModel()) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val landscape = vm.width >= vm.height

    DisposableEffect(Unit) {
        playerVisible = true
        val window = activity?.window
        applyImmersive(activity)
        // 关键：先给窗口设 JUMPCUT 再切方向 —— 旋转瞬间生效，无系统旋转动画
        window?.attributes = window?.attributes?.apply {
            rotationAnimation = WindowManager.LayoutParams.ROTATION_ANIMATION_JUMPCUT
        }
        activity?.requestedOrientation =
            if (landscape) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        // 点按钮/弹层抢焦点时系统栏会被重新显示（横屏表现为右侧竖排的返回/主页/菜单），
        // 这里在 insets 回调里立刻再隐藏一次，保证播放页始终沉浸
        val decor = window?.decorView
        if (decor != null) {
            ViewCompat.setOnApplyWindowInsetsListener(decor) { v, insets ->
                if (insets.isVisible(WindowInsetsCompat.Type.systemBars())) {
                    WindowCompat.getInsetsController(window, v)
                        .hide(WindowInsetsCompat.Type.systemBars())
                }
                ViewCompat.onApplyWindowInsets(v, insets)
            }
            // 触摸后系统会把导航栏重新亮出来：不论版本都监听，一旦出现立刻再收回去
            decor.setOnSystemUiVisibilityChangeListener { vis ->
                if (vis and View.SYSTEM_UI_FLAG_HIDE_NAVIGATION == 0) {
                    hideSystemBars(activity)
                }
            }
        }
        onDispose {
            playerVisible = false
            decor?.let {
                ViewCompat.setOnApplyWindowInsetsListener(it, null)
                it.setOnSystemUiVisibilityChangeListener(null)
            }
            // 退出同样 JUMPCUT 跳切回竖屏，再恢复窗口默认旋转行为
            activity?.window?.attributes = activity?.window?.attributes?.apply {
                rotationAnimation = WindowManager.LayoutParams.ROTATION_ANIMATION_JUMPCUT
            }
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            activity?.window?.let {
                it.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
                WindowCompat.getInsetsController(it, it.decorView)
                    .show(WindowInsetsCompat.Type.systemBars())
            }
            if (decor != null) {
                @Suppress("DEPRECATION")
                decor.systemUiVisibility = 0
            }
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    val player = remember { runCatching { vm.player() }.getOrNull() }
    if (player == null) {
        Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
            Text("视频地址无效", color = Color.White)
        }
        return
    }

    // 进入即自动播放（「视频自动播放」关闭时只 prepare 不 auto start）
    LaunchedEffect(player) {
        if (UiPrefs.autoPlayVideo) {
            if (player.playbackState == Player.STATE_IDLE) runCatching { player.prepare() }
            player.play()
        } else {
            player.playWhenReady = false
        }
    }

    // 首帧渲染前用封面占位（Coil 已缓存秒出），消除黑屏空窗
    var firstFrame by remember { mutableStateOf(false) }
    // 横屏控制层显隐：点按画面切换；竖屏常驻
    var controlsVisible by remember { mutableStateOf(true) }
    var playWhenReady by remember { mutableStateOf(player.playWhenReady) }
    var playbackState by remember { mutableStateOf(player.playbackState) }
    var playerError by remember { mutableStateOf<PlaybackException?>(null) }
    // 倍速：默认 1 倍；长按画面临时 2 倍，松手回到用户选择的速度
    var speed by remember { mutableStateOf(1f) }
    var boosting by remember { mutableStateOf(false) }
    var speedPanel by remember { mutableStateOf(false) }
    // 画中画：小窗里不需要控制层与手势
    val pipActive = VideoPipState.active
    LaunchedEffect(player) {
        // 播放器是单例复用的，进入新视频先复位倍速
        player.setPlaybackSpeed(1f)
        speed = 1f
    }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() { firstFrame = true }
            override fun onPlayWhenReadyChanged(ready: Boolean, reason: Int) { playWhenReady = ready }
            override fun onPlaybackStateChanged(state: Int) {
                playbackState = state
                if (state == Player.STATE_ENDED) controlsVisible = true
            }
            override fun onPlayerError(error: PlaybackException) {
                playerError = error
                playbackState = player.playbackState
                AppLog.w("PLAY", "播放失败 ${error.errorCodeName}: ${error.message}")
            }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }
    DisposableEffect(Unit) { onDispose { vm.holder.release() } }

    // 「视频广场」/聊天视频进入时登记宽高，供画中画设置窗口比例
    LaunchedEffect(vm.width, vm.height) {
        VideoPipState.aspectWidth = vm.width
        VideoPipState.aspectHeight = vm.height
    }

    // 兜底：个别 ROM 触摸后仍会把三键导航栏亮出来，低频复查并收回，
    // 保证任何区域的点击都不会让导航栏在屏幕上停留
    LaunchedEffect(Unit) {
        while (true) {
            if (playerVisible && !pipActive) hideSystemBars(activity)
            delay(500)
        }
    }
    // 退出画中画回到全屏：系统栏可能已恢复，重新进入沉浸
    LaunchedEffect(pipActive) {
        if (!pipActive && playerVisible) applyImmersive(activity)
    }
    // 低频自愈播放状态：个别机型回调顺序异常会让按钮图标与实际状态不一致（要按两三次）
    LaunchedEffect(player) {
        while (true) {
            playWhenReady = player.playWhenReady
            playbackState = player.playbackState
            delay(500)
        }
    }

    // 播放/暂停（竖屏点画面、底部按钮共用）：播完再点从头开始
    val togglePlay: () -> Unit = {
        val playing = player.playWhenReady && player.playbackState != Player.STATE_ENDED
        if (playing) {
            player.pause()
            playWhenReady = false
        } else {
            playerError = null
            if (player.playbackState == Player.STATE_IDLE) player.prepare()
            if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
            player.play()
            playWhenReady = true
        }
        playbackState = player.playbackState
        hideSystemBarsSoon(activity)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        // Surface 只在 factory 里绑定一次。
        // 绝不能在 update 里重绑：进度轮询会触发重组，反复 setVideoSurfaceView 会让
        // 视频画面被频繁重新挂载，表现为「播两秒就卡住」。
        AndroidView(
            factory = { ctx ->
                SurfaceView(ctx).also { player.setVideoSurfaceView(it) }
            },
            modifier = Modifier.fillMaxSize()
        )
        // 手势层只铺在画面区域：顶部/底部控制条各自吞掉点击，
        // 避免点标题、点进度条时误触发「暂停/显隐控制层」
        if (!pipActive) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(player, landscape) {
                        detectTapGestures(
                            onTap = {
                                if (landscape) controlsVisible = !controlsVisible else togglePlay()
                                hideSystemBarsSoon(activity)
                            },
                            onPress = {
                                // 手指一按下就收系统栏：部分 ROM 会把触摸当成「唤出导航栏」的交互
                                hideSystemBarsSoon(activity)
                                // 按住 300ms 以上进入 2 倍速（抖音手感），松手恢复所选倍速
                                val releasedQuickly = withTimeoutOrNull(300L) { tryAwaitRelease() }
                                if (releasedQuickly == null) {
                                    if (player.playWhenReady) {
                                        boosting = true
                                        player.setPlaybackSpeed(2f)
                                    }
                                    tryAwaitRelease()
                                    if (boosting) {
                                        boosting = false
                                        player.setPlaybackSpeed(speed)
                                    }
                                }
                            }
                        )
                    }
            )
        }
        // 首帧前的封面占位
        if (!firstFrame) {
            val cover = vm.coverFull()
            if (cover.isNotEmpty()) {
                coil.compose.AsyncImage(
                    model = cover,
                    contentDescription = null,
                    contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
        // 缓冲中转圈
        if (playerError == null && playWhenReady && playbackState == Player.STATE_BUFFERING) {
            CircularProgressIndicator(
                modifier = Modifier.align(Alignment.Center).size(44.dp),
                color = Color.White,
                strokeWidth = 3.dp
            )
        }
        // 长按加速提示
        if (boosting) {
            Text(
                "2x 倍速播放中",
                color = Color.White,
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 72.dp)
                    .background(Color.Black.copy(alpha = 0.5f), RoundedCornerShape(4.dp))
                    .padding(horizontal = 10.dp, vertical = 4.dp)
            )
        }
        // 播放失败浮层
        playerError?.let { err ->
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text("播放失败", color = Color.White, style = MaterialTheme.typography.titleMedium)
                Text(
                    err.message ?: "网络或格式异常",
                    color = Color.White.copy(alpha = 0.7f),
                    style = MaterialTheme.typography.bodySmall,
                    textAlign = TextAlign.Center,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 6.dp)
                )
                TextButton(onClick = {
                    playerError = null
                    if (player.playbackState == Player.STATE_IDLE) player.prepare()
                    player.seekTo(0)
                    player.play()
                    playWhenReady = true
                }) { Text("重试", color = Color.White) }
            }
        }

        // 竖屏控制层常驻；横屏沿用「点画面显隐」；画中画里全部收起
        if (!pipActive && (controlsVisible || !landscape)) {
            // 顶部返回条（渐变遮罩，白字）；竖屏右上角额外给「⋮」设置（倍速）
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopStart)
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Black.copy(alpha = 0.65f), Color.Transparent)
                        )
                    )
                    .padding(bottom = 12.dp)
                    // 顶部整条吞掉点击：点标题/空白不再触发暂停或显隐控制层
                    .pointerInput(Unit) { detectTapGestures { } }
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回", tint = Color.White)
                    }
                    Text(
                        vm.title.ifEmpty { "视频" },
                        color = Color.White,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (!landscape) {
                        IconButton(onClick = {
                            speedPanel = true
                            hideSystemBarsSoon(activity)
                        }) {
                            Icon(Icons.Default.MoreVert, contentDescription = "设置", tint = Color.White)
                        }
                    }
                }
            }
            // 底部控制条：进度轮询与拖拽状态都收在这一个 Composable 里，
            // 父级不再持有 positionMs，300ms 刷新只重组控制条本身
            PlayerControlBar(
                player = player,
                playWhenReady = playWhenReady,
                playbackState = playbackState,
                landscape = landscape,
                speed = speed,
                onToggle = togglePlay,
                onOpenSpeed = {
                    speedPanel = true
                    hideSystemBarsSoon(activity)
                },
                modifier = Modifier.align(Alignment.BottomStart)
            )
        }

        // 倍速面板：页内浮层而不是 DropdownMenu（Popup 窗口会抢焦点，导致系统导航栏重新出现）
        if (speedPanel) {
            SpeedPanel(
                current = speed,
                alignment = if (landscape) Alignment.BottomEnd else Alignment.TopEnd,
                modifier = if (landscape) Modifier.padding(end = 12.dp, bottom = 64.dp)
                else Modifier.padding(end = 12.dp, top = 56.dp),
                onDismiss = {
                    speedPanel = false
                    hideSystemBarsSoon(activity)
                },
                onPick = { s ->
                    speed = s
                    player.setPlaybackSpeed(s)
                    speedPanel = false
                    hideSystemBarsSoon(activity)
                }
            )
        }
    }
}

/**
 * 底部控制条。
 *
 * 进度/缓冲/总时长/拖拽位置全部由本组件自己持有并 300ms 轮询，
 * 变化只重组这一条；播放页其余部分（视频 Surface、封面、顶部栏）不再跟着刷新。
 */
@Composable
private fun PlayerControlBar(
    player: Player,
    playWhenReady: Boolean,
    playbackState: Int,
    landscape: Boolean,
    speed: Float,
    onToggle: () -> Unit,
    onOpenSpeed: () -> Unit,
    modifier: Modifier = Modifier
) {
    var positionMs by remember { mutableStateOf(player.currentPosition.coerceAtLeast(0)) }
    var bufferedMs by remember { mutableStateOf(player.bufferedPosition.coerceAtLeast(0)) }
    var durationMs by remember { mutableStateOf(player.duration.coerceAtLeast(0)) }
    // 拖动中的进度（松手才 seek，避免拖动过程被轮询回写顶掉）
    var dragMs by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(player) {
        while (true) {
            if (dragMs == null) {
                positionMs = player.currentPosition.coerceAtLeast(0)
                bufferedMs = player.bufferedPosition.coerceAtLeast(0)
                if (durationMs <= 0) durationMs = player.duration.coerceAtLeast(0)
            }
            delay(300)
        }
    }
    val shownMs = dragMs?.toLong() ?: positionMs
    val dur = durationMs.takeIf { it > 0 } ?: 1L
    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    listOf(Color.Transparent, Color.Black.copy(alpha = 0.75f))
                )
            )
            // 整条吞掉点击，避免操作控制条时误触发「点画面显隐」
            .pointerInput(Unit) { detectTapGestures { } }
            .padding(top = 32.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                // 底部留白：播放/倍速按钮抬离屏幕最下沿，避开手势导航的触摸感应区
                .padding(start = 8.dp, end = 8.dp, top = 4.dp, bottom = 18.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onToggle) {
                val playing = playWhenReady && playbackState != Player.STATE_ENDED
                Icon(
                    if (playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                    contentDescription = if (playing) "暂停" else "播放",
                    tint = Color.White,
                    modifier = Modifier.size(30.dp)
                )
            }
            Text(formatMs(shownMs), color = Color.White, style = MaterialTheme.typography.labelSmall)
            // 自定义进度条：底层缓冲 + 已播 + 可拖 thumb
            VideoProgressBar(
                position = shownMs.toFloat(),
                buffered = bufferedMs.toFloat(),
                duration = dur.toFloat(),
                onSeek = { dragMs = it },
                onSeekFinished = {
                    dragMs?.let { player.seekTo(it.toLong()) }
                    dragMs = null
                },
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 10.dp)
            )
            Text(formatMs(durationMs), color = Color.White, style = MaterialTheme.typography.labelSmall)
            // 横屏保留原样式：底部倍速入口（点开页内面板，不再用 Popup 弹窗）
            if (landscape) {
                TextButton(
                    onClick = onOpenSpeed,
                    modifier = Modifier.padding(start = 4.dp)
                ) {
                    Text(speedLabel(speed), color = Color.White, style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

/** 倍速选择面板（页内绘制，不用 Popup，避免系统栏被重新唤出） */
@Composable
private fun SpeedPanel(
    current: Float,
    alignment: Alignment,
    onDismiss: () -> Unit,
    onPick: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.35f))
            .pointerInput(Unit) { detectTapGestures { onDismiss() } }
    ) {
        Column(
            modifier = modifier
                .align(alignment)
                .width(150.dp)
                .background(Color(0xF01C1C1E), RoundedCornerShape(10.dp))
                .padding(vertical = 6.dp)
        ) {
            Text(
                "倍速播放",
                color = Color.White.copy(alpha = 0.6f),
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
            )
            listOf(1f, 1.25f, 1.5f, 2f).forEach { s ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onPick(s) }
                        .padding(horizontal = 16.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        speedLabel(s),
                        color = if (s == current) MaterialTheme.colorScheme.primary else Color.White,
                        style = MaterialTheme.typography.bodyMedium
                    )
                    if (s == current) {
                        Spacer(Modifier.weight(1f))
                        Icon(
                            Icons.Default.Check,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }
    }
}

/** 播放页是否仍在前台（延迟隐藏任务据此判断，避免退出后误伤其他页面的系统栏） */
@Volatile
private var playerVisible = false

/**
 * 画中画状态。
 * MainActivity 在 onPictureInPictureModeChanged 里写 active，播放页据此收起控制层与手势；
 * 宽高由播放页登记，供 MainActivity 进入画中画时设置窗口比例。
 */
object VideoPipState {
    var active by mutableStateOf(false)
    @Volatile
    var aspectWidth = 16
    @Volatile
    var aspectHeight = 9
}

/**
 * 进入沉浸全屏。
 *
 * 所有版本都同时下两套标记：
 * - 新接口 WindowInsetsController（API 30+ 的正路）；
 * - 旧标记 SYSTEM_UI_FLAG_IMMERSIVE_STICKY 等（国产 ROM / 三键导航基本只认这套）。
 * 只设 HIDE_NAVIGATION 时，用户一触摸屏幕系统就会把导航栏亮出来并常驻；
 * IMMERSIVE_STICKY 才会在短暂显示后自动缩回。
 */
private fun applyImmersive(activity: Activity?) {
    val window = activity?.window ?: return
    @Suppress("DEPRECATION")
    window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
    hideSystemBars(activity)
}

/** 立即隐藏系统栏（点按钮后系统会重新亮出导航键，这里主动再收一次，并重申沉浸行为） */
private fun hideSystemBars(activity: Activity?) {
    val window = activity?.window ?: return
    WindowCompat.getInsetsController(window, window.decorView).apply {
        systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        hide(WindowInsetsCompat.Type.systemBars())
    }
    @Suppress("DEPRECATION")
    window.decorView.systemUiVisibility = (
        View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            or View.SYSTEM_UI_FLAG_FULLSCREEN
            or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
            or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        )
}

/**
 * 触摸后系统栏的显示是异步的：有的 ROM 在 up 事件之后才把导航栏亮出来，
 * 单次 hide 会被覆盖。这里在几个时间点各收一次，压掉「点一下冒一下」的闪烁。
 * 页面销毁后（playerVisible=false）延迟任务直接跳过，避免把主页的系统栏也藏掉。
 */
private fun hideSystemBarsSoon(activity: Activity?) {
    if (!playerVisible) return
    hideSystemBars(activity)
    val handler = Handler(Looper.getMainLooper())
    listOf(80L, 260L, 520L).forEach { delayMs ->
        handler.postDelayed({ if (playerVisible) hideSystemBars(activity) }, delayMs)
    }
}

private fun speedLabel(s: Float): String = when (s) {
    1f -> "1.0x"
    1.25f -> "1.25x"
    1.5f -> "1.5x"
    2f -> "2.0x"
    else -> "${s}x"
}

private fun formatMs(ms: Long): String {
    val totalSec = (ms / 1000).coerceAtLeast(0)
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val s = totalSec % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

/**
 * 自定义视频进度条：
 * - 三层轨道：背景（半透明白）/ 缓冲（更透明白）/ 已播（纯白）
 * - 圆形 thumb，拖动时放大（带过渡动画）
 * - 点击任意位置跳转，拖动实时预览，松手才 seek
 */
@Composable
private fun VideoProgressBar(
    position: Float,
    buffered: Float,
    duration: Float,
    onSeek: (Float) -> Unit,
    onSeekFinished: () -> Unit,
    modifier: Modifier = Modifier
) {
    val fraction = (position / duration).coerceIn(0f, 1f)
    val bufferedFraction = (buffered / duration).coerceIn(0f, 1f)
    var dragging by remember { mutableStateOf(false) }
    val thumbRadius by animateFloatAsState(if (dragging) 9f else 6f, label = "thumbRadius")

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(30.dp)
            // 点击任意位置跳转
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    val f = (offset.x / size.width).coerceIn(0f, 1f)
                    onSeek(f * duration)
                    onSeekFinished()
                }
            }
            // 拖动 scrub
            .pointerInput(Unit) {
                var curFrac = 0f
                detectDragGestures(
                    onDragStart = { offset ->
                        dragging = true
                        curFrac = (offset.x / size.width).coerceIn(0f, 1f)
                        onSeek(curFrac * duration)
                    },
                    onDragEnd = { dragging = false; onSeekFinished() },
                    onDragCancel = { dragging = false; onSeekFinished() }
                ) { _, dragAmount ->
                    curFrac = (curFrac + dragAmount.x / size.width).coerceIn(0f, 1f)
                    onSeek(curFrac * duration)
                }
            },
        contentAlignment = Alignment.CenterStart
    ) {
        Canvas(modifier = Modifier.fillMaxWidth()) {
            val trackH = 4.dp.toPx()
            val y = size.height / 2
            // 背景
            drawRoundRect(
                color = Color.White.copy(alpha = 0.22f),
                topLeft = Offset(0f, y - trackH / 2),
                size = Size(size.width, trackH),
                cornerRadius = CornerRadius(trackH / 2)
            )
            // 缓冲
            if (bufferedFraction > 0f) {
                drawRoundRect(
                    color = Color.White.copy(alpha = 0.4f),
                    topLeft = Offset(0f, y - trackH / 2),
                    size = Size(size.width * bufferedFraction, trackH),
                    cornerRadius = CornerRadius(trackH / 2)
                )
            }
            // 已播
            drawRoundRect(
                color = Color.White,
                topLeft = Offset(0f, y - trackH / 2),
                size = Size(size.width * fraction, trackH),
                cornerRadius = CornerRadius(trackH / 2)
            )
            // 圆点 thumb
            drawCircle(
                color = Color.White,
                radius = thumbRadius.dp.toPx(),
                center = Offset(size.width * fraction, y)
            )
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
