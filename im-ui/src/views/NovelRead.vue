<script setup>
/**
 * 小说「阅读页」：点章节后进入的独立全屏路由（/novel/read/:chapterId）。
 *
 * 版式对齐参考书站：章名头 + 元信息行（书名/作者/字数/时间）+ 首行缩进纯文本段落，
 * 右上齿轮开设置面板（字号 / 夜间 / 书签 / 背景色），底栏「上一章 / 目录 / 下一章」。
 * 整章一次渲染上下滚动读完，不做章内分页——切页粒度按字数估算在不同屏高下不稳，滚动更可靠。
 *
 * 上一章/下一章靠「同书章节列表」定位：详情接口现在回 bookId，据此拉章节找当前下标；
 * 单篇（bookId=0）没有书，底栏只留「返回」，不硬凑翻页。
 */
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { ArrowLeft, EditPen, Promotion, Setting } from '@element-plus/icons-vue'
import { fetchNovelBook, fetchNovelBookChapters, fetchWorkDetail, publishNovelChapter, updateNovelChapter } from '@/api/work'
import { fetchNovelProgress, recordHistory } from '@/api/interaction'
import WorkCommentDialog from '@/components/WorkCommentDialog.vue'
import WorkInteractBar from '@/components/WorkInteractBar.vue'
import {
  FONT_STEPS,
  getBookmark,
  nextTheme,
  readFont,
  readNight,
  readTheme,
  setBookmark,
  writeFont,
  writeNight,
  writeTheme
} from '@/utils/novelReader'
import { useAuthStore } from '@/stores/auth'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()

const chapterId = computed(() => route.params.chapterId)
const loading = ref(true)
const detail = ref(null)
const book = ref(null)
const chapters = ref([])

/* ---------- 阅读互动（V1.0.21）：评论弹层 ---------- */
const cmtVisible = ref(false)
const cmtTitle = computed(() => detail.value?.title || '')

/* ---------- 跨设备续读（V1.0.21）：滚动进度节流上报 + 首次进章恢复位置 ---------- */
const scroller = ref(null)
// 只在从章节页/续读条首次进入本书时恢复一次，翻上/下一章不再跳位
let restoreHint = null
let restored = false
let lastReport = 0
let lastPct = -1

function curPercent() {
  const el = scroller.value
  if (!el) return 0
  const max = el.scrollHeight - el.clientHeight
  if (max <= 0) return 100
  return Math.max(0, Math.min(100, Math.round((el.scrollTop / max) * 100)))
}

/** 滚动时节流上报：至少隔 4s 且进度变化 ≥3% 才写一次（静默接口，不打扰阅读） */
function onScroll() {
  if (!detail.value) return
  const pct = curPercent()
  const now = Date.now()
  if (now - lastReport > 4000 && Math.abs(pct - lastPct) >= 3) {
    lastReport = now
    lastPct = pct
    reportProgress(pct)
  }
}

function reportProgress(pct) {
  const d = detail.value
  if (!d) return
  recordHistory({ board: 'novel', targetId: d.id, bookId: d.bookId || undefined, progress: pct })
}

/** 进章只注册浏览（不传 progress，服务端保留既有进度） */
function registerVisit() {
  const d = detail.value
  if (!d) return
  recordHistory({ board: 'novel', targetId: d.id, bookId: d.bookId || undefined })
}

/** 拉服务端进度：仅首次（restored=false）且目标章就是当前章时恢复滞动位置 */
async function applyRestore() {
  if (restored || !detail.value?.bookId) return
  try {
    if (!restoreHint) restoreHint = await fetchNovelProgress(detail.value.bookId)
    if (restoreHint && String(restoreHint.targetId) === String(chapterId.value) && restoreHint.progress > 0 && restoreHint.progress < 99) {
      await nextTick()
      const el = scroller.value
      if (el) {
        const max = el.scrollHeight - el.clientHeight
        el.scrollTop = Math.round((max * restoreHint.progress) / 100)
        lastPct = restoreHint.progress
      }
    }
  } catch {
    // silent：恢复失败不影响阅读，从章首开始
  } finally {
    restored = true
  }
}

/* ---------- 草稿提示与发布（仅作者看到草稿章时） ---------- */
const isDraft = computed(() => detail.value?.status === 0)
const publishing = ref(false)

async function onPublishHere() {
  const d = detail.value
  if (!d?.bookId || publishing.value) return
  publishing.value = true
  try {
    await publishNovelChapter(d.bookId, d.id)
    ElMessage.success('已发布')
    await load()
  } catch {
    // request.js 已弹过提示
  } finally {
    publishing.value = false
  }
}

