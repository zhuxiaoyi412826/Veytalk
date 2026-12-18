/**
 * 一对一语音视频通话的 WebRTC 引擎（仅封装 RTCPeerConnection 生命周期，不含业务状态）。
 *
 * 完全用浏览器 / Electron(Chromium) 原生能力：getUserMedia 采集 + RTCPeerConnection 点对点传输，
 * 不引入任何外部 RTC SDK。信令（offer/answer/ice）由调用方（stores/call.js）经已认证的
 * WebSocket 长连接收发，本模块只负责：拿到本地流、按 ICE 清单建 pc、序列化 SDP 与 candidate、
 * 维护 trickle-ICE 的到达顺序，以及静音 / 关摄像头 / 屏幕共享 / 挂断等轨操作。
 *
 * 设计取向：
 * - 不在此处发信令。onLocalSignal 回调把 { action, data } 抛给上层，由上层决定走 ws 还是别的，
 *   引擎保持与传输方式解耦，将来换传输层不用动这里。
 * - ICE candidate 可能在远端 SDP 落位前就到（trickle 竞态），先入队，setRemote 后统一冲刷。
 * - 内网直连优先：iceServers 为空时只用 host candidate，媒体不经服务器、不耗流量。
 */

/** 采集约束：语音恒开并做回声/降噪抑制；视频按 mediaType 决定是否请求 */
function mediaConstraints(mediaType) {
  const audio = { echoCancellation: true, noiseSuppression: true, autoGainControl: true }
  if (mediaType === 'video') {
    return { audio, video: { width: { ideal: 1280 }, height: { ideal: 720 }, frameRate: { ideal: 30 } } }
  }
  return { audio, video: false }
}

/**
 * 本环境能不能拿到麦/摄像头。
 *
 * 浏览器只在安全上下文（https 或 localhost/127.0.0.1）暴露 navigator.mediaDevices：
 * 手机用 http://局域网IP 访问时它是 undefined，不预检直接调 getUserMedia 会撞一个天书一样的
 * TypeError（navigator.mediaDevices 不存在），用户只看到「接通后就关闭」。
 *
 * 1:1 通话与群通话都先问这一句，所以放在引擎模块里而不是某一个 store 里。
 */
export function hasMediaApi() {
  return !!(typeof navigator !== 'undefined' && navigator.mediaDevices && navigator.mediaDevices.getUserMedia)
}

/** 拿不到媒体设备时的统一文案，两个通话场景共用一份，免得改一处漏一处 */
export const INSECURE_HINT =
  '当前访问地址不是 HTTPS/localhost，浏览器禁止使用麦克风/摄像头：手机请用 https://<电脑IP>:5173 访问（npm run gen:cert 生成证书）'

/**
 * 建引擎失败的统一文案。SyntaxError 几乎必然不是麦照问题，而是 /api/call/config 下发的
 * ICE 地址非法（生产实案：im.env 里把 `stun:` 前缀写成 `stun=`，或 `<公网IP>` 占位符没替换）——
 * Chromium 构造 RTCPeerConnection 时直接抛 SyntaxError，被上层 catch 误报成「无法获取麦克风/摄像头」。
 */
export function mediaErrorHint(error) {
  const name = (error && error.name) || ''
  if (name === 'SyntaxError') {
    return '通话初始化失败（SyntaxError）：多为服务器下发的 ICE 地址非法（必须以 stun:/turn: 开头），请核对 im.env 的 IM_CALL_STUN_URLS / IM_CALL_TURN_URLS'
  }
  // Windows 摄像头的典型现场：语音能通、视频报 NotReadableError——麦没事，是摄像头打不开：
  // 被另一个程序/标签页独占（Windows 摄像头多数只允许一个应用占用），或系统隐私开关把浏览器拦了。
  // 报错本身只有一句 Could not start video source，用户无法行动，所以把排查清单写进文案。
  if (name === 'NotReadableError' || name === 'AbortError') {
    return `设备被占用或不可用（${name}）：请关闭正在使用摄像头的其他程序（微信/钉钉/腾讯会议/另一个浏览器标签页），再检查 Windows「设置 → 隐私和安全 → 相机」总开关与「允许桌面应用访问相机」里浏览器已开启，然后重新拨打`
  }
  if (name === 'NotFoundError') {
    return '未找到可用的摄像头/麦克风（NotFoundError）：确认设备已连接、未被系统禁用（笔记本常有物理开关/Fn 相机键）'
  }
  if (name === 'NotAllowedError' || name === 'PermissionDeniedError') {
    return '权限被拒绝（NotAllowedError）：在浏览器地址栏的站点权限里恢复对本站的摄像头/麦克风访问后重试'
  }
  if (name === 'OverconstrainedError') {
    return '摄像头不支持请求的规格（OverconstrainedError）：换一个摄像头设备或降低分辨率再试'
  }
  return `无法获取麦克风/摄像头：${name || (error && error.message) || '未知错误'}`
}

