/**
 * 弱网码率自适应：定期读 RTCPeerConnection.getStats()，动态调 sender.setParameters()
 * 把视频码率/分辨率/帧率往下压，网络恢复后再逐级升回。
 *
 * ★ 为什么不是 simulcast：本项目通话/群通话/会议是**全 mesh**（1v1 除外），每个发言人
 * 要向 N-1 路推流。simulcast 的设计前提是「一份上行到 SFU，SFU 按每个下行带宽选层转发」——
 * 在 mesh 上打开 simulcast 意味着每一路 sender 都独立编 3 档，本地 CPU×3、上行×3，
 * 反而把 9 人会议本就硬夹的上行打得更穿。SFU 化才是 simulcast 的前置条件，
 * 而 SFU 属于「另立项的大工程」（见 md/待开发功能.txt）。
 *
 * 本模块走的是 mesh 场景的正解：**只影响本端发送**，接收侧无感；每一路 peer 独立跑
 * 一份实例，谁的上行弱谁自己降。会议里 floor 强降级已经把「非发言人不传视频」这条最大
 * 的省流路径吃到了，本模块补的是**发言人这一路**的自适应。
 *
 * 判据：
 * - 弱网信号：连续 3 次采样 fps<15 或 qualityLimitationReason==='network'
 *   或 availableOutgoingBitrate < 当前档位 maxBitrate × 0.6 → 降一档
 * - 良好信号：连续 5 次 fps>=24 且 qualityLimitationReason==='none' → 升一档
 *   （升得比降得慢，防抖动来回跳）
 *
 * 关键护栏：
 * - track.enabled=false 时**暂停采样**：会议里非 floor 成员视频轨是关的，
 *   fps 恒为 0 会被误判成弱网一路降到最低档，等真的成为 floor 时反而上不来。
 * - 只动 video sender：音频 Opus 40kbps 已经很省，不参与降级（弱网时先保音频）。
 * - getStats() 偶发失败不打断循环：try/catch 吞掉单次错误，下次采样继续。
 */

/** 四档预设：从高到低。maxBitrate 单位 bps，scaleResolutionDownBy 是分辨率缩放系数（1=原始，2=宽高各半） */
export const LEVELS = [
  { name: 'high', label: '高清', maxBitrate: 1_200_000, scaleResolutionDownBy: 1, maxFramerate: 30 },
  { name: 'mid', label: '标清', maxBitrate: 600_000, scaleResolutionDownBy: 1.5, maxFramerate: 24 },
  { name: 'low', label: '流畅', maxBitrate: 300_000, scaleResolutionDownBy: 2, maxFramerate: 15 },
  { name: 'lowest', label: '极弱网', maxBitrate: 150_000, scaleResolutionDownBy: 3, maxFramerate: 10 }
]

/** 判定阈值集中一处，测试与调参改一个常量即可 */
const THRESHOLDS = {
  /** fps 低于此值视为弱网 */
  badFps: 15,
  /** fps 高于此值视为良好（升档门槛） */
  goodFps: 24,
  /** availableOutgoingBitrate 低于当前档位 maxBitrate × 该比例时视为弱网 */
  badBitrateRatio: 0.6,
  /** 连续多少次弱网信号才降档 */
  badStreakToDowngrade: 3,
  /** 连续多少次良好信号才升档（比降档慢，防抖动） */
  goodStreakToUpgrade: 5
}

/**
 * 创建一个码率自适应实例。一路 PeerConnection 对应一个实例，pc 关闭时必须调 stop()。
 *
 * @param {object} engine createCallPeer 返回的引擎句柄（用它的 peerConnection 与 getVideoSender）
 * @param {object} [options]
 * @param {number} [options.intervalMs=2000] 采样间隔，2s 是「响应速度 vs. getStats 开销」的经验值：
 *   1s 太密（getStats 每次要遍历所有 report，9 人会议下 N-1 路一起打会看到明显 CPU 抬升）；
 *   5s 太疏（用户已经卡了 5 秒才降档，体感差）
 * @param {(level: object, levelIndex: number) => void} [options.onLevelChange] 档位变化回调，
 *   调用方据此更新 UI 上的「当前档位」显示（可选，默认无操作）
 * @param {(sample: object) => void} [options.onSample] 每次采样后回调，仅诊断用（默认无操作）
 * @returns {object} 实例句柄：start / stop / getLevel / getLevelIndex / getStatsSnapshot
 */
