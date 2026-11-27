package com.im.nativeapp

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.im.nativeapp.core.call.CallManager
import com.im.nativeapp.core.config.SessionStore
import com.im.nativeapp.core.config.SettingsStore
import com.im.nativeapp.core.push.ImPushService
import com.im.nativeapp.core.push.MessageNotifier
import com.im.nativeapp.data.WsDispatcher
import com.im.nativeapp.ui.call.CallOverlay
import com.im.nativeapp.ui.chat.ChatScreen
import com.im.nativeapp.ui.friend.AddFriendScreen
import com.im.nativeapp.ui.friend.FriendRequestsScreen
import com.im.nativeapp.ui.group.CreateGroupScreen
import com.im.nativeapp.ui.home.MainScreen
import com.im.nativeapp.ui.login.LoginScreen
import com.im.nativeapp.ui.live.LiveRoomScreen
import com.im.nativeapp.ui.theme.ImTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject
    lateinit var session: SessionStore

    @Inject
    lateinit var settings: SettingsStore

    @Inject
    lateinit var wsDispatcher: WsDispatcher

    @Inject
    lateinit var callManager: CallManager

    @Inject
    lateinit var videoPlayerHolder: com.im.nativeapp.core.media.VideoPlayerHolder

    /** 通知点击进入的会话 ID：onCreate/onNewIntent 写入，NavHost 就绪后消费 */
    private val pendingOpenConv = mutableStateOf<String?>(null)

    /** 当前导航路由：判断是否在视频播放页，决定按 Home 时是否进入画中画 */
    @Volatile
    private var currentRoute: String? = null

    // API 33+ 通知运行时权限：拒绝只是不弹系统通知，前台服务保活不受影响
    private val requestNotifPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // 登录态冷启动：拉起保活服务（顺带补 WS connect，connect 幂等可多处调用）
        if (session.isLoggedIn()) {
            runCatching { ContextCompat.startForegroundService(this, Intent(this, ImPushService::class.java)) }
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestNotifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        pendingOpenConv.value = intent.getStringExtra("openConversation")
        setContent {
            // 主题用可变状态承接：「我的」里改完立即重排生效，不必重启
            var themeMode by remember { mutableStateOf(settings.themeMode) }
            // 主题色/字号等本机设置变化时触发重组（UiPrefs 是同步快照，rev 只是刷新信号）
            val prefsRev by com.im.nativeapp.core.config.UiPrefs.rev.collectAsState()
            // 设置页改完回写这个状态（SettingsStore 已是单一事实源，这里只做触发）
            LaunchedEffect(Unit) {
                com.im.nativeapp.ui.theme.ThemeEvents.changes.collect { themeMode = settings.themeMode }
            }
            ImTheme(
                themeMode = themeMode,
                accent = com.im.nativeapp.core.config.UiPrefs.themeColor,
                fontScale = com.im.nativeapp.core.config.UiPrefs.fontScale
            ) {
                val nav = rememberNavController()
                // 记录当前路由：只有视频播放页允许按 Home 进小窗
                currentRoute = nav.currentBackStackEntryAsState().value?.destination?.route
                // 冷启动：有 token 先进行为主页（各仓库首拉失败会由 1002/2010 回登录页）
                val start = if (session.isLoggedIn()) "main" else "login"

                // 被顶下线：弹提示并强制回登录页（对齐 dispatch.js 的 kickout 处理）
                LaunchedEffect(Unit) {
                    wsDispatcher.kickout.collect { reason ->
                        Toast.makeText(this@MainActivity, reason, Toast.LENGTH_LONG).show()
                        nav.navigate("login") { popUpTo(0) { inclusive = true } }
                    }
                }

                // 点系统通知跳进对应会话（singleTask 下冷启动走 onCreate，热启动走 onNewIntent）
                LaunchedEffect(pendingOpenConv.value) {
                    val cid = pendingOpenConv.value
                    if (!cid.isNullOrEmpty() && session.isLoggedIn()) {
                        pendingOpenConv.value = null
                        nav.navigate("chat/$cid")
                    }
                }

                Box(Modifier.fillMaxSize()) {
                NavHost(navController = nav, startDestination = start) {
                    composable("login") {
                        LoginScreen(
                            onLoginSuccess = {
                                nav.navigate("main") { popUpTo("login") { inclusive = true } }
                            }
                        )
                    }
                    composable("main") {
                        MainScreen(
                            onOpenChat = { cid -> nav.navigate("chat/$cid") },
                            onOpenFriendRequests = { nav.navigate("friend-requests") },
                            onOpenAddFriend = { nav.navigate("add-friend") },
                            onOpenCreateGroup = { nav.navigate("group-create") },
                            onOpenLiveRoom = { roomId -> nav.navigate("live/$roomId") },
                            onOpenScan = { nav.navigate("scan") },
                            onOpenVideoPlayer = { v ->
                                // 点击即预建播放器缓冲，导航转场期间完成首帧 → 无缝切入
                                videoPlayerHolder.prepare(v.fileUrl, com.im.nativeapp.core.config.UiPrefs.autoPlayVideo)
                                val url = java.net.URLEncoder.encode(v.fileUrl ?: "", "UTF-8")
                                val title = java.net.URLEncoder.encode(v.title ?: "视频", "UTF-8")
                                val cover = java.net.URLEncoder.encode(v.coverUrl ?: "", "UTF-8")
                                nav.navigate("video-player?url=$url&title=$title&cover=$cover&w=${v.width ?: 16}&h=${v.height ?: 9}")
                            },
                            onOpenAi = { nav.navigate("ai") },
                            onOpenProfile = { nav.navigate("profile-edit") },
                            onOpenSettings = { nav.navigate("settings") },
                            onOpenFavorites = { nav.navigate("favorites") },
                            onOpenDating = { nav.navigate("dating") },
                            // 交友一级 Tab 内部的跳转
                            onOpenDatingPeer = { uid -> nav.navigate("dating/peer/$uid") },
                            onOpenDatingChat = { cid -> nav.navigate("chat/$cid") { popUpTo("main") } },
                            onOpenDatingPreferences = { nav.navigate("dating/preferences") },
                            onOpenDatingMoments = { nav.navigate("moments") },
                            onOpenDatingProfile = { nav.navigate("dating/profile") },
                            // 我的 → 远控 / 被控 / 开播
                            onOpenRemote = { nav.navigate("remote") },
                            onOpenRemoteAgent = { nav.navigate("remote/agent") },
                            onOpenGoLive = { nav.navigate("golive") },
                            onLogout = {
                                nav.navigate("login") { popUpTo("main") { inclusive = true } }
                            }
                        )
                    }
                    composable("settings") {
                        com.im.nativeapp.ui.profile.SettingsScreen(
                            page = "home",
                            onBack = { nav.popBackStack() },
                            onNavigate = { p -> nav.navigate("settings/$p") },
                            onLoggedOut = { nav.navigate("login") { popUpTo(0) { inclusive = true } } }
                        )
                    }
                    composable(
                        route = "settings/{page}",
                        arguments = listOf(navArgument("page") { type = NavType.StringType })
                    ) { entry ->
                        com.im.nativeapp.ui.profile.SettingsScreen(
                            page = entry.arguments?.getString("page") ?: "home",
                            onBack = { nav.popBackStack() },
                            onNavigate = { p -> nav.navigate("settings/$p") },
                            onLoggedOut = { nav.navigate("login") { popUpTo(0) { inclusive = true } } }
                        )
                    }
                    composable(
                        route = "chat/{conversationId}",
                        arguments = listOf(navArgument("conversationId") { type = NavType.StringType })
                    ) {
                        ChatScreen(
                            onBack = { nav.popBackStack() },
                            onOpenGroupManage = { gid -> nav.navigate("group-manage/$gid") },
                            onOpenVideo = { url, title, w, h ->
                                // 聊天视频消息（走文件通道）：点击全屏播放，复用视频广场的播放器
                                videoPlayerHolder.prepare(url, com.im.nativeapp.core.config.UiPrefs.autoPlayVideo)
                                val eUrl = java.net.URLEncoder.encode(url, "UTF-8")
                                val eTitle = java.net.URLEncoder.encode(title, "UTF-8")
                                nav.navigate("video-player?url=$eUrl&title=$eTitle&cover=&w=$w&h=$h")
                            }
                        )
                    }
                    composable(
                        route = "group-manage/{groupId}",
                        arguments = listOf(navArgument("groupId") { type = NavType.StringType })
                    ) {
                        com.im.nativeapp.ui.group.GroupManageScreen(onBack = { nav.popBackStack() })
                    }
                    composable(
                        route = "live/{roomId}",
                        arguments = listOf(navArgument("roomId") { type = NavType.StringType })
                    ) {
                        LiveRoomScreen(roomId = it.arguments?.getString("roomId") ?: "", onBack = { nav.popBackStack() })
                    }
                    composable("friend-requests") {
                        FriendRequestsScreen(
                            onBack = { nav.popBackStack() },
                            onOpenChat = { cid ->
                                nav.navigate("chat/$cid") { popUpTo("main") }
                            }
                        )
                    }
                    composable("add-friend") {
                        AddFriendScreen(onBack = { nav.popBackStack() })
                    }
                    composable("ai") {
                        com.im.nativeapp.ui.ai.AiScreen(onBack = { nav.popBackStack() })
                    }
                    // 扫一扫：识别电脑网页上的登录二维码，确认后让网页免密登录
                    composable("scan") {
                        com.im.nativeapp.ui.scan.QrScanScreen(onBack = { nav.popBackStack() })
                    }
                    composable(
                        route = "video-player?url={url}&title={title}&cover={cover}&w={w}&h={h}",
                        arguments = listOf(
                            navArgument("url") { type = NavType.StringType; defaultValue = "" },
                            navArgument("title") { type = NavType.StringType; defaultValue = "" },
                            navArgument("cover") { type = NavType.StringType; defaultValue = "" },
                            navArgument("w") { type = NavType.IntType; defaultValue = 16 },
                            navArgument("h") { type = NavType.IntType; defaultValue = 9 }
                        )
                    ) {
                        com.im.nativeapp.ui.live.VideoPlayerScreen(onBack = { nav.popBackStack() })
                    }
                    composable("profile-edit") {
                        com.im.nativeapp.ui.profile.ProfileEditScreen(onBack = { nav.popBackStack() })
                    }
                    // 我的收藏（用户维度私有：只存服务端，不推送其他成员）
                    composable("favorites") {
                        com.im.nativeapp.ui.profile.FavoritesScreen(onBack = { nav.popBackStack() })
                    }

                    // ==================== 远程控制 / 手机开播 ====================
                    composable("remote") {
                        com.im.nativeapp.ui.remote.RemoteHomeScreen(onBack = { nav.popBackStack() })
                    }
                    composable("remote/agent") {
                        com.im.nativeapp.ui.remote.RemoteAgentScreen(onBack = { nav.popBackStack() })
                    }
                    composable("golive") {
                        com.im.nativeapp.ui.live.GoLiveScreen(onBack = { nav.popBackStack() })
                    }

                    // ==================== 交友域 ====================
                    composable("dating") {
                        com.im.nativeapp.ui.dating.DatingHomeScreen(
                            onBack = { nav.popBackStack() },
                            onOpenPeer = { uid -> nav.navigate("dating/peer/$uid") },
                            onOpenChat = { cid -> nav.navigate("chat/$cid") { popUpTo("main") } },
                            onOpenPreferences = { nav.navigate("dating/preferences") },
                            onOpenMoments = { nav.navigate("moments") },
                            onOpenMyProfile = { nav.navigate("dating/profile") }
                        )
                    }
                    composable("dating/profile") {
                        com.im.nativeapp.ui.dating.DatingProfileScreen(
                            onBack = { nav.popBackStack() },
                            onOpenEdit = { nav.navigate("dating/profile/edit") },
                            onOpenPhotos = { nav.navigate("dating/photos") },
                            onOpenTags = { nav.navigate("dating/tags") },
                            onOpenPrivacy = { nav.navigate("dating/privacy") }
                        )
                    }
                    composable("dating/profile/edit") {
                        com.im.nativeapp.ui.dating.DatingEditScreen(onBack = { nav.popBackStack() })
                    }
                    composable("dating/photos") {
                        com.im.nativeapp.ui.dating.DatingPhotoWallScreen(onBack = { nav.popBackStack() })
                    }
                    composable("dating/tags") {
                        com.im.nativeapp.ui.dating.DatingTagScreen(onBack = { nav.popBackStack() })
                    }
                    composable("dating/privacy") {
                        com.im.nativeapp.ui.dating.DatingPrivacyScreen(onBack = { nav.popBackStack() })
                    }
                    composable("dating/preferences") {
                        com.im.nativeapp.ui.dating.DatingPreferenceScreen(onBack = { nav.popBackStack() })
                    }
                    composable(
                        route = "dating/peer/{userId}",
                        arguments = listOf(navArgument("userId") { type = NavType.StringType })
                    ) { entry ->
                        com.im.nativeapp.ui.dating.DatingPeerScreen(
                            userId = entry.arguments?.getString("userId") ?: "",
                            onBack = { nav.popBackStack() },
                            onOpenChat = { cid -> nav.navigate("chat/$cid") { popUpTo("main") } }
                        )
                    }
                    composable("moments") {
                        com.im.nativeapp.ui.dating.MomentFeedScreen(
                            onBack = { nav.popBackStack() },
                            onOpenPeer = { uid -> nav.navigate("dating/peer/$uid") },
                            onOpenMoment = { id -> nav.navigate("moments/$id") }
                        )
                    }
                    // 静态路由要注册在 {momentId} 之前，否则会被参数路由吃掉
                    composable("moments/mine") {
                        com.im.nativeapp.ui.dating.MyMomentsScreen(
                            onBack = { nav.popBackStack() },
                            onOpenMoment = { id -> nav.navigate("moments/$id") }
                        )
                    }
                    composable(
                        route = "moments/{momentId}",
                        arguments = listOf(navArgument("momentId") { type = NavType.StringType })
                    ) { entry ->
                        com.im.nativeapp.ui.dating.MomentDetailScreen(
                            momentId = entry.arguments?.getString("momentId") ?: "",
                            onBack = { nav.popBackStack() },
                            onOpenPeer = { uid -> nav.navigate("dating/peer/$uid") }
                        )
                    }
                    composable("group-create") {
                        CreateGroupScreen(
                            onBack = { nav.popBackStack() },
                            onOpenChat = { cid ->
                                nav.navigate("chat/$cid") { popUpTo("main") }
                            }
                        )
                    }
                }

                // 通话浮层：盖在一切路由之上，CallManager 状态驱动显隐
                CallOverlay(callManager)
                // 调试日志浮层：设置页开启后常驻右上角，结束时可导出
                com.im.nativeapp.ui.debug.DebugLogOverlay()
                }
            }
        }
    }

    /** 播放页按 Home：进入画中画继续播放（Android 8.0+） */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        if (currentRoute?.startsWith("video-player") != true) return
        val w = com.im.nativeapp.ui.live.VideoPipState.aspectWidth.coerceAtLeast(1)
        val h = com.im.nativeapp.ui.live.VideoPipState.aspectHeight.coerceAtLeast(1)
        // 系统只接受 0.42~2.39 的宽高比，超出的按边界夹住
        val ratio = (w.toFloat() / h).coerceIn(0.42f, 2.39f)
        val params = android.app.PictureInPictureParams.Builder()
            .setAspectRatio(android.util.Rational((ratio * 1000).toInt(), 1000))
            .build()
        runCatching { enterPictureInPictureMode(params) }
    }

    /** 画中画状态同步给播放页：小窗里收起控制层与手势 */
    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: android.content.res.Configuration
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        com.im.nativeapp.ui.live.VideoPipState.active = isInPictureInPictureMode
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra("openConversation")?.let { pendingOpenConv.value = it }
    }

    // 前台静默（对齐 Web 端：App 可见时不弹系统通知）
    override fun onResume() {
        super.onResume()
        MessageNotifier.appForeground = true
    }

    override fun onPause() {
        super.onPause()
        MessageNotifier.appForeground = false
    }
}
