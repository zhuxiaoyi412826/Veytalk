package com.im.nativeapp.ui.dating

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.im.nativeapp.core.location.LatLng
import com.im.nativeapp.core.location.LocationHelper
import com.im.nativeapp.core.network.ApiClient
import com.im.nativeapp.core.network.ApiError
import com.im.nativeapp.core.network.DatingDictVO
import com.im.nativeapp.core.network.DatingPrivacyRequest
import com.im.nativeapp.core.network.DatingProfileRequest
import com.im.nativeapp.core.network.DatingProfileVO
import com.im.nativeapp.core.network.FileApi
import com.im.nativeapp.core.network.FileVO
import com.im.nativeapp.core.network.TagCategoryVO
import com.im.nativeapp.core.network.TagVO
import com.im.nativeapp.core.network.UserPhotoVO
import com.im.nativeapp.core.network.unwrap
import com.im.nativeapp.data.AuthRepository
import com.im.nativeapp.data.DatingRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.time.LocalDate
import javax.inject.Inject

/**
 * 交友资料页的 ViewModel 集合。
 *
 * 统一约定：
 * - 所有写接口都返回全量 DatingProfileVO / List<UserPhotoVO>，直接用返回值覆盖本地；
 * - 失败只把后端 message 交给页面 Toast，1010（限流）与登录态失效静默；
 * - 每次进入页面重建 VM，所以 load() 不做「只加载一次」的缓存判断。
 */

// ------------------------------ 通用错误处理 ------------------------------

/** 限流 / 登录态失效不弹 toast（登录态由全局网络层处理），其余用后端 message */
internal fun MutableSharedFlow<String>.emitDatingError(e: Throwable, fallback: String = "操作失败") {
    if (e is ApiError && (e.code == 1010 || ApiError.isAuthError(e.code))) return
    tryEmit(e.message ?: fallback)
}

// ------------------------------ 资料卡 ------------------------------

@HiltViewModel
class DatingProfileViewModel @Inject constructor(
    private val repo: DatingRepository,
    auth: AuthRepository,
    @ApplicationContext context: Context
) : ViewModel() {
    @Suppress("unused")
    private val appContext = context

    val user = auth.currentUser
    val canEdit = auth.hasPerm("user:profile:update")

    private val _loading = MutableStateFlow(false)
    val loading: StateFlow<Boolean> = _loading

    private val _profile = MutableStateFlow<DatingProfileVO?>(null)
    val profile: StateFlow<DatingProfileVO?> = _profile

    private val _photos = MutableStateFlow<List<UserPhotoVO>>(emptyList())
    val photos: StateFlow<List<UserPhotoVO>> = _photos

    private val _tags = MutableStateFlow<List<TagVO>>(emptyList())
    val tags: StateFlow<List<TagVO>> = _tags

    private val _toast = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val toast: SharedFlow<String> = _toast

    /** 三个读接口互不依赖，任一失败不影响其它两块内容 */
    fun load() {
        if (_loading.value) return
        viewModelScope.launch {
            _loading.value = true
            repo.profile().onSuccess { _profile.value = it }.onFailure { _toast.emitDatingError(it, "资料加载失败") }
            repo.tags().onSuccess { _tags.value = it }.onFailure { _toast.emitDatingError(it) }
            repo.photos().onSuccess { _photos.value = it }.onFailure { _toast.emitDatingError(it) }
            _loading.value = false
        }
    }

    fun mediaUrl(path: String?): String? = repo.mediaUrl(path)
}

// ------------------------------ 编辑资料 ------------------------------

/** 编辑表单（Composable 持有，提交时整体交给 ViewModel 做 diff） */
data class DatingEditForm(
    val birthday: String = "",
    val height: String = "",
    val occupation: String = "",
    val education: Int? = null,
    val income: Int? = null,
    val marriage: Int? = null,
    val datingGoal: Int? = null,
    val province: String = "",
    val city: String = "",
    val district: String = "",
    val lng: Double? = null,
    val lat: Double? = null
)

