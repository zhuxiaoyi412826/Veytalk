import { defineStore } from 'pinia'
import { ref, shallowRef, computed, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { send as wsSend } from '@/ws/socket'
import { getCallConfig } from '@/api/call'
import { uploadFileSmart } from '@/api/file'
import { createCallPeer, hasMediaApi, mediaErrorHint, echoGuardHint, INSECURE_HINT } from '@/utils/webrtc'
import { createBandwidthAdapt, describeLevel } from '@/utils/bandwidthAdapt'
import { createCallRecorder, callRecordSupported } from '@/utils/callRecorder'
import { openRecordDir, fetchDefaultRecordDir } from '@/utils/recorder'
import { holdMediaSound } from '@/utils/notify'
import { useChatStore } from '@/stores/chat'
import { useSettingsStore } from '@/stores/settings'
import { asId } from '@/utils/id'
import { isPcPointer } from '@/utils/device'
import { dlog } from '@/utils/logger'

/**
 * 一对一语音视频通话状态机（Pinia）。
 *
 * 职责边界：
 * - 本 store 只维护「通话实时态 + 信令编解码」，媒体细节在 utils/webrtc.js，录制细节在 utils/callRecorder.js；
 * - 信令走已认证的 WebSocket 长连接（ws/socket 的 send('call', ...)），下行 call-signal 由 ws/dispatch.js
 *   转交本 store 的 onSignal；前端不感知 deviceId，服务端按连接身份处理多端振铃 / 首接胜出；
 * - 通话结束只有主叫落一条 MsgType.CALL 记录消息（避免被叫也发导致两条气泡），时长以接通后计时为准。
 *
 * 状态机：idle → dialing(主叫已发 invite) / ringing(被叫收到 invite) → active(已接通) → ended → idle。
 * 引擎句柄、MediaStream、录制器、计时器都是非响应式的裸引用（MediaStream 被 Vue 代理会破坏 WebRTC），
 * 仅把界面要读的标量放进响应式 state，流用 shallowRef 交出裸对象引用供 <video>.srcObject 绑定。
 */

/** 生成通话 ID：主叫创建，同一次通话所有信令共享 */
function newCallId() {
  if (typeof crypto !== 'undefined' && crypto.randomUUID) {
    return crypto.randomUUID()
  }
  return `call-${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 10)}`
}

export const useCallStore = defineStore('call', () => {
  /* ------------------------------ 响应式状态 ------------------------------ */
  const status = ref('idle') // idle | dialing | ringing | active | ended
  const role = ref('') // caller | callee
  const callId = ref('')
  const mediaType = ref('audio') // audio | video
  const peerUserId = ref(null)
  const conversationId = ref(null)
  const muted = ref(false)
  const cameraOff = ref(false)
  const sharing = ref(false)
  // 对端是否正在屏幕共享（由 screen 信令驱动）：本端据此把主画面改成不裁剪并尽力横屏观看
  const remoteSharing = ref(false)
  const recording = ref(false)
  const seconds = ref(0)
  const hint = ref('')
  const recordSupported = ref(false)
  // 服务端通话开关：ensureConfig 拉到后置真，未拉到前默认不可用（避免误开入口）
  const enabled = ref(false)
  // 群通话两个旋钮也从这里下发（同一个 /call/config，不为群通话再开一个端点）：
  // groupcall store 读它们而不是自己再拉一次，免得两份缓存各自看到不同时刻的开关
  const groupEnabled = ref(false)
  const groupMaxSlots = ref(0)
  // ICE 清单以 shallowRef 交出：群通话建 N-1 路 PeerConnection 时要读同一个数组，
  // 而 config 是个普通变量，不具有响应式，不能直接给别的 store 用
  const iceServers = shallowRef([])
  const localStream = shallowRef(null)
  const remoteStream = shallowRef(null)
  /**
   * 浮层是否收起成可拖动的悬浮小窗。
   * 放 store 而不是组件局部态：小窗与浮层是两个组件（都挂 MainLayout），得共享这一个开关；
   * 而浮层最小化时用的是 opacity 抹掉而不是卸载——视频元素一卸载 srcObject 就得重挂，
   * 语音通话还会连带把声音出口搞断，所以宁可让画面常驻、只是看不见。
   */
  const minimized = ref(false)

  /**
   * 通话期间暂停新消息提示音（见 utils/notify.js 的 holdMediaSound）：
   * 那一声「叮」从扬声器进麦克风送给对端，对端听到的是提示音加一圈回声，
   * 正是生产环境「回音大」的放大器之一。拨出/振铃/通话中挂起，其余一律恢复；
   * 用配对标志位保证 +1/-1 严格成对（ended→idle 这种连续离开不会重复松）。
   */
  let chimeHeld = false
  watch(status, (val) => {
    const inCall = val === 'dialing' || val === 'ringing' || val === 'active'
    if (inCall !== chimeHeld) {
      chimeHeld = inCall
      holdMediaSound(inCall)
    }
  })

  /* ------------------------------ 非响应式内部态 ------------------------------ */
  let engine = null
  let recorder = null
  let tickTimer = null
  let failTimer = null
  let startedAtTs = 0
  let wasConnected = false
  let recordedFilePath = ''
  let config = null // { enabled, iceServers }
  let configLoading = null
  // 最后一次 ICE 诊断文本：hint 会随挂断一起被 reset，但用户往往是挂断后才想起截图
  let lastIceDiag = ''
  /**
   * 本次通话已发起过的 ICE restart 次数。达上限后不再重连，直接 hangup，
   * 避免弱网下无限循环 restart 反而把流量白耗。
   * connected 时不清零：一旦发生过 restart 就说明链路本就不稳，重新计数会造成
   * 「救回一次→又 failed→又救回」的循环，总时长反而比直接挂断重拨更长。
   */
  let iceRestartAttempts = 0
  const MAX_ICE_RESTART = 2
  const ICE_RESTART_WINDOW_MS = 5000
  /** 弱网码率自适应实例（utils/bandwidthAdapt.js），connected 时启动，teardown 时 stop */
  let bandwidthAdapt = null
  /** 当前码率档位（LEVELS 里的一条）：浮层可据此提示「已降至标清」 */
  const qualityLevel = ref('')

  const isActive = computed(() => status.value === 'active')
  const visible = computed(() => status.value !== 'idle' && status.value !== 'ended')

  /* ------------------------------ 配置 ------------------------------ */

  /** 拉一次 ICE 配置并缓存；enabled=false 时整体禁用通话入口 */
  async function ensureConfig(force = false) {
    if (config && !force) {
      return config
    }
    if (configLoading) {
      return configLoading
    }
    configLoading = getCallConfig()
      .then((vo) => {
        config = {
          enabled: !!(vo && vo.enabled),
          iceServers: (vo && vo.iceServers) || []
        }
        enabled.value = config.enabled
        iceServers.value = config.iceServers
        groupEnabled.value = !!(vo && vo.groupEnabled)
        groupMaxSlots.value = Number((vo && vo.groupMaxSlots) || 0)
        recordSupported.value = callRecordSupported()
        return config
      })
      .catch(() => {
        // ★ 关键：请求失败不能缓存成「关闭」。config 一旦被写成 {enabled:false} 这个真值，
        // 第 82 行的 `if (config && !force)` 会让之后每次 ensureConfig 都提前返回、永不再请求——
        // 而 store 是全局单例，于是「页面加载那一刻后端恰好在重启/网络抖一下」就把通话入口
        // 永久藏掉，直到用户手动刷新整页（正是「按钮不见了」的成因）。
        // 这里把 config 留空、只临时置灰 enabled，下次进入会话（onMounted 再调 ensureConfig）会自动重试，
        // 后端恢复后入口即自愈。只有后端明确回 enabled=false 的成功响应才缓存关闭态（见上面 then）。
        config = null
        enabled.value = false
        iceServers.value = []
        groupEnabled.value = false
        groupMaxSlots.value = 0
        return null
      })
      .finally(() => {
        configLoading = null
      })
    return configLoading
  }

  /* ------------------------------ 信令收发 ------------------------------ */

  /** 组一帧上行 call 信令；返回 false 表示连接未就绪（发送失败由调用方提示） */
  function signal(action, extra = {}) {
    const payload = { action, callId: callId.value, ...extra }
    return wsSend('call', payload)
  }

  /* ------------------------------ 媒体引擎 ------------------------------ */

  /**
   * 取流前的安全上下文预检与提示文案都在 utils/webrtc.js（hasMediaApi / INSECURE_HINT）：
   * 1:1 通话与群通话要的是同一句解释，写两处早晚变成一个改了另一个没改。
   */

  async function buildEngine() {
    engine = createCallPeer({
      iceServers: (config && config.iceServers) || [],
      mediaType: mediaType.value,
      // perfect-negotiation 分配：主叫 impolite、被叫 polite。
      // 主叫本来就是协商发起方（accept 后 createOffer），ICE restart 撞车时主叫坚持自己的
      // offer、被叫 rollback 接受，与现有「主叫发 offer / 被叫发 answer」规则同轴，
      // 不引入新的角色不对称。
      polite: role.value === 'callee',
      onLocalSignal: (action, data) => signal(action, data),
      onLocalStream: (stream) => {
        localStream.value = stream
        // 回声消除可能被供应商/内核直接忽略（X5 等安卓浏览器），只在显式未生效时提醒一句，
        // 不阻断通话：这时候软件无从消除，戴耳机是唯一解，至少让用户知道为什么对方听到回音
        const guard = echoGuardHint(stream)
        if (guard) {
          dlog('[call] AEC 未生效', stream.getAudioTracks()[0] && stream.getAudioTracks()[0].getSettings())
          ElMessage({ type: 'warning', message: guard, duration: 10000, showClose: true })
        }
      },
      onRemoteStream: (stream) => {
        remoteStream.value = stream
      },
      onConnectionState: (state) => {
        dlog('[call] pc connectionState', state)
        if (state === 'connected') {
          clearFailTimer()
          if (status.value === 'active') {
            // 重连成功时也拼一句提示，让用户知道刚刚发生过什么（不提就看起来像无故卡了一下）
            hint.value = iceRestartAttempts > 0 ? `已重连（共 ${iceRestartAttempts} 次）` : ''
          }
          // 连通时也只把现场进 console：下次换网络拓扑（USB 共享 / 热点 / 路由器）时，
          // 能对比出上一次走通的是哪个候选对，而不是「好了但不知道为什么好」
          dlog('[call] ICE 明细', engine && engine.iceDetail())
          startTimer()
          startBandwidthAdapt()
        } else if (state === 'failed') {
          // ICE 彻底失败（同网段但防火墙拦了 UDP、两端不同网段、mDNS 解不开、
          // WiFi↔4G 互切 IP 变了等）：先试 ICE restart，不直接挂断。
          // 旧行为是 5s 重连窗口未救回就主动 hangup，对 9 人会议与移动场景致命：
          // 一次 IP 变化就把整场断。新行为：failed → restartIce（1/2）→ 5s 观察
          // → 仍 failed → restartIce（2/2）→ 5s 观察 → 仍 failed → hangup（拼入诊断）。
          reportIceFailure()
          handleIceFailed()
        } else if (state === 'disconnected') {
          // disconnected 是短暂断连（浏览器自己会尝试恢复），不走 restart；
          // 若 5s 内没回到 connected 就会自然进到 failed，那时再 restart。
          // 只把提示写上，让用户知道发生了什么，不探不断链
          if (status.value === 'active') {
            hint.value = '网络拖动，正在恢复…'
          }
        }
      }
    })
    await engine.initMedia()
  }

  /**
   * failed 处理：尝试 restartIce，达上限后才主动 hangup。
   *
   * 与旧代码的区别：旧代码直接 setTimeout(5000, hangup)，新代码把 5s 窗口用在
   * 「发 restartIce 后等它自己重新 connected」上，只有重连上限用完才挂断。
   * failTimer 依旧保留：它现在的职责是「观察 restart 后能不能在 5s 内回到 connected」，
   * 回到 connected 时 onConnectionState 会 clearFailTimer，就不会误挂断。
   */
  function handleIceFailed() {
    clearFailTimer()
    if (iceRestartAttempts < MAX_ICE_RESTART && engine && status.value === 'active') {
      iceRestartAttempts += 1
      hint.value = `网络变化，正在重连（${iceRestartAttempts}/${MAX_ICE_RESTART}）…`
      // restartIce 本身是 async，但内部失败不会抛到外面（已 try/catch），这里不 await
      // 避免阻塞 onConnectionState 回调（阻塞会让后续 state 变化排队，反而拖慢恢复）
      engine.restartIce().then((ok) => {
        dlog('[call] restartIce', iceRestartAttempts, 'ok=', ok)
      })
    }
    // 无论本轮是否发了 restart，都排一个 5s 定时器：
    // - 如果期间回到 connected，onConnectionState 会 clearFailTimer，不会挂断；
    // - 如果 5s 后仍处 failed（restart 没救回），则递归进 handleIceFailed：
    //   未达上限就再试一次，达上限就 hangup。
    failTimer = setTimeout(() => {
      failTimer = null
      if (status.value !== 'active' || !engine) {
        return
      }
      const pc = engine.peerConnection
      const currentState = pc ? pc.connectionState : 'closed'
      if (currentState === 'connected') {
        return // 已自愈（理论上不会走到这里，connected 回调会先 clearFailTimer）
      }
      if (iceRestartAttempts < MAX_ICE_RESTART) {
        handleIceFailed()
        return
      }
      // 重连上限用完仍没救回：主动 hangup，拼入诊断与重连次数，让用户知道为什么挂了
      ElMessage({
        type: 'error',
        message: `通话已重连 ${iceRestartAttempts} 次仍无法恢复，已挂断。${lastIceDiag || ''}`,
        duration: 20000,
        showClose: true
      })
      hangup()
    }, ICE_RESTART_WINDOW_MS)
  }

  /**
   * 启动弱网码率自适应（仅在 connected 后）。
   * 1v1 通话只有一路 pc，实例只需一份；多实例（群通话 / 会议）在各自 store 里按 uid 维护。
   */
  function startBandwidthAdapt() {
    if (bandwidthAdapt || !engine) return
    // 纯语音通话无视频 sender，自适应无意义（bandwidthAdapt 内部会自己卡 sender 存在，
    // 但直接不启动能省一个 setInterval）
    if (mediaType.value !== 'video') return
    bandwidthAdapt = createBandwidthAdapt(engine, {
      onLevelChange: (level) => {
        qualityLevel.value = describeLevel(level)
        // 降档时弹一下提示，让用户知道为什么画面突然模糊了（不提示会归因到「对方卡」）
        if (level.name !== 'high' && status.value === 'active') {
          hint.value = `弱网降级：${qualityLevel.value}`
        }
      }
    })
    bandwidthAdapt.start()
    qualityLevel.value = describeLevel(bandwidthAdapt.getLevel())
  }

  function stopBandwidthAdapt() {
    if (bandwidthAdapt) {
      bandwidthAdapt.stop()
      bandwidthAdapt = null
    }
    qualityLevel.value = ''
  }

  /**
   * 把 ICE 失败的原因摊开给人看。
   *
   * 以前只有一句「P2P 连接失败：确认两端在同一局域网，且电脑防火墙未拦截 UDP」，
   * 而这句话把三种互不相干的成因（入站 UDP 被拦 / 两端不同网段 / mDNS 候选解析不了）
   * 压成了一个，用户只能一遍遍重拨。现在直接把两端候选统计与选通结果写在浮层上，
   * 手机也能截图，一眼能定位到具体是哪一类。
   */
  async function reportIceFailure() {
    if (!engine) {
      hint.value = 'P2P 连接失败'
      return
    }
    lastIceDiag = engine.iceSummary()
    hint.value = `P2P 连接失败：${lastIceDiag}`
    dlog('[call] ICE 明细', engine.iceDetail())
    const selected = await engine.selectedPairText()
    if (selected) {
      lastIceDiag = `${lastIceDiag} · ${selected}`
      if (status.value === 'active') {
        hint.value = `P2P 连接失败：${lastIceDiag}`
      }
    }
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
    // 媒体真正连通后，若开了自动录制且本端支持，自动开始录制
    maybeAutoRecord()
  }

  async function maybeAutoRecord() {
    if (recording.value || !callRecordSupported()) {
      return
    }
    const settings = useSettingsStore()
    if (settings.callAutoRecord) {
      await startRecording()
    }
  }

  function stopTimer() {
    if (tickTimer) {
      clearInterval(tickTimer)
      tickTimer = null
    }
  }

  function clearFailTimer() {
    if (failTimer) {
      clearTimeout(failTimer)
      failTimer = null
    }
  }

  /* ------------------------------ 主叫：拨出 ------------------------------ */

  /**
   * 发起通话。
   * @param {number|string} userId 对端用户 ID（取自单聊会话 peerUserId）
   * @param {string} type 'audio' | 'video'
   * @param {object} ctx { conversationId } 落通话记录消息用的会话
   */
  async function dialCall(userId, type, ctx = {}) {
    if (status.value !== 'idle') {
      return
    }
    await ensureConfig()
    if (config && !config.enabled) {
      hint.value = '通话功能已关闭'
      return
    }
    const id = newCallId()
    callId.value = id
    role.value = 'caller'
    mediaType.value = type === 'video' ? 'video' : 'audio'
    peerUserId.value = asId(userId)
    conversationId.value = ctx.conversationId != null ? asId(ctx.conversationId) : null
    // 取流前先验安全上下文：非 https/localhost 下浏览器根本不给麦照，
    // 拨出去只会在接通环节默默失败；这里直接拦下并告诉用户原因，不进 dialing
    if (!hasMediaApi()) {
      ElMessage.error(INSECURE_HINT)
      return
    }
    status.value = 'dialing'
    hint.value = '正在呼叫…'
    try {
      await buildEngine()
    } catch (error) {
      // SyntaxError 不是麦照问题而是 ICE 配置非法，文案在 mediaErrorHint 里分流
      hint.value = mediaErrorHint(error)
      ElMessage.error(hint.value)
      teardown(false)
      return
    }
    const ok = wsSend('call', {
      action: 'invite',
      callId: id,
      // 同 linkmic 的 roomId：雪花用户 ID 超出 JS 安全整数，Number() 会把末尾几位舍掉
      // （2098796080763510785 → 2098796080763510800）Invite 就发给一个不存在的人。小 id（种子账号）
      // 暂时看不出来，属于定时炸弹；统一按 asId 传字符串，服务端 Long 字段两种都收
      calleeUserId: asId(userId),
      mediaType: mediaType.value
    })
    if (!ok) {
      hint.value = '连接未就绪，稍后再试'
      teardown(false)
    }
  }

  /* ------------------------------ 被叫：接听 / 拒绝 ------------------------------ */

  async function accept() {
    if (status.value !== 'ringing') {
      return
    }
    if (!hasMediaApi()) {
      // 同样先验安全上下文：拿不到麦照就早点拒接并说明原因，
      // 不要让用户点了接听、界面瞬间自己关闭（看起来像通话坏了）
      ElMessage.error(INSECURE_HINT)
      signal('reject')
      teardown(false)
      return
    }
    try {
      await buildEngine()
    } catch (error) {
      hint.value = mediaErrorHint(error)
      ElMessage.error(hint.value)
      signal('reject')
      teardown(false)
      return
    }
    status.value = 'active'
    hint.value = '已接听，等待对方连接…'
    startedAtTs = Date.now()
    wasConnected = true
    signal('accept')
  }

  function reject() {
    if (status.value !== 'ringing') {
      return
    }
    signal('reject')
    teardown(false)
  }

  /** 主叫在对方接听前取消 */
  function cancel() {
    if (status.value === 'dialing') {
      signal('cancel', { reason: 'caller-cancel' })
    }
    teardown(wasConnected)
  }

  /** 挂断（通话中） */
  function hangup() {
    signal('hangup', { reason: 'user-hangup' })
    teardown(wasConnected)
  }

  /* ------------------------------ 控制动作 ------------------------------ */

  function toggleMute() {
    muted.value = !muted.value
    if (engine) {
      engine.setMuted(muted.value)
    }
  }

  async function toggleCamera() {
    if (mediaType.value !== 'video' || !engine) {
      return
    }
    cameraOff.value = !cameraOff.value
    engine.setCameraEnabled(!cameraOff.value)
  }

  async function toggleScreen() {
    if (mediaType.value !== 'video' || !engine) {
      return
    }
    // L28：屏幕共享只有桌面 / 原生 APP 具备采集能力，手机网页端点这里直接弹提示、不去调 getDisplayMedia
    // （iOS Safari 无该 API、Android 极不稳定；判据与表情 PC-only 同一把尺 isPcPointer）
    if (!isPcPointer()) {
      ElMessage.warning('网页端不支持屏幕共享，请在桌面端或 APP 中使用')
      return
    }
    try {
      const ok = await engine.setScreenShare(!sharing.value)
      if (ok) {
        sharing.value = !sharing.value
        hint.value = sharing.value ? '正在共享屏幕' : ''
        // L29：把共享状态广播给对端，接收端据此识别「对方在共享」并调整观看布局
        wsSend('call', { action: 'screen', callId: callId.value, sharing: sharing.value })
      }
    } catch {
      hint.value = '屏幕共享已取消'
    }
  }

  async function toggleRecord() {
    if (!callRecordSupported()) {
      hint.value = '仅桌面端支持录制通话'
      return
    }
    if (recording.value) {
      await stopRecording()
    } else {
      await startRecording()
    }
  }

  async function startRecording() {
    const settings = useSettingsStore()
    recorder = createCallRecorder({
      onError: (msg) => {
        hint.value = `录制中断：${msg}`
        recording.value = false
      }
    })
    const meta = {
      type: 'im-call-recording',
      fileName: '通话录音',
      deviceName: '通话',
      callId: callId.value,
      mediaType: mediaType.value,
      peerUserId: peerUserId.value
    }
    const dir = settings.callRecordDir || settings.remoteRecordDir || (await fetchDefaultRecordDir().catch(() => ''))
    const ok = await recorder.start({
      localStream: localStream.value,
      remoteStream: remoteStream.value,
      hasVideo: mediaType.value === 'video',
      dir,
      meta
    })
    recording.value = ok
    if (ok) {
      hint.value = '正在录制本次通话'
    }
  }

  async function stopRecording() {
    if (!recorder) {
      recording.value = false
      return
    }
    const result = await recorder.stop({ meta: { type: 'im-call-recording', callId: callId.value } })
    recording.value = false
    if (result && result.filePath) {
      recordedFilePath = result.filePath
    }
    recorder = null
  }

  /* ------------------------------ 下行信令处理（由 dispatch 转交） ------------------------------ */

  /**
   * 处理一帧下行 call-signal。
   * @param {object} data 后端 WsCallPayload 形状：{ action, callId, mediaType, fromUserId, sdpType, sdp, candidate, reason }
   */
  async function onSignal(data) {
    if (!data || !data.action) {
      return
    }
    const action = data.action
    // invite 是唯一「在本机空闲时到达」的信令：置为被叫振铃
    if (action === 'invite') {
      if (status.value !== 'idle') {
        return // 本机已在通话中，服务端忙线逻辑已回主叫，这里忽略
      }
      callId.value = data.callId
      role.value = 'callee'
      mediaType.value = data.mediaType === 'video' ? 'video' : 'audio'
      peerUserId.value = asId(data.fromUserId)
      status.value = 'ringing'
      hint.value = '邀请你通话'
      return
    }

    // 其余信令必须属于当前这通电话，否则丢弃（迟到的 / 别的通话的）
    if (data.callId && callId.value && asId(data.callId) !== asId(callId.value)) {
      return
    }

    switch (action) {
      case 'accept':
        // 主叫收到：对方已接听 → 由主叫发起 offer
        if (role.value === 'caller') {
          status.value = 'active'
          hint.value = '对方已接听，正在连接…'
          startedAtTs = Date.now()
          wasConnected = true
          try {
            await engine.createOffer()
          } catch (error) {
            hint.value = '协商失败'
          }
        }
        break
      case 'offer':
        if (engine) {
          await engine.handleDescription(data.sdpType, data.sdp)
        }
        break
      case 'answer':
        if (engine) {
          await engine.handleDescription(data.sdpType, data.sdp)
        }
        break
      case 'ice':
        if (engine && data.candidate) {
          await engine.handleCandidate(data.candidate)
        }
        break
      case 'screen':
        // 对端开始 / 停止屏幕共享：只切一个标志，界面（CallOverlay）据此改主画面的裁剪与横屏
        remoteSharing.value = !!data.sharing
        break
      case 'reject':
        // 主叫收到被叫拒绝
        if (role.value === 'caller') {
          hint.value = '对方拒绝了通话'
          teardown(false)
        }
        break
      case 'cancel':
        // 被叫收到主叫取消
        if (role.value === 'callee') {
          hint.value = '对方已取消'
          teardown(false)
        }
        break
      case 'hangup':
        // 任一端收到对方挂断 / 服务端超长挂断
        teardown(wasConnected, data.reason === 'max-duration' ? '通话已达时长上限' : '')
        break
      case 'canceled':
        // 被叫其余设备：已在他端接听 / 振铃超时
        if (role.value === 'callee' && status.value === 'ringing') {
          hint.value = data.reason === 'timeout' ? '对方无应答' : '已在他端接听'
          teardown(false)
        }
        break
      case 'failed':
        teardown(false, failureText(data.reason))
        break
      default:
        break
    }
  }

  function failureText(reason) {
    switch (reason) {
      case 'offline':
        return '对方不在线'
      case 'busy':
        return '对方正忙'
      case 'self-busy':
        return '你已在通话中'
      case 'not-friend':
        return '需为好友才能通话'
      case 'timeout':
        return '对方无应答'
      case 'gone':
        return '通话已结束'
      case 'forbidden':
        return '无权操作该通话'
      default:
        return '呼叫失败'
    }
  }

  /* ------------------------------ 收尾与通话记录 ------------------------------ */

  /**
   * 结束通话，清理所有资源。
   * @param {boolean} finalize 是否落一条通话记录（仅真正接通过、且本人是主叫时）
   * @param {string} endHint 结束时展示的一次性提示（覆盖默认）
   */
  async function teardown(finalize, endHint = '') {
    const durationSeconds = seconds.value
    const recordRole = role.value
    const recordConv = conversationId.value
    const recordMediaType = mediaType.value
    const recordWasConnected = wasConnected

    stopTimer()
    clearFailTimer()
    stopBandwidthAdapt()
    if (recorder) {
      await stopRecording()
    }
    if (engine) {
      engine.close()
      engine = null
    }

    localStream.value = null
    remoteStream.value = null
    muted.value = false
    cameraOff.value = false
    sharing.value = false
    remoteSharing.value = false
    recording.value = false
    startedAtTs = 0
    wasConnected = false
    iceRestartAttempts = 0
    status.value = 'ended'
    if (endHint) {
      hint.value = endHint
      // hint 会随 800ms 后的 reset 一起被清，弹框才能让人看清「为什么刚点就关了」：
      // 最常见就是 failed(offline)——对端设备根本没连上服务器（多半是网络不通 / 非 HTTPS）
      ElMessage.warning(endHint)
    }

    // 主叫、且这通电话真正接通过，才落一条通话记录，避免两端各发一条 / 未接通的噪音
    if (finalize && recordWasConnected && recordRole === 'caller' && recordConv) {
      await writeCallRecord({
        conversationId: recordConv,
        mediaType: recordMediaType,
        durationSeconds,
        recordedFilePath
      })
    }

    recordedFilePath = ''
    // 短暂停留 ended 让浮层收尾动画播完，再回 idle
    setTimeout(() => {
      if (status.value === 'ended') {
        reset()
      }
    }, 800)
  }

  async function writeCallRecord({ conversationId: convId, mediaType: type, durationSeconds, recordedFilePath: path }) {
    const chat = useChatStore()
    const settings = useSettingsStore()
    let fileId = null
    let fileUrl = ''
    // 有录制文件：读回 → 上传 → 拿 fileId 挂到消息上
    if (path && callRecordSupported()) {
      try {
        const api = window.__IM_NATIVE__ && window.__IM_NATIVE__.record
        if (api && api.read) {
          const result = await api.read(path, (settings.callRecordMaxMb || 200) * 1024 * 1024)
          const name = path.replace(/^.*[\\/]/, '')
          const file = new File([result.data], name, { type: result.contentType || 'video/webm' })
          const vo = await uploadFileSmart(file, 'call_record', durationSeconds)
          if (vo) {
            fileId = vo.fileId || vo.id
            fileUrl = vo.url || ''
          }
        }
      } catch (error) {
        hint.value = '通话录音上传失败，仅记录本次通话'
      }
    }

    const extra = {
      callMediaType: type,
      duration: durationSeconds,
      callScreenRecorded: !!fileId
    }
    if (fileId) {
      extra.fileId = fileId
      if (fileUrl) {
        extra.fileUrl = fileUrl
      }
    }
    try {
      await chat.send(convId, {
        msgType: 6,
        content: fileId ? String(fileId) : '',
        extra
      })
    } catch {
      /* 发送失败由 chat store 的占位气泡与离线队列处理 */
    }
  }

  function reset() {
    status.value = 'idle'
    clearFailTimer()
    stopBandwidthAdapt()
    role.value = ''
    callId.value = ''
    mediaType.value = 'audio'
    peerUserId.value = null
    conversationId.value = null
    seconds.value = 0
    hint.value = ''
    muted.value = false
    cameraOff.value = false
    sharing.value = false
    remoteSharing.value = false
    recording.value = false
    minimized.value = false
    localStream.value = null
    remoteStream.value = null
    iceRestartAttempts = 0
  }

  /** 收起成悬浮小窗 / 从小窗回到通话界面（小窗那边只调 restore） */
  function minimize() {
    minimized.value = true
  }

  function restore() {
    minimized.value = false
  }

  /** 在资源管理器打开录制目录（浮层「查看录像」用） */
  function revealRecording(filePath) {
    return openRecordDir(filePath || '')
  }

  return {
    // state
    status,
    role,
    callId,
    mediaType,
    peerUserId,
    conversationId,
    muted,
    cameraOff,
    sharing,
    remoteSharing,
    recording,
    seconds,
    hint,
    recordSupported,
    enabled,
    groupEnabled,
    groupMaxSlots,
    iceServers,
    localStream,
    remoteStream,
    minimized,
    /** 当前弱网自适应码率档位描述（例：「标清（600kbps·480p·24fps）」） */
    qualityLevel,
    // getters
    isActive,
    visible,
    // actions
    ensureConfig,
    dial: dialCall,
    accept,
    reject,
    cancel,
    hangup,
    minimize,
    restore,
    toggleMute,
    toggleCamera,
    toggleScreen,
    toggleRecord,
    onSignal,
    reset,
    revealRecording
  }
})
