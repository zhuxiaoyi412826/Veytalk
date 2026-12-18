import { defineStore } from 'pinia'
import { computed, ref, shallowRef, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { send as wsSend } from '@/ws/socket'
import { getMeetingConfig, createMeeting, listMeetings, joinMeetingByCode } from '@/api/meeting'
import { createCallPeer, hasMediaApi, mediaErrorHint, echoGuardHint, INSECURE_HINT } from '@/utils/webrtc'
import { createBandwidthAdapt, describeLevel } from '@/utils/bandwidthAdapt'
import { holdMediaSound } from '@/utils/notify'
import { isPcPointer } from '@/utils/device'
import { useAuthStore } from '@/stores/auth'
import { useCallStore } from '@/stores/call'
import { useGroupcallStore } from '@/stores/groupcall'
import { useLinkmicStore } from '@/stores/linkmic'
import { asId, sameId } from '@/utils/id'
import { dlog } from '@/utils/logger'

/**
 * 多人会议（直播板块）状态机（Pinia），以 stores/groupcall.js 的 mesh 内核为蓝本。
 *
 * 与群通话相同的三条铁律：
 * 1. **本地只采集一次**：localStream 由本 store 持有并共享给每一路 createCallPeer
 *    （引擎不各自 getUserMedia，某一路 close 也不会停轨——Windows 摄像头重复打开并不安全）。
 * 2. **谁后进房谁发 offer**：收到 roster（我刚进房）→ 我对每个已有成员 createOffer；
 *    收到 member-join → 我只建 engine 等对方 offer。反了就是两侧同时 offer 撞车。
 * 3. **MediaStream 一律 shallowRef + 整体替换**：被 Vue 深度代理会破坏 srcObject / RTCTrack。
 *
 * 会议独有的两件事：
 * - **强降级**：默认人人只传音频，仅 floor（当前发言人）与屏幕共享者允许视频轨 enabled=true。
 *   9 人 mesh 若全员开视频，每人 8 路上行必然把手机带宽打穿；音频单路约 40kbps，9 人尚可。
 *   floor 与 sharing 都取服务端权威状态（roster / floor-changed / state 帧携带），本地不自封。
 * - **主持人控场**：floor 授予/收回、远程静音、踢人都是主持人专属（服务端也判，双保险）；
 *   主持人离开即散会（end / host-left）。被静音者收到的 state 帧 fromUserId 是自己 → 就地执行。
 *
 * 屏幕共享所有权：screenStream 归本 store 采集与销毁，经 setVideoTrack 共享给全部引擎
 * （每路各自 getDisplayMedia 会采出 N-1 份重复流）。手机网页端直接拦（isPcPointer 口径同 1:1 通话）。
 *
 * 已知边界：与 call/groupcall/linkmic 的忙线键是四套，服务端互不相认；跨类型互斥靠
 * ws/dispatch.js 的前端拦截（本 store 暴露 busy）。本期不做会议录制/广播（阶段 B 再接）。
 */

export const useMeetingStore = defineStore('meeting', () => {
  /* ------------------------------ 响应式状态 ------------------------------ */
  // idle | active | ended（会议无振铃态：凭码即入）
  const status = ref('idle')
  const meetingId = ref('')
  const meetingCode = ref('')
  const title = ref('')
  const hostUserId = ref(null)
  const mediaType = ref('video')
  /** 服务端权威的当前发言人；null = 无人持有（全员只传音频） */
  const floorUserId = ref(null)
  /** 房内其他成员：[{ userId, muted, cameraOff, sharing, joinedAt }] */
  const members = ref([])
  const muted = ref(false)
  /** 我自己关不关摄像头（floor 时也尊重它） */
  const cameraOff = ref(false)
  const sharing = ref(false)
  const seconds = ref(0)
  const hint = ref('')
  const peerStates = ref({})
  /**
   * 主持人审批制：非主持人的发言/视频/投屏都要先申请。
   * - incomingRequests：主持人收到的待批清单 [{ userId, kind, ts }]，MeetingStage 渲染审批条；
   * - myVideoAllowed / myShareAllowed：我自己的许可位（服务端 permission 帧下发，花名册同步持有）。
   */
  const incomingRequests = ref([])
  const myVideoAllowed = ref(false)
  const myShareAllowed = ref(false)
  const localStream = shallowRef(null)
  const screenStream = shallowRef(null)
  const remoteStreams = shallowRef({})
  /**
   * uid → 当前弱网自适应码率档位描述。与 groupcall.js 同口径：宫格 UI 逐格显示，
   * 整体替换不就地改。会议强降级下非 floor 成员 track.enabled=false，
   * bandwidthAdapt 会自动暂停采样，档位保持在 high 不动，避免误降。
   */
  const peerQuality = shallowRef({})

  /* ------------------------------ 配置缓存 ------------------------------ */
  const enabled = ref(false)
  const maxSlots = ref(9)
  const iceServers = ref([])
  let configLoaded = false

  /* ------------------------------ 非响应式内部态 ------------------------------ */
  /** uid → 引擎句柄。响应式化会让 Vue 深度代理 RTCPeerConnection，WebRTC 会坏 */
  let peers = {}
  /**
   * uid → bandwidthAdapt 实例（utils/bandwidthAdapt.js）。mesh 下每一路 pc 自己采样自己降级，
   * 实例不能共享。会议 9 人上限 = 最多 8 份采样循环，2s/次 = 4Hz 总采样频率，
   * 对 CPU 影响可忽（getStats 单次遍历 <1ms）。
   */
  let adapts = {}
  /** uid → 已发起过的 ICE restart 次数。与 1v1/群通话同口径，上限 2 次 */
  let restartAttempts = {}
  /** uid → 5s 观察定时器句柄 */
  let peerFailTimers = {}
  const MAX_PEER_RESTART = 2
  const PEER_RESTART_WINDOW_MS = 5000
  /**
   * failed 帧的会话级失败原因：只有这几种才退会（会议没了/进不去/被踢）。
   * 其余（not-host / not-member / not-needed / already / share-not-allowed …）都是
   * 操作级拒绝，人还在会里，只提示不 teardown。
   */
  const SESSION_FAILED_REASONS = new Set(['gone', 'full', 'self-busy', 'kicked'])
  let tickTimer = null
  let startedAtTs = 0
  let anyConnected = false

  const auth = useAuthStore()

  const busy = computed(() => status.value !== 'idle' && status.value !== 'ended')
  const visible = computed(() => busy.value)
  const isActive = computed(() => status.value === 'active')
  const isHost = computed(() => !!hostUserId.value && sameId(hostUserId.value, auth.userId))
  const iAmFloor = computed(() => !!floorUserId.value && sameId(floorUserId.value, auth.userId))
  /** 视频轨该不该对我开着：发言人、屏幕共享者，以及主持人单独批准过视频的成员（强降级口径的三个例外） */
  const videoWanted = computed(
    () => (iAmFloor.value && !cameraOff.value) || sharing.value || (myVideoAllowed.value && !cameraOff.value)
  )
  const participantCount = computed(() => members.value.length + 1)

  /** 会议进行中暂停新消息提示音（麦开着时「叮」会被所有人听清，同群通话口径） */
  let chimeHeld = false
  watch(status, (val) => {
    const inMeeting = val === 'active'
    if (inMeeting !== chimeHeld) {
      chimeHeld = inMeeting
      holdMediaSound(inMeeting)
    }
  })

  /* ------------------------------ 配置 ------------------------------ */

  /**
   * 拉一次会议配置（幂等）。★ 必须在直播页 onMounted 预热——「发起会议」按钮的显隐依赖
   * enabled，若只在点击里拉配置会自锁（功能全在但入口永不出现，开发指南记录过这个坑）。
   */
  async function ensureConfig() {
    if (configLoaded) {
      return
    }
    configLoaded = true
    try {
      const vo = await getMeetingConfig()
      enabled.value = !!(vo && vo.enabled)
      maxSlots.value = (vo && vo.maxSlots) || 9
      iceServers.value = (vo && vo.iceServers) || []
    } catch {
      // 拉不到就当作关闭：入口隐藏比「点了全是报错」好
      enabled.value = false
      configLoaded = false
    }
  }

  /* ------------------------------ 信令收发 ------------------------------ */

  function signal(action, extra = {}) {
    return wsSend('meeting', { action, meetingId: meetingId.value, ...extra })
  }

  /* ------------------------------ 媒体 ------------------------------ */

  /** 采集一次本地流（语音恒开；视频按 mediaType），供全部 N-1 路共享 */
  async function ensureLocalStream() {
    if (localStream.value) {
      return localStream.value
    }
    if (!hasMediaApi()) {
      throw new Error(INSECURE_HINT)
    }
    const audio = { echoCancellation: true, noiseSuppression: true, autoGainControl: true }
    if (mediaType.value === 'video') {
      try {
        localStream.value = await navigator.mediaDevices.getUserMedia({
          audio,
          video: { width: { ideal: 1280 }, height: { ideal: 720 }, frameRate: { ideal: 30 } }
        })
      } catch (error) {
        // 摄像头拿不到（被占/无设备）时降级为只传音频的会议，而不是整场开不起来
        dlog('[meeting] 摄像头采集失败，降级纯音频', error)
        ElMessage.warning('摄像头不可用，本场会议先只传音频')
        mediaType.value = 'audio'
        localStream.value = await navigator.mediaDevices.getUserMedia({ audio, video: false })
      }
    } else {
      localStream.value = await navigator.mediaDevices.getUserMedia({ audio, video: false })
    }
    const guard = echoGuardHint(localStream.value)
    if (guard) {
      ElMessage({ type: 'warning', message: guard, duration: 10000, showClose: true })
    }
    applyMediaState()
    return localStream.value
  }

  /**
   * 把本端音频开关与「强降级视频口径」落到共享轨上。
   * 动的是 track.enabled（不摘轨）：mesh 的 N-1 路 sender 都指着同一条轨，改一次全房生效；
   * 后续 floor-changed / state / toggle* 都要重跑这里，所以只从 computed 读意图、不带参数。
   */
  function applyMediaState() {
    const stream = localStream.value
    if (stream) {
      stream.getAudioTracks().forEach((track) => {
        track.enabled = !muted.value
      })
      stream.getVideoTracks().forEach((track) => {
        track.enabled = videoWanted.value
      })
    }
    const screen = screenStream.value
    if (screen) {
      screen.getVideoTracks().forEach((track) => {
        track.enabled = sharing.value
      })
    }
  }

  /* ------------------------------ mesh 引擎 ------------------------------ */

  /**
   * @param {string} uid 对端用户 ID
   * @param {boolean} polite perfect-negotiation 礼貌端标记。与「谁先发 offer」同轴：
   *   - 后进房者（roster）向先到者发 offer → 本端 impolite（polite=false）；
   *   - 先到者（member-join / 收到 offer）等对方发 offer → 本端 polite（polite=true）。
   *   ICE restart 撞车时 impolite 坚持自己的 offer，polite rollback 接受对端的。
   */
  function ensurePeer(uid, polite) {
    if (peers[uid]) {
      return peers[uid]
    }
    const engine = createCallPeer({
      iceServers: iceServers.value || [],
      mediaType: mediaType.value,
      polite: !!polite,
      // 关键：传共享流，引擎便不再采集、也不会在这路关闭时把轨停掉
      localStream: localStream.value,
      onLocalSignal: (action, data) => signal(action, { toUserId: uid, ...data }),
      onRemoteStream: (stream) => attachRemoteStream(uid, stream),
      onConnectionState: (state) => onPeerState(uid, state)
    })
    peers[uid] = engine
    engine.initMedia().catch((error) => dlog('[meeting] initMedia 失败', error))
    setPeerState(uid, 'connecting')
    return engine
  }

  function attachRemoteStream(uid, stream) {
    remoteStreams.value = { ...remoteStreams.value, [uid]: stream }
  }

  function detachRemoteStream(uid) {
    if (!remoteStreams.value[uid]) {
      return
    }
    const next = { ...remoteStreams.value }
    delete next[uid]
    remoteStreams.value = next
  }

  function setPeerState(uid, state) {
    peerStates.value = { ...peerStates.value, [uid]: state }
  }

  function onPeerState(uid, state) {
    dlog('[meeting] pc', uid, state)
    if (state === 'connected') {
      anyConnected = true
      clearPeerFailTimer(uid)
      setPeerState(uid, 'connected')
      // 重连成功后清掉旧的失败文案：hint 不复位就会「人已救回、报错还挂在屏上」，
      // 用户会拿着过期文案去查网络（仅当没有其它路仍在 failed/restarting 时才清）
      if (hint.value.startsWith('与部分成员连接失败')) {
        const stillBad = Object.values(peerStates.value).some((s) => s === 'failed' || s === 'restarting')
        if (!stillBad) {
          hint.value = ''
        }
      }
      startTimer()
      startPeerAdapt(uid)
    } else if (state === 'failed') {
      // 单路失败不影响整场（mesh 隔离性）：先试 restartIce，上限用完仍没救回才标 failed。
      // 会议场景下这一路可能正是 floor，挂了会让全场看不到发言人，所以 restart 价值比群通话更高
      handlePeerFailed(uid)
    } else if (state === 'disconnected') {
      // 短暂断连，浏览器自己会恢复；若 5s 内没回到 connected 会自然进 failed
      setPeerState(uid, 'disconnected')
    } else if (state === 'closed') {
      clearPeerFailTimer(uid)
      stopPeerAdapt(uid)
      setPeerState(uid, 'closed')
    }
  }

  /** 单路 failed 处理：尝试 restartIce，达上限后才把这一格标 failed（与 groupcall.js 同构） */
  function handlePeerFailed(uid) {
    const engine = peers[uid]
    if (!engine) return
    clearPeerFailTimer(uid)
    const attempts = restartAttempts[uid] || 0
    if (attempts < MAX_PEER_RESTART && status.value === 'active') {
      restartAttempts[uid] = attempts + 1
      setPeerState(uid, 'restarting')
      engine.restartIce().then((ok) => dlog('[meeting] restartIce', uid, restartAttempts[uid], 'ok=', ok))
    }
    peerFailTimers[uid] = setTimeout(() => {
      delete peerFailTimers[uid]
      const pc = engine.peerConnection
      if (pc && pc.connectionState === 'connected') return
      const cur = restartAttempts[uid] || 0
      if (cur < MAX_PEER_RESTART && status.value === 'active') {
        handlePeerFailed(uid)
        return
      }
      setPeerState(uid, 'failed')
      // 把 ICE 现场摊进文案（同 1:1 浮层口径）：「对端候选 0」= 信令没送到，
      // 「有候选但从未 connected」= 网络/防火墙，「无 relay 且未下发 STUN/TURN」= 配置缺口，
      // 三者处置完全不同，只甩一句「改用 TURN 中继」只能靠猜
      const summary = engine.iceSummary ? engine.iceSummary() : ''
      const detail = engine.iceDetail ? engine.iceDetail() : null
      const noIceConfig = !!detail && detail.iceServers === 0
      hint.value = `${cur > 0 ? `与部分成员连接失败（已重连 ${cur} 次）` : '与部分成员连接失败'}：${summary}` +
        (noIceConfig ? ' · 服务器未下发 STUN/TURN（当前仅局域网可直连）' : ' · 确认两端互通 UDP，或改用 TURN 中继')
    }, PEER_RESTART_WINDOW_MS)
  }

  function clearPeerFailTimer(uid) {
    if (peerFailTimers[uid]) {
      clearTimeout(peerFailTimers[uid])
      delete peerFailTimers[uid]
    }
  }

  /**
   * 启动单路码率自适应。会议强降级与自适应的交互：
   * - 非 floor 且非 sharing 时 track.enabled=false（applyMediaState 里控），
   *   bandwidthAdapt.sampleOnce 会自己卡 sender.track.enabled 并暂停采样，档位保持在 high；
   * - 成为 floor 后 track.enabled=true，采样自动恢复，若链路弱才会降档；
   * - 屏幕共享时 setVideoTrack 换到 screen 轨（依旧 enabled=true），采样继续有效。
   */
  function startPeerAdapt(uid) {
    if (adapts[uid] || !peers[uid]) return
    // 纯音频会议（mediaType==='audio'）不启动，省 N-1 个 setInterval
    if (mediaType.value !== 'video') return
    adapts[uid] = createBandwidthAdapt(peers[uid], {
      onLevelChange: (level) => {
        peerQuality.value = { ...peerQuality.value, [uid]: describeLevel(level) }
      }
    })
    adapts[uid].start()
    peerQuality.value = { ...peerQuality.value, [uid]: describeLevel(adapts[uid].getLevel()) }
  }

  function stopPeerAdapt(uid) {
    if (adapts[uid]) {
      adapts[uid].stop()
      delete adapts[uid]
    }
    if (peerQuality.value[uid]) {
      const next = { ...peerQuality.value }
      delete next[uid]
      peerQuality.value = next
    }
  }

  function closePeer(uid) {
    const engine = peers[uid]
    clearPeerFailTimer(uid)
    stopPeerAdapt(uid)
    delete restartAttempts[uid]
    if (!engine) {
      return
    }
    try {
      engine.close()
    } catch {
      /* 已经断了就没什么可收尾的 */
    }
    delete peers[uid]
    detachRemoteStream(uid)
    const next = { ...peerStates.value }
    delete next[uid]
    peerStates.value = next
  }

  function closeAllPeers() {
    Object.keys(peers).forEach(closePeer)
    peers = {}
    adapts = {}
    restartAttempts = {}
    Object.keys(peerFailTimers).forEach((uid) => clearPeerFailTimer(uid))
    peerFailTimers = {}
    remoteStreams.value = {}
    peerStates.value = {}
    peerQuality.value = {}
  }

  /* ------------------------------ 计时 ------------------------------ */

  function startTimer() {
    if (tickTimer || !startedAtTs) {
      return
    }
    seconds.value = Math.floor((Date.now() - startedAtTs) / 1000)
    tickTimer = setInterval(() => {
      seconds.value = Math.floor((Date.now() - startedAtTs) / 1000)
    }, 1000)
  }

  function stopTimer() {
    if (tickTimer) {
      clearInterval(tickTimer)
      tickTimer = null
    }
  }

  /* ------------------------------ 发起 / 加入 / 退出 ------------------------------ */

  /** 主持人建房：REST 建房（拿 id 与码）→ 采集 → ws join 把自己放进 mesh */
  async function create(titleText, type) {
    if (status.value !== 'idle') {
      return false
    }
    await ensureConfig()
    if (!enabled.value) {
      ElMessage.warning('多人会议功能已关闭')
      return false
    }
    let vo
    try {
      vo = await createMeeting({ title: titleText, mediaType: type === 'audio' ? 'audio' : 'video' })
    } catch {
      // REST 错误由 request 拦截器统一弹码文案（MEETING_DISABLED 等），这里不再重复
      return false
    }
    if (!vo || !vo.meetingId) {
      return false
    }
    meetingId.value = String(vo.meetingId)
    meetingCode.value = vo.meetingCode ? String(vo.meetingCode) : ''
    title.value = vo.title || titleText || '未命名会议'
    hostUserId.value = asId(vo.hostUserId)
    mediaType.value = vo.mediaType === 'audio' ? 'audio' : 'video'
    // 服务端建房即把 floor 定给主持人（与 MeetingSignalingService.createRoom 对齐）
    floorUserId.value = hostUserId.value
    try {
      await ensureLocalStream()
    } catch (error) {
      ElMessage.error(error && error.name === 'Error' && error.message ? error.message : mediaErrorHint(error))
      // 房已建但人没进：房间是空花名册，列表侧 closeRoom 会回收，不留下占坑的会议
      reset()
      return false
    }
    startedAtTs = Date.now()
    status.value = 'active'
    hint.value = meetingCode.value ? `会议码 ${meetingCode.value}，等待成员加入` : '等待成员加入'
    members.value = []
    const ok = signal('join')
    if (!ok) {
      hint.value = '连接未就绪，稍后再试'
      ElMessage.warning(hint.value)
      reset()
    }
    return ok
  }

  /** 从「进行中的会议」卡片加入 */
  async function joinMeeting(summary) {
    if (status.value !== 'idle' || !summary || !summary.meetingId) {
      return false
    }
    await ensureConfig()
    if (!enabled.value) {
      ElMessage.warning('多人会议功能已关闭')
      return false
    }
    if (busyCheck()) {
      return false
    }
    applySummary(summary)
    return enter()
  }

  /** 凭会议码加入：先 REST 校验存在/未满，失败在弹提示前就收住，不空跑一帧信令 */
  async function joinByCode(code) {
    if (status.value !== 'idle') {
      return false
    }
    await ensureConfig()
    if (!enabled.value) {
      ElMessage.warning('多人会议功能已关闭')
      return false
    }
    if (busyCheck()) {
      return false
    }
    const text = String(code || '').trim().toUpperCase()
    if (!text) {
      ElMessage.warning('请输入会议码')
      return false
    }
    let info
    try {
      info = await joinMeetingByCode(text)
    } catch {
      return false
    }
    if (!info || !info.meetingId) {
      ElMessage.warning('会议不存在或已结束')
      return false
    }
    if ((info.memberCount || 0) >= maxSlots.value) {
      ElMessage.warning(`会议已满（上限 ${maxSlots.value} 人）`)
      return false
    }
    applySummary(info)
    return enter()
  }

  /** 列表/查询返回的精简信息落到本地状态（服务端权威字段，原样采纳） */
  function applySummary(summary) {
    meetingId.value = String(summary.meetingId)
    meetingCode.value = summary.meetingCode ? String(summary.meetingCode) : ''
    title.value = summary.title || '会议'
    hostUserId.value = asId(summary.hostUserId)
    mediaType.value = summary.mediaType === 'audio' ? 'audio' : 'video'
    floorUserId.value = summary.floorUserId ? asId(summary.floorUserId) : null
  }

  function busyCheck() {
    // 同标签页内先拦自己（重复点加入）
    if (meetingId.value && status.value !== 'idle') {
      ElMessage.warning('你已在会议中')
      return true
    }
    // 跨类型忙线：call/groupcall/linkmic/meeting 四套服务端忙线键互不相认（已知取舍），
    // 靠这一层前端互斥，否则两个全屏媒体会话会叠在一起抢同一颗摄像头（口径同 ws/dispatch.js）
    const call = useCallStore()
    const groupcall = useGroupcallStore()
    const linkmic = useLinkmicStore()
    if (call.visible || groupcall.busy || linkmic.isAnchor || linkmic.isGuest) {
      ElMessage.warning('当前有通话/群通话/连麦在进行，请先结束后再开会')
      return true
    }
    return false
  }

  /** 采集 + 发 join（create 与两条加入路径的公共尾巴） */
  async function enter() {
    try {
      await ensureLocalStream()
    } catch (error) {
      ElMessage.error(error && error.name === 'Error' && error.message ? error.message : mediaErrorHint(error))
      reset()
      return false
    }
    startedAtTs = Date.now()
    status.value = 'active'
    hint.value = '正在连接会议…'
    const ok = signal('join', meetingCode.value && !members.value.length ? { meetingCode: meetingCode.value } : {})
    if (!ok) {
      ElMessage.warning('连接未就绪，稍后再试')
      reset()
    }
    return ok
  }

  /** 离开会议（主持人点离开 = 散会，其余人只是退房） */
  function hangup() {
    signal('leave', { reason: isHost.value ? 'host-leave' : 'user-leave' })
    teardown(anyConnected)
  }

  /* ------------------------------ 控制 ------------------------------ */

  function toggleMute() {
    muted.value = !muted.value
    applyMediaState()
    signal('state', { muted: muted.value })
  }

  function toggleCamera() {
    if (mediaType.value !== 'video') {
      ElMessage.warning('本场是纯音频会议')
      return
    }
    // 审批闸门：非主持人、非发言人且未获批时，点摄像头 = 向主持人申请视频许可
    //（获批后 permission 帧会自动把画面打开，不用再点一次）
    if (!isHost.value && !iAmFloor.value && !myVideoAllowed.value) {
      requestPermission('video')
      return
    }
    cameraOff.value = !cameraOff.value
    applyMediaState()
    signal('state', { cameraOff: cameraOff.value })
  }

  /**
   * 开关屏幕共享（仅桌面）。开启：采一路 screen，对全部引擎 replaceTrack 到这一路，
   * 广播 state(sharing=true)——即使我不是 floor，共享画面也要出去（强降级口径的两个例外之一）。
   * 停止：换回摄像头轨（或摘轨），screenStream 由本 store 采集与销毁。
   */
  async function toggleScreen() {
    if (!isPcPointer()) {
      ElMessage.warning('网页端不支持屏幕共享，请在桌面端或 APP 中使用')
      return
    }
    if (sharing.value) {
      await stopScreen()
      return
    }
    // 审批闸门：非主持人未获批时，点共享 = 向主持人申请投屏许可。获批后不能自动开共享：
    // getDisplayMedia 必须在用户手势内发起，permission 帧回调里调用会被浏览器拒，只能提示再点一次
    if (!isHost.value && !myShareAllowed.value) {
      requestPermission('share')
      return
    }
    if (status.value !== 'active') {
      return
    }
    if (!localStream.value || !localStream.value.getVideoTracks().length) {
      ElMessage.warning('屏幕共享需要视频类会议（当前为纯音频），请发起视频会议')
      return
    }
    try {
      screenStream.value = await navigator.mediaDevices.getDisplayMedia({ video: true, audio: false })
    } catch {
      // 用户在系统选择器里取消：不是错误，不提示
      return
    }
    sharing.value = true
    const track = screenStream.value.getVideoTracks()[0]
    // 用户在系统层点了「停止共享」：走同一条回收路径
    if (track) {
      track.onended = () => stopScreen()
    }
    await Promise.all(Object.values(peers).map((engine) => engine.setVideoTrack(track || null).catch(() => false)))
    applyMediaState()
    signal('state', { sharing: true })
  }

  async function stopScreen() {
    if (!sharing.value) {
      return
    }
    sharing.value = false
    const cameraTrack = localStream.value ? localStream.value.getVideoTracks()[0] || null : null
    await Promise.all(Object.values(peers).map((engine) => engine.setVideoTrack(cameraTrack).catch(() => false)))
    if (screenStream.value) {
      screenStream.value.getTracks().forEach((track) => track.stop())
      screenStream.value = null
    }
    applyMediaState()
    signal('state', { sharing: false })
  }

  /* ------------------------------ 主持人控场 ------------------------------ */

  /** 授予/收回发言权（null = 收回，全员只传音频）。广播由服务端 floor-changed 完成，本地不自改 */
  function grantFloor(userId) {
    if (!isHost.value) {
      return
    }
    signal('floor', { floorUserId: userId ? asId(userId) : null })
  }

  /** 远程静音/解除某成员（写服务端花名册并全场广播，被操作者就地执行） */
  function muteMember(userId, value = true) {
    if (!isHost.value) {
      return
    }
    signal('mute', { toUserId: asId(userId), muted: !!value })
  }

  function kickMember(userId) {
    if (!isHost.value) {
      return
    }
    signal('kick', { toUserId: asId(userId) })
  }

  /* ------------------------------ 申请 / 审批（主持人同意制） ------------------------------ */

  /**
   * 向主持人申请发言（floor）/ 视频 / 投屏。服务端只转发一帧 request 给主持人，
   * 结果经 permission（video/share）或 floor-changed（floor 同意）回来；
   * 重复申请不堆条：主持人侧的待批清单按 userId+kind 去重。
   */
  function requestPermission(kind) {
    if (status.value !== 'active') {
      return
    }
    signal('request', { kind })
    hint.value =
      kind === 'floor'
        ? '已向主持人申请发言，等待同意'
        : kind === 'video'
          ? '已向主持人申请开启视频，等待同意'
          : '已向主持人申请屏幕共享，等待同意'
    ElMessage.info(hint.value)
  }

  /** 主持人批复一条申请（approve 帧）；也兼作主持人从成员面板主动授予/收回视频与投屏许可 */
  function respondRequest(userId, kind, allow) {
    if (!isHost.value) {
      return
    }
    signal('approve', { toUserId: asId(userId), kind, allow: !!allow })
    incomingRequests.value = incomingRequests.value.filter(
      (r) => !(sameId(r.userId, userId) && r.kind === kind)
    )
  }

  /* ------------------------------ 下行信令 ------------------------------ */

  /**
   * 处理一帧下行 meeting-signal。
   * @param {object} data 后端 WsMeetingPayload 形状
   */
  async function onSignal(data) {
    if (!data || !data.action) {
      return
    }
    const action = data.action
    // 空闲态只剩一条合法路径：点加入瞬间的 failed 回执（gone/full/busy）需要收；
    // 其余迟到的同会议帧（切会后残留）一律丢弃，免得凭空建引擎
    if (status.value === 'idle' && action !== 'failed') {
      return
    }
    // 陈旧/别人的帧：本机没在会议里时只认 failed（点加入瞬间的 gone/full 回执要收）
    if (data.meetingId && meetingId.value && asId(data.meetingId) !== asId(meetingId.value)) {
      return
    }
    // floor 是每帧都带的服务端权威值（frame() 统一填充），任何帧到达都顺手对齐本地
    if (data.floorUserId !== undefined) {
      const next = data.floorUserId ? asId(data.floorUserId) : null
      if (next !== floorUserId.value) {
        floorUserId.value = next
        applyMediaState()
        // 发言权易主后重报一次自己的媒体态：花名册里 cameraOff 是服务端权威字段，
        // 不重报的话新 floor 在别人那格还是进房默认的「摄像头已关」，画面永远出不去
        signal('state', { muted: muted.value, cameraOff: cameraOff.value })
      }
    }

    switch (action) {
      case 'roster': {
        // 我刚进房：拿到先到者名单，对他们逐个发起 offer（后进房者恒为 caller，impolite）
        members.value = mergeMembers(data.members)
        status.value = 'active'
        startedAtTs = startedAtTs || Date.now()
        startTimer()
        // ★ 进房即自报一次媒体态：服务端 activeMember 给我的 cameraOff 默认 true（「还没传视频」），
        //   而前端只有手动点摄像头按钮才发 state 帧——不自报则我在别人花名册里恒为「摄像头已关」，
        //   即使我持有 floor、视频轨开着，对端也按头像态渲染，画面永远出不去（实案：对方看不到我）
        signal('state', { muted: muted.value, cameraOff: cameraOff.value })
        for (const m of members.value) {
          // polite=false：后进房者发 offer，ICE restart 撞车时坚持自己的 offer
          const engine = ensurePeer(m.userId, false)
          try {
            await engine.createOffer()
          } catch (error) {
            dlog('[meeting] createOffer 失败', m.userId, error)
          }
        }
        break
      }
      case 'member-join': {
        // 别人进房：我建好引擎等着，offer 由对方发（规则反了会两侧同时 offer 撞车）
        members.value = mergeMembers(data.members)
        // polite=true：先到者等后进房者发 offer，ICE restart 撞车时 rollback 接受对方的
        ;(data.members || []).forEach((m) => ensurePeer(asId(m.userId), true))
        break
      }
      case 'member-leave': {
        const uid = asId(data.fromUserId)
        members.value = members.value.filter((m) => m.userId !== uid)
        // 人走了，TA 的待批申请也作废（主持人审批条不能再挂着幽灵条目）
        incomingRequests.value = incomingRequests.value.filter((r) => !sameId(r.userId, uid))
        closePeer(uid)
        if (data.reason === 'kicked') {
          hint.value = '有成员被主持人移出会议'
        }
        break
      }
      case 'floor-changed': {
        // 上面已统一对齐 floorUserId 并重算视频轨口径；这里只更新文案
        hint.value = floorUserId.value
          ? sameId(floorUserId.value, auth.userId)
            ? '主持人已把发言权交给你'
            : '当前发言人已变更'
          : '发言权已收回，当前无人发言'
        break
      }
      case 'state': {
        const uid = asId(data.fromUserId)
        if (sameId(uid, auth.userId)) {
          // 主持人远程静音/解除我：就地执行（服务端已写花名册，这里同步本地轨道与按钮态）
          if (data.muted != null) {
            muted.value = !!data.muted
          }
          applyMediaState()
          hint.value = muted.value ? '主持人已将你静音' : ''
        } else {
          members.value = members.value.map((m) =>
            m.userId === uid
              ? {
                  ...m,
                  muted: data.muted != null ? !!data.muted : m.muted,
                  cameraOff: data.cameraOff != null ? !!data.cameraOff : m.cameraOff,
                  sharing: data.sharing != null ? !!data.sharing : m.sharing
                }
              : m
          )
        }
        break
      }
      case 'offer':
      case 'answer': {
        // 防御性传 polite=true（与 groupcall.js 同口径）：
        // - 收到 offer：我是先到者→ polite=true 正确；
        // - 收到 answer：我是后进房者，engine 已存在，polite 参数被忽略。
        const engine = ensurePeer(asId(data.fromUserId), true)
        await engine.handleDescription(data.sdpType, data.sdp)
        break
      }
      case 'ice': {
        const engine = peers[asId(data.fromUserId)]
        if (engine && data.candidate) {
          await engine.handleCandidate(data.candidate)
        }
        break
      }
      case 'request': {
        // 只会发给主持人（服务端按 hostUserId 定向）：进待批清单，MeetingStage 弹审批条
        if (!isHost.value) {
          break
        }
        const uid = asId(data.fromUserId)
        const kind = data.kind
        if (!incomingRequests.value.some((r) => sameId(r.userId, uid) && r.kind === kind)) {
          incomingRequests.value = [...incomingRequests.value, { userId: uid, kind, ts: Date.now() }]
        }
        break
      }
      case 'permission': {
        // 主持人批复 video/share 的结果广播（floor 同意走 floor-changed，拒绝才走这里）
        const target = asId(data.toUserId)
        const kind = data.kind
        const allow = !!data.allow
        // 花名册里的许可位同步：其他成员的画面资格（MeetingStage 的 videoEligible）由它推导
        members.value = members.value.map((m) =>
          m.userId === target
            ? {
                ...m,
                videoAllowed: kind === 'video' ? allow : m.videoAllowed,
                shareAllowed: kind === 'share' ? allow : m.shareAllowed
              }
            : m
        )
        incomingRequests.value = incomingRequests.value.filter(
          (r) => !(sameId(r.userId, target) && r.kind === kind)
        )
        if (sameId(target, auth.userId)) {
          if (kind === 'video') {
            myVideoAllowed.value = allow
            if (allow) {
              // 批准即开画面：开摄像头不需要用户手势，不用再点一次按钮
              cameraOff.value = false
              applyMediaState()
              signal('state', { muted: muted.value, cameraOff: cameraOff.value })
              hint.value = '主持人已同意你开启视频'
            } else {
              hint.value = '主持人拒绝了你的视频申请'
            }
          } else if (kind === 'share') {
            myShareAllowed.value = allow
            // getDisplayMedia 必须在用户手势内发起，批准后只能提示再点一次共享
            hint.value = allow ? '已获准屏幕共享，请点击「共享」开始' : '主持人拒绝了你的投屏申请'
          } else if (kind === 'floor' && !allow) {
            hint.value = '主持人拒绝了你的发言申请'
          }
        }
        break
      }
      case 'end': {
        const text = endText(data.reason)
        teardown(anyConnected, text)
        if (text) {
          ElMessage.warning(text)
        }
        break
      }
      case 'failed': {
        const text = failureText(data.reason)
        // 会话级失败才退会；操作级拒绝（not-host / not-needed / already / share-not-allowed 等）
        // 人还在会里，只提示不 teardown——否则一次投屏被拒就把人踢出会议了
        if (SESSION_FAILED_REASONS.has(data.reason)) {
          teardown(false, text)
        }
        if (text) {
          ElMessage.error(text)
        }
        break
      }
      default:
        break
    }
  }

  /** 花名册合并：以服务端给的 ACTIVE 列表为准（它回收了被摘除的人），补齐展示字段 */
  function mergeMembers(list) {
    const byId = new Map(members.value.map((m) => [m.userId, m]))
    return (list || []).map((m) => {
      const uid = asId(m.userId)
      const local = byId.get(uid)
      return {
        userId: uid,
        muted: !!m.muted,
        cameraOff: !!m.cameraOff,
        sharing: !!m.sharing,
        videoAllowed: !!m.videoAllowed,
        shareAllowed: !!m.shareAllowed,
        joinedAt: m.joinedAt || (local ? local.joinedAt : Date.now())
      }
    })
  }

  function endText(reason) {
    switch (reason) {
      case 'host-left':
        return '主持人已离开，会议结束'
      case 'max-duration':
        return '会议已达时长上限'
      default:
        return '会议已结束'
    }
  }

  function failureText(reason) {
    switch (reason) {
      case 'full':
        return `会议已满（上限 ${maxSlots.value} 人）`
      case 'self-busy':
        return '你已在另一场会议中'
      case 'kicked':
        return '主持人已将你移出会议'
      case 'not-host':
        return '只有主持人才能执行该操作'
      case 'not-member':
        return '该成员不在会议中'
      case 'gone':
        return '会议不存在或已结束'
      case 'forbidden':
        return '无权操作该会议'
      case 'not-needed':
        return '主持人无需申请，直接操作即可'
      case 'already':
        return '你已持有发言权'
      case 'share-not-allowed':
        return '主持人尚未批准你的屏幕共享'
      default:
        return '加入会议失败'
    }
  }

  /* ------------------------------ 收尾 ------------------------------ */

  async function teardown(finalize, endHint = '') {
    stopTimer()
    closeAllPeers()
    if (localStream.value) {
      // 共享轨归本 store：所有路都关了才停，设备指示灯这时才该灭
      localStream.value.getTracks().forEach((track) => track.stop())
      localStream.value = null
    }
    if (screenStream.value) {
      screenStream.value.getTracks().forEach((track) => track.stop())
      screenStream.value = null
    }
    status.value = 'ended'
    if (endHint) {
      hint.value = endHint
    }
    setTimeout(() => {
      if (status.value === 'ended') {
        reset()
      }
    }, 800)
    return finalize
  }

  function reset() {
    status.value = 'idle'
    stopTimer()
    meetingId.value = ''
    meetingCode.value = ''
    title.value = ''
    hostUserId.value = null
    floorUserId.value = null
    mediaType.value = 'video'
    members.value = []
    muted.value = false
    cameraOff.value = false
    sharing.value = false
    incomingRequests.value = []
    myVideoAllowed.value = false
    myShareAllowed.value = false
    seconds.value = 0
    hint.value = ''
    peerStates.value = {}
    remoteStreams.value = {}
    peerQuality.value = {}
    anyConnected = false
    startedAtTs = 0
  }

  /* ------------------------------ 板块列表 ------------------------------ */

  /** 会议大厅卡片列表（MeetingPanel 调用）；失败回空数组，板块不能因为列表报错弹错误框 */
  async function fetchActiveMeetings() {
    try {
      const list = await listMeetings()
      return Array.isArray(list) ? list : []
    } catch {
      return []
    }
  }

  return {
    // state
    status,
    meetingId,
    meetingCode,
    title,
    hostUserId,
    mediaType,
    floorUserId,
    members,
    muted,
    cameraOff,
    sharing,
    seconds,
    hint,
    peerStates,
    incomingRequests,
    myVideoAllowed,
    myShareAllowed,
    localStream,
    screenStream,
    remoteStreams,
    peerQuality,
    enabled,
    maxSlots,
    // getters
    busy,
    visible,
    isActive,
    isHost,
    iAmFloor,
    participantCount,
    // actions
    ensureConfig,
    create,
    joinMeeting,
    joinByCode,
    hangup,
    toggleMute,
    toggleCamera,
    toggleScreen,
    grantFloor,
    muteMember,
    kickMember,
    requestPermission,
    respondRequest,
    onSignal,
    fetchActiveMeetings,
    reset
  }
})
