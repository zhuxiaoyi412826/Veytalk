<template>
  <div
    class="debug-log"
    :class="{ 'debug-log--collapsed': collapsed }"
    :style="{ top: posTop + 'px', right: posRight + 'px' }"
  >
    <!-- 标题栏：可拖拽；右上角浮层，关闭时导出日志文件并复制到剪贴板 -->
    <div class="debug-log__header" @mousedown="startDrag">
      <span class="debug-log__title">调试日志 ({{ buffer.length }})</span>
      <button type="button" class="debug-log__btn" @click="collapsed = !collapsed">
        {{ collapsed ? '▼' : '▲' }}
      </button>
      <button type="button" class="debug-log__btn" @click="buffer = []">清</button>
      <button type="button" class="debug-log__btn debug-log__btn--close" title="关闭（导出日志并复制到剪贴板）" @click="closeAndExport">×</button>
    </div>
    <!-- 日志列表 -->
    <div v-show="!collapsed" ref="listRef" class="debug-log__list im-scroll">
      <div v-for="(entry, i) in buffer" :key="i" class="debug-log__entry">
        <span class="debug-log__time">{{ formatTime(entry.timestamp) }}</span>
        <span class="debug-log__level" :class="'debug-log__level--' + entry.level">{{ entry.level }}</span>
        <span class="debug-log__msg">{{ entry.message }}</span>
      </div>
    </div>
  </div>
</template>

<script setup>
import { ref, onMounted, onUnmounted, nextTick } from 'vue'
import { ElMessage } from 'element-plus'
import { onLog } from '@/utils/logger'

const MAX_BUFFER = 2000

const emit = defineEmits(['close'])

const buffer = ref([])
const collapsed = ref(false)
const listRef = ref(null)

// 位置（右上角，可被鼠标拖到任意处）
const posTop = ref(16)
const posRight = ref(16)

// 拖拽状态
let dragging = false
let startX = 0
let startY = 0
let startRight = 0
let startTop = 0

function startDrag(e) {
  dragging = true
  startX = e.clientX
  startY = e.clientY
  startRight = posRight.value
  startTop = posTop.value
  document.addEventListener('mousemove', onDrag)
  document.addEventListener('mouseup', stopDrag)
}

function onDrag(e) {
  if (!dragging) return
  posRight.value = Math.max(0, startRight - (e.clientX - startX))
  posTop.value = Math.max(0, startTop + (e.clientY - startY))
}

function stopDrag() {
  dragging = false
  document.removeEventListener('mousemove', onDrag)
  document.removeEventListener('mouseup', stopDrag)
}

/** 把当前缓冲区拼成纯文本（时间 + 级别 + 正文），导出与复制共用 */
function buildText() {
  const head = [
    'IM 桌面端调试日志',
    `导出时间：${new Date().toLocaleString('zh-CN', { hour12: false })}`,
    `共 ${buffer.value.length} 条`,
    '----------------------------------------'
  ]
  const lines = buffer.value.map((e) => {
    const d = new Date(e.timestamp)
    const t = d.toLocaleTimeString('zh-CN', { hour12: false }) + '.' + String(d.getMilliseconds()).padStart(3, '0')
    return `[${t}] [${(e.level || 'debug').toUpperCase()}] ${e.message}`
  })
  return head.join('\n') + '\n' + lines.join('\n') + '\n'
}

/** 复制文本：优先异步剪贴板 API，非安全上下文/被拒时回落 execCommand（Electron file:// 常走这条） */
async function copyText(text) {
  try {
    if (navigator.clipboard && window.isSecureContext) {
      await navigator.clipboard.writeText(text)
      return true
    }
  } catch { /* 落到下面的兑底 */ }
  try {
    const ta = document.createElement('textarea')
    ta.value = text
    ta.style.position = 'fixed'
    ta.style.top = '-9999px'
    ta.style.opacity = '0'
    document.body.appendChild(ta)
    ta.focus()
    ta.select()
    const ok = document.execCommand('copy')
    document.body.removeChild(ta)
    return ok
  } catch {
    return false
  }
}