/** 合法 ICE 地址只有 stun:/stuns:/turn:/turns: 四种前缀，且不含空白与尖括号（占位符没替换的特征） */
const ICE_URL_OK = /^(stun|stuns|turn|turns):[^\s<>]+$/i

/**
 * 检查回声消除是否真的生效，返回给用户的提示文案（'' 表示无需提示）。
 *
 * 采集约束里写 echoCancellation: true 只是「请求」：Chromium 桌面端一般会认，
 * 但 X5/QQ 浏览器、部分安卓内置 WebView 会直接忽略，getSettings() 明确回 false。
 * 那种设备上扬声器放出去的声音原样被麦克风采回去送给对端，对端听到的就是大回音——
 * 软件层面无计可施（没有参考信号可消除），只能把真相告诉用户：戴耳机是唯一解。
 * 只在显式 false 时提示：Firefox 等内核可能根本不回这个字段（undefined），
 * 拿不准就开口只会制造噪音。
 * @param {MediaStream|null} stream 本端采集流
 * @returns {string} 提示文案，空串代表 AEC 已生效或无法判定
 */
export function echoGuardHint(stream) {
  try {
    const track = stream && stream.getAudioTracks && stream.getAudioTracks()[0]
    if (!track || typeof track.getSettings !== 'function') {
      return ''
    }
    const settings = track.getSettings() || {}
    if (settings.echoCancellation === false) {
      return '本浏览器未启用回声消除（系统忽略了 echoCancellation 请求）：建议戴耳机、调低扬声器音量或拉开设备距离，否则对方会听到明显回音'
    }
  } catch {
    /* 诊断绝不打断通话主链路 */
  }
  return ''
}

/**
 * 清洗后端下发的 iceServers：非法地址直接丢弃并降级 console 警告。
 * 一条配置笔误最多让通话失去打洞/中继能力（回落 host 直连），绝不把整通电话打挂——
 * 浏览器对非法 URL 是构造即抛（SyntaxError），没有「跳过这条继续」的宽容度，所以必须在这里先滤。
 */
function sanitizeIceServers(list) {
  if (!Array.isArray(list)) {
    return []
  }
  const dropped = []
  const result = list
    .map((entry) => {
      if (!entry || typeof entry !== 'object') {
        dropped.push(entry)
        return null
      }
      const raw = Array.isArray(entry.urls) ? entry.urls : [entry.urls]
      const urls = raw.map((u) => String(u == null ? '' : u).trim()).filter((u) => ICE_URL_OK.test(u))
      raw.forEach((u) => {
        if (!ICE_URL_OK.test(String(u == null ? '' : u).trim())) {
          dropped.push(u)
        }
      })
      return urls.length ? { ...entry, urls } : null
    })
    .filter(Boolean)
  if (dropped.length) {
    console.warn('[webrtc] 已丢弃非法 ICE 地址（检查服务器 IM_CALL_STUN_URLS / IM_CALL_TURN_URLS 配置）：', dropped)
  }
  return result
}

/**
 * 解析一行 SDP candidate：`candidate:<foundation> <family> <proto> <priority> <ip> <port> typ <type> ...`
 *
 * 只取诊断要用的四件事，解析不出来就留空串，绝不因为诊断把主链路带崩。
 * `mdns` 标记这个地址是 Chrome/Edge 的 mDNS 混淆名（`xxxx.local`）而不是明文 IP：
 * 局域网通话打不通时，这是「对端解析不了本端候选」的关键线索（USB 网络共享这类点对点链路上
 * mDNS 组播常常过不去）。
 */
