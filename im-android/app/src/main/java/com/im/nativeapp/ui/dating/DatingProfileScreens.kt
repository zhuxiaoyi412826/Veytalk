package com.im.nativeapp.ui.dating

import android.Manifest
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.im.nativeapp.core.network.DatingProfileVO
import com.im.nativeapp.core.network.DictOption
import com.im.nativeapp.core.network.TagVO
import com.im.nativeapp.core.network.UserPhotoVO
import com.im.nativeapp.ui.components.Avatar
import java.time.LocalDate

/**
 * 交友域·资料板块页面。视觉沿用 ProfileTab 的微信风：圆角卡片 + 白色底 + 16dp 内边距。
 * 所有写操作成功后都用后端返回的全量 VO 覆盖本地，不再补一次 GET。
 */

// ============================== 1. 本人资料卡 ==============================

@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun DatingProfileScreen(
    onBack: () -> Unit,
    onOpenEdit: () -> Unit,
    onOpenPhotos: () -> Unit,
    onOpenTags: () -> Unit,
    onOpenPrivacy: () -> Unit,
    vm: DatingProfileViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    val user by vm.user.collectAsStateWithLifecycle()
    val profile by vm.profile.collectAsStateWithLifecycle()
    val photos by vm.photos.collectAsStateWithLifecycle()
    val tags by vm.tags.collectAsStateWithLifecycle()
    val loading by vm.loading.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) { vm.load() }
    LaunchedEffect(Unit) {
        vm.toast.collect { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                title = { Text("交友资料") },
                actions = {
                    IconButton(onClick = { vm.load() }) {
                        Icon(Icons.Default.Refresh, contentDescription = "刷新")
                    }
                    if (vm.canEdit) {
                        TextButton(onClick = onOpenEdit) { Text("编辑资料") }
                    }
                }
            )
        }
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            if (loading && profile == null) {
                CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
            } else LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item {
                    Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Avatar(
                                url = vm.mediaUrl(user.avatar),
                                name = user.nickname.ifEmpty { user.username },
                                size = 64.dp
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
                                Text(
                                    if ((profile?.profileScore ?: 0) >= 100) "资料已完善" else "完善资料，让更多人认识你",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.secondary
                                )
                            }
                        }
                    }
                }

                item { ScoreCard(profile) }

                item { BasicInfoCard(profile) }

                item { PhotoPreviewCard(photos, vm::mediaUrl, onOpenPhotos) }

                item { TagsPreviewCard(tags, onOpenTags) }

                item { PrivacySummaryCard(profile, onOpenPrivacy) }

                item { Spacer(Modifier.height(8.dp)) }
            }
        }
    }
}