@HiltViewModel
class DatingEditViewModel @Inject constructor(
    private val repo: DatingRepository,
    auth: AuthRepository,
    private val locationHelper: LocationHelper,
    @ApplicationContext context: Context
) : ViewModel() {
    @Suppress("unused")
    private val appContext = context

    val canEdit = auth.hasPerm("user:profile:update")

    private val _loading = MutableStateFlow(false)
    val loading: StateFlow<Boolean> = _loading

    private val _saving = MutableStateFlow(false)
    val saving: StateFlow<Boolean> = _saving

    private val _profile = MutableStateFlow<DatingProfileVO?>(null)
    val profile: StateFlow<DatingProfileVO?> = _profile

    private val _dict = MutableStateFlow<DatingDictVO?>(null)
    val dict: StateFlow<DatingDictVO?> = _dict

    private val _toast = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val toast: SharedFlow<String> = _toast

    /** 保存成功事件：页面收到后 onBack() */
    private val _saved = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val saved: SharedFlow<Unit> = _saved

    fun load() {
        if (_loading.value) return
        viewModelScope.launch {
            _loading.value = true
            repo.profile().onSuccess { _profile.value = it }.onFailure { _toast.emitDatingError(it, "资料加载失败") }
            repo.dict().onSuccess { _dict.value = it }.onFailure { _toast.emitDatingError(it, "字典加载失败") }
            _loading.value = false
        }
    }

    fun notify(message: String) {
        _toast.tryEmit(message)
    }

    fun hasLocationPermission(): Boolean = locationHelper.hasPermission()

    /** 取一次当前位置（拿不到属于正常状态，由页面提示「未获取到位置」） */
    fun locate(onResult: (LatLng?) -> Unit) = locationHelper.current(onResult)

    /**
     * 只提交真正改动过的非空字段；清空字段放进 clears（白名单 11 个）。
     * 一个字段都没改 -> 本地拦下，避免后端报 1001「没有需要修改的字段」。
     */
    fun save(form: DatingEditForm) {
        val p = _profile.value ?: run {
            _toast.tryEmit("资料还没加载完成")
            return
        }
        val birthday = form.birthday.trim()
        if (birthday.isNotEmpty() && !isValidBirthday(birthday)) {
            _toast.tryEmit("生日格式应为 yyyy-MM-dd")
            return
        }
        val heightText = form.height.trim()
        val height = if (heightText.isEmpty()) null else heightText.toIntOrNull()
        if (heightText.isNotEmpty() && (height == null || height !in 100..250)) {
            _toast.tryEmit("身高需在 100~250 cm 之间")
            return
        }
        val occupation = form.occupation.trim()
        if (occupation.length > 32) {
            _toast.tryEmit("职业最多 32 个字")
            return
        }
        if ((form.lng == null) != (form.lat == null)) {
            _toast.tryEmit("经纬度必须成对提供")
            return
        }

        val province = form.province.trim()
        val city = form.city.trim()
        val district = form.district.trim()

        val clears = mutableListOf<String>()
        if (birthday.isEmpty() && !p.birthday.isNullOrBlank()) clears += "birthday"
        if (heightText.isEmpty() && p.heightCm != null) clears += "heightCm"
        if (form.education == null && p.education != null) clears += "education"
        if (occupation.isEmpty() && !p.occupation.isNullOrBlank()) clears += "occupation"
        if (form.income == null && p.income != null) clears += "income"
        if (form.marriage == null && p.marriage != null) clears += "marriage"
        if (form.datingGoal == null && p.datingGoal != null) clears += "datingGoal"
        if (province.isEmpty() && !p.province.isNullOrBlank()) clears += "province"
        if (city.isEmpty() && !p.city.isNullOrBlank()) clears += "city"
        if (district.isEmpty() && !p.district.isNullOrBlank()) clears += "district"

        val req = DatingProfileRequest(
            birthday = birthday.takeIf { it.isNotEmpty() && it != p.birthday.orEmpty() },
            heightCm = height?.takeIf { it != p.heightCm },
            education = form.education?.takeIf { it != p.education },
            occupation = occupation.takeIf { it.isNotEmpty() && it != p.occupation.orEmpty() },
            income = form.income?.takeIf { it != p.income },
            marriage = form.marriage?.takeIf { it != p.marriage },
            datingGoal = form.datingGoal?.takeIf { it != p.datingGoal },
            province = province.takeIf { it.isNotEmpty() && it != p.province.orEmpty() },
            city = city.takeIf { it.isNotEmpty() && it != p.city.orEmpty() },
            district = district.takeIf { it.isNotEmpty() && it != p.district.orEmpty() },
            lng = form.lng,
            lat = form.lat,
            clears = if (clears.isEmpty()) null else clears
        )
        val hasChange = listOf(
            req.birthday, req.heightCm, req.education, req.occupation, req.income,
            req.marriage, req.datingGoal, req.province, req.city, req.district, req.lng, req.lat
        ).any { it != null } || clears.isNotEmpty()
        if (!hasChange) {
            _toast.tryEmit("没有需要修改的内容")
            return
        }

        if (_saving.value) return
        viewModelScope.launch {
            _saving.value = true
            repo.saveProfile(req)
                .onSuccess {
                    _profile.value = it
                    _toast.tryEmit("已保存")
                    _saved.tryEmit(Unit)
                }
                .onFailure { _toast.emitDatingError(it, "保存失败") }
            _saving.value = false
        }
    }

    private fun isValidBirthday(text: String): Boolean {
        if (!Regex("^\\d{4}-\\d{2}-\\d{2}$").matches(text)) return false
        return runCatching { LocalDate.parse(text) }.isSuccess
    }
}

