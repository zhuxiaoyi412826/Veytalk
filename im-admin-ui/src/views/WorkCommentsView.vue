<template>
  <div class="work-comments">
    <div class="toolbar">
      <h2 class="page-title">评论管理</h2>
      <span class="grow" />
      <el-select v-model="query.board" class="pick" clearable placeholder="全部板块" @change="reload">
        <el-option v-for="(text, code) in BOARD_TEXT" :key="code" :value="code" :label="text" />
      </el-select>
      <el-input v-model="query.targetId" :maxlength="20" clearable class="uid" placeholder="作品 ID" @clear="reload" @keyup.enter="reload" />
      <el-input v-model="query.userId" :maxlength="20" clearable class="uid" placeholder="评论人 ID" @clear="reload" @keyup.enter="reload" />
      <el-input
        v-model="query.keyword"
        :maxlength="50"
        clearable
        class="keyword"
        placeholder="评论内容 / 评论ID"
        @clear="reload"
        @keyup.enter="reload"
      >
        <template #prefix>
          <el-icon><Search /></el-icon>
        </template>
      </el-input>
      <el-select v-model="query.status" class="pick" clearable placeholder="全部状态" @change="reload">
        <el-option :value="1" label="正常" />
        <el-option :value="2" label="已屏蔽" />
      </el-select>
      <el-button :loading="loading" @click="reload">
        <el-icon><Refresh /></el-icon>
        <span>查询</span>
      </el-button>
    </div>

    <el-alert
      class="hint"
      :closable="false"
      type="info"
      title="屏蔽是可逆的隐藏，删除会连带其下全部回复"
      description="评论跨视频/图片/音乐/文章/小说/书籍六个板块同表治理，不选板块就是全站待处理队列。屏蔽一条一级评论会连带屏蔽它下面的全部回复（只藏父行会留下一批找不到父的残缺），取消屏蔽同样连带。删除是逻辑删且不可自助恢复，绝大多数情况屏蔽就够了。"
    />

    <el-card shadow="never">
      <el-table v-loading="loading" :data="rows">
        <el-table-column type="expand">
          <template #default="{ row }">
            <div class="expand">
              <p class="expand-content">{{ row.content || '（空内容）' }}</p>
              <p v-if="row.parentId" class="muted">
                回复 #{{ row.parentId }}
                <template v-if="row.replyUserNickname"> · @{{ row.replyUserNickname }}</template>
              </p>
              <p class="muted">
                评论人 {{ row.userNickname || '已注销用户' }}（#{{ row.userId }}）· 发布于 {{ formatDateTime(row.createTime) }}
              </p>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="评论内容" min-width="280">
          <template #default="{ row }">
            <div class="comment-cell">
              <span class="content">{{ clip(row.content) }}</span>
              <span v-if="row.parentId" class="muted">回复 @{{ row.replyUserNickname || row.replyToUserId }}</span>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="板块" width="90">
          <template #default="{ row }">
            <el-tag effect="plain" size="small">{{ row.boardName }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="所在作品" min-width="180">
          <template #default="{ row }">
            <div class="two-line">
              <span class="ellipsis">{{ row.targetTitle || '作品已删除' }}</span>
              <span class="muted">#{{ row.targetId }}</span>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="评论人" min-width="140">
          <template #default="{ row }">
            <div class="two-line">
              <span class="ellipsis">{{ row.userNickname || '已注销用户' }}</span>
              <span class="muted">#{{ row.userId }}</span>
            </div>
          </template>
        </el-table-column>
        <el-table-column align="center" label="层级" width="80">
          <template #default="{ row }">
            <el-tag :type="row.parentId ? 'info' : 'primary'" effect="plain" size="small">
              {{ row.parentId ? '回复' : '一级' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="90">
          <template #default="{ row }">
            <el-tag :type="row.status === 1 ? 'success' : 'warning'" effect="plain" size="small">
              {{ row.status === 1 ? '正常' : '已屏蔽' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="时间" width="120">
          <template #default="{ row }">
            <span class="num">{{ formatListTime(row.createTime) }}</span>
          </template>
        </el-table-column>
        <el-table-column fixed="right" label="操作" width="160">
          <template #default="{ row }">
            <el-button v-if="row.status === 1" text type="danger" @click="confirmBlock(row)">屏蔽</el-button>
            <el-button v-else text type="success" @click="confirmUnblock(row)">取消屏蔽</el-button>
            <el-button text type="danger" @click="confirmDelete(row)">删除</el-button>
          </template>
        </el-table-column>
        <template #empty>
          <el-empty description="没有匹配的评论" :image-size="80" />
        </template>
      </el-table>

      <div class="pager">
        <el-pagination
          v-model:current-page="query.current"
          v-model:page-size="query.size"
          :page-sizes="[10, 20, 50, 100]"
          :total="total"
          layout="total, sizes, prev, pager, next"
          @size-change="reload"
          @current-change="load"
        />
      </div>
    </el-card>
  </div>
</template>

<script setup>
import { onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { blockWorkComment, deleteWorkComment, fetchWorkCommentPage, unblockWorkComment } from '@/api/admin'
import { formatDateTime, formatListTime } from '@/utils/format'

/**
 * 后台「全板块作品评论」治理屏（权限点 136 system:comment:manage）。
 *
 * 六板块同表（im_work_comment），靠 board 过滤而不是拆成六屏：处置辱骂的人不会按板块分值班，
 * 拆六屏只会把同一件事重复六遍。板块中文名后端随每行返回（boardName），前端不再自造映射——
 * 这里这份 BOARD_TEXT 只用于<b>筛选下拉</b>（那些是查询参数，不是展示）。
 *
 * 评论平铺不组树：跨作品的审核队列里一棵子树可能被切到两页，组树反而做出「父不见只剩子」的残缺。
 */
const BOARD_TEXT = { video: '视频', image: '图片', music: '音乐', article: '文章', novel: '小说', novel_book: '书籍' }

const LIST_CLIP = 60

function clip(text) {
  if (!text) {
    return '（空内容）'
  }
  return text.length > LIST_CLIP ? `${text.slice(0, LIST_CLIP)}…` : text
}

onMounted(() => {
  load()
})

const rows = ref([])
const total = ref(0)
const loading = ref(false)
const query = reactive({ board: undefined, targetId: '', userId: '', keyword: '', status: undefined, current: 1, size: 20 })

async function load() {
  loading.value = true
  try {
    const page = await fetchWorkCommentPage({
      board: query.board || undefined,
      targetId: query.targetId || undefined,
      userId: query.userId || undefined,
      keyword: query.keyword || undefined,
      status: query.status,
      current: query.current,
      size: query.size
    })
    rows.value = page.records || []
    total.value = Number(page.total) || 0
  } catch {
    // 提示已由 request.js 弹过；保留上一次结果，不把列表清成空白
  } finally {
    loading.value = false
  }
}

function reload() {
  query.current = 1
  load()
}

function confirmBlock(row) {
  ElMessageBox.prompt(
    '屏蔽后这条评论在用户端评论区即刻不可见；若它是一级评论，会连带屏蔽它下面的全部回复。事由进服务端日志。',
    '屏蔽评论',
    { confirmButtonText: '确认屏蔽', cancelButtonText: '取消', inputPlaceholder: '选填：事由，进服务端日志', type: 'warning' }
  )
    .then(async ({ value }) => {
      const updated = await blockWorkComment(row.id, (value || '').trim() || undefined)
      Object.assign(row, updated)
      ElMessage.success('评论已屏蔽')
    })
    .catch(() => {})
}

async function confirmUnblock(row) {
  try {
    const updated = await unblockWorkComment(row.id)
    Object.assign(row, updated)
    ElMessage.success('评论已取消屏蔽')
  } catch {
    // 接口层已弹提示
  }
}

async function confirmDelete(row) {
  try {
    await ElMessageBox.confirm(
      '删除这条评论会连带删掉它下面的全部回复，不可自助恢复。绝大多数情况屏蔽就够了。',
      '删除评论',
      {
        confirmButtonText: '确认删除',
        cancelButtonText: '取消',
        type: 'error',
        inputPlaceholder: '请输入「删除」两个字确认',
        inputValidator: (value) => ((value || '').trim() === '删除' ? true : '请精确输入：删除')
      }
    )
  } catch {
    return
  }
  try {
    await deleteWorkComment(row.id)
    ElMessage.success('评论已删除')
    load()
  } catch {
    // 同上
  }
}
</script>

<style scoped>
.page-title {
  font-size: 18px;
  margin: 0;
}

.keyword {
  width: 200px;
}

.uid {
  width: 140px;
}

.pick {
  width: 130px;
}

.hint {
  margin-bottom: 16px;
}

.comment-cell {
  display: flex;
  flex-direction: column;
  gap: 4px;
  min-width: 0;
}

.content {
  word-break: break-all;
}

.two-line {
  display: flex;
  flex-direction: column;
  min-width: 0;
}

.expand {
  padding: 8px 16px;
}

.expand-content {
  white-space: pre-line;
  word-break: break-all;
  margin: 0 0 6px;
}
</style>