@Composable
private fun ScoreCard(profile: DatingProfileVO?) {
    val score = (profile?.profileScore ?: 0).coerceIn(0, 100)
    val tips = profile?.missingTips.orEmpty()
    SectionCard(title = "资料完整度") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            LinearProgressIndicator(
                progress = { score / 100f },
                modifier = Modifier.weight(1f).height(8.dp).clip(RoundedCornerShape(4.dp))
            )
            Spacer(Modifier.width(10.dp))
            Text("$score%", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
        if (tips.isEmpty()) {
            Text("资料已完善，继续保持", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
        } else {
            tips.forEach { tip ->
                Text("· $tip", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
            }
        }
    }
}

@Composable
private fun BasicInfoCard(profile: DatingProfileVO?) {
    val p = profile
    val city = listOfNotNull(p?.province, p?.city, p?.district)
        .filter { it.isNotBlank() }
        .joinToString(" ")
    val rows = listOf(
        "生日" to (p?.birthday ?: ""),
        "年龄" to (p?.age?.let { "$it 岁" } ?: ""),
        "身高" to (p?.heightCm?.let { "$it cm" } ?: ""),
        "学历" to (p?.educationDesc ?: ""),
        "职业" to (p?.occupation ?: ""),
        "收入" to (p?.incomeDesc ?: ""),
        "婚恋" to (p?.marriageDesc ?: ""),
        "交友目的" to (p?.datingGoalDesc ?: ""),
        "所在城市" to city,
        "距离" to (p?.distanceText ?: "")
    )
    SectionCard(title = "基本资料") {
        rows.forEach { (label, value) -> InfoRow(label, value) }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth()) {
        Text(
            label,
            modifier = Modifier.width(76.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.secondary
        )
        Text(
            value.ifBlank { "未填写" },
            style = MaterialTheme.typography.bodyMedium,
            color = if (value.isBlank()) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun PhotoPreviewCard(
    photos: List<UserPhotoVO>,
    mediaUrl: (String?) -> String?,
    onOpen: () -> Unit
) {
    SectionCard(title = "照片墙", action = "${photos.size}/9 · 管理", onAction = onOpen) {
        if (photos.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(90.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .clickable(onClick = onOpen),
                contentAlignment = Alignment.Center
            ) {
                Text("还没有照片，点击添加", color = MaterialTheme.colorScheme.secondary)
            }
        } else {
            // 预览最多 6 张（两行三列），其余进照片墙页查看
            val preview = photos.take(6).chunked(3)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                preview.forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEach { photo ->
                            AsyncImage(
                                model = mediaUrl(photo.url),
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .weight(1f)
                                    .aspectRatio(1f)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(MaterialTheme.colorScheme.surfaceVariant)
                                    .clickable(onClick = onOpen)
                            )
                        }
                        repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun TagsPreviewCard(tags: List<TagVO>, onOpen: () -> Unit) {
    SectionCard(title = "兴趣标签", action = "管理", onAction = onOpen) {
        if (tags.isEmpty()) {
            Text(
                "还没有选择标签，点击添加",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.secondary,
                modifier = Modifier.clickable(onClick = onOpen)
            )
        } else {
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                tags.forEach { tag ->
                    TagPill(tag.name ?: "")
                }
            }
        }
    }
}

@Composable
private fun TagPill(name: String) {
    Surface(
        shape = RoundedCornerShape(50),
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer
    ) {
        Text(
            name,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
        )
    }
}

@Composable
private fun PrivacySummaryCard(profile: DatingProfileVO?, onOpen: () -> Unit) {
    val p = profile
    SectionCard(title = "隐私设置", action = "修改", onAction = onOpen) {
        InfoRow("显示年龄", if (p?.showAge == 1) "开" else "关")
        InfoRow("显示距离", if (p?.showDistance == 1) "开" else "关")
        InfoRow("显示在线", if (p?.showOnline == 1) "开" else "关")
        InfoRow("允许被发现", if (p?.discoverable == 1) "开" else "关")
        InfoRow("动态可见", visibleDaysText(p?.momentVisibleDays))
    }
}

private fun visibleDaysText(days: Int?): String = when (days) {
    0 -> "全部"
    3 -> "最近三天"
    7 -> "最近一周"
    30 -> "最近一个月"
    else -> "全部"
}

// ============================== 2. 编辑资料 ==============================

@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun DatingEditScreen(onBack: () -> Unit) {
    val vm: DatingEditViewModel = hiltViewModel()
    val context = LocalContext.current
    val profile by vm.profile.collectAsStateWithLifecycle()
    val dict by vm.dict.collectAsStateWithLifecycle()
    val loading by vm.loading.collectAsStateWithLifecycle()
    val saving by vm.saving.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) { vm.load() }
    LaunchedEffect(Unit) {
        vm.toast.collect { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() }
    }
    LaunchedEffect(Unit) { vm.saved.collect { onBack() } }

    // profile 在加载/保存成功后变化；表单跟着重建一次即可
    var form by remember(profile) {
        mutableStateOf(
            DatingEditForm(
                birthday = profile?.birthday.orEmpty(),
                height = profile?.heightCm?.toString().orEmpty(),
                occupation = profile?.occupation.orEmpty(),
                education = profile?.education,
                income = profile?.income,
                marriage = profile?.marriage,
                datingGoal = profile?.datingGoal,
                province = profile?.province.orEmpty(),
                city = profile?.city.orEmpty(),
                district = profile?.district.orEmpty()
            )
        )
    }

    val locLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        if (grants.values.any { it }) {
            vm.locate { ll ->
                if (ll != null) {
                    form = form.copy(lat = ll.lat, lng = ll.lng)
                    vm.notify("已定位")
                } else {
                    vm.notify("未获取到位置，请稍后再试")
                }
            }
        } else {
            vm.notify("未授予定位权限")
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
                title = { Text("编辑资料") },
                actions = {
                    if (vm.canEdit) {
                        TextButton(onClick = { vm.save(form) }, enabled = !saving) {
                            Text(if (saving) "保存中…" else "保存")
                        }
                    }
                }
            )
        }
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            if (loading && profile == null) {
                CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
            } else Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                val birthdayError = form.birthday.isNotBlank() && !isValidDate(form.birthday)
                OutlinedTextField(
                    value = form.birthday,
                    onValueChange = { form = form.copy(birthday = it) },
                    label = { Text("生日") },
                    placeholder = { Text("yyyy-MM-dd") },
                    singleLine = true,
                    isError = birthdayError,
                    supportingText = {
                        Text(if (birthdayError) "格式应为 yyyy-MM-dd" else "例如 2000-01-15")
                    },
                    modifier = Modifier.fillMaxWidth()
                )

                val heightError = form.height.isNotBlank() &&
                    (form.height.toIntOrNull()?.let { it !in 100..250 } ?: true)
                OutlinedTextField(
                    value = form.height,
                    onValueChange = { form = form.copy(height = it) },
                    label = { Text("身高（cm）") },
                    singleLine = true,
                    isError = heightError,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    supportingText = { Text(if (heightError) "身高需在 100~250 cm 之间" else "100~250") },
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = form.occupation,
                    onValueChange = { if (it.length <= 32) form = form.copy(occupation = it) },
                    label = { Text("职业") },
                    singleLine = true,
                    supportingText = { Text("${form.occupation.length}/32") },
                    modifier = Modifier.fillMaxWidth()
                )

                OptionChips(
                    title = "学历",
                    options = dict?.educations.orEmpty(),
                    selected = form.education,
                    onSelect = { form = form.copy(education = it) }
                )
                OptionChips(
                    title = "收入",
                    options = dict?.incomes.orEmpty(),
                    selected = form.income,
                    onSelect = { form = form.copy(income = it) }
                )
                OptionChips(
                    title = "婚恋状态",
                    options = dict?.marriages.orEmpty(),
                    selected = form.marriage,
                    onSelect = { form = form.copy(marriage = it) }
                )
                OptionChips(
                    title = "交友目的",
                    options = dict?.datingGoals.orEmpty(),
                    selected = form.datingGoal,
                    onSelect = { form = form.copy(datingGoal = it) }
                )

                OutlinedTextField(
                    value = form.province,
                    onValueChange = { form = form.copy(province = it) },
                    label = { Text("省") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = form.city,
                    onValueChange = { form = form.copy(city = it) },
                    label = { Text("市") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = form.district,
                    onValueChange = { form = form.copy(district = it) },
                    label = { Text("区/县") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text("定位", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        val located = form.lat != null && form.lng != null
                        Text(
                            if (located) "已定位：${form.lat}, ${form.lng}" else "位置用于「附近的人」，7 天内有效",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.secondary
                        )
                        OutlinedButton(
                            onClick = {
                                if (vm.hasLocationPermission()) {
                                    vm.locate { ll ->
                                        if (ll != null) {
                                            form = form.copy(lat = ll.lat, lng = ll.lng)
                                            vm.notify("已定位")
                                        } else {
                                            vm.notify("未获取到位置，请稍后再试")
                                        }
                                    }
                                } else {
                                    locLauncher.launch(
                                        arrayOf(
                                            Manifest.permission.ACCESS_FINE_LOCATION,
                                            Manifest.permission.ACCESS_COARSE_LOCATION
                                        )
                                    )
                                }
                            },
                            enabled = !saving
                        ) { Text("更新我的位置") }
                    }
                }

                if (vm.canEdit) {
                    Button(
                        onClick = { vm.save(form) },
                        enabled = !saving,
                        modifier = Modifier.fillMaxWidth().height(46.dp)
                    ) {
                        Text(if (saving) "保存中…" else "保存")
                    }
                } else {
                    Text(
                        "当前账号无编辑资料权限",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.secondary
                    )
                }

                Spacer(Modifier.height(8.dp))
            }
        }
    }
}

/** 字典选项单选：0/N 个选项 + 「不填」（选中表示清空该字段） */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun OptionChips(
    title: String,
    options: List<DictOption>,
    selected: Int?,
    onSelect: (Int?) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall)
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            options.forEach { option ->
                FilterChip(
                    selected = selected == option.code,
                    onClick = { onSelect(option.code) },
                    label = { Text(option.desc ?: option.code?.toString().orEmpty()) }
                )
            }
            FilterChip(
                selected = selected == null,
                onClick = { onSelect(null) },
                label = { Text("不填") }
            )
        }
    }
}

private fun isValidDate(text: String): Boolean {
    if (!Regex("^\\d{4}-\\d{2}-\\d{2}$").matches(text)) return false
    return runCatching { LocalDate.parse(text) }.isSuccess
}

// ============================== 3. 照片墙 ==============================

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DatingPhotoWallScreen(onBack: () -> Unit) {
    val vm: DatingPhotoWallViewModel = hiltViewModel()
    val context = LocalContext.current
    val photos by vm.photos.collectAsStateWithLifecycle()
    val loading by vm.loading.collectAsStateWithLifecycle()
    val uploading by vm.uploading.collectAsStateWithLifecycle()
    val progress by vm.progress.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) { vm.load() }
    LaunchedEffect(Unit) {
        vm.toast.collect { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() }
    }

    val picker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(maxItems = 9)
    ) { uris -> vm.upload(uris) }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                title = { Text("照片墙") },
                actions = {
                    if (vm.canEdit) {
                        IconButton(
                            onClick = {
                                picker.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                )
                            },
                            enabled = !uploading && photos.size < 9
                        ) {
                            Icon(Icons.Default.Add, contentDescription = "上传照片")
                        }
                    }
                }
            )
        }
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            val rows = photos.chunked(3)
            if (loading && photos.isEmpty()) {
                CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
            } else LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            "${photos.size}/9 张 · 仅审核通过的照片对外可见",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.secondary
                        )
                        if (uploading) {
                            LinearProgressIndicator(
                                modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp))
                            )
                        }
                        progress?.let {
                            Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
                if (photos.isEmpty()) {
                    item {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(120.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("还没有照片，点右上角上传", color = MaterialTheme.colorScheme.secondary)
                        }
                    }
                }
                itemsIndexed(rows) { rowIndex, row ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        row.forEachIndexed { colIndex, photo ->
                            val index = rowIndex * 3 + colIndex
                            PhotoCell(
                                photo = photo,
                                url = vm.mediaUrl(photo.url),
                                canEdit = vm.canEdit,
                                canUp = index > 0,
                                canDown = index < photos.lastIndex,
                                onMain = { vm.setMain(photo) },
                                onDelete = { vm.delete(photo) },
                                onUp = { vm.move(index, -1) },
                                onDown = { vm.move(index, 1) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                        repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
                item { Spacer(Modifier.height(8.dp)) }
            }
        }
    }
}

@Composable
private fun PhotoCell(
    photo: UserPhotoVO,
    url: String?,
    canEdit: Boolean,
    canUp: Boolean,
    canDown: Boolean,
    onMain: () -> Unit,
    onDelete: () -> Unit,
    onUp: () -> Unit,
    onDown: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Box {
            AsyncImage(
                model = url,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
            )
            when (photo.auditStatus) {
                0 -> StatusBadge(
                    "审核中",
                    MaterialTheme.colorScheme.secondaryContainer,
                    MaterialTheme.colorScheme.onSecondaryContainer,
                    Modifier.align(Alignment.TopStart)
                )
                2 -> StatusBadge(
                    "已驳回",
                    MaterialTheme.colorScheme.errorContainer,
                    MaterialTheme.colorScheme.onErrorContainer,
                    Modifier.align(Alignment.TopStart)
                )
            }
            if (photo.isMain == 1) {
                StatusBadge(
                    "✓ 封面",
                    MaterialTheme.colorScheme.primary,
                    MaterialTheme.colorScheme.onPrimary,
                    Modifier.align(Alignment.TopEnd)
                )
            }
        }
        if (photo.auditStatus == 2 && !photo.rejectReason.isNullOrBlank()) {
            Text(
                photo.rejectReason,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (canEdit) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                ActionText("↑", enabled = canUp, onClick = onUp)
                ActionText("↓", enabled = canDown, onClick = onDown)
                ActionText(
                    if (photo.isMain == 1) "封面" else "设封面",
                    enabled = photo.isMain != 1,
                    onClick = onMain
                )
                ActionText("删除", onClick = onDelete, color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

@Composable
private fun StatusBadge(text: String, container: androidx.compose.ui.graphics.Color, content: androidx.compose.ui.graphics.Color, modifier: Modifier) {
    Surface(
        modifier = modifier.padding(4.dp),
        shape = RoundedCornerShape(6.dp),
        color = container,
        contentColor = content
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}

@Composable
private fun ActionText(
    text: String,
    enabled: Boolean = true,
    color: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.primary,
    onClick: () -> Unit
) {
    Text(
        text,
        style = MaterialTheme.typography.labelSmall,
        color = if (enabled) color else MaterialTheme.colorScheme.secondary.copy(alpha = 0.4f),
        modifier = Modifier
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 6.dp, horizontal = 2.dp)
    )
}

// ============================== 4. 兴趣标签 ==============================

@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun DatingTagScreen(onBack: () -> Unit) {
    val vm: DatingTagViewModel = hiltViewModel()
    val context = LocalContext.current
    val library by vm.library.collectAsStateWithLifecycle()
    val mine by vm.mine.collectAsStateWithLifecycle()
    val selected by vm.selected.collectAsStateWithLifecycle()
    val loading by vm.loading.collectAsStateWithLifecycle()
    val saving by vm.saving.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) { vm.load() }
    LaunchedEffect(Unit) {
        vm.toast.collect { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() }
    }
    LaunchedEffect(Unit) { vm.saved.collect { onBack() } }

    // 库里的标签 ID；不在库里的已选标签（已下架）单独展示，可取消
    val libraryIds = library.flatMap { it.tags.orEmpty() }.map { it.tagId }.toSet()
    val orphans = mine.filter { it.tagId in selected && it.tagId !in libraryIds }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                title = { Text("兴趣标签") },
                actions = {
                    if (vm.canEdit) {
                        TextButton(onClick = { vm.save() }, enabled = !saving && !loading) {
                            Text(if (saving) "保存中…" else "保存")
                        }
                    }
                }
            )
        }
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            if (loading && library.isEmpty()) {
                CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
            } else LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                item {
                    Text(
                        "已选 ${selected.size}/10，标签帮助同好更快找到你",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.secondary
                    )
                }
                items(library) { category ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.surface)
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            category.category ?: "其它",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        androidx.compose.foundation.layout.FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            category.tags.orEmpty().forEach { tag ->
                                FilterChip(
                                    selected = tag.tagId in selected,
                                    onClick = { vm.toggle(tag.tagId) },
                                    enabled = tag.disabled != true || tag.tagId in selected,
                                    label = { Text(tag.name ?: "") }
                                )
                            }
                        }
                    }
                }
                if (orphans.isNotEmpty()) {
                    item {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(MaterialTheme.colorScheme.surface)
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                "已失效的标签（可取消）",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            androidx.compose.foundation.layout.FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                orphans.forEach { tag ->
                                    FilterChip(
                                        selected = true,
                                        onClick = { vm.toggle(tag.tagId) },
                                        label = { Text(tag.name ?: "") }
                                    )
                                }
                            }
                        }
                    }
                }
                item { Spacer(Modifier.height(8.dp)) }
            }
        }
    }
}