/* ---------- 阅读器偏好（设备级） ---------- */
const font = ref(readFont())
const night = ref(readNight())
const theme = ref(readTheme())
const panelVisible = ref(false)

function stepFont(delta) {
  const i = FONT_STEPS.indexOf(font.value)
  font.value = FONT_STEPS[Math.min(FONT_STEPS.length - 1, Math.max(0, (i === -1 ? 1 : i) + delta))]
  writeFont(font.value)
}

function resetFont() {
  font.value = 18
  writeFont(18)
}

function toggleNight() {
  night.value = !night.value
  writeNight(night.value)
}

function cycleTheme() {
  theme.value = nextTheme(theme.value)
  writeTheme(theme.value)
}

function markBookmark() {
  if (!detail.value?.bookId) {
    ElMessage.info('单篇没有书籍，无法加入书签')
    return
  }
  setBookmark(auth.userId, detail.value.bookId, {
    chapterId: detail.value.id,
    title: detail.value.title,
    index: currentIndex.value + 1
  })
  ElMessage.success(`已加入书签：第 ${currentIndex.value + 1} 章`)
}

/* ---------- 正文 ---------- */
/** 纯文本段落：按行切、去空行；旧存量首行的 `## 篇名` Markdown 标题行剩掉（兼容历史数据） */
const paragraphs = computed(() => {
  const content = detail.value && detail.value.content
  if (!content) return []
  return content
    .split('\n')
    .map((l) => l.trim())
    .filter((l) => l && !/^#{1,6}\s/.test(l))
})

/** 作者有话说按行拆段，与正文同样首行缩进风格但区隔颜色 */
const noteLines = computed(() => {
  const note = detail.value && detail.value.authorNote
  if (!note) return []
  return note.split('\n').map((l) => l.trim()).filter(Boolean)
})

/** 当前章在同书章节列表里的下标；单篇/拉不到列表时 -1 */
const currentIndex = computed(() => chapters.value.findIndex((c) => String(c.id) === String(chapterId.value)))
const prevChapter = computed(() => (currentIndex.value > 0 ? chapters.value[currentIndex.value - 1] : null))
const nextChapter = computed(() =>
  currentIndex.value >= 0 && currentIndex.value < chapters.value.length - 1 ? chapters.value[currentIndex.value + 1] : null
)

function timeAgo(t) {
  if (!t) return ''
  const ts = new Date(String(t).replace(' ', 'T')).getTime()
  if (Number.isNaN(ts)) return String(t).slice(0, 10)
  const diff = Date.now() - ts
  const day = Math.floor(diff / 86400000)
  if (day <= 0) return '今天'
  if (day < 30) return `${day}天前`
  if (day < 365) return `${Math.floor(day / 30)}个月前`
  return `${Math.floor(day / 365)}年前`
}

function fmtWords(n) {
  if (!n) return '0'
  return n >= 10000 ? `${(n / 10000).toFixed(1)} 万` : String(n)
}

/* ---------- 加载 ---------- */
async function load() {
  loading.value = true
  panelVisible.value = false
  editing.value = false
  detail.value = null
  book.value = null
  chapters.value = []
  lastReport = 0
  lastPct = -1
  if (scroller.value) scroller.value.scrollTop = 0
  try {
    const d = await fetchWorkDetail('novel', chapterId.value)
    detail.value = d
    // 章节页格子 ✎ 带 query edit=1 跳进来：作者本人的书章直接进编辑态；
    // 顺手 replace 掉 query，防止保存/刷新后再次自动进入编辑
    if (route.query.edit && d?.mine && d?.bookId) {
      router.replace({ name: 'novel-read', params: { chapterId: d.id } })
      startEdit()
    }
    if (d && d.bookId) {
      // 同书章节列表既给底栏翻页用，也顺手落一条书签（读到第几章）
      const [bk, list] = await Promise.all([fetchNovelBook(d.bookId), fetchNovelBookChapters(d.bookId)])
      book.value = bk
      chapters.value = list || []
      const idx = chapters.value.findIndex((c) => String(c.id) === String(chapterId.value))
      if (idx >= 0) {
        setBookmark(auth.userId, d.bookId, { chapterId: d.id, title: d.title, index: idx + 1 })
      }
    }
    // V1.0.21：进章注册浏览（不清进度）+ 首次按服务端进度恢复滞动位置
    registerVisit()
    applyRestore()
  } catch {
    // request.js 已弹过提示
  } finally {
    loading.value = false
  }
}

/** 离章/离开前把当前阅读位置写回服务端（有 detail 且已滚过才写） */
function flushProgress() {
  if (detail.value && lastPct >= 0) reportProgress(curPercent())
}

function goChapters() {
  if (detail.value?.bookId) {
    router.push({ name: 'novel-book', params: { bookId: detail.value.bookId } })
  } else {
    router.push({ name: 'live', query: { tab: 'novel' } })
  }
}

function goChapter(ch) {
  if (!ch) return
  flushProgress()
  router.push({ name: 'novel-read', params: { chapterId: ch.id } })
}

function goBack() {
  flushProgress()
  if (detail.value?.bookId) goChapters()
  else router.back()
}

// 同路由换参数（点上一章/下一章）不会重挂载，靠 watch 重拉
watch(chapterId, load)
onMounted(load)
onBeforeUnmount(flushProgress)

/** 就地编辑态：正文区原位换成「标题输入框 + 整页高 textarea」，顶栏换保存/取消。
 *  入口两个：本页顶栏「编辑本章」、章节页格子 ✎（带 query edit=1 跳进来）；
 *  单篇（bookId=0）不露入口——单篇的编辑入口在信息流卡片设置菜单里 */
const editing = ref(false)
const editSaving = ref(false)
const editForm = reactive({ title: '', content: '' })

function startEdit() {
  if (!detail.value) {
    return
  }
  editForm.title = detail.value.title || ''
  editForm.content = detail.value.content || ''
  editing.value = true
  panelVisible.value = false
}

function cancelEdit() {
  editing.value = false
}

async function saveEdit() {
  const content = editForm.content.trim()
  if (!content) {
    ElMessage.warning('请填写章节正文')
    return
  }
  editSaving.value = true
  try {
    await updateNovelChapter(detail.value.bookId, detail.value.id, {
      title: editForm.title.trim(),
      content
    })
    ElMessage.success('章节已修改')
    editing.value = false
    await load()
  } catch {
    // request.js 已弹过提示（非本人/超限/章节不属于这本书）
  } finally {
    editSaving.value = false
  }
}
</script>

<template>
  <div ref="scroller" class="novel-read-page im-scroll" :class="[`theme-${theme}`, { 'is-night': night }]" @scroll.passive="onScroll">
    <header class="novel-read-page__bar">
      <el-button text :icon="ArrowLeft" @click="goBack">返回</el-button>
      <span class="novel-read-page__bar-title im-ellipsis" @click="goChapters">
        {{ book?.title || detail?.title || '阅读' }}
      </span>
      <span class="novel-read-page__bar-spacer" />
      <template v-if="editing">
        <el-button text @click="cancelEdit">取消</el-button>
        <el-button type="primary" :loading="editSaving" @click="saveEdit">保存</el-button>
      </template>
      <template v-else>
        <el-button
          v-if="isDraft && detail?.mine"
          type="primary"
          size="small"
          :icon="Promotion"
          :loading="publishing"
          @click="onPublishHere"
        >发布此草稿</el-button>
        <el-button
          v-if="detail?.mine && detail?.bookId"
          text
          :icon="EditPen"
          @click="startEdit"
        >编辑本章</el-button>
        <el-button text :icon="Setting" class="novel-read-page__gear" @click="panelVisible = !panelVisible">
          设置
        </el-button>
      </template>
    </header>

    <!-- 设置面板：字号 / 夜间 / 书签 / 背景色 -->
    <div v-if="panelVisible && !editing" class="novel-read-page__panel">
      <div class="novel-read-page__panel-row">
        <button type="button" class="novel-read-page__pbtn" @click="stepFont(-1)">A-</button>
        <button type="button" class="novel-read-page__pbtn" @click="resetFont">A</button>
        <button type="button" class="novel-read-page__pbtn" @click="stepFont(1)">A+</button>
      </div>
      <div class="novel-read-page__panel-row">
        <button type="button" class="novel-read-page__pbtn" title="加入书签" @click="markBookmark">🔖</button>
        <button
          type="button"
          class="novel-read-page__pbtn"
          :class="{ 'is-on': night }"
          title="夜间模式"
          @click="toggleNight"
        >🌙</button>
        <button type="button" class="novel-read-page__pbtn" title="切换背景色" @click="cycleTheme">▭</button>
      </div>
    </div>

    <main v-loading="loading" class="novel-read-page__main">
      <!-- 就地编辑态：正文区原位换成标题输入框 + 整页高 textarea，不用弹窗 -->
      <article v-if="detail && editing" class="novel-read-page__article">
        <el-input
          v-model="editForm.title"
          class="novel-read-page__edit-title"
          :maxlength="60"
          show-word-limit
          placeholder="章节标题，留空则落「未命名章节」"
        />
        <el-input
          v-model="editForm.content"
          class="novel-read-page__editor"
          type="textarea"
          :autosize="{ minRows: 20, maxRows: 500 }"
          :maxlength="200000"
          placeholder="纯文本正文，上限 200000 字符；换行即段落"
        />
      </article>
      <article v-else-if="detail" class="novel-read-page__article" :style="{ fontSize: `${font}px` }">
        <div v-if="isDraft" class="novel-read-page__draft">✎ 这是尚未发布的草稿，仅你本人可见</div>
        <h1 class="novel-read-page__title">{{ detail.title }}</h1>
        <div class="novel-read-page__meta">
          <span v-if="detail.volume" class="novel-read-page__volume">📚 {{ detail.volume }}</span>
          <span v-if="book" class="novel-read-page__meta-book" @click="goChapters">📖 {{ book.title }}</span>
          <span v-if="detail.uploaderName">👤 {{ detail.uploaderName }}</span>
          <span>≡ {{ fmtWords(detail.wordCount) }} 字</span>
          <span v-if="detail.createTime">🕒 {{ timeAgo(detail.createTime) }}</span>
        </div>
        <div class="novel-read-page__body">
          <p v-for="(p, i) in paragraphs" :key="i" class="novel-read-page__p">{{ p }}</p>
          <el-empty v-if="!paragraphs.length" description="没有正文内容" :image-size="60" />
        </div>
        <!-- 作者有话说（V1.0.21）：与正文分开存储的章末附言 -->
        <div v-if="detail.authorNote" class="novel-read-page__note">
          <div class="novel-read-page__note-title">作者有话说</div>
          <p v-for="(l, i) in noteLines" :key="i" class="novel-read-page__note-p">{{ l }}</p>
        </div>
        <!-- 互动条（V1.0.21）：收藏/点赞/评论，board=novel 定位到本章 -->
        <div class="novel-read-page__interact">
          <WorkInteractBar board="novel" :id="detail.id" @comment="cmtVisible = true" />
        </div>
      </article>
    </main>

    <footer v-if="!editing" class="novel-read-page__nav">
      <button type="button" class="novel-read-page__navbtn" :disabled="!prevChapter" @click="goChapter(prevChapter)">
        ◀◀ 上一章
      </button>
      <button type="button" class="novel-read-page__navbtn novel-read-page__navbtn--toc" @click="goChapters">
        目录
      </button>
      <button type="button" class="novel-read-page__navbtn" :disabled="!nextChapter" @click="goChapter(nextChapter)">
        下一章 ▶▶
      </button>
    </footer>

    <!-- 本章评论弹层（V1.0.21）：board=novel，targetId=当前章 -->
    <WorkCommentDialog v-model="cmtVisible" board="novel" :target-id="detail?.id" :title="cmtTitle" />
  </div>
</template>

<style scoped>
.novel-read-page {
  display: flex;
  flex-direction: column;
  /* body 全局 overflow:hidden（聊天布局防误滚），整章长文只能靠页面自滚容器往下滑 */
  height: 100vh;
  overflow-y: auto;
  transition: background 0.2s, color 0.2s;
}

/* 纸张主题：米白 / 护眼绿 / 灰白（方块按钮循环） */
.novel-read-page.theme-paper {
  background: #f5f0e6;
  color: #333;
}

.novel-read-page.theme-green {
  background: #d9ead3;
  color: #2f3b2c;
}

.novel-read-page.theme-gray {
  background: #e9e9e9;
  color: #333;
}

/* 夜间模式压过主题：深底浅字 */
.novel-read-page.is-night {
  background: #1c1c1c;
  color: #999;
}

.novel-read-page__bar {
  align-items: center;
  display: flex;
  gap: 8px;
  padding: 8px 16px;
}

.novel-read-page__bar-title {
  cursor: pointer;
  font-size: 15px;
  font-weight: 600;
  min-width: 0;
}

.novel-read-page__bar-spacer {
  flex: 1;
}

.novel-read-page__panel {
  background: rgba(255, 255, 255, 0.92);
  border-radius: 10px;
  box-shadow: 0 4px 16px rgba(0, 0, 0, 0.15);
  display: inline-flex;
  flex-direction: column;
  gap: 10px;
  margin: 0 16px 0 auto;
  padding: 12px;
  width: 150px;
}

.is-night .novel-read-page__panel {
  background: rgba(40, 40, 40, 0.95);
}

.novel-read-page__panel-row {
  display: flex;
  gap: 10px;
  justify-content: center;
}

.novel-read-page__pbtn {
  align-items: center;
  background: #6b6b6b;
  border: none;
  border-radius: 6px;
  color: #fff;
  cursor: pointer;
  display: flex;
  font-size: 14px;
  height: 34px;
  justify-content: center;
  width: 38px;
}

.novel-read-page__pbtn:hover {
  background: #555;
}

.novel-read-page__pbtn.is-on {
  background: #fe2c55;
}

.novel-read-page__main {
  flex: 1;
  margin: 0 auto;
  max-width: 860px;
  /* 顶栏与正文卡之间不留空：用户反馈顶部空白浪费视口 */
  padding: 0 20px 32px;
  width: 100%;
}

/* 正文直接铺在页面背景色（纸张/护眼绿/灰白/夜间）上，不叠白卡：用户对照书站参考图确认正文背景就是页色；
   顶内边距归零：用户两轮反馈顶栏与章标题之间仍有空白 */
.novel-read-page__article {
  padding: 0 32px 40px;
}

.novel-read-page__title {
  font-size: 1.4em;
  font-weight: 700;
  margin: 0 0 12px;
}

/* ---------- 就地编辑态：标题输入框 + 整页高 textarea，贴着原正文的位置与宽度 ---------- */
.novel-read-page__edit-title {
  margin-bottom: 12px;
}

.novel-read-page__edit-title :deep(.el-input__inner) {
  font-size: 20px;
  font-weight: 700;
}

.novel-read-page__editor :deep(.el-textarea__inner) {
  /* 白底黑字固定：夜间/纸张主题下输入框自带透明底会看不清 */
  background: #fff;
  color: #333;
  font-size: 16px;
  line-height: 1.9;
  padding: 16px;
}

.novel-read-page__meta {
  border-bottom: 1px solid rgba(0, 0, 0, 0.08);
  color: #8a8a8a;
  display: flex;
  flex-wrap: wrap;
  font-size: 0.75em;
  gap: 16px;
  margin-bottom: 24px;
  padding-bottom: 12px;
}

.is-night .novel-read-page__meta {
  border-bottom-color: rgba(255, 255, 255, 0.1);
}

.novel-read-page__meta-book {
  cursor: pointer;
}

.novel-read-page__meta-book:hover {
  color: #fe2c55;
}

.novel-read-page__body {
  line-height: 1.9;
}

.novel-read-page__p {
  margin: 0 0 1.2em;
  text-indent: 2em;
  text-align: justify;
}

/* 分卷小标（V1.0.21） */
.novel-read-page__volume {
  color: #fe2c55;
}

/* 草稿提醒条（仅作者可见） */
.novel-read-page__draft {
  background: rgba(254, 44, 85, 0.08);
  border: 1px dashed #fe2c55;
  border-radius: 8px;
  color: #fe2c55;
  font-size: 0.8em;
  margin-bottom: 14px;
  padding: 8px 12px;
}

/* 作者有话说（V1.0.21）：区隔背景，弱于正文 */
.novel-read-page__note {
  border-radius: 10px;
  background: rgba(0, 0, 0, 0.04);
  margin-top: 28px;
  padding: 14px 16px;
}

.is-night .novel-read-page__note {
  background: rgba(255, 255, 255, 0.06);
}

.novel-read-page__note-title {
  color: #fe2c55;
  font-size: 0.8em;
  font-weight: 600;
  margin-bottom: 8px;
}

.novel-read-page__note-p {
  font-size: 0.9em;
  line-height: 1.8;
  margin: 0 0 0.6em;
  opacity: 0.85;
  text-indent: 2em;
}

/* 互动条：居右靠正文末尾，不挤占阅读宽度 */
.novel-read-page__interact {
  display: flex;
  font-size: 1.05em;
  justify-content: center;
  margin-top: 30px;
}

.novel-read-page__nav {
  display: flex;
  gap: 10px;
  margin: 0 auto 24px;
  max-width: 860px;
  padding: 0 20px;
  width: 100%;
}

.novel-read-page__navbtn {
  background: rgba(255, 255, 255, 0.75);
  border: 1px solid rgba(0, 0, 0, 0.08);
  border-radius: 6px;
  cursor: pointer;
  flex: 1;
  font-size: 15px;
  padding: 12px 0;
}

.is-night .novel-read-page__navbtn {
  background: rgba(255, 255, 255, 0.06);
  border-color: rgba(255, 255, 255, 0.12);
  color: #999;
}

.novel-read-page__navbtn:hover:not(:disabled) {
  background: #fff;
  color: #fe2c55;
}

.novel-read-page__navbtn:disabled {
  cursor: not-allowed;
  opacity: 0.4;
}

.novel-read-page__navbtn--toc {
  flex: 1.2;
}
</style>