// ------------------------------ 照片墙 ------------------------------

@HiltViewModel
class DatingPhotoWallViewModel @Inject constructor(
    private val repo: DatingRepository,
    auth: AuthRepository,
    private val apiClient: ApiClient,
    @ApplicationContext private val context: Context
) : ViewModel() {
    val canEdit = auth.hasPerm("user:profile:update")

    private val _loading = MutableStateFlow(false)
    val loading: StateFlow<Boolean> = _loading

    private val _uploading = MutableStateFlow(false)
    val uploading: StateFlow<Boolean> = _uploading

    /** 批量上传时的进度文案，如「上传中 2/5」 */
    private val _progress = MutableStateFlow<String?>(null)
    val progress: StateFlow<String?> = _progress

    private val _photos = MutableStateFlow<List<UserPhotoVO>>(emptyList())
    val photos: StateFlow<List<UserPhotoVO>> = _photos

    private val _toast = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val toast: SharedFlow<String> = _toast

    fun load() {
        if (_loading.value) return
        viewModelScope.launch {
            _loading.value = true
            repo.photos().onSuccess { _photos.value = it }.onFailure { _toast.emitDatingError(it, "照片加载失败") }
            _loading.value = false
        }
    }

    fun mediaUrl(path: String?): String? = repo.mediaUrl(path)

    /**
     * 逐个上传 → addPhoto(files 返回全量列表) → 覆盖本地。
     * machineChecked 由仓库固定传 false（未接机审，照片会进人工复审）。
     */
    fun upload(uris: List<Uri>) {
        if (uris.isEmpty() || _uploading.value) return
        if (!canEdit) {
            _toast.tryEmit("当前账号无此权限")
            return
        }
        viewModelScope.launch {
            _uploading.value = true
            for ((index, uri) in uris.withIndex()) {
                if (_photos.value.size >= 9) {
                    _toast.tryEmit("照片墙最多 9 张，先删一张再传")
                    break
                }
                _progress.value = "上传中 ${index + 1}/${uris.size}"
                try {
                    val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: throw IllegalStateException("无法读取所选图片")
                    val name = queryName(uri) ?: "dating_photo.jpg"
                    val mime = context.contentResolver.getType(uri) ?: "image/jpeg"
                    val part = MultipartBody.Part.createFormData(
                        "file", name,
                        bytes.toRequestBody(mime.toMediaTypeOrNull())
                    )
                    val file = apiClient.service(FileApi::class.java)
                        .upload(part, "dating_photo", null)
                        .unwrap<FileVO>(apiClient.json)
                    val fileId = file.fileId ?: throw IllegalStateException("上传未返回 fileId")
                    // 读宽高只需要解码头部
                    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                    repo.addPhoto(
                        fileId,
                        opts.outWidth.takeIf { it > 0 },
                        opts.outHeight.takeIf { it > 0 }
                    ).onSuccess { _photos.value = it }
                        .onFailure { _toast.emitDatingError(it, "照片提交失败") }
                } catch (e: Exception) {
                    _toast.tryEmit(e.message ?: "上传失败")
                }
            }
            _progress.value = null
            _uploading.value = false
        }
    }

    fun delete(photo: UserPhotoVO) {
        viewModelScope.launch {
            repo.deletePhoto(photo.id)
                .onSuccess { _photos.value = it }
                .onFailure { e ->
                    _toast.emitDatingError(e, "删除失败")
                    // 2028 / 1004：照片已不存在，重拉一次让列表回到真实状态
                    if (e is ApiError && (e.code == 2028 || e.code == 1004)) load()
                }
        }
    }

    fun setMain(photo: UserPhotoVO) {
        viewModelScope.launch {
            repo.setMainPhoto(photo.id)
                .onSuccess { _photos.value = it }
                .onFailure { e ->
                    _toast.emitDatingError(e, "设置封面失败")
                    if (e is ApiError && (e.code == 2028 || e.code == 1004)) load()
                }
        }
    }

    /** 上移 / 下移：本地先重排，再把完整 id 顺序交给 sortPhotos；2029 静默重拉 */
    fun move(index: Int, delta: Int) {
        val list = _photos.value.toMutableList()
        val target = index + delta
        if (index !in list.indices || target !in list.indices) return
        val item = list.removeAt(index)
        list.add(target, item)
        _photos.value = list
        viewModelScope.launch {
            repo.sortPhotos(list.map { it.id })
                .onSuccess { _photos.value = it }
                .onFailure { e ->
                    if (e is ApiError && e.code == 2029) {
                        load()
                    } else {
                        _toast.emitDatingError(e, "排序失败")
                        load()
                    }
                }
        }
    }

    private fun queryName(uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && c.moveToFirst()) c.getString(idx) else null
        }
    }.getOrNull()
}

