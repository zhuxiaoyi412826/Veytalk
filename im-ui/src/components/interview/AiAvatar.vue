<template>
  <canvas ref="canvasEl" class="ai-avatar" aria-label="AI 面试官形象"></canvas>
</template>

<script setup>
import { onBeforeUnmount, onMounted, ref, watch } from 'vue'

/**
 * AI 面试官「数字人」：纯 Canvas 绘制的口型动画头像，零依赖零后端改造。
 *
 * 两档驱动，与 speech.js 的双引擎同构：
 *   · 神经音色（remote）：父件把播放中 <audio> 的 AnalyserNode 递进来，
 *     每帧取时域波形 RMS 作为 mouthOpen，嘴型跟真声音动；
 *   · 系统音色（system）：speechSynthesis 拿不到音频流，按 phase 回退
 *     ——speaking 用「说话中」的节律伪随机开合，listening 呼吸微光。
 * 不接付费数字人服务；厂商级逼真数字人（阿里云数字人/硅基智能）是后续
 * 可插拔升级点：届时只需换掉这里的绘制层，对外 props 不变。
 */
defineOptions({ name: 'AiAvatar' })

const props = defineProps({
  /** 通话状态机：connecting/listening/thinking/speaking/muted */
  phase: { type: String, default: 'listening' },
  /** 神经音色播放中的 AnalyserNode（时域），null 表示走 phase 回退动画 */
  analyser: { type: Object, default: null }
})

const canvasEl = ref(null)
let rafId = 0
let smooth = 0 // 口型一阶平滑，防逐帧抖动像抽搐
let fakeTick = 0 // phase 回退动画的相位累加器

/* ---------- 画风常量（dpr 缩放后使用） ---------- */
const FACE_TOP = 0.06
const FACE_SIZE = 0.88

function drawFace(ctx, size, level, t) {
  const cx = size / 2
  const faceR = (size * FACE_SIZE) / 2
  const cy = size * FACE_TOP + faceR

  ctx.clearRect(0, 0, size, size)

  // 外圈状态光晕：speaking 亮蓝、listening 呼吸青、其余静灰
  const glow = level * 0.55 + (props.phase === 'listening' ? 0.12 + 0.08 * Math.sin(t / 620) : 0.05)
  const ring = ctx.createRadialGradient(cx, cy, faceR * 0.85, cx, cy, faceR * 1.22)
  ring.addColorStop(0, `rgba(96, 165, 250, ${Math.min(0.55, glow)})`)
  ring.addColorStop(1, 'rgba(96, 165, 250, 0)')
  ctx.fillStyle = ring
  ctx.beginPath()
  ctx.arc(cx, cy, faceR * 1.22, 0, Math.PI * 2)
  ctx.fill()

  // 脸部底盘
  const face = ctx.createLinearGradient(cx, cy - faceR, cx, cy + faceR)
  face.addColorStop(0, '#3b4c63')
  face.addColorStop(1, '#232f3f')
  ctx.fillStyle = face
  ctx.beginPath()
  ctx.arc(cx, cy, faceR, 0, Math.PI * 2)
  ctx.fill()
  ctx.strokeStyle = 'rgba(147, 197, 253, 0.35)'
  ctx.lineWidth = Math.max(1.5, size * 0.008)
  ctx.stroke()

  // 眼睛：speaking/thinking 时偶尔眨一下（正弦周期里挑一段窄谷模拟）
  const blink = Math.sin(t / 3400) > 0.985 ? 0.15 : 1
  const eyeY = cy - faceR * 0.18
  const eyeDx = faceR * 0.34
  const eyeR = faceR * 0.09
  ctx.fillStyle = '#cfe3ff'
  for (const dir of [-1, 1]) {
    ctx.beginPath()
    ctx.ellipse(cx + dir * eyeDx, eyeY, eyeR, eyeR * blink, 0, 0, Math.PI * 2)
    ctx.fill()
  }

  // 嘴：level(0~1) 控制开合的圆角长条，闭合时是一条微笑弧线
  const mouthW = faceR * 0.62
  const mouthH = Math.max(size * 0.008, faceR * (0.06 + 0.34 * level))
  const mouthY = cy + faceR * 0.36
  ctx.fillStyle = '#9ecbff'
  ctx.beginPath()
  if (level < 0.08) {
    // 静音：微笑弧线（两段弧围出的窄月牙）
    ctx.moveTo(cx - mouthW / 2, mouthY)
    ctx.quadraticCurveTo(cx, mouthY + faceR * 0.1, cx + mouthW / 2, mouthY)
    ctx.quadraticCurveTo(cx, mouthY + faceR * 0.02, cx - mouthW / 2, mouthY)
  } else {
    ctx.ellipse(cx, mouthY, mouthW / 2, mouthH / 2, 0, 0, Math.PI * 2)
  }
  ctx.fill()
}

/** 神经音色：从 AnalyserNode 取时域 RMS，映射到 0~1 口型幅度 */
function readLevel(analyser) {
  const buf = new Uint8Array(analyser.fftSize)
  analyser.getByteTimeDomainData(buf)
  let sum = 0
  for (let i = 0; i < buf.length; i += 1) {
    const d = (buf[i] - 128) / 128
    sum += d * d
  }
  const rms = Math.sqrt(sum / buf.length)
  // 语音 RMS 常态 <0.3，放大一档再截断，让口型肉眼可辨
  return Math.min(1, rms * 3.2)
}

/** 系统音色回退：按节律伪随机开合（两个不同频正弦相乘，避免机械的等宽呼吸） */
function fakeLevel(t) {
  const a = Math.sin(t / 130) * 0.5 + 0.5
  const b = Math.sin(t / 311 + 1.7) * 0.5 + 0.5
  return Math.min(1, a * 0.7 + a * b * 0.5)
}

function frame(ts) {
  const canvas = canvasEl.value
  if (!canvas) {
    return
  }
  const size = canvas.clientWidth
  if (size > 0) {
    const dpr = Math.min(2, window.devicePixelRatio || 1)
    const px = Math.round(size * dpr)
    if (canvas.width !== px) {
      canvas.width = px
      canvas.height = px
    }
    const ctx = canvas.getContext('2d')
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0)

    let target = 0
    if (props.phase === 'speaking') {
      if (props.analyser) {
        target = readLevel(props.analyser)
      } else {
        target = fakeLevel(ts)
      }
    }
    // 开快合慢：起音跟得上，收尾不突兀
    smooth += (target - smooth) * (target > smooth ? 0.45 : 0.18)
    drawFace(ctx, size, smooth, ts + fakeTick)
  }
  rafId = requestAnimationFrame(frame)
}

onMounted(() => {
  rafId = requestAnimationFrame(frame)
})

onBeforeUnmount(() => {
  cancelAnimationFrame(rafId)
})

// 说话中 RMS 恒 0 的极端情况（analyser 接早了）不该让嘴冻成一条线，切回 phase 动画重开一帧
watch(() => props.analyser, () => {
  smooth = 0
  fakeTick = performance.now()
})
</script>

<style scoped>
.ai-avatar {
  width: 100%;
  height: 100%;
  display: block;
}
</style>
