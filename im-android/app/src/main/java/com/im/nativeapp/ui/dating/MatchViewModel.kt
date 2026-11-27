package com.im.nativeapp.ui.dating

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.im.nativeapp.core.location.LatLng
import com.im.nativeapp.core.location.LocationHelper
import com.im.nativeapp.core.network.ApiError
import com.im.nativeapp.core.network.DatingCardDTO
import com.im.nativeapp.core.network.DatingDictVO
import com.im.nativeapp.core.network.DatingProfileRequest
import com.im.nativeapp.core.network.DatingProfileVO
import com.im.nativeapp.core.network.IcebreakerSuggestVO
import com.im.nativeapp.core.network.IntimacyVO
import com.im.nativeapp.core.network.MatchActionVO
import com.im.nativeapp.core.network.MatchLikeVO
import com.im.nativeapp.core.network.MatchPairVO
import com.im.nativeapp.core.network.NearbyPeerVO
import com.im.nativeapp.core.network.PreferenceRequest
import com.im.nativeapp.core.network.PreferenceVO
import com.im.nativeapp.core.network.TagVO
import com.im.nativeapp.data.AuthRepository
import com.im.nativeapp.data.DatingRepository
import com.im.nativeapp.data.MatchSuccessEvent
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * 交友 / 匹配板块 ViewModel。
 *
 * 约定：
 * - 数据层全部返回 Result，错误统一看 ApiError.code；
 * - 1010（限流）静默丢掉本次请求并只提示一句，不回退卡片；
 * - 2040（对方已刷不到）把卡片从本地池移除；
 * - 2041（未配对/已解除）提示后重拉配对列表；
 * - 2042（定位失效）不弹 toast，由页面原地展示「需要先更新位置」。
 */
