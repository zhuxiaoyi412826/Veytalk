package com.im.nativeapp.ui.remote

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.im.nativeapp.core.remote.RemoteAgentManager
import com.im.nativeapp.core.remote.ScreenAccessibilityService
import kotlinx.coroutines.delay

/**
 * 「远程协助·被控端」设置页。
 *
 * <p>状态全部来自 [RemoteAgentManager.state]（前台服务写入），本页不做长生命周期
 * 的 ViewModel —— 被控端的真相在服务进程里，页面只是观察者和开关入口。
 *
 * <p>开启前必须弹风险确认：远控会把屏幕内容实时传给对方，这件事不能靠用户
 * 自己从「开关」两个字里体会；确认框同时说明系统能力边界（FLAG_SECURE 黑屏等）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RemoteAgentScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val state by RemoteAgentManager.state.collectAsStateWithLifecycle()

    var enabled by remember { mutableStateOf(RemoteAgentManager.isAllowControl(context)) }
    var deviceName by remember { mutableStateOf(RemoteAgentManager.deviceName(context)) }
    var accessCode by remember { mutableStateOf(RemoteAgentManager.accessCode(context)) }
    var accessibilityOn by remember { mutableStateOf(ScreenAccessibilityService.isEnabled(context)) }
    var showConfirm by remember { mutableStateOf(false) }

    // 服务是开关的唯一事实源：服务因故停止时开关要跟着回弹，不能显示「开着」却连不上
    LaunchedEffect(state.enabled) {
        enabled = state.enabled
    }

    // 从系统无障碍设置页返回不会触发重组，轮询一次成本极低且不会漏状态
    LaunchedEffect(Unit) {
        while (true) {
            accessibilityOn = ScreenAccessibilityService.isEnabled(context)
            delay(1500)
        }
    }

    // API 33+ 通知权限：没有它邀请通知弹不出来，用户就没法在通知里点「同意」
    val notifPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("远程协助（被控端）") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            RiskCard()

            StatusCard(state)

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("设备信息", style = MaterialTheme.typography.titleMedium)
                    OutlinedTextField(
                        value = deviceName,
                        onValueChange = { if (it.length <= 64) deviceName = it },
                        label = { Text("设备名称") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = {
                            RemoteAgentManager.setDeviceName(context, deviceName)
                            deviceName = RemoteAgentManager.deviceName(context)
                            Toast.makeText(context, "设备名称已保存", Toast.LENGTH_SHORT).show()
                        }) {
                            Text("保存名称")
                        }
                        Spacer(Modifier.weight(1f))
                        IconButton(onClick = {
                            accessCode = RemoteAgentManager.refreshAccessCode(context)
                            Toast.makeText(context, "识别码已刷新", Toast.LENGTH_SHORT).show()
                        }) {
                            Icon(Icons.Filled.Refresh, contentDescription = "刷新识别码")
                        }
                    }
                    Text("识别码（对方可凭它向你发起邀请）", style = MaterialTheme.typography.bodySmall)
                    Text(
                        accessCode,
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        letterSpacing = 6.sp
                    )
                }
            }

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("允许被远程控制", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "关闭后立即断开当前会话并停止前台服务",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        Switch(
                            checked = enabled,
                            onCheckedChange = { checked ->
                                if (checked) {
                                    showConfirm = true
                                } else {
                                    enabled = false
                                    RemoteAgentManager.stop(context)
                                }
                            }
                        )
                    }

                    StatusRow(
                        title = "无障碍手势服务",
                        value = if (accessibilityOn) "已开启" else "未开启（只能看，不能操作）"
                    )
                    Button(
                        onClick = {
                            runCatching {
                                context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                            }
                        },
                        enabled = !accessibilityOn
                    ) {
                        Text(if (accessibilityOn) "无障碍服务已开启" else "去开启无障碍服务")
                    }

                    StatusRow(
                        title = "录屏权限",
                        value = if (state.projectionReady) "已授权" else "未授权（会话开始时会请求）"
                    )
                }
            }

            Text(
                "说明：远程协助依赖系统录屏与无障碍能力，不同厂商 ROM 可能对后台弹窗、"
                    + "通知权限或录屏授权有额外限制。Android 14 及以上需在首次会话中"
                    + "同意录屏授权后，服务才会转入常驻前台模式。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(8.dp))
        }
    }

    if (showConfirm) {
        AlertDialog(
            onDismissRequest = { showConfirm = false },
            title = { Text("开启远程协助？") },
            text = {
                Text(
                    "开启后本机会连接远程协助服务器并等待他人发起邀请。"
                        + "你同意某次邀请后，对方可以实时看到你的屏幕；"
                        + "若已开启无障碍服务，对方还能代为点按和滑动。\n\n"
                        + "银行、支付等受保护的页面无法被采集（显示为黑屏），"
                        + "系统级弹窗与锁屏界面也无法被远程操作。你可以随时在通知栏或本页结束协助。"
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showConfirm = false
                    enabled = true
                    requestNotificationPermission()
                    RemoteAgentManager.start(context)
                }) {
                    Text("同意并开启")
                }
            },
            dismissButton = {
                TextButton(onClick = { showConfirm = false }) { Text("取消") }
            }
        )
    }
}

@Composable
private fun RiskCard() {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer
        )
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                "使用前请了解",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onErrorContainer
            )
            listOf(
                "开启后他人经你同意可实时查看本机屏幕",
                "银行/支付等 FLAG_SECURE 页面无法采集，会显示为黑屏",
                "系统级弹窗、锁屏界面无法被远程操作",
                "仅 Android 设备可作为被控端",
                "随时可在通知栏或本页立即结束协助"
            ).forEach { line ->
                Text(
                    "· $line",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer
                )
            }
        }
    }
}

@Composable
private fun StatusCard(state: RemoteAgentManager.State) {
    val status = when (state.link) {
        RemoteAgentManager.LinkState.STOPPED -> "未开启"
        RemoteAgentManager.LinkState.CONNECTING -> "正在连接服务器…"
        RemoteAgentManager.LinkState.WAITING -> "等待他人连接"
        RemoteAgentManager.LinkState.INVITING ->
            "${state.inviter.ifEmpty { "对方" }} 请求远程协助，等待你确认"
        RemoteAgentManager.LinkState.ACTIVE -> when {
            state.streaming -> "正在被远程控制（画面传输中）"
            state.projectionReady -> "已授权，等待控制端请求画面"
            else -> "已授权，等待录屏权限"
        }
    }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text("运行状态", style = MaterialTheme.typography.titleMedium)
            Text(
                status,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium
            )
            if (state.sessionId != 0L) {
                val permission = if (state.permission == RemoteAgentManager.PERMISSION_OPERATE) {
                    "可操作"
                } else {
                    "只读"
                }
                Text(
                    "当前权限：$permission",
                    style = MaterialTheme.typography.bodySmall
                )
            }
            if (state.note.isNotBlank()) {
                Text(
                    state.note,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}

@Composable
private fun StatusRow(title: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Text(
            value,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