// ============================== 5. 隐私设置 ==============================

@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun DatingPrivacyScreen(onBack: () -> Unit) {
    val vm: DatingPrivacyViewModel = hiltViewModel()
    val context = LocalContext.current
    val profile by vm.profile.collectAsStateWithLifecycle()
    val loading by vm.loading.collectAsStateWithLifecycle()
    val saving by vm.saving.collectAsStateWithLifecycle()

    var showAge by remember(profile) { mutableIntStateOf(profile?.showAge ?: 1) }
    var showDistance by remember(profile) { mutableIntStateOf(profile?.showDistance ?: 1) }
    var showOnline by remember(profile) { mutableIntStateOf(profile?.showOnline ?: 1) }
    var discoverable by remember(profile) { mutableIntStateOf(profile?.discoverable ?: 1) }
    var visibleDays by remember(profile) { mutableIntStateOf(profile?.momentVisibleDays ?: 7) }

    LaunchedEffect(Unit) { vm.load() }
    LaunchedEffect(Unit) {
        vm.toast.collect { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                title = { Text("隐私设置") }
            )
        }
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            if (loading && profile == null) {
                CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
            } else Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
                    Column {
                        SwitchRow(
                            title = "显示年龄",
                            desc = "关闭后资料卡不展示年龄",
                            checked = showAge == 1,
                            onCheckedChange = { showAge = if (it) 1 else 0 }
                        )
                        HorizontalDivider()
                        SwitchRow(
                            title = "显示距离",
                            desc = "关闭后不展示与对方的距离",
                            checked = showDistance == 1,
                            onCheckedChange = { showDistance = if (it) 1 else 0 }
                        )
                        HorizontalDivider()
                        SwitchRow(
                            title = "显示在线",
                            desc = "关闭后不展示在线状态",
                            checked = showOnline == 1,
                            onCheckedChange = { showOnline = if (it) 1 else 0 }
                        )
                        HorizontalDivider()
                        SwitchRow(
                            title = "允许被发现",
                            desc = "关闭后不出现在推荐流与附近的人（也不留访客足迹）",
                            checked = discoverable == 1,
                            onCheckedChange = { discoverable = if (it) 1 else 0 }
                        )
                    }
                }

                Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text("动态可见天数", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Text(
                            "超出天数的动态不再对他人展示",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.secondary
                        )
                        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(0 to "全部", 3 to "最近三天", 7 to "最近一周", 30 to "最近一个月").forEach { (value, label) ->
                                FilterChip(
                                    selected = visibleDays == value,
                                    onClick = { visibleDays = value },
                                    label = { Text(label) }
                                )
                            }
                        }
                    }
                }

                if (vm.canEdit) {
                    Button(
                        onClick = {
                            vm.save(showAge, showDistance, showOnline, discoverable, visibleDays)
                        },
                        enabled = !saving,
                        modifier = Modifier.fillMaxWidth().height(46.dp)
                    ) {
                        Text(if (saving) "保存中…" else "保存")
                    }
                } else {
                    Text(
                        "当前账号无修改隐私设置的权限",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.secondary
                    )
                }
            }
        }
    }
}

@Composable
private fun SwitchRow(
    title: String,
    desc: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(desc, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.secondary)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

// ============================== 公共小组件 ==============================

@Composable
private fun SectionCard(
    title: String,
    action: String? = null,
    onAction: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                if (action != null && onAction != null) {
                    Text(
                        action,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.clickable(onClick = onAction).padding(4.dp)
                    )
                }
            }
            content()
        }
    }
}
