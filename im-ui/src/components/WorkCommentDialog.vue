<script setup>
/**
 * 全板块评论区弹层（V1.0.21）：列表 / 发表 / 一层楼中楼 / 删自己的。
 *
 * 后端按时间升序一页页给（雪花 ID 即时间序），前端把楼中楼（parentId!=0）并进各顶层评论
 * 下面缩进展示。翻页只做「加载更多」：评论区越翻越深，分页器不如按钮顺手。
 * 嵌套在其它弹层之上使用，append-to-body 是硬要求（项目规范）。
 */
import { computed, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { addComment, deleteComment, fetchComments } from '@/api/interaction'
import UserAvatar from '@/components/UserAvatar.vue'

const props = defineProps({
  modelValue: { type: Boolean, default: false },
  /** video/image/music/article/novel/novel_book */
  board: { type: String, required: true },
  /** 目标作品 ID */
  targetId: { type: [String, Number], default: null },
  title: { type: String, default: '评论' }
})

const emit = defineEmits(['update:modelValue'])

const visible = computed({
  get: () => props.modelValue,
  set: (v) => emit('update:modelValue', v)
})

const loading = ref(false)
const submitting = ref(false)
const current = ref(1)
const total = ref(0)
const flat = ref([])
const draft = ref('')
/** 正在回复的评论行（WorkCommentVO）；null = 发一级评论 */
const replyTo = ref(null)
const replyDraft = ref('')

/** 顶层 + 楼中楼分组：回复挂在被回复的顶层评论下面 */
const grouped = computed(() => {
  const tops = []
  const index = new Map()
  for (const c of flat.value) {
    if (!c.parentId || String(c.parentId) === '0') {
      index.set(String(c.id), c)
      tops.push({ ...c, replies: [] })
    }
  }
  for (const c of flat.value) {
    if (c.parentId && String(c.parentId) !== '0') {
      const top = index.get(String(c.parentId))
      if (top) top.replies.push(c)
    }
  }
  return tops
})

async function load(reset = false) {
  if (!props.targetId) return
  if (reset) {
    current.value = 1
    flat.value = []
    total.value = 0
  }
  loading.value = true
  try {
    const page = await fetchComments(props.board, props.targetId, { current: current.value, size: 20 })
    const records = page?.records || []
    flat.value = reset ? records : flat.value.concat(records)
    total.value = page?.total || 0
  } catch {
    // request.js 已弹过提示
  } finally {
    loading.value = false
  }
}

function loadMore() {
  current.value += 1
  load(false)
}

function startReply(c) {
  replyTo.value = c
  replyDraft.value = ''
}

function cancelReply() {
  replyTo.value = null
}

async function submit(parentId) {
  const text = (parentId ? replyDraft : draft).value.trim()
  if (!text) {
    ElMessage.warning('评论内容不能为空')
    return
  }
  if (text.length > 500) {
    ElMessage.warning('评论内容最多 500 字')
    return
  }
  submitting.value = true
  try {
    const row = await addComment(props.board, props.targetId, { content: text, parentId: parentId || 0 })
    if (parentId) {
      flat.value.push(row)
      replyTo.value = null
      replyDraft.value = ''
    } else {
      flat.value.push(row)
      draft.value = ''
    }
    total.value += 1
  } catch {
    // request.js 已弹过提示
  } finally {
    submitting.value = false
  }
}

async function remove(c) {
  try {
    await ElMessageBox.confirm('删除这条评论？', '删除评论', { type: 'warning' })
  } catch {
    return
  }
  try {
    await deleteComment(c.id)
    flat.value = flat.value.filter((x) => x.id !== c.id && String(x.parentId) !== String(c.id))
    total.value = Math.max(0, total.value - 1)
    ElMessage.success('已删除')
  } catch {
    // request.js 已弹过提示
  }
}

function fmtTime(t) {
  if (!t) return ''
  return String(t).replace('T', ' ').slice(0, 16)
}

watch(
  () => [props.modelValue, props.targetId],
  ([v]) => {
    if (v) {
      replyTo.value = null
      draft.value = ''
      load(true)
    }
  }
)
</script>

<template>
  <el-dialog v-model="visible" :title="title" width="560px" append-to-body top="8vh">
    <div v-loading="loading" class="cmt-body">
      <el-empty v-if="!loading && !flat.length" description="还没有评论，抢个沙发" :image-size="70" />
      <div v-for="c in grouped" :key="c.id" class="cmt-item">
        <UserAvatar :src="c.avatar" :name="c.nickname" :size="32" />
        <div class="cmt-main">
          <div class="cmt-head">
            <span class="cmt-name">{{ c.nickname }}</span>
            <span class="cmt-time">{{ fmtTime(c.createTime) }}</span>
          </div>
          <div class="cmt-text">{{ c.content }}</div>
          <div class="cmt-ops">
            <span @click="startReply(c)">回复</span>
            <span v-if="c.mine" class="cmt-del" @click="remove(c)">删除</span>
          </div>
          <div v-if="c.replies.length" class="cmt-replies">
            <div v-for="r in c.replies" :key="r.id" class="cmt-item cmt-item--sub">
              <UserAvatar :src="r.avatar" :name="r.nickname" :size="24" />
              <div class="cmt-main">
                <div class="cmt-head">
                  <span class="cmt-name">{{ r.nickname }}</span>
                  <span v-if="r.replyToName" class="cmt-quote">回复 @{{ r.replyToName }}</span>
                  <span class="cmt-time">{{ fmtTime(r.createTime) }}</span>
                </div>
                <div class="cmt-text">{{ r.content }}</div>
                <div class="cmt-ops">
                  <span @click="startReply(r)">回复</span>
                  <span v-if="r.mine" class="cmt-del" @click="remove(r)">删除</span>
                </div>
              </div>
            </div>
          </div>
        </div>
      </div>
      <div v-if="flat.length < total" class="cmt-more" @click="loadMore">加载更多（还有 {{ total - flat.length }} 条）</div>
    </div>
    <template #footer>
      <div v-if="replyTo" class="cmt-replybox">
        <div class="cmt-replying">回复 @{{ replyTo.nickname }}：{{ replyTo.content.slice(0, 30) }}</div>
        <div class="cmt-replyrow">
          <el-input v-model="replyDraft" placeholder="友善发言，最多 500 字" maxlength="500" @keyup.enter="submit(replyTo.id)" />
          <el-button type="primary" :loading="submitting" @click="submit(replyTo.id)">回复</el-button>
          <el-button @click="cancelReply">取消</el-button>
        </div>
      </div>
      <div v-else class="cmt-row">
        <el-input v-model="draft" placeholder="说点什么，最多 500 字" maxlength="500" @keyup.enter="submit(0)" />
        <el-button type="primary" :loading="submitting" @click="submit(0)">发表</el-button>
      </div>
    </template>
  </el-dialog>
</template>

<style scoped>
.cmt-body {
  max-height: 55vh;
  overflow-y: auto;
  min-height: 120px;
}
.cmt-item {
  display: flex;
  gap: 8px;
  padding: 8px 0;
  border-bottom: 1px solid var(--im-border, #f0f1f4);
}
.cmt-item--sub {
  border-bottom: none;
  padding: 6px 0;
}
.cmt-main {
  flex: 1;
  min-width: 0;
}
.cmt-head {
  display: flex;
  align-items: baseline;
  gap: 8px;
  font-size: 12px;
}
.cmt-name {
  font-weight: 600;
  color: var(--im-text, #303133);
}
.cmt-quote {
  color: var(--im-text-secondary, #8a8f99);
}
.cmt-time {
  color: var(--im-text-secondary, #b3b7bd);
  margin-left: auto;
}
.cmt-text {
  font-size: 13px;
  color: var(--im-text, #303133);
  margin-top: 2px;
  white-space: pre-wrap;
  word-break: break-word;
}
.cmt-ops {
  font-size: 12px;
  color: var(--im-text-secondary, #8a8f99);
  margin-top: 4px;
  display: flex;
  gap: 12px;
}
.cmt-ops span {
  cursor: pointer;
}
.cmt-ops span:hover {
  color: var(--im-primary, #4b7bec);
}
.cmt-del:hover {
  color: #f56c6c !important;
}
.cmt-replies {
  margin-top: 4px;
  padding-left: 10px;
  border-left: 2px solid var(--im-border, #f0f1f4);
}
.cmt-more {
  text-align: center;
  font-size: 12px;
  color: var(--im-text-secondary, #8a8f99);
  padding: 10px 0;
  cursor: pointer;
}
.cmt-more:hover {
  color: var(--im-primary, #4b7bec);
}
.cmt-row,
.cmt-replyrow {
  display: flex;
  gap: 8px;
}
.cmt-replybox {
  display: flex;
  flex-direction: column;
  gap: 6px;
}
.cmt-replying {
  font-size: 12px;
  color: var(--im-text-secondary, #8a8f99);
}
</style>