function parseCandidate(line) {
  const parts = String(line || '').trim().split(/\s+/)
  const address = parts[4] || ''
  const typIndex = parts.indexOf('typ')
  return {
    address,
    proto: (parts[2] || '').toLowerCase(),
    type: typIndex >= 0 ? parts[typIndex + 1] : '',
    mdns: /\.local$/i.test(address)
  }
}

/**
 * ICE 诊断采集器。
 *
 * 过去「P2P 连接失败」就是浮层上一句话，可局域网通话打不通的原因至少有三类，
 * 现场特征完全不同却看不出来：① 电脑防火墙拦了浏览器的入站 UDP（电脑打给手机能通、
 * 手机打给电脑不通就是它）；② 两端根本不在同一网段（比如一边路由器 Wi-Fi、一边手机热点）；
 * ③ mDNS `.local` 候选解析不了。三者的解法互不相干，靠猜只能一遍遍让用户重拨。
 * 所以这里把两端各自收集到的候选、收到的对端候选、connectionState 轨迹攒起来，
 * 失败时拼成一句话显示在浮层上（手机也能截图），成功时只进 console。
 */
function createIceDiag() {
  return {
    local: [], // 本端收集到的候选
    remote: [], // 收到的对端候选
    queued: 0, // 对端 SDP 未就绪时先入队的候选数
    dropped: 0, // addIceCandidate 抛错的候选数
    states: [] // connectionState 变迁轨迹（去重连续相同值）
  }
}

/**
 * 创建一个通话引擎实例。一次通话对应一个实例，挂断即弃。
 *
 * @param {object} options
 * @param {Array} options.iceServers RTCConfiguration.iceServers（来自 /api/call/config）
 * @param {string} options.mediaType 'audio' | 'video'
 * @param {(action: string, data: object) => void} options.onLocalSignal 本地产生的信令：'offer'|'answer'|'ice'
 * @param {(stream: MediaStream) => void} [options.onRemoteStream] 远端流就绪（挂到 <video>.srcObject）
 * @param {(stream: MediaStream) => void} [options.onLocalStream] 本地流就绪（预览小窗 + 录制取流）
 * @param {(state: string) => void} [options.onConnectionState] RTCPeerConnection 连接状态变化
 * @param {boolean} [options.polite=false] perfect-negotiation 里的「礼貌端」标记。
 *   ICE restart 场景下两端可能同时检测到 failed 并各自发起 offer，此时两边都处于
 *   have-local-offer，后到的 offer 若直接 setRemoteDescription 会撞 signaling state 错。
 *   W3C 约定的解法：一端标记 polite，收到对端 offer 时若自己也在 makeOffer 中，
 *   就 rollback 本地描述并接受对端 offer；另一端（impolite）则忽略对端 offer，
 *   坚持自己的协商。1v1 通话由 caller=impolite / callee=polite 分配；
 *   群通话与会议由「后进房者=impolite / 先进房者=polite」分配（与谁先发 offer 的规则同轴，
 *   见 stores/groupcall.js 与 stores/meeting.js 的注释）。
 * @param {MediaStream} [options.localStream] 外部已有的本地流。**群通话（mesh）必传**：
 *   四人通话要开三路 RTCPeerConnection，若不共享，每一路都会各自 getUserMedia 一次——
 *   Windows 上同一摄像头设备被重复打开并不安全（常见表现为第二路黑屏或整个设备被占用报错），
 *   而且三路采集意味着三份编码开销。传了外部流时本实例不采集、
 *   {@code close()} 也**不停**这些轨（谁采集谁销毁），其余 N-1 路不受影响。
 *   附带一个语义：{@code setMuted}/{@code setCameraEnabled} 动的是共享轨，
 *   于是一按静音就对房间里所有人同时静音——这正是群通话想要的效果，不是副作用。
 * @returns {object} 引擎句柄，见下方方法
 */
