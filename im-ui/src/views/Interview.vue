<template>
  <div class="interview">
    <header class="interview__header">
      <div class="interview__title">
        <el-icon :size="20"><Microphone /></el-icon>
        <span>后端 Java 全栈面试</span>
        <el-tag v-if="status.model" size="small" type="info">{{ status.model }}</el-tag>
        <el-tooltip v-if="aiQuota.text.value" :content="aiQuota.tip.value" placement="bottom">
          <el-tag :type="aiQuota.tagType.value" size="small" effect="light">{{ aiQuota.text.value }}</el-tag>
        </el-tooltip>
      </div>
      <div class="interview__meta">
        <span v-if="status.dirExists === false" class="interview__warn">知识库目录不存在</span>
        <span v-else class="interview__meta-info">知识库 {{ status.fileCount ?? 0 }} 个文件 / {{ status.chunkCount ?? 0 }} 个片段</span>
        <span v-if="status.apiKeyConfigured === false" class="interview__warn">API Key 未配置</span>
        <span v-if="proctor.enabled" class="interview__meta-sep">|</span>
        <el-tag v-if="proctor.enabled && sessionId" :type="violationTag" size="small" effect="plain">
          违规 {{ violation.total }}{{ violationLimit ? ` / ${violationLimit}` : '' }}
        </el-tag>
        <el-button
          v-if="proctor.enabled && sessionId && !isFullscreen"
          size="small"
          text
          @click="toggleFullscreen"
        >
          全屏监考
        </el-button>
        <el-button v-else-if="proctor.enabled && sessionId" size="small" text @click="toggleFullscreen">
          退出全屏
        </el-button>
        <el-tooltip
          :disabled="audioAvailable"
          content="语音服务未启用：服务端配置 ALI_BABA_API_KEY 并重启后可用"
          placement="bottom"
        >
          <span>
            <el-button
              size="small"
              type="primary"
              plain
              :disabled="!audioAvailable || finished || streaming || aiQuota.voiceInsufficient.value"
              @click="openCall(false)"
            >
              📞 电话面试
            </el-button>
          </span>
        </el-tooltip>
        <!-- 视频面试 = 电话同一套语音环 + 本地摄像头预览 + AI 数字人出镜，两态共用实时额度池 -->
        <el-button
          v-if="audioAvailable"
          size="small"
          type="primary"
          plain
          :disabled="finished || streaming || aiQuota.videoInsufficient.value"
          @click="openCall(true)"
        >
          📹 视频面试
        </el-button>
        <el-button size="small" :disabled="!started || finished || streaming" @click="finish">
          结束面试
        </el-button>
        <el-button
          size="small"
          :disabled="streaming && messages.length === 0"
          @click="restart"
        >
          重新开始面试
        </el-button>
      </div>
    </header>

    <div ref="listEl" class="interview__body">
      <!-- 空态：面试由面试官先开场，点击后请求体带空历史 -->
      <div v-if="messages.length === 0" class="interview__empty">
        <el-icon :size="46" color="var(--im-primary)"><Microphone /></el-icon>
        <p class="interview__empty-title">后端 Java 全栈面试</p>
        <p class="interview__empty-desc">
          面试官将围绕后端 Java 全栈知识体系循序渐进地面试：
          先了解项目经历，再深挖 Java/JVM、并发、Spring、MySQL、Redis、分布式与架构设计，
          知识库中有相关内容时优先结合命题，最后给出打分总结。
        </p>
        <p v-if="proctorNotice" class="interview__notice">{{ proctorNotice }}</p>
        <!-- 开场前先把计费说清楚：一个「开始面试」点下去就是付费调用，事后才知道余额不够会格外恼火 -->
        <p v-if="aiQuota.text.value && !aiQuota.unlimited.value" class="interview__notice">
          本场面试按积分计费：文字 {{ aiQuota.textPoints.value }} 积分/条、电话 {{ aiQuota.voicePointsPerMinute.value }} 积分/分钟、视频 {{ aiQuota.videoPointsPerMinute.value }} 积分/分钟；
          当前余额 {{ aiQuota.balance.value }} 积分{{ aiQuota.affordableText.value >= 0 ? `，约可发 ${aiQuota.affordableText.value} 条` : '' }}
        </p>
        <p v-else-if="aiQuota.text.value" class="interview__notice">{{ aiQuota.text.value }}（护栏关闭或未接钱包，不扣积分）</p>
        <el-button
          v-if="!aiQuota.textInsufficient.value"
          type="primary"
          :loading="streaming"
          :disabled="finished"
          @click="send()"
        >
          开始面试{{ aiQuota.unlimited.value ? '' : `（扣 ${aiQuota.textPoints.value} 积分）` }}
        </el-button>
        <p v-else class="interview__notice">
          {{ aiQuota.insufficientTip }}
          <el-button type="primary" link @click="goRecharge">去充值</el-button>
        </p>
      </div>

      <div
        v-for="(item, index) in messages"
        :key="index"
        class="interview__row"
        :class="`interview__row--${item.role}`"
      >
        <div v-if="item.role === 'ai'" class="interview__avatar interview__avatar--ai">
          <el-icon :size="18"><Microphone /></el-icon>
        </div>
        <div class="interview__bubble" :class="{ 'interview__bubble--error': item.role === 'error' }">
          <span class="interview__text">{{ item.content }}</span>
          <span v-if="item.role === 'ai' && streaming && index === messages.length - 1" class="interview__cursor">▍</span>
        </div>
        <div v-if="item.role === 'user'" class="interview__avatar interview__avatar--user">
          <el-icon :size="18"><User /></el-icon>
        </div>
      </div>
    </div>

    <footer class="interview__footer">
      <el-input
        v-model="draft"
        type="textarea"
        :rows="2"
        resize="none"
        :disabled="streaming || finished"
        :placeholder="finished ? '本次面试已结束，可点「重新开始面试」再来一场' : '输入你的回答，Enter 发送，Shift+Enter 换行'"
        @keydown.enter.exact.prevent="onSendKey"
      />
      <div class="interview__footer-side">
        <VoiceSendBar
          :disabled="voiceBarDisabled"
          :disabled-hint="voiceBarHint"
          @text="onVoiceText"
        />
        <el-checkbox v-model="autoSendVoice" size="small" class="interview__autosend">转完即发</el-checkbox>
      </div>
      <el-button
        v-if="!streaming"
        type="primary"
        :disabled="!draft.trim() || finished || aiQuota.textInsufficient.value"
        @click="onSendKey"
      >
        {{ aiQuota.textInsufficient.value ? '积分不足' : '发送' }}
      </el-button>
      <el-button v-else type="danger" plain @click="stop">停止</el-button>
    </footer>

    <CallPanel
      v-if="callVisible"
      :phase="callPhase"
      :captions="callCaptions"
      :duration-text="callDuration"
      :muted="callMuted"
      :engine="callEngine"
      :sys-available="ttsSysAvailable"
      :mode="callMode"
      :analyser="callAnalyser"
      :remaining-text="aiQuota.callRemainingMs.value >= 0 ? aiQuota.mmss(aiQuota.callRemainingMs.value) : ''"
      @toggle-mute="toggleCallMute"
      @interrupt="interruptCall"
      @hangup="hangupCall"
      @switch-engine="switchCallEngine"
      @switch-mode="switchCallMode"
      @camera-error="onCameraError"
    />
  </div>
