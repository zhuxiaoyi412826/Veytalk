package com.im.nativeapp.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.im.nativeapp.ui.friend.FriendTab
import com.im.nativeapp.ui.live.LiveTab
import com.im.nativeapp.ui.profile.ProfileTab

/**
 * 登录后的主容器：底部四 Tab（消息 / 好友 / 视频 / 我的）。
 * 群聊并入好友页的「群聊」入口（对齐微信通讯录）；直播列表已下线，仅保留视频板块。
 * 各 Tab 内容保活：用 when 切换会把离开的组合销毁，这里用「全部常驻 + 显隐」保住滚动位置与输入态。
 */
@Composable
fun MainScreen(
    onOpenChat: (String) -> Unit,
    onOpenFriendRequests: () -> Unit,
    onOpenAddFriend: () -> Unit,
    onOpenCreateGroup: () -> Unit,
    onOpenLiveRoom: (String) -> Unit,
    onOpenScan: () -> Unit = {},
    onOpenVideoPlayer: (com.im.nativeapp.core.network.VideoVO) -> Unit = {},
    onOpenAi: () -> Unit = {},
    onOpenProfile: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onOpenFavorites: () -> Unit = {},
    onOpenDating: () -> Unit = {},
    // 交友作为底部一级 Tab 后的页内跳转
    onOpenDatingPeer: (String) -> Unit = {},
    onOpenDatingChat: (String) -> Unit = {},
    onOpenDatingPreferences: () -> Unit = {},
    onOpenDatingMoments: () -> Unit = {},
    onOpenDatingProfile: () -> Unit = {},
    onOpenRemote: () -> Unit = {},
    onOpenRemoteAgent: () -> Unit = {},
    onOpenGoLive: () -> Unit = {},
    onLogout: () -> Unit,
    vm: MainViewModel = hiltViewModel()
) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    // 底部「+」上传请求：自增一次代表一次点击，视频页消费后立刻归零
    var uploadRequest by rememberSaveable { mutableIntStateOf(0) }
    val totalUnread by vm.totalUnread.collectAsStateWithLifecycle()
    val pendingCount by vm.pendingCount.collectAsStateWithLifecycle()

    // 登录态被服务端判定失效（1002/2010）→ 回登录页
    LaunchedEffect(Unit) {
        vm.forceLogin.collect { onLogout() }
    }

    // 微信导航样式：无 pill 指示器，图标文字选中变绿
    val navItemColors = androidx.compose.material3.NavigationBarItemDefaults.colors(
        selectedIconColor = MaterialTheme.colorScheme.primary,
        selectedTextColor = MaterialTheme.colorScheme.primary,
        indicatorColor = androidx.compose.ui.graphics.Color.Transparent
    )

    Scaffold(
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = tab == 0,
                    onClick = { tab = 0 },
                    colors = navItemColors,
                    icon = {
                        BadgedBox(badge = { if (totalUnread > 0) Badge { Text(if (totalUnread > 99) "99+" else totalUnread.toString()) } }) {
                            Icon(Icons.Default.Forum, contentDescription = "消息")
                        }
                    },
                    label = { Text("消息") }
                )
                NavigationBarItem(
                    selected = tab == 1,
                    onClick = { tab = 1 },
                    colors = navItemColors,
                    icon = {
                        BadgedBox(badge = { if (pendingCount > 0) Badge { Text(pendingCount.toString()) } }) {
                            Icon(Icons.Default.Person, contentDescription = "好友")
                        }
                    },
                    label = { Text("好友") }
                )
                NavigationBarItem(
                    selected = tab == 2,
                    // 视频页时这一格变成「+」发布入口；其它页保持「视频」用于切回视频页
                    onClick = {
                        if (tab == 2) uploadRequest++ else tab = 2
                    },
                    colors = navItemColors,
                    icon = {
                        if (tab == 2) {
                            // 抖音式加号：圆角矩形块内一个白 +
                            Box(
                                modifier = Modifier
                                    .width(44.dp)
                                    .height(28.dp)
                                    .clip(RoundedCornerShape(7.dp))
                                    .background(MaterialTheme.colorScheme.primary),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    Icons.Default.Add,
                                    contentDescription = "上传视频",
                                    tint = Color.White,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        } else {
                            Icon(Icons.Default.PlayCircle, contentDescription = "视频")
                        }
                    },
                    label = if (tab == 2) null else {
                        { Text("视频") }
                    }
                )
                NavigationBarItem(
                    selected = tab == 3,
                    onClick = { tab = 3 },
                    colors = navItemColors,
                    icon = { Icon(Icons.Default.Favorite, contentDescription = "交友") },
                    label = { Text("交友") }
                )
                NavigationBarItem(
                    selected = tab == 4,
                    onClick = { tab = 4 },
                    colors = navItemColors,
                    icon = { Icon(Icons.Default.AccountCircle, contentDescription = "我的") },
                    label = { Text("我的") }
                )
            }
        }
    ) { padding ->
        androidx.compose.foundation.layout.Box(modifier = Modifier.padding(padding)) {
            when (tab) {
                0 -> ConversationTab(
                    onOpenChat = onOpenChat,
                    onOpenScan = onOpenScan,
                    onOpenAddFriend = onOpenAddFriend,
                    onOpenCreateGroup = onOpenCreateGroup,
                    onOpenDating = onOpenDating
                )
                1 -> FriendTab(
                    onOpenChat = onOpenChat,
                    onOpenRequests = onOpenFriendRequests,
                    onOpenAddFriend = onOpenAddFriend,
                    onOpenCreateGroup = onOpenCreateGroup
                )
                2 -> LiveTab(
                    onOpenRoom = onOpenLiveRoom,
                    onOpenVideoPlayer = onOpenVideoPlayer,
                    uploadRequest = uploadRequest,
                    onUploadHandled = { uploadRequest = 0 }
                )
                // 交友作为一级 Tab：不显示返回箭头，其余跳转走独立路由
                3 -> com.im.nativeapp.ui.dating.DatingHomeScreen(
                    onBack = {},
                    onOpenPeer = onOpenDatingPeer,
                    onOpenChat = onOpenDatingChat,
                    onOpenPreferences = onOpenDatingPreferences,
                    onOpenMoments = onOpenDatingMoments,
                    onOpenMyProfile = onOpenDatingProfile,
                    showBack = false
                )
                4 -> ProfileTab(
                    onOpenSettings = onOpenSettings,
                    onOpenProfile = onOpenProfile,
                    onOpenFavorites = onOpenFavorites,
                    onOpenAi = onOpenAi,
                    onOpenRemote = onOpenRemote,
                    onOpenRemoteAgent = onOpenRemoteAgent,
                    onOpenGoLive = onOpenGoLive
                )
            }
        }
    }
}
