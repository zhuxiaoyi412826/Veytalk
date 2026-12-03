import { computed, ref, watch } from 'vue'
import { ElNotification } from 'element-plus'
import { fetchInterviewStatus } from '@/api/ai'

/**
 * AI 积分视图（V1.0.14 纯积分制，取代上一版「文字 10 条 / 实时 3 分钟」两池额度）。
 *
 * 后端护栏（im-ai 的 AiGuardService）现在一律扣钱包积分，`/api/ai/interview/status` 的
 * quota 回的是积分口径（quotaView）：
 *   · balance：当前可用积分；
 *   · textPoints / voicePointsPerMinute / videoPointsPerMinute：三档单价（运行态可配）；
 *   · affordableText / affordableVoiceSeconds / affordableVideoSeconds：按余额推导的「大概能用多少」；
 *   · pointsEnabled=false（总闸关 / 无钱包）→ unlimited=true，不扣也不拦。
 *
 * 前端的职责只有两件：把余额/单价说清楚，以及在明显不够时提前拦下并引导充值。
 * 真账永远在服务端——文字一轮成功后 SSE 收尾才落账、通话按墙钟在 stop 时结算，
 * 这里的本地乐观扣减（chargeTextLocal）与通话倒计时（beginCallQuota）只为肉眼在走，
 * 谎报不影响真账。
 *
 * 失败一律按「不知道余额」处理（raw 保持 null，界面什么都不显示），绝不因为配额拉不到
 * 就禁掉 AI 入口：提示是增强，把增强变成新的不可用点是本末倒置。
 */

/** 余额提醒去重：进「不足」态时只提一次，充值后重置；存 sessionStorage，下次登录再提醒一轮可接受 */
const NOTICE_KEY = 'im-ai-points-noticed'

const raw = ref(null)
// 触发通话倒计时/乐观扣减重算的心跳数字：computed 读它才拿得到「每秒重算一次」的驱动力
const tick = ref(0)
// 本地已扣但服务端还没入账的积分（连续发文字时先让徽章在动，sync 回来整体覆盖）
let pendingPoints = 0
// 进行中的一通实时通话窗口：applyRealtime(start) 记下 maxSeconds，beginCallQuota 起表按墙钟倒数
let callMaxSeconds = -1
let callStartAt = 0
let callActive = false
let tickTimer = null
let tickAt = 0

function startTick() {
  if (tickTimer) {
    return
  }
  tickAt = Date.now()
  tickTimer = setInterval(() => {
    tick.value += 1
    tickAt = Date.now()
  }, 1000)
}

function stopTick() {
  if (callActive) {
    return // 还有通话在跑，不能拆表
  }
  if (tickTimer) {
    clearInterval(tickTimer)
    tickTimer = null
    tick.value += 1
  }
}

/** 把后端 quota（积分口径）原样接进来；Interview 页已顺手拉到 status 时用它，省一次请求 */
export function applyQuota(quota) {
  if (!quota || typeof quota.balance !== 'number') {
    return
  }
  pendingPoints = 0
  raw.value = quota
  tick.value += 1
}

/** 向服务器要一次积分概况；force=false 时只在还没拿到过的时候真发请求 */
export async function syncQuota(force = false) {
  if (raw.value && !force) {
    return raw.value
  }
  try {
    const status = await fetchInterviewStatus()
    applyQuota(status && status.quota)
  } catch {
    // silent 接口，拉不到就维持「不知道」，界面自然什么都不显示
  }
  return raw.value
}

/**
 * 服务端 realtime start/stop 直接回的积分概况（balance / mode / rate / maxSeconds）：
 * 用它对齐余额，并把「这通最长能打多久」记进本地通话窗口供倒计时与到点自动挂断。
 */
export function applyRealtime(view) {
  if (!view) {
    return
  }
  if (typeof view.balance === 'number') {
    pendingPoints = 0
    raw.value = {
      ...(raw.value || {}),
      balance: view.balance,
      pointsEnabled: view.pointsEnabled ?? raw.value?.pointsEnabled,
      unlimited: view.pointsEnabled === false ? true : raw.value?.unlimited
    }
    tick.value += 1
  }
  if (typeof view.maxSeconds === 'number') {
    // -1 表示不设上限（未扣模式）；非负则作为本通倒计时基准
    callMaxSeconds = view.maxSeconds
    callStartAt = Date.now()
  }
}

/** 通话已开：以当前通话窗口起本地秒表（倒 count 到 0 触发自动挂断） */
export function beginCallQuota() {
  callActive = true
  if (!callStartAt) {
    callStartAt = Date.now()
  }
  startTick()
}

/** 通话已收尾：停表并回服务器对一次账（余额以服务端结算后为准） */
export function endCallQuota() {
  callActive = false
  callMaxSeconds = -1
  callStartAt = 0
  stopTick()
  syncQuota(true)
}

/* ==================== 兼容旧付费窗口钩子（speech.js 的 TTS 计费窗） ==================== */

/**
 * 一次付费调用开始/结束。纯积分制下面试 TTS 归通话墙钟、聊天转文字归旧预算，
 * 前端不再逐次计时扣减，这里保留同名导出只为不打断既有调用：结束时顺手对一次账即可。
 */
export function beginQuotaCall() {
  // no-op：不再维护前端在途计时
}

export function endQuotaCall() {
  syncQuota(true)
}

/* ==================== 文字：发送成功后本地先扣一条 ==================== */

/**
 * 面试文字发送成功一条：本地按 textPoints 先扣，让徽章立刻在动，
 * 延迟 sync 对账（服务端在 SSE 收尾时才落账，太快拿到的仍是旧数，下一次任何 sync 都会修正）。
 */