@HiltViewModel
class MatchViewModel @Inject constructor(
    private val repo: DatingRepository,
    private val auth: AuthRepository,
    @ApplicationContext appContext: Context
) : ViewModel() {

    private val locationHelper = LocationHelper(appContext)

    // ------------------------------ 通用 ------------------------------

    private val _toast = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val toast: SharedFlow<String> = _toast

    /** friend:apply：喜欢 / 回喜欢 / 解除配对 */
    val canLike: StateFlow<Boolean> = auth.currentUser
        .map { auth.hasPerm("friend:apply") }
        .stateIn(viewModelScope, SharingStarted.Eagerly, auth.hasPerm("friend:apply"))

    /** user:profile:update：保存偏好 */
    val canEditProfile: StateFlow<Boolean> = auth.currentUser
        .map { auth.hasPerm("user:profile:update") }
        .stateIn(viewModelScope, SharingStarted.Eagerly, auth.hasPerm("user:profile:update"))

    fun mediaUrl(path: String?): String? = repo.mediaUrl(path)

    private fun showToast(message: String?) {
        val text = message?.takeIf { it.isNotBlank() } ?: return
        _toast.tryEmit(text)
    }

    private fun toastError(t: Throwable) {
        val msg = if (t is ApiError && t.code == 1003) "当前账号无此权限" else t.message ?: "操作失败"
        showToast(msg)
    }

    // ------------------------------ 配对成功弹层 ------------------------------

    /** HTTP 响应里的 matched=true 与 WS 的 match-success 共用这个弹层，同一对不重复弹 */
    private val _matchDialog = MutableStateFlow<MatchSuccessEvent?>(null)
    val matchDialog: StateFlow<MatchSuccessEvent?> = _matchDialog

    private var recentHttpPeerId: String? = null
    private var recentHttpAt = 0L

    fun dismissMatchDialog() {
        _matchDialog.value = null
    }

    private fun showMatched(card: DatingCardDTO?, conversationId: String?) {
        val peerId = card?.userId.orEmpty()
        recentHttpPeerId = peerId.ifBlank { null }
        recentHttpAt = System.currentTimeMillis()
        _matchDialog.value = MatchSuccessEvent(
            peerUserId = peerId,
            nickname = card?.nickname ?: "TA",
            avatar = card?.avatar,
            conversationId = conversationId
        )
    }

    init {
        // WS 被动配对：没有刚由 HTTP 弹出的同一人时再提示，避免一次喜欢弹两层
        viewModelScope.launch {
            repo.matched.collect { ev ->
                val shown = _matchDialog.value
                if (shown != null && (shown.conversationId == ev.conversationId || shown.peerUserId == ev.peerUserId)) {
                    return@collect
                }
                val recent = ev.peerUserId == recentHttpPeerId &&
                    System.currentTimeMillis() - recentHttpAt < 60_000
                if (recent) return@collect
                _matchDialog.value = ev
            }
        }
    }

    // ------------------------------ 推荐卡池 ------------------------------

    private val _deck = MutableStateFlow<List<DatingCardDTO>>(emptyList())
    val deck: StateFlow<List<DatingCardDTO>> = _deck

    private val _deckLoading = MutableStateFlow(false)
    val deckLoading: StateFlow<Boolean> = _deckLoading

    /** 服务端已经连续补不出新卡时才置 true，页面显示「暂时没有更多推荐」 */
    private val _deckExhausted = MutableStateFlow(false)
    val deckExhausted: StateFlow<Boolean> = _deckExhausted

    private var deckLoaded = false
    private var deckStagnant = 0

    fun ensureDeck() {
        if (deckLoaded) return
        deckLoaded = true
        loadMoreDeck()
    }

    /** 剩余 ≤3 张时页面调用；返回长度 < size 也可能还有，继续拉即可 */
    fun loadMoreDeck() {
        if (_deckLoading.value) return
        _deckLoading.value = true
        viewModelScope.launch {
            repo.deck(size = 10).onSuccess { list ->
                val existing = _deck.value.map { it.userId }.toSet()
                val fresh = list.filter { it.userId.isNotBlank() && it.userId !in existing }
                if (fresh.isNotEmpty()) _deck.value = _deck.value + fresh
                if (list.isEmpty() || fresh.isEmpty()) {
                    deckStagnant++
                    if (list.isEmpty() || deckStagnant >= 2) _deckExhausted.value = true
                } else {
                    deckStagnant = 0
                    _deckExhausted.value = false
                }
            }.onFailure { e ->
                if (e is ApiError && e.code == 1010) {
                    showToast("操作太频繁")
                } else {
                    toastError(e)
                }
            }
            _deckLoading.value = false
        }
    }

    fun refreshDeck() {
        deckLoaded = true
        deckStagnant = 0
        _deckExhausted.value = false
        _deck.value = emptyList()
        loadMoreDeck()
    }

    /** 滑卡：先乐观移除，失败（1010/2040 除外）再放回卡池顶部 */
    fun swipe(card: DatingCardDTO, action: Int, source: Int? = 1) {
        val userId = card.userId
        if (userId.isBlank()) return
        _deck.value = _deck.value.filterNot { it.userId == userId }
        viewModelScope.launch {
            repo.act(userId, action, source).onSuccess { vo ->
                if (vo.matched) showMatched(vo.peer ?: card, vo.conversationId)
            }.onFailure { e ->
                when {
                    e is ApiError && e.code == 1010 -> {
                        // 限流：保留已有数据，卡片算已划过，不回退
                        showToast("操作太频繁")
                    }
                    e is ApiError && e.code == 2040 -> {
                        showToast(e.message ?: "对方已经刷不到了")
                    }
                    else -> {
                        toastError(e)
                        _deck.value = listOf(card) + _deck.value
                    }
                }
            }
        }
    }

    fun likePeer(card: DatingCardDTO) {
        if (card.userId.isBlank()) return
        viewModelScope.launch {
            repo.act(card.userId, 1, 1).onSuccess { vo ->
                if (vo.matched) showMatched(vo.peer ?: card, vo.conversationId)
                else showToast(vo.message ?: "已喜欢")
            }.onFailure { toastError(it) }
        }
    }

    /** 他人资料卡底部的「喜欢 TA」：没有卡片对象时只传 userId */
    fun likeUser(userId: String) {
        if (userId.isBlank()) return
        viewModelScope.launch {
            repo.act(userId, 1, 1).onSuccess { vo ->
                if (vo.matched) showMatched(vo.peer, vo.conversationId) else showToast(vo.message ?: "已喜欢")
            }.onFailure { toastError(it) }
        }
    }

    // ------------------------------ 喜欢我的 ------------------------------

    private val _likes = MutableStateFlow<List<MatchLikeVO>>(emptyList())
    val likes: StateFlow<List<MatchLikeVO>> = _likes

    private val _likesLoading = MutableStateFlow(false)
    val likesLoading: StateFlow<Boolean> = _likesLoading

    private val _likesEnd = MutableStateFlow(false)
    val likesEnd: StateFlow<Boolean> = _likesEnd

    private var likesLoaded = false
    private var likesPage = 1L

    fun ensureLikes() {
        if (likesLoaded) return
        likesLoaded = true
        loadLikes(reset = true)
    }

    fun refreshLikes() = loadLikes(reset = true)

    fun loadLikes(reset: Boolean = false) {
        if (_likesLoading.value) return
        if (!reset && _likesEnd.value) return
        if (reset) {
            likesPage = 1L
            _likesEnd.value = false
        }
        _likesLoading.value = true
        viewModelScope.launch {
            repo.likes(likesPage, PAGE_SIZE).onSuccess { page ->
                _likes.value = if (reset) page.records else _likes.value + page.records
                // total 会偏大，只用本页条数判断是否到底
                _likesEnd.value = page.records.size.toLong() < PAGE_SIZE
                likesPage++
            }.onFailure { e ->
                if (e is ApiError && e.code == 1010) showToast("操作太频繁") else toastError(e)
                if (reset) _likesEnd.value = true
            }
            _likesLoading.value = false
        }
    }

    /** 回喜欢：action=1 source=1，成对则弹「配对成功」 */
    fun likeBack(like: MatchLikeVO) {
        val peerId = like.peerUserId
        if (peerId.isBlank()) return
        viewModelScope.launch {
            repo.act(peerId, 1, 1).onSuccess { vo ->
                _likes.value = _likes.value.map { item ->
                    if (item.likeId == like.likeId) {
                        item.copy(
                            likedBack = true,
                            paired = vo.matched,
                            conversationId = vo.conversationId ?: item.conversationId
                        )
                    } else item
                }
                if (vo.matched) showMatched(vo.peer ?: like.card, vo.conversationId)
            }.onFailure { e ->
                when {
                    e is ApiError && e.code == 1010 -> showToast("操作太频繁")
                    e is ApiError && e.code == 2040 -> showToast(e.message ?: "对方已经刷不到了")
                    else -> toastError(e)
                }
            }
        }
    }

    // ------------------------------ 配对 ------------------------------

    private val _pairs = MutableStateFlow<List<MatchPairVO>>(emptyList())
    val pairs: StateFlow<List<MatchPairVO>> = _pairs

    private val _pairsLoading = MutableStateFlow(false)
    val pairsLoading: StateFlow<Boolean> = _pairsLoading

    private val _pairsEnd = MutableStateFlow(false)
    val pairsEnd: StateFlow<Boolean> = _pairsEnd

    private var pairsLoaded = false
    private var pairsPage = 1L

    fun ensurePairs() {
        if (pairsLoaded) return
        pairsLoaded = true
        loadPairs(reset = true)
    }

    fun refreshPairs() = loadPairs(reset = true)

    fun loadPairs(reset: Boolean = false) {
        if (_pairsLoading.value) return
        if (!reset && _pairsEnd.value) return
        if (reset) {
            pairsPage = 1L
            _pairsEnd.value = false
        }
        _pairsLoading.value = true
        viewModelScope.launch {
            repo.pairs(pairsPage, PAGE_SIZE).onSuccess { page ->
                _pairs.value = if (reset) page.records else _pairs.value + page.records
                _pairsEnd.value = page.records.size.toLong() < PAGE_SIZE
                pairsPage++
            }.onFailure { e ->
                if (e is ApiError && e.code == 1010) showToast("操作太频繁") else toastError(e)
                if (reset) _pairsEnd.value = true
            }
            _pairsLoading.value = false
        }
    }

    fun unmatch(pair: MatchPairVO) {
        if (pair.pairId.isBlank()) return
        viewModelScope.launch {
            repo.unmatch(pair.pairId).onSuccess {
                _pairs.value = _pairs.value.filterNot { it.pairId == pair.pairId }
                showToast("已解除配对")
            }.onFailure { e ->
                if (e is ApiError && e.code == 2041) {
                    showToast(e.message ?: "你们还没有配对")
                    loadPairs(reset = true)
                } else {
                    toastError(e)
                }
            }
        }
    }

    // ------------------------------ 附近的人 ------------------------------

    private val _nearby = MutableStateFlow<List<NearbyPeerVO>>(emptyList())
    val nearby: StateFlow<List<NearbyPeerVO>> = _nearby

    private val _nearbyLoading = MutableStateFlow(false)
    val nearbyLoading: StateFlow<Boolean> = _nearbyLoading

    /** 2042：不弹 toast，页面原地展示「需要先更新位置」 */
    private val _nearbyNeedLocation = MutableStateFlow(false)
    val nearbyNeedLocation: StateFlow<Boolean> = _nearbyNeedLocation

    /** 本次页面生命周期内是否已经弹过系统定位授权框，避免每次切 tab 都弹 */
    var locationAsked = false
        private set

    fun markLocationAsked() {
        locationAsked = true
    }

    fun hasLocationPermission(): Boolean = locationHelper.hasPermission()

    fun currentLocation(onResult: (LatLng?) -> Unit) = locationHelper.current(onResult)

    fun markNeedLocation() {
        _nearbyNeedLocation.value = true
    }

    /** 上传坐标（lng/lat 必须成对）后再拉附近的人 */
    fun uploadLocation(lat: Double, lng: Double) {
        if (_nearbyLoading.value) return
        _nearbyLoading.value = true
        viewModelScope.launch {
            repo.saveProfile(DatingProfileRequest(lng = lng, lat = lat)).onSuccess {
                _nearbyLoading.value = false
                loadNearby()
            }.onFailure { e ->
                _nearbyLoading.value = false
                _nearbyNeedLocation.value = true
                toastError(e)
            }
        }
    }

    fun loadNearby() {
        if (_nearbyLoading.value) return
        _nearbyLoading.value = true
        viewModelScope.launch {
            repo.nearby(radius = 3000, size = 20).onSuccess { list ->
                _nearby.value = list
                _nearbyNeedLocation.value = false
            }.onFailure { e ->
                if (e is ApiError && e.code == 2042) {
                    // 定位过期：不弹 toast
                    _nearbyNeedLocation.value = true
                } else {
                    toastError(e)
                }
            }
            _nearbyLoading.value = false
        }
    }

    fun likeNearby(peer: NearbyPeerVO) {
        if (peer.peerUserId.isBlank()) return
        viewModelScope.launch {
            repo.act(peer.peerUserId, 1, 2).onSuccess { vo ->
                _nearby.value = _nearby.value.map { item ->
                    if (item.peerUserId == peer.peerUserId) {
                        item.copy(
                            liked = true,
                            paired = vo.matched,
                            conversationId = vo.conversationId ?: item.conversationId
                        )
                    } else item
                }
                if (vo.matched) showMatched(vo.peer ?: peer.card, vo.conversationId)
            }.onFailure { e ->
                when {
                    e is ApiError && e.code == 1010 -> showToast("操作太频繁")
                    e is ApiError && e.code == 2040 -> showToast(e.message ?: "对方已经刷不到了")
                    else -> toastError(e)
                }
            }
        }
    }

    // ------------------------------ 访客 ------------------------------

    private val _visits = MutableStateFlow<List<com.im.nativeapp.core.network.VisitorVO>>(emptyList())
    val visits: StateFlow<List<com.im.nativeapp.core.network.VisitorVO>> = _visits

    private val _visitsLoading = MutableStateFlow(false)
    val visitsLoading: StateFlow<Boolean> = _visitsLoading

    private var visitsLoaded = false

    fun ensureVisits() {
        if (visitsLoaded) return
        visitsLoaded = true
        loadVisits()
    }

    fun loadVisits() {
        if (_visitsLoading.value) return
        _visitsLoading.value = true
        viewModelScope.launch {
            repo.visits().onSuccess { _visits.value = it }.onFailure { toastError(it) }
            _visitsLoading.value = false
        }
    }

    fun likeVisitor(visitor: com.im.nativeapp.core.network.VisitorVO) {
        if (visitor.visitorId.isBlank()) return
        viewModelScope.launch {
            repo.act(visitor.visitorId, 1, 4).onSuccess { vo ->
                _visits.value = _visits.value.map { item ->
                    if (item.visitorId == visitor.visitorId) {
                        item.copy(
                            liked = true,
                            paired = vo.matched,
                            conversationId = vo.conversationId ?: item.conversationId
                        )
                    } else item
                }
                if (vo.matched) showMatched(vo.peer ?: visitor.card, vo.conversationId)
            }.onFailure { e ->
                when {
                    e is ApiError && e.code == 1010 -> showToast("操作太频繁")
                    e is ApiError && e.code == 2040 -> showToast(e.message ?: "对方已经刷不到了")
                    else -> toastError(e)
                }
            }
        }
    }

    // ------------------------------ 他人资料卡 ------------------------------

    private val _peerProfile = MutableStateFlow<DatingProfileVO?>(null)
    val peerProfile: StateFlow<DatingProfileVO?> = _peerProfile

    private val _peerPhotos = MutableStateFlow<List<com.im.nativeapp.core.network.UserPhotoVO>>(emptyList())
    val peerPhotos: StateFlow<List<com.im.nativeapp.core.network.UserPhotoVO>> = _peerPhotos

    private val _peerTags = MutableStateFlow<List<TagVO>>(emptyList())
    val peerTags: StateFlow<List<TagVO>> = _peerTags

    private val _peerIntimacy = MutableStateFlow<IntimacyVO?>(null)
    val peerIntimacy: StateFlow<IntimacyVO?> = _peerIntimacy

    private val _peerIcebreakers = MutableStateFlow<IcebreakerSuggestVO?>(null)
    val peerIcebreakers: StateFlow<IcebreakerSuggestVO?> = _peerIcebreakers

    private val _peerLoading = MutableStateFlow(false)
    val peerLoading: StateFlow<Boolean> = _peerLoading

    private var peerLoadedFor: String? = null

    fun loadPeer(userId: String) {
        if (userId.isBlank() || peerLoadedFor == userId) return
        peerLoadedFor = userId
        _peerLoading.value = true
        _peerProfile.value = null
        _peerPhotos.value = emptyList()
        _peerTags.value = emptyList()
        _peerIntimacy.value = null
        _peerIcebreakers.value = null
        viewModelScope.launch {
            // 空卡也要能渲染，不因为字段为空而报错
            repo.peerProfile(userId).onSuccess { _peerProfile.value = it }.onFailure { toastError(it) }
            repo.photos(userId).onSuccess { _peerPhotos.value = it }
            repo.tags(userId).onSuccess { _peerTags.value = it }
            repo.intimacy(userId).onSuccess { _peerIntimacy.value = it }
            repo.icebreakers(userId).onSuccess { _peerIcebreakers.value = it }
            _peerLoading.value = false
        }
    }

    /** 埋点接口，失败完全静默 */
    fun useIcebreaker(id: String?) {
        val safeId = id?.takeIf { it.isNotBlank() } ?: return
        viewModelScope.launch { repo.useIcebreaker(safeId) }
    }

    // ------------------------------ 偏好 ------------------------------

    private val _preference = MutableStateFlow<PreferenceVO?>(null)
    val preference: StateFlow<PreferenceVO?> = _preference

    private val _dict = MutableStateFlow<DatingDictVO?>(null)
    val dict: StateFlow<DatingDictVO?> = _dict

    private val _preferenceLoading = MutableStateFlow(false)
    val preferenceLoading: StateFlow<Boolean> = _preferenceLoading

    private val _preferenceSaving = MutableStateFlow(false)
    val preferenceSaving: StateFlow<Boolean> = _preferenceSaving

    private var preferenceLoaded = false
    private var dictLoaded = false

    fun ensurePreference() {
        if (!preferenceLoaded) {
            preferenceLoaded = true
            loadPreference()
        }
        ensureDict()
    }

    fun loadPreference() {
        if (_preferenceLoading.value) return
        _preferenceLoading.value = true
        viewModelScope.launch {
            repo.preference().onSuccess { _preference.value = it }.onFailure { toastError(it) }
            _preferenceLoading.value = false
        }
    }

    fun ensureDict() {
        if (dictLoaded) return
        dictLoaded = true
        viewModelScope.launch {
            repo.dict().onSuccess { _dict.value = it }.onFailure { toastError(it) }
        }
    }

    /** 整组替换：越界/自相矛盾时后端 message 原样 Toast */
    fun savePreference(req: PreferenceRequest) {
        if (_preferenceSaving.value) return
        _preferenceSaving.value = true
        viewModelScope.launch {
            repo.savePreference(req).onSuccess {
                _preference.value = it
                showToast("偏好已保存")
            }.onFailure { showToast(it.message ?: "保存失败") }
            _preferenceSaving.value = false
        }
    }

    companion object {
        private const val PAGE_SIZE = 20L
    }
}