</template>

<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Microphone, User } from '@element-plus/icons-vue'
import CallPanel from '@/components/interview/CallPanel.vue'
import VoiceSendBar from '@/components/interview/VoiceSendBar.vue'
import {
  endInterviewSession,
  fetchInterviewStatus,
  interviewLeaveBeacon,
  reportInterviewEvents,
  saveInterviewTurn,
  startInterviewSession,
  startRealtime,
  stopRealtime,
  streamInterviewChat,
  transcribeAudio
} from '@/api/ai'
import { createMicSource, encodeWav16k } from '@/utils/audioRec'
import { createEnergyVad } from '@/utils/vad'
import { canSystemSpeak, createSpeech, loadEngine, saveEngine } from '@/utils/speech'
import { isNarrowViewport } from '@/utils/device'
import { useRouter } from 'vue-router'
import { applyQuota, applyRealtime, beginCallQuota, beginQuotaCall, chargeTextLocal, endCallQuota, endQuotaCall, syncQuota, useAiQuota } from '@/utils/aiQuota'

defineOptions({ name: 'Interview' })

/**
 * 页面持有的对话状态就是「会话」本身：每轮把完整历史带过去。
 * 服务端另存一份问答与事件副本用于事后复盘，不反过来参与对话组装。
 * role 有三种：ai（面试官）、user（候选人）、error（本地错误提示，不参与历史）。
 */
const messages = ref([])
const draft = ref('')
const streaming = ref(false)
const status = ref({})
const aiQuota = useAiQuota()
const router = useRouter()
/** 余额不足时把用户送去设置页的钱包/充值套餐区 */
function goRecharge() {
  router.push({ name: 'settings' })
}
const listEl = ref(null)
let abortController = null

/* ---------- 语音输入（按住说话）状态 ---------- */
/**
 * 「转完即发」：默认开。
 *
 * 之前默认关，松手后文字只进草稿不发送，而触屏上输入框没获得焦点、光标也不闪，
 * 用户看到的就是「说了半天什么也没发出去」。按住说完就提交才是微信的手感，
 * 想先改字的人可以手动关掉这一项（偏好存 localStorage，下次还是自己习惯的那个）。
 */
const AUTO_SEND_KEY = 'im.interview.autoSendVoice'
const autoSendVoice = ref(localStorage.getItem(AUTO_SEND_KEY) !== '0')
watch(autoSendVoice, (value) => localStorage.setItem(AUTO_SEND_KEY, value ? '1' : '0'))
/** 服务端语音能力：/status 回的 audio.enabled，false 时两个语音入口都置灰 */
const audioAvailable = computed(() => !!status.value.audio?.enabled)
const voiceBarDisabled = computed(
  // 不再把 !started 算进来：未开场时录音只是往草稿里填字，与输入框同性质，
  // 拦着它只会换来触屏上「按住没反应」的困惑（发送环节仍有 onSendKey 把关）
  // 文字条数用尽后按住说话也发不出去（同走 text 通道），不如直接置灰说清楚
  () => !audioAvailable.value || streaming.value || finished.value || aiQuota.textInsufficient.value
)
const voiceBarHint = computed(() => {
  if (!audioAvailable.value) {
    return '语音服务未启用：服务端配置 ALI_BABA_API_KEY 并重启后可用'
  }
  if (streaming.value) {
    return '面试官正在说话，稍后再录'
  }
  if (finished.value) {
    return '本次面试已结束，可点「重新开始面试」再来一场'
  }
  if (aiQuota.textInsufficient.value) {
    return aiQuota.insufficientTip
  }
  return ''
})

/** 转写文本的去向：勾了「转完即发」直接提交，否则进草稿可编辑 */
function onVoiceText(text) {
  if (!autoSendVoice.value) {
    fillDraft(text)
    // 不发送是本地的选择，但得说一句：否则只剩输入框里多了一行字，用户以为失败了
    ElMessage.success('已转成文字，可编辑后点发送')
    return
  }
  if (!started.value) {
    // 未开场时不能替用户跳过「开始面试」：首轮必须由面试官先出题
    fillDraft(text)
    ElMessage.info('请先点击「开始面试」，由面试官先开场提问')
    return
  }
  if (streaming.value || finished.value) {
    fillDraft(text)
    ElMessage.info(streaming.value ? '面试官正在说话，回答已存进输入框' : '本次面试已结束，回答已存进输入框')
    return
  }
  send(text)
}

function fillDraft(text) {
  draft.value = draft.value ? `${draft.value}\n${text}` : text
}

/* ---------- 监考状态 ---------- */
/** 审计会话 ID：null 表示当前没有进行中的面试 */
const sessionId = ref(null)
/** 面试是否已终止（正常结束或被违规强制结束），终止后不再作答也不再接受上报结果 */
const finished = ref(false)
const violation = ref({ total: 0, blur: 0, copy: 0, paste: 0, fullscreenExit: 0 })
const isFullscreen = ref(false)
/** 待上报事件队列：攒一批或到时间窗才发，页面隐藏时强制带走 */
const pendingEvents = ref([])
let flushTimer = null
let blurProbeTimer = null
/** 面试官出完上一题的时刻，用于算本题作答耗时 */
let questionAt = 0
/** 已出到第几题，随事件一起上报，让审计能回答「他是在答第几题时切屏的」 */
let turnNo = 0
/** 上一题的作答文本与耗时，等面试官出完下一题时一起落库（顺序才对得上真实对话） */
let pendingAnswer = null