export function createBandwidthAdapt(engine, options = {}) {
  const {
    intervalMs = 2000,
    onLevelChange = () => {},
    onSample = () => {}
  } = options

  let levelIndex = 0
  let badStreak = 0
  let goodStreak = 0
  let timer = null
  let stopped = false
  let lastSample = null
  // 首次 applyLevel 之前不主动 setParameters，避免把浏览器自己算出来的合理初值一把压死；
  // 只有需要升/降档时才动 sender。这个标志区分「刚起来」和「已经手动调过」。
  let applied = false

  /**
   * 从 getStats() 里挑出我们关心的两类报告：
   * - outbound-rtp（video）：本端发出去的帧率/分辨率/编码器限流原因
   * - candidate-pair（selected）：链路可用上行带宽（浏览器自己算的估计值）
   *
   * 拿不到 outbound-rtp 时直接回 null（视频未开或 pc 未连通），调用方跳过本轮采样。
   */
  async function collect() {
    const pc = engine && engine.peerConnection
    if (!pc) return null
    let stats
    try {
      stats = await pc.getStats()
    } catch (error) {
      // Safari 在 pc 关闭瞬间调 getStats 会抛 InvalidStateError，吞掉即可
      return null
    }
    let outbound = null
    let selectedPair = null
    stats.forEach((report) => {
      // outbound-rtp：只关心视频、非远端报告（Safari 会同时给 inbound/outbound，用 isRemote 区分已废弃，
      // 现代浏览器只有 outbound-rtp 且没有 isRemote 字段，这里靠 kind==='video' 就够了）
      if (report.type === 'outbound-rtp' && report.kind === 'video' && !report.isRemote) {
        // 一路 pc 只有一条视频 sender，不会有多份 outbound；保险起见取最新一份（timestamp 大）
        if (!outbound || (report.timestamp || 0) > (outbound.timestamp || 0)) {
          outbound = report
        }
      }
      if (report.type === 'candidate-pair' && (report.selected || report.nominated)) {
        if (!selectedPair || (report.timestamp || 0) > (selectedPair.timestamp || 0)) {
          selectedPair = report
        }
      }
    })
    if (!outbound) return null
    return {
      fps: outbound.framesPerSecond || 0,
      width: outbound.frameWidth || 0,
      height: outbound.frameHeight || 0,
      // qualityLimitationReason: 'none' | 'cpu' | 'bandwidth' | 'other'
      // 浏览器自己检测到编码受限时会写这里，比 fps 单一判据可靠
      limitation: outbound.qualityLimitationReason || 'none',
      retransmitted: outbound.retransmittedPacketsSent || 0,
      // availableOutgoingBitrate 只在 selected candidate-pair 上有（单位 bps）
      availableBitrate: selectedPair ? selectedPair.availableOutgoingBitrate || 0 : 0,
      timestamp: outbound.timestamp || Date.now()
    }
  }

  /**
   * 判断本次采样是弱网、良好、还是中性。中性时两个 streak 都清零，
   * 避免「偶尔一次抖动」累积到阈值。
   */
  function classify(sample) {
    // 视频轨关闭时（会议 floor 强降级）fps=0 是预期而非弱网，本函数不会被调到
    const currentLevel = LEVELS[levelIndex]
    const fpsBad = sample.fps > 0 && sample.fps < THRESHOLDS.badFps
    const limitationBad = sample.limitation === 'bandwidth' || sample.limitation === 'network'
    // availableOutgoingBitrate 有可能拿不到（Safari 有时不给），拿到才当判据用
    const bitrateBad =
      sample.availableBitrate > 0 &&
      sample.availableBitrate < currentLevel.maxBitrate * THRESHOLDS.badBitrateRatio
    const fpsGood = sample.fps >= THRESHOLDS.goodFps
    const limitationNone = sample.limitation === 'none' || sample.limitation === 'cpu'
    // cpu 限制不算「网络良好」也不算「网络差」，属于设备性能问题，降码率能缓解但不参与升档判定

    if (fpsBad || limitationBad || bitrateBad) return 'bad'
    if (fpsGood && limitationNone && !bitrateBad) return 'good'
    return 'neutral'
  }

  /**
   * 把当前档位的编码参数写回 sender。
   *
   * 三档参数一起写：maxBitrate（bps 上限）、scaleResolutionDownBy（分辨率缩放系数）、
   * maxFramerate（fps 上限）。浏览器会取三者交集实际生效。
   *
   * 注意：Chrome 允许在 sender.getParameters().encodings 为空数组时手动补一条 [{}]，
   * 但 Safari 会拒绝（要求必须至少有一条已存在的 encoding）。所以只在已有 encoding
   * 时才写；没有的话就跳过这一轮，等浏览器自己协商出一条来。
   */
  async function applyLevel() {
    const sender = engine && typeof engine.getVideoSender === 'function' ? engine.getVideoSender() : null
    if (!sender) return false
    const level = LEVELS[levelIndex]
    let params
    try {
      params = sender.getParameters()
    } catch (error) {
      console.warn('[bandwidthAdapt] getParameters 失败', error)
      return false
    }
    if (!params.encodings || !params.encodings.length) {
      // 浏览器还没协商出 encoding 条目，跳过本轮（下次采样时会再试）
      return false
    }
    // 只改第一档 encoding：本项目未启用 simulcast，encodings 恒为 1 条
    const enc = params.encodings[0]
    enc.maxBitrate = level.maxBitrate
    enc.scaleResolutionDownBy = level.scaleResolutionDownBy
    enc.maxFramerate = level.maxFramerate
    try {
      await sender.setParameters(params)
      applied = true
      return true
    } catch (error) {
      // Safari 在 track 已 ended 时会抛 InvalidStateError；此时降档已无意义，静默即可
      console.warn('[bandwidthAdapt] setParameters 失败', error)
      return false
    }
  }

  /**
   * 单次采样 → 分类 → 累积 streak → 触发升/降档。
   * 单独抽出来是为了让手动 stepOnce()（测试用）能复用同一段逻辑。
   */
  async function sampleOnce() {
    if (stopped) return
    // 视频轨关闭时暂停采样：会议里非 floor 成员 track.enabled=false，fps 恒 0 会被误判成弱网
    const sender = engine && typeof engine.getVideoSender === 'function' ? engine.getVideoSender() : null
    if (!sender || !sender.track || !sender.track.enabled || sender.track.readyState !== 'live') {
      // 清零两个 streak：从关闭到重新开启时不应该带着上一段的计数
      badStreak = 0
      goodStreak = 0
      return
    }
    const sample = await collect()
    if (!sample) return
    lastSample = sample
    onSample(sample)
    const verdict = classify(sample)
    if (verdict === 'bad') {
      badStreak += 1
      goodStreak = 0
    } else if (verdict === 'good') {
      goodStreak += 1
      badStreak = 0
    } else {
      badStreak = 0
      goodStreak = 0
    }

    if (badStreak >= THRESHOLDS.badStreakToDowngrade && levelIndex < LEVELS.length - 1) {
      levelIndex += 1
      badStreak = 0
      const ok = await applyLevel()
      if (ok) onLevelChange(LEVELS[levelIndex], levelIndex)
    } else if (goodStreak >= THRESHOLDS.goodStreakToUpgrade && levelIndex > 0) {
      levelIndex -= 1
      goodStreak = 0
      const ok = await applyLevel()
      if (ok) onLevelChange(LEVELS[levelIndex], levelIndex)
    }
  }

  function start() {
    if (timer || stopped) return
    // 起步不立即 setParameters：让浏览器用自己协商出来的初值先跑一会儿，
    // 只有真的检测到弱网才动手（避免刚接通就把码率一把压到 mid）
    timer = setInterval(() => {
      sampleOnce().catch((error) => {
        // sampleOnce 内部已 try/catch 大部分异常，这里是兜底，防止未捕获 rejection
        // 冒到 setInterval 外面导致整个循环被浏览器停掉
        console.warn('[bandwidthAdapt] sampleOnce 未捕获异常', error)
      })
    }, intervalMs)
  }

  function stop() {
    if (timer) {
      clearInterval(timer)
      timer = null
    }
    stopped = true
  }

  return {
    start,
    stop,
    /** 手动跑一次采样，测试与调试用 */
    stepOnce: sampleOnce,
    /** 当前档位对象（LEVELS 里的一条） */
    getLevel: () => LEVELS[levelIndex],
    /** 当前档位序号（0=high，3=lowest） */
    getLevelIndex: () => levelIndex,
    /** 最近一次采样的原始数据，诊断用 */
    getStatsSnapshot: () => lastSample,
    /** 是否已经真的调过 sender.setParameters（起步时是 false，第一次升/降档后变 true） */
    isApplied: () => applied
  }
}

/**
 * 一行可读的档位描述，浮层用。
 * 例：`流畅（300kbps·360p·15fps）`——分辨率是「720p ÷ scaleResolutionDownBy」估算出来的，
 * 因为发送端实际输出的分辨率要等 getStats 才知道，档位表里只写缩放系数。
 */
export function describeLevel(level, baseHeight = 720) {
  if (!level) return ''
  const estimatedHeight = Math.round(baseHeight / (level.scaleResolutionDownBy || 1))
  const kbps = Math.round(level.maxBitrate / 1000)
  return `${level.label}（${kbps}kbps·${estimatedHeight}p·${level.maxFramerate}fps）`
}