export function chargeTextLocal() {
  const price = Number(raw.value?.textPoints) || 0
  pendingPoints += price
  tick.value += 1
  setTimeout(() => syncQuota(true), 1200)
}

/** 旧命名兼容：等价于 chargeTextLocal */
export const chargeTextSent = chargeTextLocal

function mmss(ms) {
  const total = Math.max(0, Math.ceil(ms / 1000))
  const m = Math.floor(total / 60)
  const s = total % 60
  return `${m}:${String(s).padStart(2, '0')}`
}

function readNoticed() {
  try {
    return JSON.parse(sessionStorage.getItem(NOTICE_KEY) || '{}')
  } catch {
    // 无痕模式下访问 storage 直接抛：提醒发不出去就算了，不该把 AI 页面带崩
    return {}
  }
}

function markNoticed(key, level) {
  try {
    const cur = readNoticed()
    cur[key] = level
    sessionStorage.setItem(NOTICE_KEY, JSON.stringify(cur))
  } catch {
    // 同上，写不进去顶多多提示一次
  }
}

/* ==================== 计算属性（积分口径） ==================== */

const enabled = computed(() => !!raw.value && raw.value.enabled !== false)
const pointsEnabled = computed(() => !!raw.value && raw.value.pointsEnabled === true)
// unlimited：护栏关 / 无钱包可扣 → 不扣也不拦（raw 未就绪时按不拦处理，避免误禁入口）
const unlimited = computed(() => !raw.value || raw.value.unlimited === true || !enabled.value)

const balance = computed(() => {
  tick.value
  if (!raw.value) {
    return 0
  }
  const base = Number(raw.value.balance) || 0
  return Math.max(0, base - pendingPoints)
})
const textPoints = computed(() => Number(raw.value?.textPoints) || 0)
const voicePointsPerMinute = computed(() => Number(raw.value?.voicePointsPerMinute) || 0)
const videoPointsPerMinute = computed(() => Number(raw.value?.videoPointsPerMinute) || 0)
const affordableText = computed(() => {
  tick.value
  const base = Number(raw.value?.affordableText)
  if (Number.isFinite(base)) {
    return unlimited.value ? -1 : Math.max(0, base - Math.ceil(pendingPoints / (textPoints.value || 1)))
  }
  return unlimited.value ? -1 : textPoints.value > 0 ? Math.floor(balance.value / textPoints.value) : -1
})
const affordableVoiceSeconds = computed(() => Number(raw.value?.affordableVoiceSeconds) ?? -1)
const affordableVideoSeconds = computed(() => Number(raw.value?.affordableVideoSeconds) ?? -1)

// 不足判定：只在「真扣积分」时成立；unlimited 永远够
const textInsufficient = computed(() => pointsEnabled.value && balance.value < textPoints.value)
const voiceInsufficient = computed(() => pointsEnabled.value && balance.value < voicePointsPerMinute.value)
const videoInsufficient = computed(() => pointsEnabled.value && balance.value < videoPointsPerMinute.value)

/** 按模式取「这通够不够开一分钟」：video 用视频单价，其余用语音单价 */
function callInsufficientFor(video) {
  return video ? videoInsufficient.value : voiceInsufficient.value
}

/* 通话倒计时：进行中有上限时按墙钟倒数到 0，用于 CallPanel 剩余时长与到点自动挂断 */
const callRemainingMs = computed(() => {
  tick.value
  if (!callActive || callMaxSeconds < 0) {
    return -1
  }
  const usedMs = Date.now() - callStartAt
  return Math.max(0, callMaxSeconds * 1000 - usedMs)
})
const callExhausted = computed(() => callActive && callRemainingMs.value === 0)

const insufficientTip = 'AI 积分余额不足，请先充值后再继续'

/** 徽章文案：未知或不扣时给可区分的说法（调用方据此决定渲不渲染） */
const text = computed(() => {
  if (!raw.value) {
    return ''
  }
  if (unlimited.value) {
    return 'AI 不扣积分'
  }
  return `积分 ${balance.value}`
})
const tagType = computed(() => {
  if (unlimited.value) {
    return 'success'
  }
  if (textInsufficient.value) {
    return 'danger'
  }
  return balance.value <= textPoints.value * 3 ? 'warning' : 'info'
})
const tip = computed(() => {
  if (!raw.value) {
    return ''
  }
  if (unlimited.value) {
    return 'AI 护栏已关闭或服务端未接钱包，调用不扣积分'
  }
  const afford = affordableText.value >= 0 ? `，约可发 ${affordableText.value} 条` : ''
  return `当前 ${balance.value} 积分；文字 ${textPoints.value}/条、电话 ${voicePointsPerMinute.value}/分钟、视频 ${videoPointsPerMinute.value}/分钟${afford}`
})

/** 余额耗尽（连一条文字都发不出）时提一次「去充值」，充值后（不足解除）重置标记可再提醒 */
watch(textInsufficient, (insufficient) => {
  if (!raw.value) {
    return
  }
  const noticed = readNoticed()
  if (!insufficient) {
    if (noticed.points === 'out') {
      markNoticed('points', '')
    }
    return
  }
  if (noticed.points === 'out') {
    return
  }
  markNoticed('points', 'out')
  ElNotification({ title: 'AI 积分不足', message: insufficientTip, type: 'warning', duration: 0 })
})

export function useAiQuota() {
  return {
    enabled,
    pointsEnabled,
    unlimited,
    balance,
    textPoints,
    voicePointsPerMinute,
    videoPointsPerMinute,
    affordableText,
    affordableVoiceSeconds,
    affordableVideoSeconds,
    textInsufficient,
    voiceInsufficient,
    videoInsufficient,
    callInsufficientFor,
    callRemainingMs,
    callExhausted,
    insufficientTip,
    // 汇总展示
    text,
    tip,
    tagType,
    mmss
  }
}