/** sessionStorage 里标记「有一个没收尾的会话」，刷新回来时据此补记结束原因 */
const LEFTOVER_KEY = 'im-interview-left-session'

/** 面试是否已经开始：未开始时输入框不可直接发（先点「开始面试」让面试官开场） */
const started = computed(() => messages.value.some((item) => item.role !== 'error'))

const proctor = computed(() => status.value.proctor || {})
const violationLimit = computed(() => Number(proctor.value.violationLimit) || 0)

const violationTag = computed(() => {
  const limit = violationLimit.value
  if (limit > 0 && violation.value.total >= limit) {
    return 'danger'
  }
  return violation.value.total > 0 ? 'warning' : 'success'
})

/** 开场前的监考告知：事后说「你怎么知道我切屏」是最难看的，必须先讲清楚 */
const proctorNotice = computed(() => {
  if (!proctor.value.enabled) {
    return ''
  }
  const watched = []
  if (proctor.value.watchVisibilityHidden || proctor.value.watchBlur) {
    watched.push('切屏与窗口失焦')
  }
  if (proctor.value.watchCopy) {
    watched.push('复制')
  }
  if (proctor.value.watchPaste) {
    watched.push('粘贴')
  }
  if (proctor.value.watchContextmenu) {
    watched.push('右键菜单')
  }
  if (proctor.value.watchFullscreenExit) {
    watched.push('退出全屏')
  }
  if (!watched.length) {
    return ''
  }
  const limit = violationLimit.value
  return `本场面试开启监考，将记录并上报：${watched.join('、')}`
    + (limit > 0 ? `；累计违规达 ${limit} 次将被强制结束` : '')
})

onMounted(async () => {
  try {
    status.value = (await fetchInterviewStatus()) || {}
    applyQuota(status.value.quota)
  } catch {
    // 状态条只是辅助信息，拉取失败不打扰用户
    status.value = {}
  }
  await recoverLeftover()
})

onBeforeUnmount(() => {
  abortController?.abort()
  closeCall()
  detachProctor()
  flushEvents(true)
})

/**
 * 刷新回来时补记上一场：只有新页面加载时才分得清「刷新」还是「关页」。
 * 关页的情况这里根本不会执行，那条会话由服务端在下次开始时补记为未完成。
 */
async function recoverLeftover() {
  const leftover = sessionStorage.getItem(LEFTOVER_KEY)
  if (!leftover) {
    return
  }
  sessionStorage.removeItem(LEFTOVER_KEY)
  const reloaded = (performance.getEntriesByType('navigation') || [])[0]?.type === 'reload'
  try {
    await endInterviewSession(leftover, reloaded ? 'reload' : 'close')
  } catch {
    // 收尾失败不影响这一场面试
  }
}

/** 组装发送给后端的历史：只保留 ai/user 两种角色，ai 映射回 assistant */
function buildHistory() {
  return messages.value
    .filter((item) => item.role === 'ai' || item.role === 'user')
    .map((item) => ({ role: item.role === 'ai' ? 'assistant' : 'user', content: item.content }))
}

function onSendKey() {
  const text = draft.value.trim()
  if (!text || streaming.value) {
    return
  }
  // 未开始时不允许直接发：首轮必须走「开始面试」让面试官先开场。
  // 以前靠 disabled 按钮静默拦，触屏上既无 tooltip 也无点击事件，用户只看到「按了没反应」；
  // 现在按钮可点，点下去把原因说出来。
  if (!started.value) {
    ElMessage.info('请先点击「开始面试」，由面试官先开场提问')
    return
  }
  draft.value = ''
  send(text)
}

/**
 * 发送一轮对话。text 为空表示「开始面试」——历史为空数组，
 * 后端会让面试官直接输出阶段 1 的开场问题。
 * channel：text=文字通道（扣文字条数池，本地拦截+落账）；realtime=电话/视频通话内
 * （时长由 realtime start/stop 结算，这里不逐条扣，耗尽时由 watch 自动挂断）。
 * 返回本轮面试官的最终文本（电话模式要用它朗读；失败/被停返回 null 或部分内容）。
 */
async function send(text, channel = 'text') {
  if (streaming.value || finished.value) {
    return
  }
  // 余额不够一条就不再发起付费调用：本地拦一次，省一个必然失败的来回
  if (channel === 'text' && aiQuota.textInsufficient.value) {
    ElMessage.warning(aiQuota.insufficientTip)
    return
  }
  if (text) {
    // 作答先攒着：面试官下一题出来时两个一起落库，入库顺序才与真实对话一致
    pendingAnswer = { text, elapsedMs: questionAt ? Date.now() - questionAt : 0 }
    messages.value.push({ role: 'user', content: text })
  } else {
    await ensureSession()
  }
  const history = buildHistory()
  const aiMessage = { role: 'ai', content: '' }
  messages.value.push(aiMessage)
  scrollToBottom()

  streaming.value = true
  abortController = new AbortController()
  beginQuotaCall()
  try {
    await streamInterviewChat(history, {
      onDelta: (delta) => {
        // 必须经数组代理改：push 进去的原始对象直接 += 不触发响应，
        // 文字页与通话转写就看不到逐 token 流式（整块文字到流结束才出现）
        const last = messages.value[messages.value.length - 1]
        last.content += delta
        scrollToBottom()
      },
      signal: abortController.signal,
      channel
    })
    if (!finished.value && aiMessage.content.trim()) {
      await persistTurn(aiMessage.content.trim())
      if (channel === 'text') {
        // 服务端在 SSE 收尾时才落账：本地先按 textPoints 扣让徽章立刻在动，延迟 sync 对账
        chargeTextLocal()
      }
    }
  } catch (error) {
    if (error?.name === 'AbortError') {
      // 用户点了停止：保留已生成的部分并标注
      aiMessage.content += aiMessage.content ? '\n（已停止）' : '（已停止）'
    } else {
      // 失败时把空的 ai 占位气泡撤掉，换成错误提示条
      const index = messages.value.indexOf(aiMessage)
      if (index >= 0 && !aiMessage.content) {
        messages.value.splice(index, 1)
      }
      messages.value.push({ role: 'error', content: error?.message || 'AI 服务异常，请稍后重试' })
      // 服务端拒绝很可能意味着额度状态变了（10009/10007）：静默对一次账让门控追上真账
      syncQuota(true)
    }
  } finally {
    endQuotaCall()
    streaming.value = false
    abortController = null
    // 本题从面试官说完这一刻开始计时，不是从前端发起请求算：
    // 模型流式输出本身要几秒，那部分不该算到候选人头上
    questionAt = Date.now()
    scrollToBottom()
  }
  return aiMessage.content.trim() || null
}

