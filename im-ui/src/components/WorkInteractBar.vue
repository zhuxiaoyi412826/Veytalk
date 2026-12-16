<script setup>
/**
 * 全板块互动按钮条（V1.0.21）：收藏 / 点赞 / 评论入口，五个板块共用。
 *
 * board + id 定位目标，挂载后静默拉一次互动态（GET /status 单条复用批量端点）；
 * toggle 乐观更新——收藏/点赞是轻量写，失败再回滚并交给 request.js 弹提示。
 * 评论按钮只 emit('comment')，弹层归父组件管（WorkCommentDialog 一处挂一份，避免每卡片一个）。
 */
import { onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { fetchInteractStatus, toggleFavorite, toggleLike } from '@/api/interaction'

const props = defineProps({
  /** video/image/music/article/novel/novel_book */
  board: { type: String, required: true },
  /** 目标作品 ID */
  id: { type: [String, Number], required: true },
  /** 是否显示评论按钮 */
  showComment: { type: Boolean, default: true },
  /** 点赞按钮文案（小说书壳用「推荐」口径） */
  likeLabel: { type: String, default: '点赞' },
  compact: { type: Boolean, default: false }
})

const emit = defineEmits(['comment'])

const favorited = ref(false)
const liked = ref(false)
const likeCount = ref(0)
const busy = ref(false)

async function load() {
  if (!props.id) return
  try {
    const map = await fetchInteractStatus(props.board, [props.id])
    const st = map?.[String(props.id)] || map?.[props.id]
    if (st) {
      favorited.value = !!st.favorited
      liked.value = !!st.liked
      likeCount.value = st.likeCount || 0
    }
  } catch {
    // silent 接口：拉不到就按未互动渲染，点了再报错
  }
}

async function onFavorite() {
  if (busy.value) return
  busy.value = true
  const before = favorited.value
  favorited.value = !before
  try {
    favorited.value = await toggleFavorite(props.board, props.id)
    ElMessage.success(favorited.value ? '已收藏' : '已取消收藏')
  } catch {
    favorited.value = before
  } finally {
    busy.value = false
  }
}

async function onLike() {
  if (busy.value) return
  busy.value = true
  const before = liked.value
  // 乐观 ±1；以后端返回的布尔为准，不一致（含请求失败）时把计数补回去
  liked.value = !before
  likeCount.value = Math.max(0, likeCount.value + (before ? -1 : 1))
  try {
    const now = await toggleLike(props.board, props.id)
    if (now !== liked.value) {
      liked.value = now
      likeCount.value = Math.max(0, likeCount.value + (now ? 1 : -1))
    }
  } catch {
    liked.value = before
    likeCount.value = Math.max(0, likeCount.value + (before ? 1 : -1))
  } finally {
    busy.value = false
  }
}

onMounted(load)
defineExpose({ refresh: load })
</script>

<template>
  <span class="interact-bar" :class="{ 'interact-bar--compact': compact }">
    <span
      class="interact-btn"
      :class="{ 'is-on': favorited }"
      :title="favorited ? '取消收藏' : '收藏'"
      @click.stop.prevent="onFavorite"
    >{{ favorited ? '★' : '☆' }}<template v-if="!compact">{{ favorited ? '已收藏' : '收藏' }}</template></span>
    <span
      class="interact-btn"
      :class="{ 'is-on': liked }"
      :title="liked ? `取消${likeLabel}` : likeLabel"
      @click.stop.prevent="onLike"
    >👍 {{ likeCount }}</span>
    <span v-if="showComment" class="interact-btn" :title="'评论'" @click.stop.prevent="emit('comment')">💬</span>
  </span>
</template>

<style scoped>
.interact-bar {
  display: inline-flex;
  align-items: center;
  gap: 10px;
  font-size: 12px;
  color: var(--im-text-secondary, #8a8f99);
  user-select: none;
}
.interact-bar--compact {
  gap: 6px;
}
.interact-btn {
  cursor: pointer;
  white-space: nowrap;
}
.interact-btn:hover {
  color: var(--im-primary, #4b7bec);
}
.interact-btn.is-on {
  color: #f5a623;
}
.interact-btn.is-on:hover {
  color: #f5a623;
}
</style>
