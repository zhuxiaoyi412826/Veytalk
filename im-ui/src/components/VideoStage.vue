<template>
  <div class="video-stage" @wheel.passive="onWheel">
    <!-- 满屏画面区：顶栏/底栏都浮在画面上，视频铺满整个视口，抖音网页版同款 -->
    <div class="video-stage__body">
      <!-- 背景层：同一路源 cover 铺满 + 重度模糊，竖屏视频两侧不再是死黑而是内容自身的虚化。
           必须 muted：同一路媒体挂两个元素都不静音就是双份声音 -->
      <video
        ref="bgEl"
        class="video-stage__bg"
        :src="src"
        autoplay
        muted
        playsinline
        preload="auto"
        @seeked="syncBg"
      ></video>

      <!-- 前景层：原比例居中。背景必须 transparent，inset:0 全尺寸的黑底会把模糊层整个盖掉 -->
      <video
        ref="videoEl"
        class="video-stage__video"
        :src="src"
        controls
        autoplay
        playsinline
        preload="auto"
        @canplay="onCanPlay"
        @playing="onPlaying"
        @pause="onPause"
        @ended="onEnded"
        @error="onLoadError"
      ></video>

      <!-- 未开播时的覆盖层：加载/失败/浏览器拦 autoplay 时点这层继续播放，
           不能只靠 play() 被拒后静默吞掉，那就是「点了不播放」的观感来源。
           用户自己按控制条暂停后不再盖回去，免得挡住进度条 -->
      <div v-if="showOverlay" class="video-stage__overlay" @click="onOverlayClick">
        <template v-if="loadFailed">
          <el-icon :size="30"><WarningFilled /></el-icon>
          <span>视频加载失败，点击重试</span>
        </template>
        <template v-else-if="src">
          <el-icon :size="64"><VideoPlay /></el-icon>
        </template>
        <template v-else>
          <el-icon :size="30"><Loading /></el-icon>
          <span>视频加载中…</span>
        </template>
      </div>

      <!-- 右侧操作栏：浮在画面右缘，不参与排版抢宽度 -->
      <aside class="video-stage__rail">
        <button type="button" class="video-stage__rail-btn" :disabled="!canPrev" @click="step(-1)">
          <el-icon :size="22"><ArrowUp /></el-icon>
        </button>
        <span class="video-stage__pos">{{ index + 1 }} / {{ videos.length }}</span>
        <button type="button" class="video-stage__rail-btn" :disabled="!canNext" @click="step(1)">
          <el-icon :size="22"><ArrowDown /></el-icon>
        </button>
      </aside>
    </div>

    <header class="video-stage__bar">
      <button type="button" class="video-stage__back" @click="$emit('close')">
        <el-icon :size="18"><Close /></el-icon>
        <span>返回</span>
      </button>
    </header>

    <footer class="video-stage__info">
      <UserAvatar :src="current.uploaderAvatar" :name="current.uploaderName" :size="40" />
      <div class="video-stage__meta">
        <h3 class="video-stage__title">{{ current.title }}</h3>
        <p class="video-stage__sub">
          <span>@{{ current.uploaderName }}</span>
          <span class="video-stage__dot">·</span>
          <span>{{ fmtDuration(current.duration) }}</span>
          <span class="video-stage__dot">·</span>
          <span>{{ current.playCount || 0 }} 次播放</span>
          <span v-if="current.category" class="video-stage__cat">{{ current.category }}</span>
          <span v-if="current.width && current.height" class="video-stage__res">
            {{ current.width }}×{{ current.height }}
          </span>
        </p>
      </div>
    </footer>
  </div>
</template>

<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { ArrowDown, ArrowUp, Close, Loading, VideoPlay, WarningFilled } from '@element-plus/icons-vue'
import { reportVideoPlay } from '@/api/live'
import { mediaUrl, mediaUrlAsync, mediaForget } from '@/utils/media'
import UserAvatar from '@/components/UserAvatar.vue'

const props = defineProps({
  videos: { type: Array, default: () => [] },
  index: { type: Number, default: 0 }
})
const emit = defineEmits(['update:index', 'close'])

const videoEl = ref(null)
const bgEl = ref(null)
const started = ref(false)
const loadFailed = ref(false)
const handPaused = ref(false)
const showOverlay = computed(() => !started.value && !loadFailed.value && !handPaused.value)
const current = computed(() => props.videos[props.index] || {})
const src = computed(() => (current.value.fileUrl ? mediaUrl(current.value.fileUrl) : ''))
const canPrev = computed(() => props.index > 0)
const canNext = computed(() => props.index < props.videos.length - 1)