function stop() {
  abortController?.abort()
}

async function restart() {
  if (messages.value.length === 0) {
    return
  }
  try {
    await ElMessageBox.confirm('重新开始将清空当前面试对话记录，确定继续？', '重新开始面试', {
      confirmButtonText: '重新开始',
      cancelButtonText: '取消',
      type: 'warning'
    })
  } catch {
    return
  }
  abortController?.abort()
  streaming.value = false
  messages.value = []
  draft.value = ''
  // 旧会话要真结束掉而不是抹了就当没发生：它没答完，审计上就是「未完成」
  await closeSession('close')
  resetProctorState()
  ElMessage.success('已清空，点击「开始面试」重新进行')
}

/** 主动结束：先让面试官给出总结，再关会话并把结论弹给候选人看 */
async function finish() {
  if (!started.value || finished.value) {
    return
  }
  try {
    await ElMessageBox.confirm('结束后将请面试官给出评分与总结，本场面试不能再继续作答，确定结束？', '结束面试', {
      confirmButtonText: '结束并出总结',
      cancelButtonText: '取消',
      type: 'warning'
    })
  } catch {
    return
  }
  await send('本次面试到此结束，请对我的整体表现给出各维度评分、总分与简要总结。')
  await closeSession('user-end')
}

/**
 * 收尾会话：先把积压事件带走再 end，否则最后几秒的切屏恰好落在空里。
 * 顺序不能倒：end 之后会话已不算进行中，上报会被服务端拒收。
 */
async function closeSession(reason) {
  if (!sessionId.value) {
    return
  }
  finished.value = true
  detachProctor()
  const id = sessionId.value
  sessionStorage.removeItem(LEFTOVER_KEY)
  // 先把积压事件带走再关会话：顺序倒了会被服务端拒收（会话已不算进行中）
  await flushEvents(true)
  sessionId.value = null
  let summary = null
  try {
    summary = await endInterviewSession(id, reason)
  } catch {
    // 结束失败不弹错：面试页已经走完，报错只会多一个没人管的弹窗
  }
  if (reason === 'user-end') {
    ElMessageBox.alert(summarizeText(summary), '面试结束', { confirmButtonText: '知道了' }).catch(() => {})
  }
}

function summarizeText(summary) {
  if (!summary) {
    return '面试已结束。'
  }
  const seconds = Number(summary.durationSeconds) || 0
  const minutes = Math.floor(seconds / 60)
  const detail = `切屏 ${summary.blurCount ?? 0} 次、复制 ${summary.copyCount ?? 0} 次、粘贴 ${summary.pasteCount ?? 0} 次、退出全屏 ${summary.fullscreenExitCount ?? 0} 次`
  return `共 ${summary.turnCount ?? 0} 轮问答，用时 ${minutes} 分 ${seconds % 60} 秒；违规合计 ${summary.violationCount ?? 0} 次（${detail}）。\n完整的问答与事件时间线可在「面试记录」中查看。`
}

/** 违规达上限：服务端已经把这个会话置为强制结束，本地只需停下 */
function forceFinish() {
  finished.value = true
  sessionId.value = null
  sessionStorage.removeItem(LEFTOVER_KEY)
  detachProctor()
  abortController?.abort()
  streaming.value = false
  messages.value.push({ role: 'error', content: '违规次数已达上限，本次面试已被强制结束。' })
  ElMessageBox.alert(`违规累计 ${violation.value.total} 次，已达上限 ${violationLimit.value} 次，本次面试被强制结束。`,
    '面试已终止', { type: 'error', confirmButtonText: '知道了' }).catch(() => {})
}

function resetProctorState() {
  pendingEvents.value = []
  turnNo = 0
  pendingAnswer = null
  questionAt = 0
  finished.value = false
  isFullscreen.value = !!document.fullscreenElement
  violation.value = { total: 0, blur: 0, copy: 0, paste: 0, fullscreenExit: 0 }
}

/* ==================== 监考：检测与上报 ==================== */

/**
 * 建审计会话。
 *
 * 失败不拦面试：监考是附加能力，不能因为它把主流程卡住。
 * 建不成会话时后续一切 pushEvent 都会因为 sessionId 为空而自然空转。
 */
async function ensureSession() {
  if (sessionId.value || finished.value) {
    return
  }
  resetProctorState()
  try {
    const result = await startInterviewSession({
      title: '后端 Java 全栈面试',
      screen: `${window.screen.width}x${window.screen.height}`
    })
    sessionId.value = result?.sessionId ?? null
    if (sessionId.value) {
      attachProctor()
    }
  } catch {
    ElMessage.warning('监考会话创建失败，本场面试不记录切屏等事件')
  }
}

/** 把「上一答 + 本新题」一次性落库，失败只记日志：审计不能打断答题 */
async function persistTurn(question) {
  if (!sessionId.value) {
    return
  }
  const answer = pendingAnswer
  pendingAnswer = null
  turnNo += 1
  try {
    await saveInterviewTurn({
      sessionId: sessionId.value,
      // 带上题号：服务端拿它做幂等键，重试才不会多插一行（作答行归上一题）
      turnNo,
      question,
      answer: answer?.text || '',
      elapsedMs: answer?.elapsedMs || 0
    })
  } catch {
    // 落库失败只影响事后复盘，本题仍在屏幕上，候选人可以接着答
  }
}

