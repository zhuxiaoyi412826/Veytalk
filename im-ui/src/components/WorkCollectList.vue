<script setup>
/**
 * 「我的收藏」/「浏览历史」通用列表（V1.0.21），各板块「我的」子页签复用。
 *
 * 行数据是互动表的快照（title/coverUrl 收藏时刻定格），点击一律按 board + targetId 定位：
 * novel / novel_book 直接走路由进阅读页/章节页；其余板块 emit('open', item)，由父组件
 * 回对应板块信息流弹层（图集/播放器/文章详情的打开逻辑各板块自己最清楚）。
 */
import { onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Close } from '@element-plus/icons-vue'
import { clearHistory, fetchFavorites, fetchHistory } from '@/api/interaction'
import { mediaUrl } from '@/utils/media'

const props = defineProps({
  /** favorites 收藏 / history 浏览历史 */
  mode: { type: String, required: true },
  /** 板块过滤（video/image/music/article/novel/novel_book）；空 = 全板块 */
  board: { type: String, default: '' }
})

const emit = defineEmits(['open'])

const router = useRouter()
const loading = ref(false)
const rows = ref([])
const query = ref({ current: 1, size: 20, total: 0 })

const BOARD_LABEL = {
  video: '视频',
  image: '图片',
  music: '音乐',
  article: '文章',
  novel: '小说',
  novel_book: '书籍'
}

async function load(reset = false) {
  if (reset) query.value.current = 1
  loading.value = true
  try {
    const params = { current: query.value.current, size: query.value.size }
    if (props.board) params.board = props.board
    const page = props.mode === 'favorites' ? await fetchFavorites(params) : await fetchHistory(params)
    rows.value = page?.records || []
    query.value.total = page?.total || 0
  } catch {
    // request.js 已弹过提示
  } finally {
    loading.value = false
  }
}

function onPage(p) {
  query.value.current = p
  load(false)
}

function onRemoveRow(item) {
  // 收藏行点「取消」就地取消收藏并刷新；历史行走清空（后端没有单删端点，隐私数据少一条不值得开洞）
  emit('remove', item)
}

async function onClear() {
  try {
    await ElMessageBox.confirm('确定清空这些浏览记录吗？清空后不可恢复。', '清空历史', { type: 'warning' })
  } catch {
    return
  }
  try {
    await clearHistory(props.board || undefined)
    ElMessage.success('已清空')
    load(true)
  } catch {
    // request.js 已弹过提示
  }
}

/** 点击行：小说两级直接进路由（阅读页/章节页都吃 targetId），其余交回父组件弹层 */
function onOpen(item) {
  if (item.board === 'novel') {
    router.push(`/novel/read/${item.targetId}`)
    return
  }
  if (item.board === 'novel_book') {
    router.push(`/novel/book/${item.targetId}`)
    return
  }
  emit('open', item)
}

function coverSrc(item) {
  return item.coverUrl ? mediaUrl(item.coverUrl) : ''
}

function fmtTime(t) {
  if (!t) return ''
  return String(t).replace('T', ' ').slice(0, 16)
}

/** 历史里的小说章节行带章内进度，值得展示；收藏行恒 0 不显示 */
function progressText(item) {
  if (props.mode !== 'history' || item.board !== 'novel' || !item.progress) return ''
  return `读至 ${item.progress}%`
}

watch(() => [props.mode, props.board], () => load(true))
onMounted(() => load(true))
defineExpose({ reload: () => load(false) })
</script>

<template>
  <div v-loading="loading" class="collect-list">
    <div class="collect-head">
      <span class="collect-count">共 {{ query.total }} 条</span>
      <el-button v-if="mode === 'history'" size="small" text type="danger" @click="onClear">清空历史</el-button>
    </div>
    <el-empty v-if="!loading && !rows.length" :description="mode === 'favorites' ? '还没有收藏，去逛逛心动内容吧' : '还没有浏览记录'" :image-size="80" />
    <div v-for="item in rows" :key="item.board + '-' + item.targetId" class="collect-row" @click="onOpen(item)">
      <img v-if="coverSrc(item)" class="collect-cover" :src="coverSrc(item)" alt="" />
      <div v-else class="collect-cover collect-cover--ph">{{ BOARD_LABEL[item.board] || '作品' }}</div>
      <div class="collect-info">
        <div class="collect-title">{{ item.title || '（无标题）' }}</div>
        <div class="collect-sub">
          <span class="collect-board">{{ BOARD_LABEL[item.board] || item.board }}</span>
          <span>{{ fmtTime(item.time) }}</span>
          <span v-if="progressText(item)">{{ progressText(item) }}</span>
        </div>
      </div>
      <el-icon v-if="mode === 'favorites'" class="collect-x" title="取消收藏" @click.stop="onRemoveRow(item)"><Close /></el-icon>
    </div>
    <el-pagination
      v-if="query.total > query.size"
      class="collect-pager"
      layout="prev, pager, next"
      small
      background
      :current-page="query.current"
      :page-size="query.size"
      :total="query.total"
      @current-change="onPage"
    />
  </div>
</template>

<style scoped>
.collect-list {
  min-height: 200px;
}
.collect-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 8px;
}
.collect-count {
  font-size: 12px;
  color: var(--im-text-secondary, #8a8f99);
}
.collect-row {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 8px 6px;
  border-radius: 8px;
  cursor: pointer;
}
.collect-row:hover {
  background: var(--im-hover, #f5f7fa);
}
.collect-cover {
  width: 72px;
  height: 50px;
  border-radius: 6px;
  object-fit: cover;
  flex: none;
  background: var(--im-bg-soft, #eef0f4);
}
.collect-cover--ph {
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 12px;
  color: var(--im-text-secondary, #b3b7bd);
}
.collect-info {
  flex: 1;
  min-width: 0;
}
.collect-title {
  font-size: 13px;
  font-weight: 600;
  color: var(--im-text, #303133);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.collect-sub {
  display: flex;
  gap: 10px;
  font-size: 12px;
  color: var(--im-text-secondary, #8a8f99);
  margin-top: 3px;
}
.collect-board {
  padding: 0 6px;
  border-radius: 4px;
  background: var(--im-bg-soft, #eef0f4);
}
.collect-x {
  color: var(--im-text-secondary, #b3b7bd);
  flex: none;
}
.collect-x:hover {
  color: #f56c6c;
}
.collect-pager {
  justify-content: center;
  margin-top: 10px;
}
</style>