function step(delta) {
  const next = props.index + delta
  if (next < 0 || next >= props.videos.length) {
    return
  }
  emit('update:index', next)
}

function fmtDuration(sec) {
  if (!sec || sec <= 0) {
    return '0:00'
  }
  const m = Math.floor(sec / 60)
  const s = sec % 60
  return `${m}:${String(s).padStart(2, '0')}`
}

// 受控地址转 blob 是异步的；mediaUrl 取回失败后会把空串留在缓存里不再自取，
// 这里带次数上限地「清缓存重取」，超过 3 次才落到失败覆盖层，黑屏不该是终点
let retryTimer = null
let retryCount = 0

function scheduleRetry(rawUrl) {
  clearTimeout(retryTimer)
  if (retryCount >= 3) {
    loadFailed.value = true
    return
  }
  retryCount += 1
  retryTimer = setTimeout(() => {
    if (current.value.fileUrl !== rawUrl || mediaUrl(rawUrl)) {
      return
    }
    // 先清掉失败留下的空串缓存，否则 mediaUrlAsync 读回的还是那个空串
    mediaForget(rawUrl)
    mediaUrlAsync(rawUrl).catch(() => {})
  }, 1200 * retryCount)
}

watch(src, (value) => {
  if (value) {
    loadFailed.value = false
    nextTick(() => doPlay())
    if (current.value.id) {
      reportVideoPlay(current.value.id)
    }
  } else if (current.value.fileUrl) {
    scheduleRetry(current.value.fileUrl)
  }
})

// 切换上下条时回到未开播态：否则上一条的播放状态会让新视频少了「点我播放」的兜底
watch(() => current.value.id, () => {
  started.value = false
  loadFailed.value = false
  handPaused.value = false
  retryCount = 0
})

function doPlay() {
  const el = videoEl.value
  if (!el || !src.value) {
    return
  }
  // 已在播就不再重复驱动：快速切片时上一次 play 还在飞，再调会互相中断出 AbortError
  if (!el.paused) {
    return
  }
  handPaused.value = false
  // 播完后再点：进度停在最后一帧（多为黑帧），从头重播，不然观感就是「点了没反应」
  if (el.ended) {
    el.currentTime = 0
  }
  el.play().then(() => {
    started.value = true
  }).catch(() => {
    // NotAllowedError（浏览器拦 autoplay）与 AbortError（快速切片上一次 play 被中断）
    // 都收口到覆盖层，让用户点一下继续，而不是静默停在暂停帧
    started.value = false
  })
}

function onCanPlay() {
  doPlay()
}

function onPlaying() {
  started.value = true
  handPaused.value = false
  const bg = bgEl.value
  if (bg && bg.paused) {
    bg.play().catch(() => {})
  }
}

function onPause() {
  const el = videoEl.value
  if (el && el.ended) {
    // 播完的 pause 由 onEnded 接，不该被当成用户手动暂停
    return
  }
  const bg = bgEl.value
  if (bg) {
    bg.pause()
  }
  // 播过之后用户按控制条暂停：控制条还在，不该再拿覆盖层去挡
  if (started.value) {
    handPaused.value = true
  }
}

function onEnded() {
  started.value = false
  handPaused.value = false
}

// 前景拖进度条后把背景拉回同一时刻；模糊层几帧的漂移看不出来，不必逐秒硬同步
function syncBg() {
  const el = videoEl.value
  const bg = bgEl.value
  if (el && bg) {
    bg.currentTime = el.currentTime
  }
}

function onOverlayClick() {
  if (loadFailed.value) {
    loadFailed.value = false
    retryCount = 0
    const rawUrl = current.value.fileUrl
    if (rawUrl) {
      mediaForget(rawUrl)
      mediaUrlAsync(rawUrl).catch(() => {})
    }
    return
  }
  doPlay()
}

function onLoadError() {
  started.value = false
  loadFailed.value = true
}

let wheelLock = false

function onWheel(event) {
  // 一次滚轮只翻一条：不锁住的话一格滚轮能划过去七八个视频
  if (wheelLock) {
    return
  }
  wheelLock = true
  setTimeout(() => {
    wheelLock = false
  }, 350)
  step(event.deltaY > 0 ? 1 : -1)
}