export function createCallPeer(options = {}) {
  const {
    iceServers = [],
    mediaType = 'audio',
    polite = false,
    onLocalSignal = () => {},
    onRemoteStream = () => {},
    onLocalStream = () => {},
    onConnectionState = () => {}
  } = options
  // 后端配置笔误不能把通话打挂：先滤掉非法 ICE 地址再交给浏览器（见 sanitizeIceServers）
  const safeIceServers = sanitizeIceServers(iceServers)

  let pc = null
  // 共享流由调用方注入，所有权也在调用方；自己采集的才归自己停
  let localStream = options.localStream || null
  const ownsStream = !options.localStream
  let screenStream = null
  // 远端 candidate 早于 remoteDescription 到达时暂存，setRemote 后冲刷
  const pendingCandidates = []
  const diag = createIceDiag()
  let closed = false
  // perfect-negotiation 标志：本端正在发起 offer 期间为 true，用于 polite 端识别撞车并 rollback
  let makingOffer = false
  // ICE restart 计数：诊断用，浮层文案会读它显示「已重连 N 次」
  let iceRestartCount = 0

  function ensurePc() {
    if (pc || closed) {
      return pc
    }
    pc = new RTCPeerConnection({ iceServers: safeIceServers })

    pc.onicecandidate = (event) => {
      // candidate 为 null 表示 ICE 收集结束，无需上报
      if (event.candidate) {
        diag.local.push(parseCandidate(event.candidate.candidate))
        onLocalSignal('ice', { candidate: event.candidate.toJSON ? event.candidate.toJSON() : event.candidate })
      }
    }
    pc.ontrack = (event) => {
      const stream = event.streams && event.streams[0]
      if (stream) {
        onRemoteStream(stream)
      }
    }
    pc.onconnectionstatechange = () => {
      const state = pc ? pc.connectionState : 'closed'
      if (diag.states[diag.states.length - 1] !== state) {
        diag.states.push(state)
      }
      onConnectionState(state)
    }
    return pc
  }

  /** 采集本地音视频并挂到 pc；采集失败（无权限/无设备）时抛错，由上层提示。已有共享流时只挂不采 */
  async function initMedia() {
    if (closed) {
      throw new Error('通话已结束')
    }
    if (!localStream) {
      localStream = await navigator.mediaDevices.getUserMedia(mediaConstraints(mediaType))
    }
    onLocalStream(localStream)
    const conn = ensurePc()
    localStream.getTracks().forEach((track) => conn.addTrack(track, localStream))
    return localStream
  }

  /** 主叫在收到被叫 accept 后调用：生成 offer 并经信令发出 */
  async function createOffer() {
    const conn = ensurePc()
    makingOffer = true
    try {
      const offer = await conn.createOffer()
      await conn.setLocalDescription(offer)
      onLocalSignal('offer', { sdpType: conn.localDescription.type, sdp: conn.localDescription.sdp })
    } finally {
      makingOffer = false
    }
  }

  /**
   * 收到远端 offer 或 answer：落 remoteDescription 并冲刷排队 candidate；
   * 被叫侧在 offer 后顺手生成 answer 回投。
   *
   * <p>perfect-negotiation：两端同时 restartIce 时两边都发了 offer，此时本端
   * signalingState 可能已是 have-local-offer：
   * - polite 端：rollback 本地描述（setLocalDescription() 无参）后接受对端 offer；
   * - impolite 端：忽略对端 offer（对端会收到自己的 offer 并 rollback）。
   * 不做这一层就会在弱网 WiFi↔4G 互切时双端同时 restart 撞车，setRemoteDescription
   * 抛 InvalidStateError，反而把本来能重连的一路直接推到 failed 彻底挂断。
   * @returns {Promise<void>}
   */
  async function handleDescription(sdpType, sdp) {
    const conn = ensurePc()
    // 区分首次协商与 restart 协商：restart 时 pc 已有 remoteDescription（上一轮的），
    // pc.restartIce() 已作废旧的 candidate pair，新一轮候选从 0 开始收集，
    // 旧排队项直接清空（diag 计数不清、会话累计，原因见下）；首次协商则要靠 flushCandidates 处理 trickle 竞态。
    const isRestart = !!conn.remoteDescription
    const offerCollision = sdpType === 'offer' && (makingOffer || conn.signalingState === 'have-local-offer')
    const ignoreOffer = offerCollision && !polite
    if (ignoreOffer) {
      // impolite 端：保留自己已发的 offer，对端（polite）会 rollback 并接受它
      return
    }
    if (offerCollision) {
      // polite 端：先回滚本地描述再接受对端 offer（W3C perfect negotiation 口径）
      try {
        await conn.setLocalDescription()
      } catch (error) {
        console.warn('[webrtc] rollback 失败', error)
      }
    }
    await conn.setRemoteDescription(new RTCSessionDescription({ type: sdpType, sdp }))
    if (isRestart) {
      // restart 后旧排队项已失效：只清排队。diag 计数**不清零**——
      // 前科：polite 端回滚路径下每收对端一帧 restart offer/answer 就把本端候选计数抹成 0，
      // 浮层于是谎报「本端候选 0（无）」（本端其实采集并发送过候选），把排障引向错方向。
      // 候选失效是「配对」层面事实，不是「采集」层面事实，诊断按会话累计口径才不撒谎。
      pendingCandidates.length = 0
    } else {
      flushCandidates()
    }
    if (sdpType === 'offer') {
      makingOffer = false
      const answer = await conn.createAnswer()
      await conn.setLocalDescription(answer)
      onLocalSignal('answer', { sdpType: conn.localDescription.type, sdp: conn.localDescription.sdp })
    }
  }

  /** 收到远端 candidate：remoteDescription 未就绪则入队，否则直接添加 */
  async function handleCandidate(candidate) {
    const conn = ensurePc()
    if (!conn.remoteDescription) {
      pendingCandidates.push(candidate)
      diag.remote.push(parseCandidate(candidate && candidate.candidate))
      diag.queued += 1
      return
    }
    diag.remote.push(parseCandidate(candidate && candidate.candidate))
    try {
      await conn.addIceCandidate(new RTCIceCandidate(candidate))
    } catch (error) {
      diag.dropped += 1
      console.warn('[webrtc] addIceCandidate 失败', error)
    }
  }

  function flushCandidates() {
    const conn = pc
    if (!conn) {
      return
    }
    while (pendingCandidates.length) {
      const candidate = pendingCandidates.shift()
      conn.addIceCandidate(new RTCIceCandidate(candidate)).catch((error) => console.warn('[webrtc] 冲刷 candidate 失败', error))
    }
  }

  /**
   * ICE restart：弱网 / IP 变化 / WiFi↔4G 互切时重建候选对。
   *
   * <p>不重建 pc、不重新采集、不中断已有的 MediaStreamTrack：只让浏览器重新跑一轮
   * ICE 收集，新候选伴随带 iceRestart 的 offer 发给对端，对端 setRemoteDescription 后
   * 也会重新收集候选。媒体轨（sender）保持不变，一旦新候选对选通，画面无缝恢复。
   *
   * <p>与 createOffer 的区别：多了 { iceRestart: true }，浏览器会探探新的 ice-ufrag/ice-pwd
   * 并作废上一轮的 candidate pair；对端在 handleDescription 里看到新的 ice-ufrag 就知道要走
   * restart 分支（本文件里靠 conn.remoteDescription 存在与否判定）。
   *
   * <p>撞车保护：两端同时 failed 时两边都会调本方法，造成 both-have-local-offer；
   * 该场景下靠 polite/impolite 参数与 handleDescription 里的 rollback 分支收敛，
   * 本方法本身不做额外互斥，保持单职责。
   *
   * @returns {Promise<boolean>} 是否成功发出了 restart offer；pc 已关 / closed / 未建立都回 false
   */
  async function restartIce() {
    if (closed || !pc) {
      return false
    }
    // pc.restartIce() 是 Chromium/Firefox/Safari 都支持的提示位：告诉浏览器下一次 createOffer
    // 必需带 iceRestart（不直接调它也能透传 { iceRestart: true }，但调了可以确保内部 candidate
    // 收集器同步重置）。Safari 14 以下没有该方法，typeof 卡一下就行。
    if (typeof pc.restartIce === 'function') {
      try {
        pc.restartIce()
      } catch (error) {
        console.warn('[webrtc] pc.restartIce() 抛错，仍尝试 createOffer({iceRestart:true})', error)
      }
    }
    makingOffer = true
    try {
      const offer = await pc.createOffer({ iceRestart: true })
      await pc.setLocalDescription(offer)
      iceRestartCount += 1
      diag.states.push('restart#' + iceRestartCount)
      onLocalSignal('offer', { sdpType: pc.localDescription.type, sdp: pc.localDescription.sdp })
      return true
    } catch (error) {
      console.warn('[webrtc] restartIce 失败', error)
      return false
    } finally {
      makingOffer = false
    }
  }

  /**
   * 拿到当前的视频 RTCRtpSender（没有就回 null）。
   *
   * <p>弱网码率自适应（utils/bandwidthAdapt.js）需要反复读它的 getParameters() /
   * 写 setParameters()。不在引擎里直接提供 setBitrate 封装的原因：自适应策略需要
   * 自己控制采样频率 / 升降级阈值 / 多档预设，属于可插拔模块，引擎只负责把 sender 交出去。
   */
  function getVideoSender() {
    if (!pc) {
      return null
    }
    return pc.getSenders().find((s) => s.track && s.track.kind === 'video') || null
  }

  /** 静音 / 取消静音（只动音频轨，不影响传输本身） */
  function setMuted(muted) {
    if (!localStream) {
      return
    }
    localStream.getAudioTracks().forEach((track) => {
      track.enabled = !muted
    })
  }

  /** 开 / 关摄像头（关停用 enabled=false，保持 sender 结构不变，便于恢复） */
  function setCameraEnabled(enabled) {
    if (!localStream) {
      return
    }
    localStream.getVideoTracks().forEach((track) => {
      track.enabled = enabled
    })
  }

  /**
   * 开关屏幕共享：开启时用 getDisplayMedia 的视频轨替换当前视频 sender 的摄像头轨；
   * 关闭时换回原摄像头轨。纯语音通话（无视频 sender）时不支持，返回 false。
   * @returns {Promise<boolean>} 是否切换成功
   */
  async function setScreenShare(enable) {
    const conn = ensurePc()
    const videoSender = conn.getSenders().find((s) => s.track && s.track.kind === 'video')
    if (!videoSender) {
      return false
    }
    if (enable) {
      screenStream = await navigator.mediaDevices.getDisplayMedia({ video: true, audio: false })
      const screenTrack = screenStream.getVideoTracks()[0]
      // 用户在系统层停止共享时，同步撤掉本端的共享状态
      screenTrack.onended = () => setScreenShare(false)
      await videoSender.replaceTrack(screenTrack)
    } else {
      const cameraTrack = localStream ? localStream.getVideoTracks()[0] : null
      await videoSender.replaceTrack(cameraTrack || null)
      if (screenStream) {
        screenStream.getTracks().forEach((t) => t.stop())
        screenStream = null
      }
    }
    return true
  }

  /**
   * 把视频 sender 换成调用方指定的轨（null = 摘掉视频），本引擎不采集也不销毁这条轨。
   *
   * 多人会议专用：9 路 mesh 共享同一路摄像头轨 / 同一路 screen 轨，所有权在会议 store
   * （谁采集谁销毁）；floor 变更、开/停屏幕共享时由 store 对全部引擎各调一次 replaceTrack，
   * 避免每路各自 getDisplayMedia 采出 N-1 份重复流。与 {@link setScreenShare} 的区别就在这个
   * 所有权：setScreenShare 自己采自己停（1:1 通话一路连接够用），setVideoTrack 只换不停。
   * @param {MediaStreamTrack|null} track kind 必须是 video；纯语音连接（无视频 sender）时返回 false
   * @returns {Promise<boolean>} 是否切换成功
   */
  async function setVideoTrack(track) {
    if (track && track.kind !== 'video') {
      return false
    }
    const conn = ensurePc()
    const videoSender = conn.getSenders().find((s) => s.track && s.track.kind === 'video')
    if (!videoSender) {
      return false
    }
    await videoSender.replaceTrack(track || null)
    return true
  }

  /** 释放媒体资源：停本地轨（仅自己采集的那些）、停共享轨、关闭 pc */
  function close() {
    if (closed) {
      return
    }
    closed = true
    if (localStream) {
      // 共享流的轨属于群通话本体，剩下 N-2 路还在用，误停就是「一个人挂断全房黑屏」
      if (ownsStream) {
        localStream.getTracks().forEach((track) => track.stop())
      }
      localStream = null
    }
    if (screenStream) {
      screenStream.getTracks().forEach((track) => track.stop())
      screenStream = null
    }
    if (pc) {
      try {
        pc.onicecandidate = null
        pc.ontrack = null
        pc.onconnectionstatechange = null
        pc.close()
      } catch {
        /* 关闭异常不影响资源已释放的事实 */
      }
      pc = null
    }
  }

  /** 把候选列表压成 `host×2/srflx×1` 这种计数形式，一行能看完 */
  function countTypes(list) {
    const counts = {}
    list.forEach((item) => {
      const key = item.type || '?'
      counts[key] = (counts[key] || 0) + 1
    })
    return Object.keys(counts)
      .map((key) => `${key}×${counts[key]}`)
      .join('/')
  }

  /**
   * 一行可读诊断，给通话浮层用（手机截图就能看懂）。
   *
   * 「对端候选 0」= 信令没把 candidate 送过来（信令/版本问题）；
   * 「对端候选 N 但从未 connected」= 收得到候选、发不过去（防火墙 / 不同网段）；
   * 「.local」出现 = 候选是 mDNS 混淆名，得靠组播解析，点对点链路上常常解不开。
   */
  function iceSummary() {
    const mdnsRemote = diag.remote.filter((item) => item.mdns).length
    // 采集状态进文案：本端候选真为 0 时，gather=new/complete 能区分「采集没启动」与「采集了但没有」，
    // 前者是 setLocalDescription 没走到（代码断点），后者才是网络/配置问题
    const gather = pc ? pc.iceGatheringState : 'closed'
    const parts = [
      `本端候选 ${diag.local.length}（${countTypes(diag.local) || '无'}${gather === 'complete' ? '' : `，gather=${gather}`}）`,
      `对端候选 ${diag.remote.length}（${countTypes(diag.remote) || '无'}${mdnsRemote ? `，${mdnsRemote} 个 .local` : ''}）`
    ]
    if (diag.dropped) {
      parts.push(`丢弃 ${diag.dropped}`)
    }
    if (diag.states.length) {
      parts.push(`状态 ${diag.states.join('→')}`)
    }
    return parts.join(' · ')
  }

  /** 完整现场（含每个候选的地址与端口），只进 console，不进界面 */
  function iceDetail() {
    return {
      iceServers: safeIceServers.length,
      local: diag.local,
      remote: diag.remote,
      queued: diag.queued,
      dropped: diag.dropped,
      states: diag.states.slice()
    }
  }

  /**
   * 从 getStats 里取最终选通（selected / nominated）的候选对，用来区分
   * 「一个候选对都没走通」与「走通了但媒体传不动」。拿不到就回一句人话，不抛错。
   */
  async function selectedPairText() {
    if (!pc) {
      return '无 PeerConnection'
    }
    try {
      const stats = await pc.getStats()
      const byId = new Map()
      let selected = null
      stats.forEach((entry) => {
        byId.set(entry.id, entry)
        if (entry.type === 'candidate-pair' && (entry.selected || entry.nominated)) {
          selected = entry
        }
      })
      if (!selected) {
        return '未选通任何候选对'
      }
      const local = byId.get(selected.localCandidateId) || {}
      const remote = byId.get(selected.remoteCandidateId) || {}
      const ip = (c) => c.address || c.ip || '?'
      return `选通 ${local.candidateType || '?'}→${remote.candidateType || '?'}（${ip(local)}:${local.port || '?'} → ${ip(remote)}:${remote.port || '?'}）`
    } catch (error) {
      console.warn('[webrtc] getStats 失败', error)
      return ''
    }
  }

  return {
    initMedia,
    createOffer,
    handleDescription,
    handleCandidate,
    restartIce,
    getVideoSender,
    setMuted,
    setCameraEnabled,
    setScreenShare,
    setVideoTrack,
    close,
    /** 一行可读 ICE 诊断（浮层用） */
    iceSummary,
    /** ICE 诊断完整结构体（console 用） */
    iceDetail,
    /** 异步：最终选通的候选对描述 */
    selectedPairText,
    /** 本地媒体流，供界面预览与录制取流 */
    get localStream() {
      return localStream
    },
    get peerConnection() {
      return pc
    },
    get ended() {
      return closed
    },
    /** 已成功发起过多少次 ICE restart（浮层可用于提示「已重连 N 次」） */
    get restartCount() {
      return iceRestartCount
    }
  }
}