/** 本地墙上时间：后端收的是 LocalDateTime，换成 UTC 会把时间对不上 */
function localDateTime() {
  const d = new Date()
  const p = (n, w = 2) => String(n).padStart(w, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}`
    + `T${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}.${p(d.getMilliseconds(), 3)}`
}

/**
 * 记一个事件：只报「发生了什么」，算不算违规由服务端按配置判定。
 * 前端不携带 violation 标志：否则改一下控制台就能把粘贴上报成非违规。
 */
function pushEvent(eventType, detail) {
  if (!proctor.value.enabled || !sessionId.value || finished.value) {
    return
  }
  pendingEvents.value.push({ eventType, eventTime: localDateTime(), turnNo, detail: detail || null })
  if (!flushTimer) {
    flushTimer = setTimeout(() => flushEvents(), 3000)
  }
}

async function flushEvents(silent = false) {
  if (flushTimer) {
    clearTimeout(flushTimer)
    flushTimer = null
  }
  if (!sessionId.value || !pendingEvents.value.length) {
    return
  }
  const batch = pendingEvents.value.splice(0, pendingEvents.value.length)
  try {
    applyProctorState(await reportInterviewEvents(sessionId.value, batch))
  } catch (error) {
    // 失败的回放：丢在网络抖动里的那几条，正是让违规计数偏低的原因
    pendingEvents.value.unshift(...batch)
    if (pendingEvents.value.length > 200) {
      pendingEvents.value.splice(0, pendingEvents.value.length - 200)
    }
    if (!silent && !flushTimer) {
      flushTimer = setTimeout(() => flushEvents(true), 8000)
    }
  }
}

function applyProctorState(state) {
  if (!state) {
    return
  }
  violation.value = {
    total: state.violationCount ?? 0,
    blur: state.blurCount ?? 0,
    copy: state.copyCount ?? 0,
    paste: state.pasteCount ?? 0,
    fullscreenExit: state.fullscreenExitCount ?? 0
  }
  if (state.ended) {
    forceFinish()
  } else if (state.reachedLimit) {
    // 阈値到了但服务端没强制结束（enforceLimit=false）时，至少要让候选人知道在被记
    ElMessage.warning(`已记录 ${state.violationCount} 次违规`)
  }
}

function onVisibilityChange() {
  if (document.visibilityState !== 'hidden') {
    return
  }
  pushEvent('visibility-hidden', '切到其他标签页或最小化')
  // 切走的这一刻是最后一批记录的机会：pagehide 不一定来，visibilitychange 一定来
  flushEvents(true)
}

function onWindowBlur() {
  // 切标签页会连着给 blur 与 visibility-hidden，只留后者会重复计一次；
  // 延迟判定：250ms 后仍未聚焦且页面还可见，才是切到别的程序/窗口
  clearTimeout(blurProbeTimer)
  blurProbeTimer = setTimeout(() => {
    if (!document.hasFocus() && document.visibilityState === 'visible') {
      pushEvent('blur', '窗口失焦')
    }
  }, 250)
}

function clipboardSummary(event, action) {
  const text = event.clipboardData?.getData('text') || ''
  return `${action} ${text.length} 字符`
}

function onCopy(event) {
  pushEvent('copy', clipboardSummary(event, '复制'))
}

function onCut(event) {
  pushEvent('cut', clipboardSummary(event, '剪切'))
}

function onPaste(event) {
  pushEvent('paste', clipboardSummary(event, '粘贴'))
}

function onContextMenu() {
  // 只记录不拦截：右键也是合法的系统菜单入口，禁掉反而干扰正常输入
  pushEvent('contextmenu', '打开右键菜单')
}

function onFullscreenChange() {
  isFullscreen.value = !!document.fullscreenElement
  if (!isFullscreen.value) {
    pushEvent('fullscreen-exit', '退出全屏监考')
  }
}

function onPageHide() {
  if (!sessionId.value || finished.value) {
    return
  }
  sessionStorage.setItem(LEFTOVER_KEY, String(sessionId.value))
  // 只带走事件不下结论：刷新还是关页要等下次加载才分得出
  interviewLeaveBeacon(sessionId.value, pendingEvents.value.splice(0, pendingEvents.value.length))
}

/** 按配置只挂需要的那几个：不监控的项连监都省，也不会弹无意义的警告 */
function attachProctor() {
  if (!proctor.value.enabled) {
    return
  }
  if (proctor.value.watchVisibilityHidden) {
    document.addEventListener('visibilitychange', onVisibilityChange)
  }
  if (proctor.value.watchBlur) {
    window.addEventListener('blur', onWindowBlur)
  }
  if (proctor.value.watchCopy) {
    document.addEventListener('copy', onCopy)
  }
  if (proctor.value.watchCut) {
    document.addEventListener('cut', onCut)
  }
  if (proctor.value.watchPaste) {
    document.addEventListener('paste', onPaste)
  }
  if (proctor.value.watchContextmenu) {
    document.addEventListener('contextmenu', onContextMenu)
  }
  if (proctor.value.watchFullscreenExit) {
    document.addEventListener('fullscreenchange', onFullscreenChange)
  }
  // 卸载补发与监考开关无关：只要可能有积压事件就得挂
  window.addEventListener('pagehide', onPageHide)
}

function detachProctor() {
  if (flushTimer) {
    clearTimeout(flushTimer)
    flushTimer = null
  }
  if (blurProbeTimer) {
    clearTimeout(blurProbeTimer)
    blurProbeTimer = null
  }
  document.removeEventListener('visibilitychange', onVisibilityChange)
  window.removeEventListener('blur', onWindowBlur)
  document.removeEventListener('copy', onCopy)
  document.removeEventListener('cut', onCut)
  document.removeEventListener('paste', onPaste)
  document.removeEventListener('contextmenu', onContextMenu)
  document.removeEventListener('fullscreenchange', onFullscreenChange)
  window.removeEventListener('pagehide', onPageHide)
}

async function toggleFullscreen() {
  try {
    if (document.fullscreenElement) {
      await document.exitFullscreen()
    } else {
      await document.documentElement.requestFullscreen()
      ElMessage.info('已进入全屏监考，中途退出会被记录')
    }
  } catch {
    ElMessage.warning('浏览器拒绝了全屏请求，切屏仍会被记录')
  }
}

/* ==================== 电话面试（免提环路） ==================== */
/**
 * 半双工状态机挂在本页，CallPanel 只做展示与事件上抛：
 *   listening --VAD 断句--> thinking（ASR + /chat SSE）--> speaking（朗读）--onEnd--> listening
 * v1 不做 barge-in（自动打断）：朗读期间不收麦，要打断点手动按钮。
 * callToken 用于挂断/最小化后作废所有在途异步链，防迟到的回调
 * 把已结束的通话复活。
 */
const callVisible = ref(false)
const callPhase = ref('connecting')
const callMuted = ref(false)
const callDuration = ref('00:00')
const callEngine = ref('system')
const ttsSysAvailable = ref(true)
/** 通话形态：voice=语音（默认），video=在语音基础上开摄像头本地预览 + AI 数字人出镜 */
const callMode = ref('voice')
let callMic = null
let callVad = null
let callTimer = null
let callStartedAt = 0
let callToken = 0

/** 通话中正在说的草稿（逐段转写累加，停顿 5 秒后整段送出） */
const callDraft = ref('')

/** 字幕给全量并带问题序号：ai 每出一题计一号，我的回答/正在说的草稿都归属当前这题 */
const callCaptions = computed(() => {
  const list = []
  let no = 0
  for (const item of messages.value) {
    if (item.role === 'error') {
      continue
    }
    if (item.role === 'ai') {
      no += 1
      list.push({ role: 'ai', content: item.content, no })
    } else {
      list.push({ role: 'user', content: item.content, no })
    }
  }
  if (callDraft.value) {
    list.push({ role: 'user', content: callDraft.value, draft: true, no })
  }
  return list
})

const speechCtl = createSpeech({
  engine: loadEngine(),
  onEnd: () => resumeAfterSpeech(),
  onError: (error) => {
    ElMessage.error(error?.message || '播报失败')
    resumeAfterSpeech()
  }
})

/**
 * 传给 CallPanel → AiAvatar 的神经音色 AnalyserNode：
 * 只在「播报中 + 神经音色」时取（speak 同步置起 speakingFlag，此时拿得到），
 * 系统音色/非播报拿 null，AiAvatar 自动回退按 phase 的口型动画。
 * 依 callPhase/callEngine 重算，而非轮询。
 */
const callAnalyser = computed(() => {
  if (callPhase.value === 'speaking' && callEngine.value === 'remote') {
    return speechCtl.getAnalyser()
  }
  return null
})

function formatDuration(ms) {
  const total = Math.floor(ms / 1000)
  const h = Math.floor(total / 3600)
  const m = Math.floor((total % 3600) / 60)
  const s = total % 60
  const p = (n) => String(n).padStart(2, '0')
  return h > 0 ? `${h}:${p(m)}:${p(s)}` : `${p(m)}:${p(s)}`
}

function resumeAfterSpeech() {
  if (!callVisible.value || finished.value || streaming.value) {
    return
  }
  if (callMuted.value) {
    callPhase.value = 'muted'
    return
  }
  callListening()
}

function stopCallMic() {
  if (callVad) {
    callVad.abort()
    callVad = null
  }
  if (callMic) {
    callMic.stop()
    callMic = null
  }
}

/** 只在 listening 态开麦 + VAD；断句不关麦不送出，转写进草稿实时显示，静满 5 秒才整段送出 */
async function callListening() {
  if (!callVisible.value || finished.value || callMic || callMuted.value) {
    return
  }
  callPhase.value = 'listening'
  const token = callToken
  try {
    const mic = await createMicSource({
      onFrame: (frame, rate) => {
        if (callVad && callPhase.value === 'listening') {
          callVad.feed(frame, rate)
        }
      }
    })
    if (token !== callToken || !callVisible.value || callMuted.value) {
      mic.stop() // 权限弹窗磨蹭期间状态已变，开好的轨道当场关掉
      return
    }
    callMic = mic
  } catch {
    ElMessage.error('无法访问麦克风，请检查浏览器权限，或改用文字回答')
    closeCall()
    return
  }
  callVad = createEnergyVad({
    onSegment: (segment) => onCallSegment(segment, token)
  })
}

/** 送答前的静默等待：最后一段转写完再等这么久没新语音，就把草稿整段送出 */
const CALL_SEND_SILENCE_MS = 5000
let callChunkQueue = []
let callChunkBusy = false
let callSilenceTimer = null

function onCallSegment(segment, token) {
  if (token !== callToken || !callVisible.value || callPhase.value !== 'listening') {
    return
  }
  // 不再断句即送：每段只转写进草稿，麦继续开着让用户把话说完
  callChunkQueue.push(segment)
  armCallSilence(token)
  pumpCallChunks(token)
}

/** 段转写串行消费：并发回包会把说话顺序打乱 */
function pumpCallChunks(token) {
  if (callChunkBusy || callChunkQueue.length === 0) {
    return
  }
  callChunkBusy = true
  const segment = callChunkQueue.shift()
  beginQuotaCall()
  transcribeAudio(encodeWav16k([segment.samples], segment.sampleRate), 'realtime')
    .then((text) => {
      if (token !== callToken || !callVisible.value) {
        return
      }
      const piece = (text || '').trim()
      if (piece) {
        // 上一段没落标点时补个逗号：ASR 分段结果直接拼接会糊成一串
        const glue = callDraft.value && !/[，。？！、；：?!,.;:]$/.test(callDraft.value) ? '，' : ''
        callDraft.value += glue + piece
        armCallSilence(token) // 新文字落地才重新起 5 秒表
      }
    })
    .catch(() => {
      if (token !== callToken || !callVisible.value) {
        return
      }
      ElMessage.warning('有段话没转写成功，可继续说，或停顿几秒先送出已说部分')
    })
    .finally(() => {
      endQuotaCall()
      callChunkBusy = false
      pumpCallChunks(token)
    })
}

function armCallSilence(token) {
  if (callSilenceTimer) {
    clearTimeout(callSilenceTimer)
  }
  callSilenceTimer = setTimeout(() => tryFinalizeCallAnswer(token), CALL_SEND_SILENCE_MS)
}

/** 静满 5 秒：把累积草稿当一次完整回答送出；还在说/还在转写就顺延 */
function tryFinalizeCallAnswer(token) {
  callSilenceTimer = null
  if (token !== callToken || !callVisible.value || callMuted.value) {
    return
  }
  if (callChunkBusy || callChunkQueue.length > 0 || (callVad && callVad.speaking)) {
    armCallSilence(token)
    return
  }
  const answer = callDraft.value.trim()
  if (!answer) {
    return
  }
  callDraft.value = '' // 先清草稿：send 会把同文本作为正式用户气泡入列，不双显
  runCallRound(() => send(answer, 'realtime'), token)
}

/** 一轮完整通话：thinking → send（SSE）→ speaking（朗读 onEnd 自动回 listening） */
async function runCallRound(task, token) {
  stopCallMic()
  callPhase.value = 'thinking'
  const answer = await task()
  if (token !== callToken || !callVisible.value || finished.value) {
    return
  }
  if (answer) {
    callPhase.value = 'speaking'
    speechCtl.speak(answer)
  } else {
    resumeAfterSpeech()
  }
}

function onCallVisibility() {
  if (document.visibilityState !== 'hidden' || !callVisible.value) {
    return
  }
  // 桌面端（宽屏浏览器 / Electron 壳）切标签页、最小化、切虚拟桌面时，麦克风采集与 TTS 朗读
  // 仍在正常工作，不该因此把通话和整场面试结束掉——这正是「切走再回来掉回主界面」的根因。
  // 只有手机（窄屏移动浏览器）切后台才真的断麦断播，按收尾处理（监考逻辑不经这里，一行没动）。
  if (!isNarrowViewport()) {
    return
  }
  const hadSession = !!sessionId.value && !finished.value
  closeCall()
  if (hadSession) {
    closeSession('close')
  }
}

function onCallBackKey() {
  // 返回键/左滑 = 退出通话回文字页（会话不断）；浮层内的「文字模式」不走到这里，它不退出通话
  if (callVisible.value) {
    closeCall()
  }
}

async function openCall(video = false) {
  if (!audioAvailable.value || callVisible.value) {
    return
  }
  if (aiQuota.callInsufficientFor(video)) {
    ElMessage.warning(aiQuota.insufficientTip)
    goRecharge()
    return
  }
  // 服务端先按余额推导最长通话时长并记开始：余额不够一分钟拒 10010，这里拦下不进入通话
  let view = null
  try {
    view = await startRealtime(video ? 'video' : 'voice')
  } catch (err) {
    ElMessage.error(err?.message || '积分余额不足，无法开始通话，请先充值')
    syncQuota(true)
    return
  }
  if (view) {
    applyRealtime(view)
  }
  beginCallQuota()
  callMode.value = video ? 'video' : 'voice'
  ttsSysAvailable.value = canSystemSpeak()
  callEngine.value = loadEngine()
  if (callEngine.value === 'system' && !ttsSysAvailable.value) {
    callEngine.value = 'remote' // 个别国产壳没有中文音色，自动回退神经音色
  }
  speechCtl.setEngine(callEngine.value)
  callVisible.value = true
  callMuted.value = false
  callPhase.value = 'connecting'
  callStartedAt = Date.now()
  callDuration.value = '00:00'
  callTimer = setInterval(() => {
    callDuration.value = formatDuration(Date.now() - callStartedAt)
  }, 1000)
  document.addEventListener('visibilitychange', onCallVisibility)
  window.addEventListener('popstate', onCallBackKey)
  window.addEventListener('hashchange', onCallBackKey)

  const token = ++callToken
  if (!started.value) {
    // 还没开场：面试官先出第一题并朗读（复用主管线的空历史语义）
    await runCallRound(() => send('', 'realtime'), token)
    return
  }
  const last = messages.value[messages.value.length - 1]
  if (last && last.role === 'ai' && last.content) {
    // 屏幕上是没答的题：进入时先朗读一遍，让候选人知道在答哪一题
    callPhase.value = 'speaking'
    speechCtl.speak(last.content)
  } else {
    callListening()
  }
}

function closeCall() {
  if (!callVisible.value) {
    return
  }
  callToken += 1 // 在途异步链全部作废
  if (callTimer) {
    clearInterval(callTimer)
    callTimer = null
  }
  speechCtl.stop()
  stopCallMic()
  callVisible.value = false
  callMuted.value = false
  callPhase.value = 'connecting'
  callMode.value = 'voice'
  // 在途的分段转写与 5 秒送答定时器一并作废
  if (callSilenceTimer) {
    clearTimeout(callSilenceTimer)
    callSilenceTimer = null
  }
  callChunkQueue = []
  callChunkBusy = false
  callDraft.value = ''
  document.removeEventListener('visibilitychange', onCallVisibility)
  window.removeEventListener('popstate', onCallBackKey)
  window.removeEventListener('hashchange', onCallBackKey)
  // 收尾实时通话：服务端按墙钟入账本通时长，停本地心跳并用回包对齐倒计时
  endCallQuota()
  stopRealtime()
    .then((v) => v && applyRealtime(v))
    .catch(() => { /* 收尾失败交服务端兜底（下次 start 会先结算遗留） */ })
}

/**
 * 三态无缝切换（不重进通话、不断会话）：
 *   text → 收起浮层回文字页（closeCall 会结算实时时长，面试历史保留）；
 *   voice / video → 只切形态，语音环路继续跑；video 的摄像头由 CallPanel 自管。
 */
function switchCallMode(mode) {
  if (mode === 'text') {
    closeCall()
    return
  }
  if (mode === 'video' && aiQuota.videoInsufficient.value) {
    ElMessage.warning(aiQuota.insufficientTip)
    return
  }
  callMode.value = mode
}

/** 摄像头开启失败（权限拒绝/无设备）：CallPanel 内部已回退语音态，这里只补一句提示 */
function onCameraError() {
  callMode.value = 'voice'
  ElMessage.warning('无法访问摄像头，已切回语音面试')
}

function toggleCallMute() {
  callMuted.value = !callMuted.value
  if (callMuted.value) {
    stopCallMic()
    if (callPhase.value === 'listening') {
      callPhase.value = 'muted'
    }
  } else if (callPhase.value === 'muted') {
    callListening()
  }
}

function interruptCall() {
  if (callPhase.value !== 'speaking') {
    return
  }
  speechCtl.stop() // stop 不触发 onEnd，这里手动回收听
  resumeAfterSpeech()
}

function hangupCall() {
  closeCall()
  if (started.value && !finished.value) {
    // 挂断 = 既有收尾流程：让面试官出总结并关会话
    finish()
  }
}

function switchCallEngine(engine) {
  if (engine === callEngine.value) {
    return
  }
  if (engine === 'system' && !canSystemSpeak()) {
    ElMessage.warning('浏览器没有可用的中文音色，请用神经音色')
    return
  }
  callEngine.value = engine
  saveEngine(engine)
  speechCtl.setEngine(engine)
}

// 面试被结束（强制/总结收尾）→ 通话环路必须跟着下台
watch(finished, (ended) => {
  if (ended && callVisible.value) {
    closeCall()
  }
})

// 本通可通话时长归零（服务端推导上限 + 本地心跳推出来的）：通话中自动挂断并提示，不能让用户以为还在说
watch(() => aiQuota.callExhausted.value, (out) => {
  if (out && callVisible.value) {
    ElMessage.warning('本通可通话时长已用尽，正在挂断结算')
    closeCall()
  }
})

function scrollToBottom() {
  nextTick(() => {
    if (listEl.value) {
      listEl.value.scrollTop = listEl.value.scrollHeight
    }
  })
}
</script>

<style scoped>
.interview {
  display: flex;
  flex-direction: column;
  height: 100%;
  background: var(--im-bg);
}

.interview__header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex: none;
  padding: 12px 20px;
  background: #ffffff;
  border-bottom: 1px solid var(--im-border, #e4e7ed);
}

.interview__title {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 16px;
  font-weight: 600;
  color: #303133;
}

.interview__meta {
  display: flex;
  align-items: center;
  flex-wrap: wrap; /* 窄屏下开关/按钮/计数自然换行，不再挤成一团溢出 */
  gap: 8px 12px;
  font-size: 12px;
  color: #909399;
}

.interview__warn {
  color: #e6a23c;
}

/* 头部两组信息之间的分隔，避免「知识库 …」与「违规 …」黏成一行 */
.interview__meta-sep {
  color: var(--im-border, #dcdfe6);
}

.interview__body {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  padding: 20px;
}

.interview__empty {
  max-width: 460px;
  margin: 8vh auto 0;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 10px;
  text-align: center;
}

.interview__empty-title {
  margin: 0;
  font-size: 18px;
  font-weight: 600;
  color: #303133;
}

.interview__empty-desc {
  margin: 0 0 8px;
  font-size: 13px;
  line-height: 1.7;
  color: #909399;
}

/* 监考告知：开面前就把「记什么、记到多少次会结束」写在脸上 */
.interview__notice {
  max-width: 420px;
  margin: 0;
  padding: 8px 12px;
  border-radius: 6px;
  background: #fdf6ec;
  border: 1px solid #faecd8;
  font-size: 12px;
  line-height: 1.6;
  color: #b88230;
  text-align: left;
}

.interview__row {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  margin-bottom: 16px;
}

.interview__row--user {
  justify-content: flex-end;
}

.interview__row--error {
  justify-content: center;
}

.interview__avatar {
  flex: none;
  display: flex;
  align-items: center;
  justify-content: center;
  width: 34px;
  height: 34px;
  border-radius: 6px;
  color: #ffffff;
}

.interview__avatar--ai {
  background: var(--im-primary, #409eff);
}

.interview__avatar--user {
  background: #909399;
}

.interview__bubble {
  max-width: min(680px, 78%);
  padding: 10px 14px;
  border-radius: 8px;
  background: #ffffff;
  border: 1px solid var(--im-border, #e4e7ed);
  font-size: 14px;
  line-height: 1.7;
  color: #303133;
}

.interview__row--user .interview__bubble {
  background: var(--im-primary, #409eff);
  border-color: transparent;
  color: #ffffff;
}

.interview__bubble--error {
  background: #fef0f0;
  border-color: #fde2e2;
  color: #f56c6c;
  font-size: 13px;
}

/* AI 输出保留换行与缩进；不做 Markdown 渲染，纯文本展示即可读 */
.interview__text {
  white-space: pre-wrap;
  word-break: break-word;
}

.interview__cursor {
  animation: interview-blink 1s step-start infinite;
  color: var(--im-primary, #409eff);
}

@keyframes interview-blink {
  50% {
    opacity: 0;
  }
}

.interview__footer {
  flex: none;
  display: flex;
  align-items: flex-end;
  gap: 10px;
  padding: 12px 20px;
  background: #ffffff;
  border-top: 1px solid var(--im-border, #e4e7ed);
}

.interview__footer .el-textarea {
  flex: 1;
}

/* 语音按钮与自动发送开关同一列摆放，不抢输入框宽度 */
.interview__footer-side {
  flex: none;
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: 2px;
}

.interview__autosend {
  height: auto;
  font-weight: 400;
}

.interview__autosend :deep(.el-checkbox__label) {
  font-size: 12px;
  color: #909399;
}

/* 窄屏：头部收纳成两行、页脚换成微信式两层（第一行输入+发送，第二行整宽按住说话） */
@media (max-width: 768px) {
  .interview__header {
    flex-direction: column;
    align-items: flex-start;
    gap: 6px;
    padding: 10px 12px;
  }

  /* 知识库文件/片段计数是桌面调试信息，手机上只保留告警，减少杂乱 */
  .interview__meta-info {
    display: none;
  }

  .interview__body {
    padding: 12px;
  }

  .interview__bubble {
    max-width: 86%;
  }

  .interview__footer {
    flex-wrap: wrap;
    gap: 8px;
    padding: 10px 12px calc(10px + env(safe-area-inset-bottom));
  }

  .interview__footer .el-textarea {
    flex: 1 1 auto;
    min-width: 0;
  }

  /* 语音条整宽放第二行，「转完即发」靠右；order 保证 DOM 里的发送按钮留在第一行 */
  .interview__footer-side {
    order: 3;
    flex: 1 1 100%;
    flex-direction: row;
    align-items: center;
    justify-content: space-between;
    gap: 10px;
  }

  .interview__footer-side .voice-bar {
    flex: 1;
    justify-content: center;
  }
}
</style>
