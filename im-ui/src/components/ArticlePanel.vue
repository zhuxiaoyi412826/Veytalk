<script setup>
/**
 * 直播页「文章」板块（作者侧全部 UI）。
 *
 * 从 Live.vue 抽出来独立成组件——Live.vue 已逾 4000 行，把文章的列表 / 阅读 / 撰写
 * 三块 UI 再塞进去只会让它更难维护；这个组件自持状态、自带分页，Live.vue 只需在
 * tab 切到 article 时挂上它。
 *
 * 两个子视图：「广场」看已发布（status=2），「我的」看自己全部状态（含草稿/待审/驳回）。
 * 撰写走 Markdown，右侧实时预览；封面与正文图片都经 im-file 上传（article_cover / article_img），
 * 落库的是受控地址，阅读时由 MarkdownView 统一转 blob 渲染。
 * 正文另支持导入本地 Markdown 文档：纯前端读文本灌入正文（文档本体不落 im-file），
 * 因为正文本来就是 Markdown 原文落库，导入与手打对后端无任何区别。
 */
import { reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { EditPen, Picture, Document, Upload } from '@element-plus/icons-vue'
import {
  fetchArticlePage,
  fetchMyArticles,
  fetchArticleDetail,
  fetchArticleCategories,
  createArticle,
  updateArticle,
  submitArticle,
  updateArticleHidden,
  updateArticleCategory,
  deleteArticle
} from '@/api/article'
import { uploadFileSmart } from '@/api/file'
import { fetchTarget, recordHistory, toggleFavorite } from '@/api/interaction'
import { mediaUrl } from '@/utils/media'
import UserAvatar from '@/components/UserAvatar.vue'
import MarkdownView from '@/components/MarkdownView.vue'
import WorkCollectList from '@/components/WorkCollectList.vue'
import WorkCommentDialog from '@/components/WorkCommentDialog.vue'
import WorkInteractBar from '@/components/WorkInteractBar.vue'

/* ---------- 状态字典 ---------- */
const STATUS_TEXT = { 0: '草稿', 1: '待审核', 2: '已发布', 3: '已驳回', 4: '已下架' }
const STATUS_TAG = { 0: 'info', 1: 'warning', 2: 'success', 3: 'danger', 4: 'info' }

/* ---------- 列表：广场 / 我的 ---------- */
const subTab = ref('square')
const list = ref([])
const loading = ref(false)
const query = reactive({ current: 1, size: 12, total: 0 })

/* 「我的」子页签（V1.0.21）：我的作品 / 收藏 / 历史记录，与其余板块同一形态 */
const MINE_TABS = [
  { key: 'works', label: '我的作品' },
  { key: 'favorites', label: '收藏' },
  { key: 'history', label: '历史记录' }
]
const mineTab = ref('works')
const collectRef = ref(null)

function switchMineTab(key) {
  if (mineTab.value === key) return
  mineTab.value = key
}

/* 评论弹层：board 固定 article，一层挂在全局 */
const cmtVisible = ref(false)
const cmtId = ref(null)
const cmtTitle = ref('')

function openComments(item) {
  cmtId.value = item.id
  cmtTitle.value = item.title
  cmtVisible.value = true
}

/** 收藏/历史行点击：board 恒为 article，拉最新详情后进阅读层 */
async function onCollectOpen(item) {
  try {
    await fetchTarget(item.board, item.targetId)
    openRead({ id: item.targetId, title: item.title })
  } catch {
    ElMessage.info('该文章已删除或不可见')
    collectRef.value?.reload()
  }
}

async function onCollectRemove(item) {
  try {
    await toggleFavorite('article', item.targetId)
    ElMessage.success('已取消收藏')
    collectRef.value?.reload()
  } catch {
    // request.js 已弹过提示
  }
}

/* ---------- 分类栏（与图片/音乐/小说同一形态） ----------
 * 分类名由后台字典（type=article）驱动，不硬编码；FALLBACK_CATS 仅作为接口未回前的兑底，
 * 拉到后整体替换。首项固定「全部」（不过滤），与后端 resolveFilterCategory 同一口径。 */
const FALLBACK_CATS = ['全部', '综合', '技术', '生活', '随笔', '教程']
const categories = ref([...FALLBACK_CATS])
const filter = reactive({ category: '全部' })

async function loadCategories() {
  try {
    const names = await fetchArticleCategories()
    if (Array.isArray(names) && names.length) {
      categories.value = ['全部', ...names]
    }
  } catch {
    // 静默失败：保留兑底分类，request.js 的 silent 不弹提示
  }
}

async function loadList() {
  loading.value = true
  try {
    const params = { current: query.current, size: query.size }
    let page
    if (subTab.value === 'square') {
      // 分类过滤仅广场生效（“全部”不限）；“我的”看本人全状态，不按分类筛
      if (filter.category && filter.category !== '全部') {
        params.category = filter.category
      }
      page = await fetchArticlePage(params)
    } else {
      page = await fetchMyArticles(params)
    }
    list.value = page?.records || []
    query.total = page?.total || 0
  } catch {
    // request.js 已弹过提示
  } finally {
    loading.value = false
  }
}

function switchCategory(cat) {
  if (filter.category === cat) {
    return
  }
  filter.category = cat
  query.current = 1
  loadList()
}

function switchSubTab(tab) {
  if (subTab.value === tab) {
    return
  }
  subTab.value = tab
  mineTab.value = 'works'
  query.current = 1
  loadList()
}

function onPageChange(p) {
  query.current = p
  loadList()
}

function coverSrc(item) {
  return item.coverUrl ? mediaUrl(item.coverUrl) : ''
}

/* ---------- 阅读 ---------- */
const readVisible = ref(false)
const reading = ref(null)
const readLoading = ref(false)

async function openRead(item) {
  readVisible.value = true
  readLoading.value = true
  reading.value = null
  recordHistory({ board: 'article', targetId: item.id })
  try {
    reading.value = await fetchArticleDetail(item.id)
  } catch {
    readVisible.value = false
  } finally {
    readLoading.value = false
  }
}

/* ---------- 撰写 / 编辑 ---------- */
const editVisible = ref(false)
const editSaving = ref(false)
const editingId = ref(null)
const coverUploading = ref(false)
const imgUploading = ref(false)
const form = reactive({ title: '', category: '综合', summary: '', content: '', coverFileId: null, coverRaw: '' })

function resetForm() {
  editingId.value = null
  form.title = ''
  form.category = '综合'
  form.summary = ''
  form.content = ''
  form.coverFileId = null
  form.coverRaw = ''
}

function openCreate() {
  resetForm()
  // 撰写时默认带上当前分类栏选中的分类（“全部”不是真分类，退回“综合”）
  if (filter.category && filter.category !== '全部') {
    form.category = filter.category
  }
  editVisible.value = true
}

async function openEdit(item) {
  resetForm()
  try {
    const detail = await fetchArticleDetail(item.id)
    editingId.value = detail.id
    form.title = detail.title || ''
    form.category = detail.category || '综合'
    form.summary = detail.summary || ''
    form.content = detail.content || ''
    form.coverFileId = detail.coverFileId || null
    form.coverRaw = detail.coverUrl || ''
    editVisible.value = true
  } catch {
    // 拉不到详情（如已发布非本人不可编辑），错误提示已由拦截器弹出
  }
}

/** 封面上传：走 article_cover，成功后落 coverFileId 并即时预览受控地址。
 * ★ FileVO 的文件主键叫 fileId，不是 id（取 vo.id 会得到 undefined，封面静默丢失） */
const coverInput = ref(null)
function pickCover() {
  coverInput.value && coverInput.value.click()
}
async function onCoverChange(e) {
  const file = e.target.files && e.target.files[0]
  e.target.value = ''
  if (!file) {
    return
  }
  coverUploading.value = true
  try {
    const vo = await uploadFileSmart(file, 'article_cover')
    if (vo && vo.fileId) {
      form.coverFileId = vo.fileId
      form.coverRaw = `/api/file/download/${vo.fileId}`
    }
  } catch {
    ElMessage.error('封面上传失败')
  } finally {
    coverUploading.value = false
  }
}

/** 正文插图：走 article_img，拿到 fileId 后把受控地址按 Markdown 图片语法插进光标处（主键同样是 fileId） */
const imgInput = ref(null)
const contentArea = ref(null)
function pickImage() {
  imgInput.value && imgInput.value.click()
}
async function onImageChange(e) {
  const file = e.target.files && e.target.files[0]
  e.target.value = ''
  if (!file) {
    return
  }
  imgUploading.value = true
  try {
    const vo = await uploadFileSmart(file, 'article_img')
    if (vo && vo.fileId) {
      insertAtCursor(`![图片](/api/file/download/${vo.fileId})`)
    }
  } catch {
    ElMessage.error('图片上传失败')
  } finally {
    imgUploading.value = false
  }
}

/** 导入 Markdown 文档：本地读文本灌入正文，不经 im-file、零后端改动（正文本就是 Markdown 原文落库）。
 * 守卫：≤5MB（防浏览器卡死）、必须 UTF-8（出现替换符 \uFFFD 即拒收，避免 GBK 文档灌成乱码）；
 * 正文已有内容时询问「替换 / 追加 / 放弃」；标题为空时取文档首个标题行，退化用文件名（截 120 对齐后端 TITLE_MAX）。 */
const MD_MAX_SIZE = 5 * 1024 * 1024
const mdInput = ref(null)
function pickMarkdown() {
  mdInput.value && mdInput.value.click()
}
async function onMdFileChange(e) {
  const file = e.target.files && e.target.files[0]
  e.target.value = ''
  if (!file) {
    return
  }
  if (file.size > MD_MAX_SIZE) {
    ElMessage.error('文档过大，请控制在 5MB 以内')
    return
  }
  let text = ''
  try {
    text = await file.text()
  } catch {
    ElMessage.error('读取文档失败')
    return
  }
  if (text.includes('\uFFFD')) {
    ElMessage.error('文档不是 UTF-8 编码，已出现乱码，请转存为 UTF-8 后重试')
    return
  }
  if (!text.trim()) {
    ElMessage.warning('文档内容为空')
    return
  }
  if (form.content.trim()) {
    try {
      await ElMessageBox.confirm('正文已有内容，导入的文档如何处理？', '导入文档', {
        distinguishCancelAndClose: true,
        confirmButtonText: '替换正文',
        cancelButtonText: '追加到末尾',
        type: 'warning'
      })
      form.content = text
    } catch (act) {
      if (act !== 'cancel') {
        return // 点 X 关闭 = 放弃导入
      }
      form.content = `${form.content.replace(/\s+$/, '')}\n\n${text}`
    }
  } else {
    form.content = text
  }
  if (!form.title.trim()) {
    form.title = deriveTitle(text, file.name)
  }
  ElMessage.success(`已导入「${file.name}」`)
}

/** 从文档提取标题：首个 Markdown 标题行（# …）优先，否则用去扩展名的文件名 */
function deriveTitle(text, fileName) {
  const heading = text
    .split('\n')
    .map((l) => l.trim())
    .find((l) => /^#+\s+/.test(l))
  const base = heading ? heading.replace(/^#+\s*/, '') : fileName.replace(/\.(md|markdown|txt)$/i, '')
  return base.trim().slice(0, 120)
}

function insertAtCursor(text) {
  const el = contentArea.value
  const snippet = `\n\n${text}\n`
  if (el && typeof el.selectionStart === 'number') {
    const start = el.selectionStart
    form.content = form.content.slice(0, start) + snippet + form.content.slice(el.selectionEnd)
    requestAnimationFrame(() => {
      el.focus()
      const pos = start + snippet.length
      el.setSelectionRange(pos, pos)
    })
  } else {
    form.content += snippet
  }
}

/** 存草稿（action=draft）或提交审核（action=submit） */
async function saveArticle(action) {
  if (!form.title.trim()) {
    ElMessage.warning('请填写标题')
    return
  }
  if (!form.content.trim()) {
    ElMessage.warning('请填写正文')
    return
  }
  editSaving.value = true
  try {
    const body = {
      title: form.title.trim(),
      category: (form.category || '').trim() || undefined,
      summary: form.summary.trim() || undefined,
      content: form.content,
      coverFileId: form.coverFileId || undefined,
      action
    }
    if (editingId.value) {
      await updateArticle(editingId.value, body)
    } else {
      await createArticle(body)
    }
    ElMessage.success(action === 'submit' ? '已提交审核' : '已存草稿')
    editVisible.value = false
    loadList()
  } catch {
    // 错误提示已由拦截器弹出
  } finally {
    editSaving.value = false
  }
}

/* ---------- 提交草稿 / 删除（我的列表） ---------- */
async function onSubmitDraft(item) {
  try {
    await submitArticle(item.id)
    ElMessage.success('已提交审核')
    loadList()
  } catch {
    // 错误提示已由拦截器弹出
  }
}

async function onRemove(item) {
  try {
    await ElMessageBox.confirm(`确定删除文章「${item.title}」吗？删除后不可恢复。`, '删除文章', {
      type: 'warning',
      confirmButtonText: '删除',
      confirmButtonClass: 'el-button--danger'
    })
  } catch {
    return
  }
  try {
    await deleteArticle(item.id)
    ElMessage.success('已删除')
    loadList()
  } catch {
    // 错误提示已由拦截器弹出
  }
}

/* ---------- 隐藏/取消隐藏（仅已发布文章，「我的」列表） ---------- */
async function onToggleHidden(item) {
  const hide = item.hidden !== 1
  const tip = hide
    ? '隐藏后广场与详情对其他人不可见，你自己仍能在「我的」里看到并随时取消隐藏。'
    : '取消隐藏后这篇文章重新在广场对所有人可见。'
  try {
    await ElMessageBox.confirm(tip, hide ? '隐藏文章' : '取消隐藏文章', { type: 'warning' })
  } catch {
    return
  }
  try {
    await updateArticleHidden(item.id, hide)
    item.hidden = hide ? 1 : 0
    ElMessage.success(hide ? '已隐藏' : '已取消隐藏')
  } catch {
    // 错误提示已由拦截器弹出
  }
}

/* ---------- 改分类（作者自助，不重走编辑表单） ----------
 * 与编辑不同：只改 category 一列，不拉正文回来、不触发重新送审（草稿/待审/已发布均可改）。
 * 分类选项复用已加载的 categories（去掉「全部」这个非真分类），后端 requireEnabledName 会再校验一次。 */
const catVisible = ref(false)
const catSaving = ref(false)
const catItem = ref(null)
const catValue = ref('')

function openCategory(item) {
  catItem.value = item
  catValue.value = item.category || '综合'
  catVisible.value = true
}

async function submitCategory() {
  const item = catItem.value
  if (!item || catSaving.value) return
  if (!catValue.value) {
    ElMessage.warning('请选择分类')
    return
  }
  // 幂等：没改就不发请求，直接关层
  if (catValue.value === item.category) {
    catVisible.value = false
    return
  }
  catSaving.value = true
  try {
    await updateArticleCategory(item.id, catValue.value)
    item.category = catValue.value
    ElMessage.success('已修改分类')
    catVisible.value = false
  } catch {
    // 错误提示已由拦截器弹出
  } finally {
    catSaving.value = false
  }
}

/* ---------- 「我的」卡片设置菜单 ---------- */
/** 命令分发：编辑/提交审核/改分类/隐藏/删除收进右上角一个下拉；
 *  广场（公开流）不渲染该下拉，别人与自己的已发布文章都只展示内容本身。 */
function onSettingCommand(cmd, item) {
  if (cmd === 'edit') openEdit(item)
  else if (cmd === 'submit') onSubmitDraft(item)
  else if (cmd === 'category') openCategory(item)
  else if (cmd === 'hidden') onToggleHidden(item)
  else if (cmd === 'delete') onRemove(item)
}

/* ---------- 首次挂载 ---------- */
loadCategories()
loadList()
</script>

<template>
  <div class="article-panel">
    <!-- 子视图切换 + 撰写入口 -->
    <div class="article-panel__head">
      <div class="article-panel__tabs">
        <el-radio-group :model-value="subTab" size="default" @change="switchSubTab">
          <el-radio-button value="square">广场</el-radio-button>
          <el-radio-button value="mine">我的</el-radio-button>
        </el-radio-group>
      </div>
      <div class="article-panel__actions">
        <span class="article-panel__count">共 {{ query.total }} 篇</span>
        <el-button type="primary" :icon="EditPen" @click="openCreate">写文章</el-button>
      </div>
    </div>

    <!-- 「我的」子页签：我的作品 / 收藏 / 历史记录（V1.0.21） -->
    <div v-if="subTab === 'mine'" class="article-panel__subtabs">
      <span
        v-for="t in MINE_TABS"
        :key="t.key"
        class="article-panel__subtab"
        :class="{ 'is-active': mineTab === t.key }"
        @click="switchMineTab(t.key)"
      >{{ t.label }}</span>
    </div>

    <!-- 分类栏（仅广场）：与图片/音乐/小说同形态的胶囊按钮组 -->
    <div v-if="subTab === 'square'" class="article-panel__cats">
      <button
        v-for="cat in categories"
        :key="cat"
        type="button"
        class="article-cat"
        :class="{ 'article-cat--active': filter.category === cat }"
        @click="switchCategory(cat)"
      >{{ cat }}</button>
    </div>

    <!-- 列表卡片：「我的」切到收藏/历史子页签时换成通用列表 -->
    <div v-if="subTab !== 'mine' || mineTab === 'works'" v-loading="loading" class="article-grid">
      <div v-for="item in list" :key="item.id" class="article-card" @click="openRead(item)">
        <div class="article-card__cover">
          <img v-if="coverSrc(item)" :src="coverSrc(item)" alt="" />
          <div v-else class="article-card__placeholder">
            <el-icon :size="30"><Document /></el-icon>
          </div>
          <el-tag
            v-if="subTab === 'mine'"
            class="article-card__status"
            :type="STATUS_TAG[item.status]"
            size="small"
            effect="dark"
          >
            {{ STATUS_TEXT[item.status] }}
          </el-tag>
          <el-tag
            v-if="subTab === 'mine' && item.hidden === 1"
            class="article-card__hidden"
            type="warning"
            size="small"
            effect="dark"
          >
            已隐藏
          </el-tag>
          <!-- 设置入口只在「我的」：广场（公开流）不露任何管理操作，只展示文章本身 -->
          <el-dropdown
            v-if="subTab === 'mine'"
            trigger="click"
            class="article-card__set"
            @command="(cmd) => onSettingCommand(cmd, item)"
          >
            <span class="article-card__set-btn" title="设置" @click.stop>
              <el-icon><Setting /></el-icon>
            </span>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item v-if="item.status === 0 || item.status === 3" command="edit">编辑</el-dropdown-item>
                <el-dropdown-item v-if="item.status === 0 || item.status === 3" command="submit">提交审核</el-dropdown-item>
                <el-dropdown-item command="category">改分类</el-dropdown-item>
                <el-dropdown-item v-if="item.status === 2" command="hidden">{{ item.hidden === 1 ? '取消隐藏' : '隐藏' }}</el-dropdown-item>
                <el-dropdown-item command="delete" divided>删除</el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
        </div>
        <div class="article-card__body">
          <div class="article-card__title im-two-line">{{ item.title }}</div>
          <div class="article-card__summary im-two-line">{{ item.summary || '暂无摘要' }}</div>
          <div class="article-card__meta">
            <UserAvatar :src="item.authorAvatar" :name="item.authorName" :size="20" />
            <span class="im-ellipsis article-card__author">{{ item.authorName }}</span>
            <span v-if="item.category" class="article-card__cat">{{ item.category }}</span>
            <span class="article-card__views">👁 {{ item.viewCount || 0 }}</span>
          </div>
          <div v-if="item.status === 3 && item.rejectReason" class="article-card__reject">
            驳回：{{ item.rejectReason }}
          </div>
          <!-- 互动只对已发布文章开放：草稿/待审/驳回/下架不露收藏入口 -->
          <div v-if="item.status === 2" class="article-card__interact" @click.stop>
            <WorkInteractBar board="article" :id="item.id" @comment="openComments(item)" />
          </div>
        </div>
      </div>
      <el-empty
        v-if="!loading && !list.length"
        :description="subTab === 'square' ? '还没有已发布的文章' : '你还没有写过文章'"
        class="article-grid__empty"
      />
    </div>
    <WorkCollectList
      v-else
      ref="collectRef"
      :mode="mineTab"
      board="article"
      @open="onCollectOpen"
      @remove="onCollectRemove"
    />

    <div v-if="(subTab !== 'mine' || mineTab === 'works') && query.total > query.size" class="article-panel__pager">
      <el-pagination
        layout="prev, pager, next"
        :total="query.total"
        :page-size="query.size"
        :current-page="query.current"
        @current-change="onPageChange"
      />
    </div>

    <!-- 阅读弹窗 -->
    <el-dialog v-model="readVisible" title="正文" width="760px" top="6vh" class="article-read__dialog">
      <div v-loading="readLoading" class="article-read">
        <template v-if="reading">
          <h2 class="article-read__title">{{ reading.title }}</h2>
          <div class="article-read__meta">
            <UserAvatar :src="reading.authorAvatar" :name="reading.authorName" :size="26" />
            <span class="article-read__author">{{ reading.authorName }}</span>
            <el-tag v-if="reading.category" size="small" effect="plain">{{ reading.category }}</el-tag>
            <span class="article-read__views">👁 {{ reading.viewCount || 0 }}</span>
            <el-tag :type="STATUS_TAG[reading.status]" size="small">{{ STATUS_TEXT[reading.status] }}</el-tag>
            <WorkInteractBar
              v-if="reading.status === 2"
              board="article"
              :id="reading.id"
              class="article-read__interact"
              @comment="openComments(reading)"
            />
          </div>
          <img v-if="coverSrc(reading)" :src="coverSrc(reading)" class="article-read__cover" alt="" />
          <MarkdownView :content="reading.content" class="article-read__content" />
        </template>
      </div>
    </el-dialog>

    <!-- 文章评论弹层：全板块通用组件，board=article -->
    <WorkCommentDialog v-model="cmtVisible" board="article" :target-id="cmtId" :title="cmtTitle" />

    <!-- 改分类弹层：仅作者本人，把文章改挂到另一个启用分类下（不重新送审） -->
    <el-dialog v-model="catVisible" title="修改所属分类" width="400px" :close-on-click-modal="false">
      <div class="article-cat-dialog">
        <div class="article-cat-dialog__title im-ellipsis">{{ catItem?.title }}</div>
        <el-select v-model="catValue" placeholder="选择分类" class="article-cat-dialog__select">
          <el-option v-for="cat in categories.filter((c) => c !== '全部')" :key="cat" :label="cat" :value="cat" />
        </el-select>
        <div class="article-cat-dialog__hint">当前：{{ catItem?.category || '综合' }}；改分类不会重新触发审核</div>
      </div>
      <template #footer>
        <el-button :disabled="catSaving" @click="catVisible = false">取消</el-button>
        <el-button type="primary" :loading="catSaving" @click="submitCategory">保存</el-button>
      </template>
    </el-dialog>

    <!-- 撰写 / 编辑弹窗 -->
    <el-dialog
      v-model="editVisible"
      :title="editingId ? '编辑文章' : '写文章'"
      width="920px"
      top="5vh"
      :close-on-click-modal="false"
      class="article-edit__dialog"
    >
      <div class="article-edit">
        <el-input v-model="form.title" maxlength="120" show-word-limit placeholder="标题（必填，最多 120 字）" />
        <el-select
          v-model="form.category"
          class="article-edit__category"
          filterable
          allow-create
          default-first-option
          placeholder="选择分类（可输入新分类）"
        >
          <el-option v-for="cat in categories.filter((c) => c !== '全部')" :key="cat" :label="cat" :value="cat" />
        </el-select>
        <el-input
          v-model="form.summary"
          type="textarea"
          :rows="2"
          maxlength="255"
          show-word-limit
          resize="none"
          placeholder="摘要（选填，空则由服务端从正文截取）"
          class="article-edit__summary"
        />
        <!-- 封面 -->
        <div class="article-edit__cover">
          <el-button :loading="coverUploading" :icon="Picture" @click="pickCover">
            {{ form.coverFileId ? '更换封面' : '上传封面' }}
          </el-button>
          <img v-if="form.coverRaw" :src="mediaUrl(form.coverRaw)" class="article-edit__cover-img" alt="" />
          <el-button v-if="form.coverFileId" text type="danger" @click="form.coverFileId = null; form.coverRaw = ''">
            移除封面
          </el-button>
          <input ref="coverInput" type="file" accept="image/*" hidden @change="onCoverChange" />
          <input ref="imgInput" type="file" accept="image/*" hidden @change="onImageChange" />
          <input
            ref="mdInput"
            type="file"
            accept=".md,.markdown,.txt,text/markdown,text/plain"
            hidden
            @change="onMdFileChange"
          />
        </div>
        <!-- 正文 + 实时预览 -->
        <div class="article-edit__editor">
          <div class="article-edit__pane">
            <div class="article-edit__pane-bar">
              <span>Markdown 正文</span>
              <div class="article-edit__pane-ops">
                <el-button size="small" :icon="Upload" @click="pickMarkdown">导入文档</el-button>
                <el-button size="small" :loading="imgUploading" :icon="Picture" @click="pickImage">插入图片</el-button>
              </div>
            </div>
            <el-input
              ref="contentArea"
              v-model="form.content"
              type="textarea"
              :autosize="{ minRows: 16, maxRows: 24 }"
              placeholder="支持 Markdown：# 标题、**加粗**、- 列表、`代码`、![图片](地址)…"
            />
          </div>
          <div class="article-edit__pane">
            <div class="article-edit__pane-bar"><span>实时预览</span></div>
            <div class="article-edit__preview">
              <MarkdownView :content="form.content" />
            </div>
          </div>
        </div>
      </div>
      <template #footer>
        <el-button @click="editVisible = false">取消</el-button>
        <el-button :loading="editSaving" @click="saveArticle('draft')">存草稿</el-button>
        <el-button type="primary" :loading="editSaving" @click="saveArticle('submit')">提交审核</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.article-panel__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 14px;
  flex-wrap: wrap;
  gap: 10px;
}

.article-panel__actions {
  display: flex;
  align-items: center;
  gap: 12px;
}

.article-panel__count {
  color: var(--el-text-color-secondary);
  font-size: 13px;
}

.article-panel__cats {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-bottom: 14px;
}

/* 「我的」子页签：下划线式，与其余板块同形态（颜色走 Element 变量以适配深色） */
.article-panel__subtabs {
  display: flex;
  gap: 18px;
  margin: -4px 0 12px;
  border-bottom: 1px solid var(--el-border-color-lighter);
  padding-left: 2px;
}

.article-panel__subtab {
  position: relative;
  padding: 6px 2px 8px;
  font-size: 13px;
  color: var(--el-text-color-regular);
  cursor: pointer;
}

.article-panel__subtab.is-active {
  color: var(--el-color-primary);
  font-weight: 600;
}

.article-panel__subtab.is-active::after {
  content: '';
  position: absolute;
  left: 0;
  right: 0;
  bottom: -1px;
  height: 2px;
  border-radius: 2px;
  background: var(--el-color-primary);
}

.article-card__interact {
  margin-top: 8px;
}

.article-read__interact {
  margin-left: auto;
}

.article-cat {
  border: 1px solid var(--el-border-color-lighter);
  background: var(--el-bg-color-overlay);
  color: var(--el-text-color-regular);
  border-radius: 16px;
  padding: 4px 14px;
  font-size: 13px;
  cursor: pointer;
  transition: all 0.15s;
}

.article-cat:hover {
  border-color: var(--el-color-primary-light-5);
  color: var(--el-color-primary);
}

.article-cat--active {
  background: var(--el-color-primary);
  border-color: var(--el-color-primary);
  color: #fff;
}

.article-card__cat {
  padding: 1px 8px;
  border-radius: 10px;
  background: var(--el-color-primary-light-9);
  color: var(--el-color-primary);
  font-size: 11px;
}

.article-edit__category {
  width: 240px;
}

/* 改分类弹层 */
.article-cat-dialog {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.article-cat-dialog__title {
  font-size: 14px;
  color: var(--el-text-color-primary);
}

.article-cat-dialog__select {
  width: 100%;
}

.article-cat-dialog__hint {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.article-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(240px, 1fr));
  gap: 14px;
  min-height: 120px;
}

.article-grid__empty {
  grid-column: 1 / -1;
}

.article-card {
  background: var(--el-bg-color-overlay);
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 10px;
  overflow: hidden;
  cursor: pointer;
  transition: box-shadow 0.2s, transform 0.2s;
  display: flex;
  flex-direction: column;
}

.article-card:hover {
  box-shadow: 0 6px 18px rgba(0, 0, 0, 0.12);
  transform: translateY(-2px);
}

.article-card__cover {
  position: relative;
  aspect-ratio: 16 / 9;
  background: var(--el-fill-color-light);
}

.article-card__cover img {
  width: 100%;
  height: 100%;
  object-fit: cover;
  display: block;
}

.article-card__placeholder {
  width: 100%;
  height: 100%;
  display: flex;
  align-items: center;
  justify-content: center;
  color: var(--el-text-color-placeholder);
}

.article-card__status {
  position: absolute;
  top: 8px;
  left: 8px;
}

/* 隐藏 tag 放右下角：右上角让位给设置按钮 */
.article-card__hidden {
  position: absolute;
  bottom: 8px;
  right: 8px;
}

/* 「我的」卡片右上角的设置按钮：广场不渲染，常显更直观 */
.article-card__set {
  position: absolute;
  top: 8px;
  right: 8px;
  z-index: 2;
}

.article-card__set-btn {
  align-items: center;
  background: rgba(0, 0, 0, 0.55);
  border-radius: 50%;
  color: #fff;
  cursor: pointer;
  display: flex;
  height: 26px;
  justify-content: center;
  width: 26px;
}

.article-card__set-btn:hover {
  background: rgba(0, 0, 0, 0.75);
}

.article-card__body {
  padding: 10px 12px 12px;
  display: flex;
  flex-direction: column;
  gap: 8px;
  flex: 1;
}

.article-card__title {
  font-size: 15px;
  font-weight: 600;
  line-height: 1.4;
}

.article-card__summary {
  font-size: 13px;
  color: var(--el-text-color-secondary);
  line-height: 1.5;
  min-height: 38px;
}

.article-card__meta {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.article-card__author {
  max-width: 90px;
}

.article-card__views {
  margin-left: auto;
}

.article-card__reject {
  font-size: 12px;
  color: var(--el-color-danger);
  background: var(--el-color-danger-light-9);
  padding: 4px 8px;
  border-radius: 6px;
}

.article-panel__pager {
  display: flex;
  justify-content: center;
  margin-top: 18px;
}

/* 阅读 */
.article-read {
  min-height: 120px;
  max-height: 72vh;
  overflow: auto;
}

.article-read__title {
  margin: 0 0 12px;
  font-size: 22px;
}

.article-read__meta {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 13px;
  color: var(--el-text-color-secondary);
  margin-bottom: 12px;
}

.article-read__views {
  margin-left: auto;
}

.article-read__cover {
  width: 100%;
  border-radius: 8px;
  margin-bottom: 14px;
}

/* 编辑 */
.article-edit {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.article-edit__cover {
  display: flex;
  align-items: center;
  gap: 10px;
}

.article-edit__cover-img {
  width: 84px;
  height: 48px;
  object-fit: cover;
  border-radius: 6px;
  border: 1px solid var(--el-border-color-lighter);
}

.article-edit__editor {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 12px;
}

.article-edit__pane {
  display: flex;
  flex-direction: column;
  gap: 6px;
  min-width: 0;
}

.article-edit__pane-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 13px;
  color: var(--el-text-color-secondary);
}

.article-edit__pane-ops {
  display: flex;
  align-items: center;
}

.article-edit__preview {
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 8px;
  padding: 10px 14px;
  height: 420px;
  overflow: auto;
  background: var(--el-bg-color);
}

@media (max-width: 720px) {
  .article-edit__editor {
    grid-template-columns: 1fr;
  }
}
</style>