function onKeydown(event) {
  if (event.key === 'Escape') {
    emit('close')
  } else if (event.key === 'ArrowUp') {
    event.preventDefault()
    step(-1)
  } else if (event.key === 'ArrowDown') {
    event.preventDefault()
    step(1)
  }
}

onMounted(() => {
  window.addEventListener('keydown', onKeydown)
})

onBeforeUnmount(() => {
  window.removeEventListener('keydown', onKeydown)
  clearTimeout(retryTimer)
})
</script>

<style scoped>
.video-stage {
  position: fixed;
  inset: 0;
  z-index: 2600;
  background: #000;
  color: #fff;
}

.video-stage__body {
  position: absolute;
  inset: 0;
}

/* 背景层：同一路源 cover 铺满整屏再模糊提暗，竖屏两侧的黑边由它消化；
   横屏时前景整个盖住它，等于不花额外代价 */
.video-stage__bg {
  position: absolute;
  inset: 0;
  width: 100%;
  height: 100%;
  object-fit: cover;
  filter: blur(26px) brightness(0.5);
  transform: scale(1.15);
  pointer-events: none;
}

.video-stage__video {
  position: relative;
  z-index: 1;
  display: block;
  width: 100%;
  height: 100%;
  object-fit: contain;
  background: transparent;
}

.video-stage__overlay {
  position: absolute;
  inset: 0;
  z-index: 2;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 10px;
  background: rgba(0, 0, 0, 0.22);
  color: rgba(255, 255, 255, 0.88);
  font-size: 14px;
  cursor: pointer;
  user-select: none;
}

.video-stage__rail {
  position: absolute;
  right: 22px;
  top: 50%;
  transform: translateY(-50%);
  z-index: 3;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 10px;
}

.video-stage__rail-btn {
  display: grid;
  place-items: center;
  width: 44px;
  height: 44px;
  border: 0;
  border-radius: 50%;
  background: rgba(255, 255, 255, 0.14);
  color: #fff;
  cursor: pointer;
  transition: background 0.15s;
}

.video-stage__rail-btn:hover:not(:disabled) {
  background: rgba(255, 255, 255, 0.3);
}

.video-stage__rail-btn:disabled {
  opacity: 0.35;
  cursor: not-allowed;
}

.video-stage__pos {
  font-size: 12px;
  color: rgba(255, 255, 255, 0.7);
  text-shadow: 0 1px 3px rgba(0, 0, 0, 0.6);
}

/* 顶栏 / 底栏浮在画面上（抖音式），各垫一层渐变保证白字可读；
   底栏左缘对齐到控制条下方留白处，pointer-events 关掉避免挡住原生控制条 */
.video-stage__bar {
  position: absolute;
  left: 0;
  right: 0;
  top: 0;
  z-index: 4;
  display: flex;
  align-items: center;
  justify-content: flex-end;
  padding: 14px 18px 34px;
  background: linear-gradient(rgba(0, 0, 0, 0.45), transparent);
  pointer-events: none;
}

.video-stage__back {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 6px 12px;
  border: 0;
  border-radius: 20px;
  background: rgba(255, 255, 255, 0.16);
  color: #fff;
  font-size: 14px;
  cursor: pointer;
  transition: background 0.15s;
  pointer-events: auto;
}

.video-stage__back:hover {
  background: rgba(255, 255, 255, 0.3);
}

.video-stage__info {
  position: absolute;
  left: 0;
  bottom: 0;
  z-index: 4;
  display: flex;
  align-items: flex-start;
  gap: 12px;
  width: min(560px, 68%);
  padding: 44px 20px 76px;
  background: linear-gradient(transparent, rgba(0, 0, 0, 0.55));
  pointer-events: none;
}

.video-stage__meta {
  min-width: 0;
}

.video-stage__title {
  margin: 0 0 6px;
  font-size: 16px;
  font-weight: 600;
  line-height: 1.4;
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
  text-shadow: 0 1px 3px rgba(0, 0, 0, 0.7);
}

.video-stage__sub {
  margin: 0;
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  font-size: 13px;
  color: rgba(255, 255, 255, 0.82);
  text-shadow: 0 1px 3px rgba(0, 0, 0, 0.7);
}

.video-stage__dot {
  color: rgba(255, 255, 255, 0.4);
}

.video-stage__cat,
.video-stage__res {
  padding: 2px 8px;
  border-radius: 10px;
  background: rgba(255, 255, 255, 0.14);
  font-size: 12px;
}
</style>