// ------------------------------ 兴趣标签 ------------------------------

@HiltViewModel
class DatingTagViewModel @Inject constructor(
    private val repo: DatingRepository,
    auth: AuthRepository,
    @ApplicationContext context: Context
) : ViewModel() {
    @Suppress("unused")
    private val appContext = context

    val canEdit = auth.hasPerm("user:profile:update")

    private val _loading = MutableStateFlow(false)
    val loading: StateFlow<Boolean> = _loading

    private val _saving = MutableStateFlow(false)
    val saving: StateFlow<Boolean> = _saving

    private val _library = MutableStateFlow<List<TagCategoryVO>>(emptyList())
    val library: StateFlow<List<TagCategoryVO>> = _library

    /** 我当前的标签（含已下架的 disabled 行，用于「已选但失效」展示） */
    private val _mine = MutableStateFlow<List<TagVO>>(emptyList())
    val mine: StateFlow<List<TagVO>> = _mine

    private val _selected = MutableStateFlow<Set<String>>(emptySet())
    val selected: StateFlow<Set<String>> = _selected

    private val _toast = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val toast: SharedFlow<String> = _toast

    private val _saved = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val saved: SharedFlow<Unit> = _saved

    fun load() {
        if (_loading.value) return
        viewModelScope.launch {
            _loading.value = true
            repo.tagLibrary().onSuccess { _library.value = it }
                .onFailure { _toast.emitDatingError(it, "标签库加载失败") }
            repo.tags().onSuccess {
                _mine.value = it
                _selected.value = it.map { t -> t.tagId }.toSet()
            }.onFailure { _toast.emitDatingError(it, "已选标签加载失败") }
            _loading.value = false
        }
    }

    fun toggle(tagId: String) {
        val current = _selected.value
        if (tagId in current) {
            _selected.value = current - tagId
        } else {
            if (current.size >= 10) {
                _toast.tryEmit("最多选 10 个")
                return
            }
            _selected.value = current + tagId
        }
    }

    /** 清空也要显式传空数组（后端 @NotNull，不传会报错） */
    fun save() {
        if (_saving.value) return
        viewModelScope.launch {
            _saving.value = true
            var needReloadLibrary = false
            repo.saveTags(_selected.value.toList())
                .onSuccess {
                    _mine.value = it
                    _selected.value = it.map { t -> t.tagId }.toSet()
                    _toast.tryEmit("已保存")
                    _saved.tryEmit(Unit)
                }
                .onFailure { e ->
                    _toast.emitDatingError(e, "保存失败")
                    // 2031：有标签下架，重拉库让选择器回到真实状态
                    if (e is ApiError && e.code == 2031) needReloadLibrary = true
                }
            if (needReloadLibrary) {
                repo.tagLibrary().onSuccess { _library.value = it }
            }
            _saving.value = false
        }
    }
}