/** 导出为文件：Blob + a[download]，桌面端会走下载管理（保存对话框或配置的下载目录） */
function downloadText(text) {
  try {
    const d = new Date()
    const stamp = `${d.getFullYear()}${String(d.getMonth() + 1).padStart(2, '0')}${String(d.getDate()).padStart(2, '0')}-${String(d.getHours()).padStart(2, '0')}${String(d.getMinutes()).padStart(2, '0')}${String(d.getSeconds()).padStart(2, '0')}`
    const blob = new Blob([text], { type: 'text/plain;charset=utf-8' })
    const url = URL.createObjectURL(blob)
    const a = document.createElement('a')
    a.href = url
    a.download = `im-debug-log-${stamp}.log`
    document.body.appendChild(a)
    a.click()
    document.body.removeChild(a)
    setTimeout(() => URL.revokeObjectURL(url), 2000)
    return true
  } catch {
    return false
  }
}

/** 关闭浮层：先导出文件 + 复制到剪贴板，再通知父组件收起（debugLog 关掉） */
async function closeAndExport() {
  const had = buffer.value.length > 0
  const text = buildText()
  let copied = false
  let saved = false
  if (had) {
    copied = await copyText(text)
    saved = downloadText(text)
  }
  emit('close')
  if (had) {
    const parts = []
    if (saved) parts.push('导出为文件')
    if (copied) parts.push('复制到剪贴板')
    ElMessage.success(parts.length ? `调试日志已${parts.join('，并')}` : '调试日志已关闭')
  }
}

let unsubscribe = null
onMounted(() => {
  unsubscribe = onLog((entry) => {
    buffer.value.push(entry)
    if (buffer.value.length > MAX_BUFFER) {
      buffer.value.splice(0, buffer.value.length - MAX_BUFFER)
    }
    // 自动滚到底
    nextTick(() => {
      if (listRef.value) {
        listRef.value.scrollTop = listRef.value.scrollHeight
      }
    })
  })
})

onUnmounted(() => {
  if (unsubscribe) unsubscribe()
})

function formatTime(ts) {
  const d = new Date(ts)
  return d.toLocaleTimeString('zh-CN', { hour12: false }) + '.' + String(d.getMilliseconds()).padStart(3, '0')
}
</script>

<style scoped>
.debug-log {
  position: fixed;
  z-index: 99999;
  width: 480px;
  max-width: 90vw;
  background: rgba(24, 24, 24, 0.62);
  backdrop-filter: blur(2px);
  border-radius: 8px;
  box-shadow: 0 4px 24px rgba(0, 0, 0, 0.25);
  font-family: 'JetBrains Mono', 'Fira Code', Consolas, monospace;
  font-size: 11px;
  color: #e0e0e0;
  user-select: text;
}

.debug-log--collapsed {
  width: auto;
}

.debug-log__header {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 6px 10px;
  cursor: move;
  border-bottom: 1px solid rgba(255, 255, 255, 0.1);
}

.debug-log__title {
  flex: 1;
  font-weight: 600;
  white-space: nowrap;
}

.debug-log__btn {
  border: none;
  background: rgba(255, 255, 255, 0.1);
  color: #ccc;
  padding: 2px 8px;
  border-radius: 4px;
  cursor: pointer;
  font-size: 11px;
}

.debug-log__btn:hover {
  background: rgba(255, 255, 255, 0.2);
}

.debug-log__btn--close {
  background: rgba(244, 71, 71, 0.25);
  color: #ffb4b4;
  font-size: 14px;
  line-height: 1;
  padding: 1px 8px;
}

.debug-log__btn--close:hover {
  background: rgba(244, 71, 71, 0.45);
}

.debug-log__list {
  max-height: 260px;
  overflow-y: auto;
  padding: 4px 10px 8px;
}

.debug-log__entry {
  display: flex;
  gap: 6px;
  padding: 2px 0;
  line-height: 1.5;
}

.debug-log__time {
  flex-shrink: 0;
  color: #6a9955;
}

.debug-log__level {
  flex-shrink: 0;
  text-transform: uppercase;
  font-weight: 600;
}

.debug-log__level--debug {
  color: #569cd6;
}

.debug-log__level--warn {
  color: #ce9178;
}

.debug-log__level--error {
  color: #f44747;
}

.debug-log__msg {
  word-break: break-all;
  white-space: pre-wrap;
}
</style>
