<script setup>
/**
 * 小说「章节页」：点书城某本书后进入的独立全屏路由（/novel/book/:bookId）。
 *
 * 刻意不做成弹层：一本书动辄几十上百章，弹层里滚网格既挤又丢深链；独立页可以整屏铺章节、
 * 浏览器可收藏/后退，也与参考书站「点书进目录页」的手感一致。本页只拉书壳 + 章节标题
 * （都不含正文），点某一章才跳阅读页现取正文。
 */
import { computed, onMounted, reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { ArrowDown, ArrowLeft, ArrowUp, Delete, Document, EditPen, Plus, Promotion, Reading, Upload } from '@element-plus/icons-vue'
import {
  appendNovelChapters,
  deleteNovelChapter,
  fetchNovelBook,
  fetchNovelBookChapters,
  importNovelEpub,
  moveNovelChapter,
  publishNovelChapter
} from '@/api/work'
import { fetchInteractStatus, fetchNovelProgress, toggleFavorite } from '@/api/interaction'
import { mediaUrl } from '@/utils/media'
import { getBookmark } from '@/utils/novelReader'
import { useAuthStore } from '@/stores/auth'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()

const bookId = computed(() => route.params.bookId)
const loading = ref(true)
const book = ref(null)
const chapters = ref([])
const bookmark = ref(null)
/* 书架收藏（V1.0.21）：board=novel_book 的收藏即「加入书架」，与设备级 localStorage 书签独立 */
const favorited = ref(false)
const favBusy = ref(false)

async function loadFavStatus() {
  try {
    const map = await fetchInteractStatus('novel_book', [bookId.value])
    favorited.value = !!(map?.[String(bookId.value)]?.favorited)
  } catch {
    // silent：拉不到按未收藏渲染
  }
}

async function onToggleFav() {
  if (favBusy.value) return
  favBusy.value = true
  const before = favorited.value
  favorited.value = !before
  try {
    favorited.value = await toggleFavorite('novel_book', bookId.value)
    ElMessage.success(favorited.value ? '已加入书架' : '已移出书架')
  } catch {
    favorited.value = before
  } finally {
    favBusy.value = false
  }
}

/** 服务端续读进度（V1.0.21）：跨设备一致；拉不到降级 localStorage 书签 */
const serverProg = ref(null)
const resumeInfo = computed(() => {
  const p = serverProg.value
  if (p) {
    return {
      chapterId: p.targetId,
      title: p.title || bookmark.value?.title || '上次章节',
      index: chapters.value.findIndex((c) => String(c.id) === String(p.targetId)) + 1,
      progress: p.progress || 0,
      fromServer: true
    }
  }
  if (bookmark.value) return { ...bookmark.value, progress: 0, fromServer: false }
  return null
})

/** 章节目录分页：一页 50 章（一行 5 个 × 10 行，用户指定）；几百章一页铺完既难翻也找不到位置 */
const PAGE_SIZE = 50
const page = ref(1)
const pagedChapters = computed(() => chapters.value.slice((page.value - 1) * PAGE_SIZE, page.value * PAGE_SIZE))

/** 整页滚动容器：body 全局 overflow:hidden，本页自己滚 */
const scroller = ref(null)

/* 分卷分组（V1.0.21）：按 volume 首次出现序把当页章节切成块，无卷归入匿名块；
   gi 保留全局序号（跨页连续），分页翻动不丢章号 */
const grouped = computed(() => {
  const out = []
  let lastKey = Symbol('none')
  pagedChapters.value.forEach((ch, i) => {
    const key = ch.volume || ''
    if (key !== lastKey) {
      out.push({ volume: key, items: [] })
      lastKey = key
    }
    out[out.length - 1].items.push({ ch, gi: (page.value - 1) * PAGE_SIZE + i })
  })
  return out
})

function onPager(p) {
  page.value = p
  scroller.value?.scrollTo({ top: 0 })
}

const coverSrc = computed(() => (book.value?.coverUrl ? mediaUrl(book.value.coverUrl) : ''))

function fmtWords(n) {
  if (!n) return '0'
  return n >= 10000 ? `${(n / 10000).toFixed(1)} 万` : String(n)
}

async function load() {
  loading.value = true
  try {
    book.value = await fetchNovelBook(bookId.value)
    chapters.value = (await fetchNovelBookChapters(bookId.value)) || []
    page.value = 1
    bookmark.value = getBookmark(auth.userId, bookId.value)
    loadFavStatus()
    // 续读以服务端为准（V1.0.21 跨设备同步），顺手翻到上次所在页；失败回退 localStorage
    try {
      serverProg.value = await fetchNovelProgress(bookId.value)
      const at = serverProg.value
        ? chapters.value.findIndex((c) => String(c.id) === String(serverProg.value.targetId))
        : -1
      if (at >= 0) page.value = Math.floor(at / PAGE_SIZE) + 1
    } catch {
      serverProg.value = null
    }
  } catch {
    // request.js 已弹过提示（书不存在/下架/无权限）
  } finally {
    loading.value = false
  }
}

function goBack() {
  router.push({ name: 'live', query: { tab: 'novel' } })
}

function openChapter(ch) {
  router.push({ name: 'novel-read', params: { chapterId: ch.id } })
}

function resume() {
  if (resumeInfo.value) {
    router.push({ name: 'novel-read', params: { chapterId: resumeInfo.value.chapterId } })
  }
}

/* ---------- 发布/追加章节（仅作者） ---------- */
const publishDialog = ref(false)
const publishSaving = ref(false)
const publishForm = reactive({
  title: '',
  content: '',
  afterChapterId: null,
  volume: '',
  draft: false,
  publishAt: null,
  authorNote: ''
})

function openPublish() {
  publishForm.title = ''
  publishForm.content = ''
  publishForm.afterChapterId = null
  publishForm.volume = ''
  publishForm.draft = false
  publishForm.publishAt = null
  publishForm.authorNote = ''
  publishDialog.value = true
}

async function submitPublish() {
  const content = publishForm.content.trim()
  if (!content && !publishForm.draft) {
    ElMessage.warning('请填写章节正文（存草稿可留空）')
    return
  }
  publishSaving.value = true
  try {
    const afterId = publishForm.afterChapterId || null
    // 新章的全局落点：插到第 ai 章后即 ai+1；追加书尾即末尾
    const ai = afterId ? chapters.value.findIndex((c) => String(c.id) === String(afterId)) : -1
    const newIndex = ai >= 0 ? ai + 1 : chapters.value.length
    await appendNovelChapters(bookId.value, [{
      title: publishForm.title.trim(),
      content: content || '（草稿）',
      volume: publishForm.volume.trim() || undefined,
      draft: publishForm.draft || undefined,
      publishAt: publishForm.draft && publishForm.publishAt ? publishForm.publishAt : undefined,
      authorNote: publishForm.authorNote.trim() || undefined
    }], afterId)
    ElMessage.success(publishForm.draft ? '已存为草稿' : '章节已发布')
    publishDialog.value = false
    await load()
    // 翻到新章所在页让作者立刻看到刚发的那章
    page.value = Math.min(
      Math.max(1, Math.ceil(chapters.value.length / PAGE_SIZE)),
      Math.floor(newIndex / PAGE_SIZE) + 1
    )
  } catch {
    // request.js 已弹过提示（非本人/超限/书不存在/锚点章不属于这本书）
  } finally {
    publishSaving.value = false
  }
}

/* ---------- 草稿发布 / EPUB 导入（V1.0.21，仅作者） ---------- */
const publishingId = ref(null)

async function onPublishDraft(ch) {
  try {
    await ElMessageBox.confirm(`立即发布草稿「${ch.title}」？发布后读者即可阅读`, '发布草稿', { type: 'info' })
  } catch {
    return
  }
  publishingId.value = ch.id
  try {
    await publishNovelChapter(bookId.value, ch.id)
    ElMessage.success('已发布')
    await load()
  } catch {
    // request.js 已弹过提示
  } finally {
    publishingId.value = null
  }
}

const epubInput = ref(null)
const epubImporting = ref(false)

function pickEpub() {
  epubInput.value?.click()
}

async function onEpubChange(e) {
  const file = e.target.files && e.target.files[0]
  e.target.value = ''
  if (!file) return
  if (file.size > 64 * 1024 * 1024) {
    ElMessage.warning('EPUB 超过 64MB，请先拆分再导入')
    return
  }
  epubImporting.value = true
  try {
    const n = await importNovelEpub(bookId.value, file)
    ElMessage.success(`EPUB 已导入 ${n} 章`)
    await load()
    page.value = Math.max(1, Math.ceil(chapters.value.length / PAGE_SIZE))
  } catch (err) {
    ElMessage.error('EPUB 导入失败：' + ((err && err.message) || '解析中断'))
  } finally {
    epubImporting.value = false
  }
}

/** 修改已发布章节（仅作者本人）：格子悬停出 ✎，跳阅读页带 edit=1 直接进整页就地编辑态 */
function openEdit(ch) {
  router.push({ name: 'novel-read', params: { chapterId: ch.id }, query: { edit: '1' } })
}

/** 上移/下移（仅作者本人）：↑＝挪到上上章后面（第 2 章上移＝挪到首章前面），↓＝挪到下一章后面；
 *  服务端取两邻中点落位，成功后整页重拉刷新序号 */
const moveBusy = ref(false)

async function move(ch, delta) {
  const i = chapters.value.findIndex((c) => String(c.id) === String(ch.id))
  if (i < 0 || moveBusy.value) {
    return
  }
  const body =
    delta < 0
      ? i === 1
        ? { beforeChapterId: chapters.value[0].id }
        : { afterChapterId: chapters.value[i - 2].id }
      : { afterChapterId: chapters.value[i + 1].id }
  moveBusy.value = true
  try {
    await moveNovelChapter(bookId.value, ch.id, body)
    await load()
    page.value = Math.min(Math.max(1, Math.ceil(chapters.value.length / PAGE_SIZE)), Math.floor((i + delta) / PAGE_SIZE) + 1)
  } catch {
    // request.js 已弹过提示（非本人/章节不属于这本书）
  } finally {
    moveBusy.value = false
  }
}

/** 删除章节（仅作者本人）：逻辑删除，二次确认防误点；删后书壳章节数/字数由服务端回写 */
async function remove(ch) {
  try {
    await ElMessageBox.confirm(`删除章节「${ch.title}」？读者将不再可见（误删可联系后台恢复）`, '删除章节', {
      type: 'warning',
      confirmButtonText: '删除',
      cancelButtonText: '取消'
    })
  } catch {
    return
  }
  try {
    await deleteNovelChapter(bookId.value, ch.id)
    ElMessage.success('章节已删除')
    await load()
  } catch {
    // request.js 已弹过提示
  }
}

onMounted(load)
</script>

<template>
  <div ref="scroller" class="novel-book im-scroll">
    <header class="novel-book__bar">
      <el-button text :icon="ArrowLeft" @click="goBack">书城</el-button>
      <span class="novel-book__bar-title im-ellipsis">{{ book?.title || '书籍' }}</span>
      <!-- 隐藏角标：本页仅作者在书隐藏时能进（非作者 NOT_FOUND），角标提醒作者这本书当前对外不可见 -->
      <el-tag v-if="book?.hidden === 1" type="warning" size="small" effect="dark">已隐藏</el-tag>
      <span class="novel-book__bar-spacer" />
      <!-- 书架收藏（V1.0.21）：独立于设备书签，服务端存储多端一致 -->
      <el-button
        :type="favorited ? 'warning' : 'default'"
        size="small"
        :loading="favBusy && !favorited"
        @click="onToggleFav"
      >{{ favorited ? '★ 已在书架' : '☆ 加入书架' }}</el-button>
      <el-button v-if="book?.mine" type="primary" size="small" :icon="Plus" @click="openPublish">
        发布章节
      </el-button>
      <el-button v-if="book?.mine" size="small" :icon="Upload" :loading="epubImporting" @click="pickEpub">
        EPUB 导入
      </el-button>
      <input ref="epubInput" type="file" accept=".epub,application/epub+zip" hidden @change="onEpubChange" />
    </header>

    <div v-loading="loading" class="novel-book__main">
      <template v-if="book">
        <section class="novel-book__head">
          <img v-if="coverSrc" :src="coverSrc" class="novel-book__cover" alt="" />
          <div v-else class="novel-book__cover novel-book__cover--empty">
            <el-icon :size="40"><Document /></el-icon>
          </div>
          <div class="novel-book__intro">
            <h1 class="novel-book__title">{{ book.title }}</h1>
            <div class="novel-book__meta">
              <span v-if="book.uploaderName">✍ {{ book.uploaderName }}</span>
              <span v-if="book.category">📖 {{ book.category }}</span>
              <span>≡ {{ book.chapterCount || 0 }} 章</span>
              <span>● {{ fmtWords(book.wordCount) }} 字</span>
              <span v-if="book.likeCount">👍 {{ book.likeCount }} 推荐</span>
            </div>
            <p v-if="book.summary" class="novel-book__summary">{{ book.summary }}</p>
          </div>
        </section>

        <div v-if="resumeInfo" class="novel-book__resume" @click="resume">
          <el-icon><Reading /></el-icon>
          <span class="im-ellipsis">
            {{ resumeInfo.fromServer ? '☁ 上次读到' : '🔖 上次读到' }}：第 {{ resumeInfo.index }} 章 · {{ resumeInfo.title }}<template v-if="resumeInfo.progress">（读至 {{ resumeInfo.progress }}%）</template>
          </span>
          <el-button type="primary" size="small" round>续读</el-button>
        </div>

        <!-- 章节网格（V1.0.21 分卷）：按卷切块，卷名单独一行；无卷的书保持平铺观感 -->
        <div v-for="grp in grouped" :key="grp.volume + '-' + grp.items[0].gi" class="novel-book__volume">
          <div v-if="grp.volume" class="novel-book__volume-title">📚 {{ grp.volume }}</div>
          <div class="novel-book__grid">
            <div
              v-for="{ ch, gi } in grp.items"
              :key="ch.id"
              class="novel-book__cell"
              :class="{ 'is-read': resumeInfo && String(resumeInfo.chapterId) === String(ch.id), 'is-draft': ch.status === 0 }"
              :title="ch.title"
              @click="openChapter(ch)"
            >
              <span class="novel-book__no">{{ gi + 1 }}</span>
              <span class="novel-book__cell-title im-ellipsis">{{ ch.title }}</span>
              <el-tag v-if="ch.status === 0" size="small" type="info" effect="plain" class="novel-book__draft-tag">
                {{ ch.publishAt ? '定时' : '草稿' }}
              </el-tag>
              <!-- 仅作者的书悬停露操作组（↑↓ 改序 / ✎ 编辑 / 🗑 删除）；草稿章多露一枚「发布」：.stop 防触发格子的开章跳转 -->
              <span v-if="book?.mine" class="novel-book__cell-acts" @click.stop>
                <el-icon
                  v-if="ch.status === 0"
                  class="novel-book__cell-act"
                  :class="{ 'is-disabled': publishingId === ch.id }"
                  title="立即发布"
                  @click="onPublishDraft(ch)"
                ><Promotion /></el-icon>
                <el-icon
                  class="novel-book__cell-act"
                  :class="{ 'is-disabled': gi === 0 || moveBusy }"
                  title="上移"
                  @click="move(ch, -1)"
                ><ArrowUp /></el-icon>
                <el-icon
                  class="novel-book__cell-act"
                  :class="{ 'is-disabled': gi === chapters.length - 1 || moveBusy }"
                  title="下移"
                  @click="move(ch, 1)"
                ><ArrowDown /></el-icon>
                <el-icon class="novel-book__cell-act" title="修改章节" @click="openEdit(ch)"><EditPen /></el-icon>
                <el-icon class="novel-book__cell-act novel-book__cell-act--danger" title="删除章节" @click="remove(ch)"><Delete /></el-icon>
              </span>
            </div>
          </div>
        </div>
        <div v-if="chapters.length > PAGE_SIZE" class="novel-book__pager">
          <el-pagination
            layout="prev, pager, next, jumper"
            :total="chapters.length"
            :page-size="PAGE_SIZE"
            :current-page="page"
            @current-change="onPager"
          />
        </div>
        <el-empty v-if="!loading && !chapters.length" description="这本书还没有章节" :image-size="70" />
      </template>
    </div>

    <!-- 发布章节弹窗：仅作者本人；标题留空服务端落「未命名章节」，正文上限 20 万字符 -->
    <el-dialog v-model="publishDialog" title="发布章节" width="640px" :close-on-click-modal="false">
      <el-form label-width="72px">
        <el-form-item label="章节标题">
          <el-input v-model="publishForm.title" :maxlength="60" show-word-limit placeholder="留空则落「未命名章节」" />
        </el-form-item>
        <el-form-item v-if="chapters.length" label="插入位置">
          <el-select
            v-model="publishForm.afterChapterId"
            filterable
            clearable
            placeholder="追加到书尾（默认）"
            class="novel-book__insert-select"
          >
            <el-option
              v-for="(c, i) in chapters"
              :key="c.id"
              :label="`插到第 ${i + 1} 章「${c.title}」之后`"
              :value="c.id"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="正文">
          <el-input
            v-model="publishForm.content"
            type="textarea"
            :autosize="{ minRows: 12, maxRows: 20 }"
            placeholder="纯文本正文，上限 200000 字符；换行即段落（存草稿可留空）"
          />
        </el-form-item>
        <!-- V1.0.21 扩展：分卷 / 作者说 / 草稿与定时发布 -->
        <el-form-item label="所属分卷">
          <el-input v-model="publishForm.volume" :maxlength="60" clearable placeholder="可空；同卷名会归为一段，例：第一卷 长夜将至" />
        </el-form-item>
        <el-form-item label="作者说">
          <el-input
            v-model="publishForm.authorNote"
            type="textarea"
            :autosize="{ minRows: 2, maxRows: 4 }"
            :maxlength="1000"
            show-word-limit
            placeholder="章末附言，与正文分开存储（可空）"
          />
        </el-form-item>
        <el-form-item label="发布方式">
          <el-checkbox v-model="publishForm.draft">存为草稿（不公开，可稍后手动发布）</el-checkbox>
          <el-date-picker
            v-if="publishForm.draft"
            v-model="publishForm.publishAt"
            type="datetime"
            value-format="YYYY-MM-DDTHH:mm:ss"
            placeholder="选填：到点自动发布"
            class="novel-book__sched"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="publishDialog = false">取消</el-button>
        <el-button type="primary" :loading="publishSaving" @click="submitPublish">{{ publishForm.draft ? '存草稿' : '发布' }}</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.novel-book {
  background: #f6f7f9;
  /* body 全局 overflow:hidden（聊天布局防误滚），整页滚动只能靠页面自滚容器 */
  height: 100vh;
  overflow-y: auto;
}

.novel-book__bar {
  align-items: center;
  background: #fff;
  border-bottom: 1px solid #ebedf0;
  display: flex;
  gap: 8px;
  padding: 6px 16px;
  position: sticky;
  top: 0;
  z-index: 5;
}

.novel-book__bar-title {
  font-size: 15px;
  font-weight: 600;
  min-width: 0;
}

.novel-book__bar-spacer {
  flex: 1;
}

.novel-book__main {
  margin: 0 auto;
  max-width: 980px;
  padding: 20px 16px 48px;
}

.novel-book__head {
  background: #fff;
  border-radius: 12px;
  display: flex;
  gap: 18px;
  padding: 20px;
}

.novel-book__cover {
  border-radius: 8px;
  flex: none;
  height: 150px;
  object-fit: cover;
  width: 110px;
}

.novel-book__cover--empty {
  align-items: center;
  background: #f2f3f5;
  color: #86909c;
  display: flex;
  justify-content: center;
}

.novel-book__intro {
  min-width: 0;
}

.novel-book__title {
  font-size: 22px;
  font-weight: 700;
  margin: 0 0 8px;
}

.novel-book__meta {
  color: #86909c;
  display: flex;
  flex-wrap: wrap;
  font-size: 13px;
  gap: 14px;
  margin-bottom: 10px;
}

.novel-book__summary {
  color: #4e5969;
  font-size: 13px;
  line-height: 1.7;
  margin: 0;
}

.novel-book__resume {
  align-items: center;
  background: #fff2f5;
  border: 1px solid #ffd7e0;
  border-radius: 10px;
  color: #fe2c55;
  cursor: pointer;
  display: flex;
  font-size: 13px;
  gap: 8px;
  margin: 14px 0 0;
  padding: 10px 14px;
}

.novel-book__resume span {
  flex: 1;
  min-width: 0;
}

/* 章节网格（V1.0.21 分卷）：一行 5 个，窄屏逐级降 4/3/2（与书城卡片自适应同口径） */
.novel-book__grid {
  display: grid;
  gap: 8px;
  grid-template-columns: repeat(5, 1fr);
  margin-top: 16px;
}

/* 分卷块：卷与卷之间拉开距离，卷名置顶 */
.novel-book__volume + .novel-book__volume {
  margin-top: 10px;
}

.novel-book__volume-title {
  color: #1d2129;
  font-size: 14px;
  font-weight: 600;
  margin: 14px 0 2px;
}

.novel-book__cell.is-draft {
  background: #f7f8fa;
  border-style: dashed;
}

.novel-book__cell.is-draft .novel-book__cell-title {
  color: #86909c;
}

.novel-book__draft-tag {
  flex: none;
  transform: scale(0.86);
  transform-origin: right center;
}

.novel-book__sched {
  margin-left: 12px;
  width: 220px;
}

.novel-book__pager {
  display: flex;
  justify-content: center;
  margin-top: 16px;
}

.novel-book__cell {
  align-items: center;
  background: #fff;
  border: 1px solid #eef0f3;
  border-radius: 8px;
  cursor: pointer;
  display: flex;
  gap: 6px;
  min-width: 0;
  padding: 10px 12px;
  transition: background 0.15s, border-color 0.15s;
}

.novel-book__cell:hover {
  background: #fff2f5;
  border-color: #ffd7e0;
}

.novel-book__cell.is-read {
  border-color: #fe2c55;
}

.novel-book__no {
  color: #86909c;
  flex: none;
  font-size: 12px;
  font-variant-numeric: tabular-nums;
}

.novel-book__cell-title {
  color: #1d2129;
  flex: 1;
  font-size: 13px;
  min-width: 0;
}

/* 章节操作组（↑↓/✎/🗑）：平时隐藏，悬停格子才露，避免非悬停态网格密密麻麻全是图标 */
.novel-book__cell-acts {
  align-items: center;
  display: none;
  flex: none;
  gap: 5px;
}

.novel-book__cell:hover .novel-book__cell-acts {
  display: inline-flex;
}

.novel-book__cell-act {
  color: #fe2c55;
  font-size: 14px;
}

.novel-book__cell-act--danger {
  color: #f53f3f;
}

.novel-book__cell-act.is-disabled {
  color: #c9cdd4;
  cursor: not-allowed;
}

.novel-book__insert-select {
  width: 100%;
}

@media (max-width: 900px) {
  .novel-book__grid {
    grid-template-columns: repeat(4, 1fr);
  }
}

@media (max-width: 700px) {
  .novel-book__grid {
    grid-template-columns: repeat(3, 1fr);
  }

  .novel-book__head {
    flex-direction: column;
  }
}

@media (max-width: 520px) {
  .novel-book__grid {
    grid-template-columns: repeat(2, 1fr);
  }
}
</style>