// ------------------------------ 隐私设置 ------------------------------

@HiltViewModel
class DatingPrivacyViewModel @Inject constructor(
    private val repo: DatingRepository,
    auth: AuthRepository,
    @ApplicationContext context: Context
) : ViewModel() {
    @Suppress("unused")
    private val appContext = context

    val canEdit = auth.hasPerm("user:profile:update")

    private val _loading = MutableStateFlow(false)
    val loading: StateFlow<Boolean> = _loading

    private val _saving = MutableStateFlow(false)
    val saving: StateFlow<Boolean> = _saving

    private val _profile = MutableStateFlow<DatingProfileVO?>(null)
    val profile: StateFlow<DatingProfileVO?> = _profile

    private val _toast = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val toast: SharedFlow<String> = _toast

    fun load() {
        if (_loading.value) return
        viewModelScope.launch {
            _loading.value = true
            repo.profile().onSuccess { _profile.value = it }
                .onFailure { _toast.emitDatingError(it, "隐私设置加载失败") }
            _loading.value = false
        }
    }

    /** 只把改动的开关放进请求（null 表示不修改，一个都没改后端会报 1001） */
    fun save(showAge: Int, showDistance: Int, showOnline: Int, discoverable: Int, momentVisibleDays: Int) {
        val p = _profile.value ?: run {
            _toast.tryEmit("设置还没加载完成")
            return
        }
        val req = DatingPrivacyRequest(
            showAge = showAge.takeIf { it != p.showAge },
            showDistance = showDistance.takeIf { it != p.showDistance },
            showOnline = showOnline.takeIf { it != p.showOnline },
            discoverable = discoverable.takeIf { it != p.discoverable },
            momentVisibleDays = momentVisibleDays.takeIf { it != p.momentVisibleDays }
        )
        if (req == DatingPrivacyRequest()) {
            _toast.tryEmit("没有需要修改的开关")
            return
        }
        if (_saving.value) return
        viewModelScope.launch {
            _saving.value = true
            repo.savePrivacy(req)
                .onSuccess {
                    _profile.value = it
                    _toast.tryEmit("已保存")
                }
                .onFailure { _toast.emitDatingError(it, "保存失败") }
            _saving.value = false
        }
    }
}
