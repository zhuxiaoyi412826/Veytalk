<template>
  <div class="moderation">
    <div class="toolbar">
      <h2 class="page-title">审核记录</h2>
      <span class="grow" />
      <el-button :loading="activeLoading" @click="reloadActive">
        <el-icon><Refresh /></el-icon>
        <span>刷新</span>
      </el-button>
    </div>

    <el-alert
      class="hint"
      :closable="false"
      type="warning"
      title="两类记录、两套权限：图片命中走 system:log，文字命中走 system:message:manage"
      description="「图片」tab 记的是发送端识别到的违规图片判定（类别 / 概率 / 阈值 + 隔离区副本）；「文字」tab 记的是聊天文本被敏感词遮罩的对照留痕（遮罩前原文 / 遮罩后内容 / 命中词），并可在这一屏经客服好友向用户下发内容警告。★ 文字记录存的是<b>被遮掉之前的聊天原文</b>，读它等于读聊天正文，权限比图片高一档（system:message:manage）——没有该权限的人看不到「文字」这个 tab。"
    />

    <el-tabs v-model="activeTab">
      <!-- ==================== 图片审核（既有） ==================== -->
      <el-tab-pane label="图片" name="image">
        <div class="filters">
          <el-input
            v-model="img.query.userName"
            :maxlength="30"
            clearable
            class="uid"
            placeholder="用户名"
            @clear="reloadImage"
            @keyup.enter="reloadImage"
          >
            <template #prefix>
              <el-icon><Search /></el-icon>
            </template>
          </el-input>
          <el-select v-model="img.query.scene" class="pick" clearable placeholder="全部场景" @change="reloadImage">
            <el-option value="chat_image" label="聊天图片" />
            <el-option value="avatar" label="头像" />
            <el-option value="video_cover" label="直播封面" />
            <el-option value="image_work" label="图集作品" />
            <el-option value="music_cover" label="音乐封面" />
            <el-option value="novel_cover" label="小说封面" />
          </el-select>
          <el-select v-model="img.query.hitClass" class="pick" clearable filterable placeholder="全部类别" @change="reloadImage">
            <el-option v-for="c in HIT_CLASSES" :key="c" :value="c" :label="c" />
          </el-select>
          <el-date-picker
            v-model="img.dateRange"
            :default-time="defaultTime"
            class="range"
            end-placeholder="结束"
            start-placeholder="开始"
            type="datetimerange"
            unlink-panels
            value-format="YYYY-MM-DDTHH:mm:ss"
            @change="reloadImage"
          />
        </div>

        <el-card shadow="never">
          <el-table v-loading="img.loading" :data="img.rows" size="small">
            <el-table-column label="时间" width="150">
              <template #default="{ row }">
                <span class="num">{{ formatDateTime(row.createTime) }}</span>
              </template>
            </el-table-column>
            <el-table-column label="用户" min-width="150">
              <template #default="{ row }">
                <div class="stack">
                  <span class="ellipsis">{{ row.nickname }}</span>
                  <span class="muted">#{{ row.userId }}</span>
                </div>
              </template>
            </el-table-column>
            <el-table-column label="场景" width="100">
              <template #default="{ row }">
                <span>{{ sceneText(row.scene) }}</span>
              </template>
            </el-table-column>
            <el-table-column label="命中类别" width="100">
              <template #default="{ row }">
                <el-tag effect="plain" size="small" type="danger">{{ row.hitClass }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column align="right" label="概率" width="90">
              <template #default="{ row }">
                <span class="num out">{{ percent(row.hitProbability) }}</span>
              </template>
            </el-table-column>
            <el-table-column align="right" label="阈值" width="90">
              <template #default="{ row }">
                <span class="num muted">{{ row.threshold != null ? percent(row.threshold) : EMPTY_TEXT }}</span>
              </template>
            </el-table-column>
            <el-table-column label="文件名" min-width="170" show-overflow-tooltip>
              <template #default="{ row }">
                <span class="code">{{ row.fileName || EMPTY_TEXT }}</span>
              </template>
            </el-table-column>
            <el-table-column align="right" label="大小" width="90">
              <template #default="{ row }">
                <span class="num">{{ row.fileSize != null ? formatBytes(row.fileSize) : EMPTY_TEXT }}</span>
              </template>
            </el-table-column>
            <el-table-column label="会话" width="120">
              <template #default="{ row }">
                <span v-if="row.conversationId" class="muted num">#{{ row.conversationId }}</span>
                <span v-else class="muted">{{ EMPTY_TEXT }}</span>
              </template>
            </el-table-column>
            <el-table-column align="center" label="图片" width="76">
              <template #default="{ row }">
                <!-- 有 evidenceFileId 才给按钮：无图是常态而不是错误（开关关掉 / 图超大 / 上传失败） -->
                <el-button v-if="row.evidenceFileId" link size="small" type="primary" @click="openImage(row)">
                  查看
                </el-button>
                <span v-else class="muted">无图</span>
              </template>
            </el-table-column>
            <el-table-column label="评分明细" min-width="200">
              <template #default="{ row }">
                <span v-if="!row.scores?.length" class="muted">{{ EMPTY_TEXT }}</span>
                <el-tag
                  v-for="s in row.scores || []"
                  :key="s.className"
                  class="score-tag"
                  :type="s.className === row.hitClass ? 'danger' : 'info'"
                  effect="plain"
                  size="small"
                >
                  {{ s.className }} {{ percent(s.probability) }}
                </el-tag>
              </template>
            </el-table-column>
            <template #empty>
              <el-empty description="没有匹配的图片审核命中记录" :image-size="80" />
            </template>
          </el-table>

          <div class="pager">
            <el-pagination
              v-model:current-page="img.query.current"
              v-model:page-size="img.query.size"
              :page-sizes="[10, 20, 50]"
              :total="img.total"
              layout="total, sizes, prev, pager, next"
              @size-change="reloadImage"
              @current-change="loadImage"
            />
          </div>
        </el-card>
      </el-tab-pane>

      <!-- ==================== 文字审核（新增） ==================== -->
      <el-tab-pane label="文字" name="text">
        <div class="filters">
          <el-input
            v-model="txt.query.userName"
            :maxlength="30"
            clearable
            class="uid"
            placeholder="用户名"
            @clear="reloadText"
            @keyup.enter="reloadText"
          >
            <template #prefix>
              <el-icon><Search /></el-icon>
            </template>
          </el-input>
          <el-select v-model="txt.query.scene" class="pick" clearable placeholder="全部场景" @change="reloadText">
            <el-option value="chat_send" label="发送" />
            <el-option value="chat_edit" label="编辑" />
          </el-select>
          <el-date-picker
            v-model="txt.dateRange"
            :default-time="defaultTime"
            class="range"
            end-placeholder="结束"
            start-placeholder="开始"
            type="datetimerange"
            unlink-panels
            value-format="YYYY-MM-DDTHH:mm:ss"
            @change="reloadText"
          />
        </div>

        <el-card shadow="never">
          <el-table v-loading="txt.loading" :data="txt.rows" size="small">
            <el-table-column label="时间" width="150">
              <template #default="{ row }">
                <span class="num">{{ formatDateTime(row.createTime) }}</span>
              </template>
            </el-table-column>
            <el-table-column label="用户" min-width="140">
              <template #default="{ row }">
                <div class="stack">
                  <span class="ellipsis">{{ row.nickname }}</span>
                  <span class="muted">#{{ row.userId }}</span>
                </div>
              </template>
            </el-table-column>
            <el-table-column label="场景" width="90">
              <template #default="{ row }">
                <span>{{ textSceneText(row.scene) }}</span>
              </template>
            </el-table-column>
            <el-table-column label="命中词" min-width="180">
              <template #default="{ row }">
                <span v-if="!row.hitWords?.length" class="muted">{{ EMPTY_TEXT }}</span>
                <el-tag
                  v-for="(w, i) in row.hitWords || []"
                  :key="`${row.id}-${i}`"
                  class="score-tag"
                  effect="dark"
                  size="small"
                  type="danger"
                >
                  {{ w }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column label="屏蔽后内容" min-width="220" show-overflow-tooltip>
              <template #default="{ row }">
                <span class="code">{{ row.contentAfter || EMPTY_TEXT }}</span>
                <span v-if="row.contentTruncated" class="muted">…</span>
              </template>
            </el-table-column>
            <el-table-column label="警告" width="120">
              <template #default="{ row }">
                <el-tag v-if="row.warnCount > 0" effect="plain" size="small" type="warning">
                  已警告 {{ row.warnCount }} 次
                </el-tag>
                <span v-else class="muted">未警告</span>
              </template>
            </el-table-column>
            <el-table-column align="center" label="操作" width="150" fixed="right">
              <template #default="{ row }">
                <el-button link size="small" type="primary" @click="openText(row)">查看</el-button>
                <el-button link size="small" type="warning" @click="openWarn(row)">发送警告</el-button>
              </template>
            </el-table-column>
            <template #empty>
              <el-empty description="没有匹配的文字审核命中记录" :image-size="80" />
            </template>
          </el-table>

          <div class="pager">
            <el-pagination
              v-model:current-page="txt.query.current"
              v-model:page-size="txt.query.size"
              :page-sizes="[10, 20, 50]"
              :total="txt.total"
              layout="total, sizes, prev, pager, next"
              @size-change="reloadText"
              @current-change="loadText"
            />
          </div>
        </el-card>
      </el-tab-pane>
    </el-tabs>

    <!-- 图片弹框 -->
    <el-dialog
      v-model="viewer.visible"
      :title="viewerTitle"
      width="640px"
      append-to-body
      destroy-on-close
    >
      <div class="viewer">
        <p v-if="viewer.loading" class="muted">图片加载中…</p>
        <p v-else-if="!viewer.url" class="muted">
          图片不可用：隔离区里的字节已经不在了，而这条记录当时确实上传过一份副本。
        </p>
        <template v-else>
          <el-image :src="viewer.url" fit="contain" :preview-src-list="[viewer.url]" preview-teleported />
          <p class="muted">
            {{ viewer.row?.fileName || EMPTY_TEXT }} · {{ viewer.row?.fileSize != null ? formatBytes(viewer.row.fileSize) : EMPTY_TEXT }}
            · {{ sceneText(viewer.row?.scene) }} · {{ viewer.row?.nickname }}
          </p>
          <p class="muted tip">
            这是发送端拦下后另传的证据副本，它从未作为消息投递给任何人；原图仍在那台设备上，服务端只持有这一份。
          </p>
        </template>
      </div>
    </el-dialog>

    <!-- 文字前后对照弹框 -->
    <el-dialog v-model="textViewer.visible" :title="textViewerTitle" width="760px" append-to-body destroy-on-close>
      <div v-loading="textViewer.loading" class="compare">
        <div class="compare-col">
          <div class="compare-hd out">屏蔽前原文（命中词红色高亮）</div>
          <div class="compare-body">
            <template v-for="(seg, i) in textViewer.beforeSegments" :key="i">
              <span :class="seg.hit ? 'hit' : ''">{{ seg.text }}</span>
            </template>
            <span v-if="!textViewer.beforeSegments.length" class="muted">{{ EMPTY_TEXT }}</span>
          </div>
        </div>
        <div class="compare-col">
          <div class="compare-hd">屏蔽后内容（实际落库与投递）</div>
          <div class="compare-body">
            <span class="code">{{ textViewer.row?.contentAfter || EMPTY_TEXT }}</span>
          </div>
        </div>
        <p class="muted tip">
          命中词：
          <el-tag v-for="(w, i) in textViewer.row?.hitWords || []" :key="i" class="score-tag" effect="dark" size="small" type="danger">{{ w }}</el-tag>
          <span v-if="!textViewer.row?.hitWords?.length" class="muted">无</span>
        </p>
        <p class="muted">
          发送者：{{ textViewer.row?.nickname }} #{{ textViewer.row?.userId }} ·
          场景：{{ textViewer.row ? textSceneText(textViewer.row.scene) : '' }} ·
          时间：{{ textViewer.row ? formatDateTime(textViewer.row.createTime) : '' }} ·
          消息：<span class="num">#{{ textViewer.row?.messageId || EMPTY_TEXT }}</span>
        </p>
        <p class="muted">当前查看的是遮罩前的聊天原文，本次查看已在后台留一行只读审计。</p>
      </div>
      <template #footer>
        <el-button @click="textViewer.visible = false">关闭</el-button>
        <el-button type="warning" @click="openWarnFromViewer">发送警告</el-button>
      </template>
    </el-dialog>

    <!-- 发送警告弹框 -->
    <el-dialog v-model="warn.visible" title="发送内容警告" width="560px" append-to-body destroy-on-close>
      <div class="warn">
        <p class="muted">
          将以<b>官方客服</b>身份向
          <span class="num">#{{ warn.row?.userId }}</span>（{{ warn.row?.nickname }}）的单聊会话发送以下警告；
          即使用户已删除客服仍能送达。文案可编辑，留空则用系统默认模板。
        </p>
        <el-input
          v-model="warn.content"
          :maxlength="500"
          :rows="5"
          show-word-limit
          type="textarea"
          placeholder="留空则使用默认警告文案"
        />
        <p v-if="warn.row && warn.row.warnCount > 0" class="muted tip">
          该记录此前已警告 {{ warn.row.warnCount }} 次，最近一次：{{ formatDateTime(warn.row.warnTime) }}
        </p>
      </div>
      <template #footer>
        <el-button @click="warn.visible = false">取消</el-button>
        <el-button :loading="warn.sending" type="warning" @click="submitWarn">确认发送</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import {
  fetchModerationLogs,
  fetchTextModerationLogs,
  fetchTextModerationDetail,
  sendTextModerationWarn
} from '@/api/admin'
import { fetchMedia } from '@/api/request'
import { EMPTY_TEXT, formatBytes, formatDateTime } from '@/utils/format'

/**
 * 审核记录：图片（既有，纯读）+ 文字（新增，屏蔽前后对照 + 客服警告）。
 *
 * 两个 tab 数据分属两张表、两套检索条件与两套权限：图片 im_moderation_log 走 system:log，
 * 文字 im_text_moderation_log 走 system:message:manage（吐的是遮罩前聊天原文）。各自维护 query /
 * 分页 / dateRange，互不干扰；首次进入只加载图片 tab，切到文字 tab 时才拉数据（懒加载，省一次越权读）。
 *
 * 图片 tab 与文字 tab 排序都固定主键倒序（雪花即时间序），不给排序旋钮：这一屏永远「最近的在上面」，
 * 而 create_time 上无索引，带时间区间排序会对整个命中集 filesort。
 */

// 后端默认警告模板（各存一份，前端预填、可改；管理员清空后提交，后端仍用它兜底）
const DEFAULT_WARNING_TEMPLATE =
  '【安全提醒】您发送的消息包含违规内容，已被系统屏蔽。请遵守社区规范、文明交流，' +
  '如再次发布违规内容，平台将视情节对您的账号作出处理。'

const HIT_CLASSES = ['Porn', 'Hentai', 'Sexy', 'Violent', 'Drawing', 'Neutral']

/** 与后端 FileBizType 对齐的图片类场景 */
const SCENE_TEXT = {
  chat_image: '聊天图片',
  avatar: '头像',
  video_cover: '直播封面',
  image_work: '图集作品',
  music_cover: '音乐封面',
  novel_cover: '小说封面'
}
/** 文字场景只有发送 / 编辑两个取值（发送链路的两个遮罩点） */
const TEXT_SCENE_TEXT = { chat_send: '发送', chat_edit: '编辑' }

const activeTab = ref('image')

/* ==================== 图片 tab ==================== */
const img = reactive({
  rows: [],
  total: 0,
  loading: false,
  loaded: false,
  query: { userName: '', scene: undefined, hitClass: undefined, current: 1, size: 20 },
  dateRange: null
})

/** el-date-picker 范围端点：开始那天取 00:00:00、结束那天取 23:59:59 */
const defaultTime = [new Date(2000, 0, 1, 0, 0, 0), new Date(2000, 0, 1, 23, 59, 59)]

function trimmedOrUndefined(value) {
  const text = String(value ?? '').trim()
  return text.length ? text : undefined
}
function sceneText(scene) {
  return SCENE_TEXT[scene] || scene
}
function textSceneText(scene) {
  return TEXT_SCENE_TEXT[scene] || scene
}
function percent(value) {
  return value == null ? EMPTY_TEXT : `${Math.round(value * 100)}%`
}

async function loadImage() {
  img.loading = true
  try {
    const page = await fetchModerationLogs({
      userName: trimmedOrUndefined(img.query.userName),
      scene: img.query.scene || undefined,
      hitClass: img.query.hitClass || undefined,
      startTime: img.dateRange?.[0] || undefined,
      endTime: img.dateRange?.[1] || undefined,
      current: img.query.current,
      size: img.query.size
    })
    img.rows = page.records || []
    img.total = Number(page.total) || 0
    img.loaded = true
  } catch {
    // 提示已由 request.js 弹过；保留上一次的结果
  } finally {
    img.loading = false
  }
}
function reloadImage() {
  img.query.current = 1
  loadImage()
}

const viewer = reactive({ visible: false, loading: false, url: '', row: null })
let viewerSeq = 0
const viewerTitle = computed(() =>
  viewer.row ? `命中记录 #${viewer.row.id} 的隔离区图片` : '隔离区图片'
)
async function openImage(row) {
  const seq = ++viewerSeq
  viewer.row = row
  viewer.url = ''
  viewer.loading = true
  viewer.visible = true
  const src = await fetchMedia(`/api/admin/log/moderation/${row.id}/image`, { timeout: 0 })
  if (seq === viewerSeq) {
    viewer.url = src
    viewer.loading = false
  }
}

/* ==================== 文字 tab ==================== */
const txt = reactive({
  rows: [],
  total: 0,
  loading: false,
  loaded: false,
  query: { userName: '', scene: undefined, current: 1, size: 20 },
  dateRange: null
})

async function loadText() {
  txt.loading = true
  try {
    const page = await fetchTextModerationLogs({
      userName: trimmedOrUndefined(txt.query.userName),
      scene: txt.query.scene || undefined,
      startTime: txt.dateRange?.[0] || undefined,
      endTime: txt.dateRange?.[1] || undefined,
      current: txt.query.current,
      size: txt.query.size
    })
    txt.rows = page.records || []
    txt.total = Number(page.total) || 0
    txt.loaded = true
  } catch {
    // 忽略：提示已由 request.js 弹过
  } finally {
    txt.loading = false
  }
}
function reloadText() {
  txt.query.current = 1
  loadText()
}

/** 把正文按命中词切成片段，命中的标红；不命中就是一段普通文本。避免 v-html，用 span 渲染防注入 */
function buildSegments(text, words) {
  if (!text) return []
  const flags = new Array(text.length).fill(false)
  for (const w of words || []) {
    if (!w || !w.length) continue
    let idx = text.indexOf(w)
    while (idx !== -1) {
      for (let k = idx; k < idx + w.length; k++) flags[k] = true
      idx = text.indexOf(w, idx + w.length)
    }
  }
  const segs = []
  let cur = ''
  let curHit = flags[0]
  for (let i = 0; i < text.length; i++) {
    if (flags[i] === curHit) {
      cur += text[i]
    } else {
      if (cur) segs.push({ text: cur, hit: curHit })
      cur = text[i]
      curHit = flags[i]
    }
  }
  if (cur) segs.push({ text: cur, hit: curHit })
  return segs
}

const textViewer = reactive({ visible: false, loading: false, row: null, beforeSegments: [] })
const textViewerTitle = computed(() =>
  textViewer.row ? `命中记录 #${textViewer.row.id} 的屏蔽前后对照` : '屏蔽前后对照'
)

async function openText(row) {
  textViewer.row = row
  textViewer.beforeSegments = buildSegments(row.contentBefore, row.hitWords)
  textViewer.loading = true
  textViewer.visible = true
  try {
    // 列表正文被截断过，取全文重新高亮；取到后用全文覆盖本地行，供「发送警告」也引用最新值
    const full = await fetchTextModerationDetail(row.id)
    textViewer.row = full
    textViewer.beforeSegments = buildSegments(full.contentBefore, full.hitWords)
  } catch {
    // 取全文失败就退回列表里的截断值，不掀弹框
  } finally {
    textViewer.loading = false
  }
}

/* ==================== 发送警告 ==================== */
const warn = reactive({ visible: false, sending: false, row: null, content: '' })

function openWarn(row) {
  warn.row = row
  warn.content = DEFAULT_WARNING_TEMPLATE
  warn.sending = false
  warn.visible = true
}
function openWarnFromViewer() {
  if (textViewer.row) openWarn(textViewer.row)
}

async function submitWarn() {
  if (!warn.row) return
  warn.sending = true
  try {
    const updated = await sendTextModerationWarn(warn.row.id, warn.content)
    // 就地刷新列表里那一行的警告态
    const idx = txt.rows.findIndex((r) => r.id === updated.id)
    if (idx !== -1) txt.rows[idx] = updated
    textViewer.row = updated
    ElMessage.success('警告已通过客服发送')
    warn.visible = false
  } catch {
    // 失败提示由 request.js 弹；不置警告态（后端发送失败时也不会回写）
  } finally {
    warn.sending = false
  }
}

/* ==================== tab 与刷新调度 ==================== */
const activeLoading = computed(() => (activeTab.value === 'image' ? img.loading : txt.loading))
function reloadActive() {
  if (activeTab.value === 'image') reloadImage()
  else reloadText()
}
// 懒加载：切到文字 tab 且从未加载过时才拉数据（这是一次越权敏感的读，不进页面就预取）
watch(activeTab, (tab) => {
  if (tab === 'text' && !txt.loaded) loadText()
})

onMounted(loadImage)
</script>

<style scoped>
.page-title {
  font-size: 18px;
  margin: 0;
}

.grow {
  flex: 1;
}

.toolbar {
  align-items: center;
  display: flex;
  gap: 12px;
  margin-bottom: 12px;
}

.hint {
  margin-bottom: 16px;
}

.filters {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-bottom: 12px;
}

.uid {
  width: 190px;
}

.pick {
  width: 140px;
}

.range {
  max-width: 420px;
}

.stack {
  display: flex;
  flex-direction: column;
  min-width: 0;
}

.num {
  font-variant-numeric: tabular-nums;
}

.code {
  font-family: 'SFMono-Regular', Consolas, 'Liberation Mono', Menlo, monospace;
  font-size: 12px;
}

.out {
  color: #f56c6c;
}

.muted {
  color: var(--el-text-color-secondary);
  font-size: 12px;
}

.score-tag {
  margin: 2px 4px 2px 0;
}

.viewer {
  display: flex;
  flex-direction: column;
  gap: 8px;
  min-height: 80px;
}

.viewer :deep(.el-image) {
  max-height: 60vh;
  width: 100%;
}

.compare {
  display: flex;
  gap: 16px;
  flex-wrap: wrap;
  min-height: 80px;
}

.compare-col {
  display: flex;
  flex-direction: column;
  flex: 1;
  min-width: 280px;
}

.compare-hd {
  font-size: 13px;
  font-weight: 600;
  margin-bottom: 6px;
}

.compare-body {
  background: var(--el-fill-color-light);
  border-radius: 6px;
  line-height: 1.7;
  max-height: 40vh;
  overflow: auto;
  padding: 10px 12px;
  white-space: pre-wrap;
  word-break: break-all;
}

.compare-body .hit {
  background: #fde2e2;
  color: #f56c6c;
  font-weight: 600;
  padding: 0 1px;
}

.warn,
.tip {
  line-height: 1.6;
}

.warn {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.tip {
  flex-basis: 100%;
}

.pager {
  display: flex;
  justify-content: flex-end;
  margin-top: 12px;
}
</style>
