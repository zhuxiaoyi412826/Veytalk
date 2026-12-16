<script setup>
/**
 * 直播页「图片 / 音乐 / 小说」三个新板块共用的信息流组件。
 *
 * 一份组件吃三个板块：三张表的列口径在库里已对齐（计数列统一 play_count）、后端三个
 * 控制器形状完全一致、VO 也刻意只有一个 WorkVO，所以这里只需按 props.type 分支渲染卡片
 * 与发布表单，布局（左一级频道 + 顶搜索/二级分类 + 自适应网格）与视频板块同构。
 *
 * 刻意不改 Live.vue 里的视频板块、也不复用它的模板：那 4600 行已经上线跑通，
 * 把三种新形态塞进去等于把已验证的功能拖进回归风险；新板块独立成组件，Live.vue 只挂标签。
 *
 * 一处与视频不同的取舍：音乐**不做卡片内联 <audio>**。mediaUrl 是「首次返回空串 + 后台取
 * blob」的异步模型，15 张卡片各挂一个 audio 会一次性拉 15 个音频文件；改成点卡片后在网格
 * 上方起一个播放条，同时只有一个源在取内容，行为也与视频板块一致。
 */
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Document, Picture, Search } from '@element-plus/icons-vue'
import {
  appendNovelChapters,
  createNovelBook,
  createWork,
  deleteWork,
  fetchNovelBookPage,
  fetchWorkCategories,
  fetchWorkDetail,
  fetchWorkPage,
  offlineNovelBook,
  reportWorkPlay,
  updateNovelBookCategory,
  updateNovelBookHidden,
  updateWork,
  updateWorkCategory,
  updateWorkHidden
} from '@/api/work'
import { uploadFileSmart } from '@/api/file'
import { fetchTarget, recordHistory, toggleFavorite } from '@/api/interaction'
import { mediaUrl, readAudioDuration } from '@/utils/media'
import {
  IMPORT_CONFIRM_COUNT,
  IMPORT_MAX_BYTES,
  decodeText,
  splitIntoPieces
} from '@/utils/novelImport'
import { guardImage } from '@/utils/nsfw'
import { getBookmark } from '@/utils/novelReader'
import UserAvatar from '@/components/UserAvatar.vue'
import WorkCollectList from '@/components/WorkCollectList.vue'
import WorkCommentDialog from '@/components/WorkCommentDialog.vue'
import WorkInteractBar from '@/components/WorkInteractBar.vue'
import { useAuthStore } from '@/stores/auth'

const router = useRouter()
const auth = useAuthStore()

const props = defineProps({
  /** 板块标识，同时决定接口前缀与卡片形态 */
  type: { type: String, required: true }
})

const LABEL = { image: '图片', music: '音乐', novel: '小说' }
/** 图集张数区间，与后端 LiveImage.MIN_IMAGES / MAX_IMAGES 同口径（这里只是提前拦一次） */
const ALBUM_MIN = 1
const ALBUM_MAX = 9
/** 小说正文上限，与后端 LiveNovel.CONTENT_MAX 对齐；超了服务端也会拒，这里给个更友好的提示 */
const CONTENT_MAX = 200000
/** 整本导入分批追加的批量阈值（累计正文字符数）：单请求正文过大易触发网关/nginx 体积限制，约 1.5M 字符切一批 */
const BATCH_CHARS = 1500000

const type = computed(() => props.type)
const label = computed(() => LABEL[type.value] || '作品')
const isImage = computed(() => type.value === 'image')
const isMusic = computed(() => type.value === 'music')
const isNovel = computed(() => type.value === 'novel')

/* ---------- 一级频道 / 二级分类 / 搜索 ---------- */
const CHANNELS = [
  { key: 'featured', label: '精选' },
  { key: 'hot', label: '热门' },
  { key: 'mine', label: '我的' }
]
const channel = ref('featured')
/* 「我的」频道下的三个子页签（V1.0.21）：我的作品 / 收藏 / 历史记录。
 * 收藏/历史列表按板块过滤（小说含书与单篇两种 board），复用全板块通用的 WorkCollectList。 */
const MINE_TABS = [
  { key: 'works', label: '我的作品' },
  { key: 'favorites', label: '收藏' },
  { key: 'history', label: '历史记录' }
]
const mineTab = ref('works')
/** 收藏/历史列表的 board 过滤：小说页同时看书籍与单篇 */
const listBoard = computed(() => (isNovel.value ? 'novel,novel_book' : type.value))
const collectRef = ref(null)

function switchMineTab(key) {
  if (mineTab.value === key) return
  mineTab.value = key
}
/** 分类兜底值：接口异常时分类栏不至于空掉（拉到非空则整体替换），与视频板块同一策略 */
const FALLBACK_CATS = {
  image: ['综合', '风景', '人像', '美食', '动物', '建筑', '插画', '生活记录'],
  music: ['综合', '流行', '摇滚', '说唱', '电子', '古典', '民谣', '纯音乐'],
  novel: ['综合', '玄幻', '都市', '科幻', '悬疑推理', '历史', '言情', '武侠']
}
const categories = ref(FALLBACK_CATS[type.value] || ['综合'])
const filter = reactive({ category: '全部', keyword: '' })

const works = ref([])
const loading = ref(false)
// 与视频板块一致：一行约 5 个 × 三行 = 15，列数按屏宽 auto-fill 自适应
const query = reactive({ current: 1, size: 15, total: 0 })

async function loadCategories() {
  try {
    const list = await fetchWorkCategories(type.value)
    if (Array.isArray(list) && list.length) {
      categories.value = list
    }
  } catch {
    // silent 接口，拉不到就吃兜底，不打扰浏览
  }
}

async function loadWorks() {
  loading.value = true
  try {
    const params = { current: query.current, size: query.size }
    if (channel.value === 'hot') params.sort = 'hot'
    if (channel.value === 'mine') params.mine = true
    if (filter.category && filter.category !== '全部') params.category = filter.category
    const kw = filter.keyword.trim()
    if (kw) params.keyword = kw
    // 小说板块按「书」翻页（书 ∪ 单篇伪装成的单章书），其余板块仍按作品条翻页
    const page = isNovel.value ? await fetchNovelBookPage(params) : await fetchWorkPage(type.value, params)
    let records = page?.records || []
    if (isNovel.value) {
      // 书卡片没有统一的 id 列：真书用 bookId、单篇用 novelId，这里归一出一个 id 供 :key 与后续操作复用
      records = records.map((b) => ({ ...b, id: b.bookId ?? b.novelId }))
    }
    works.value = records
    query.total = page?.total || 0
  } catch {
    // request.js 已弹过提示
  } finally {
    loading.value = false
  }
}

function switchChannel(key) {
  if (channel.value === key) return
  channel.value = key
  mineTab.value = 'works'
  query.current = 1
  loadWorks()
}

function switchCategory(cat) {
  if (filter.category === cat) return
  filter.category = cat
  query.current = 1
  loadWorks()
}

function onSearch() {
  query.current = 1
  loadWorks()
}

/* ---------- 卡片展示 ---------- */
/** 三个板块的封面都是 coverUrl（图片板块恒等于首图），所以取法统一 */
function coverSrc(w) {
  return w.coverUrl ? mediaUrl(w.coverUrl) : ''
}

function fmtDuration(sec) {
  if (!sec || sec <= 0) return '0:00'
  const m = Math.floor(sec / 60)
  const s = sec % 60
  return `${m}:${String(s).padStart(2, '0')}`
}

function fmtSize(bytes) {
  if (!bytes || bytes <= 0) return ''
  if (bytes < 1024) return `${bytes} B`
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(0)} KB`
  return `${(bytes / 1024 / 1024).toFixed(1)} MB`
}

/** 封面右下角那一枚角标：图集张数 / 音频时长 / 小说字数，一眼看出这条是什么 */
function badgeText(w) {
  if (isImage.value) return `${w.imageCount || 1} 图`
  if (isMusic.value) return fmtDuration(w.duration)
  // 小说书卡片：多章书显示章数、单篇显示字数，一眼分辨“一本”还是“一篇”
  if (isNovel.value && (w.chapterCount || 0) > 1) return `${w.chapterCount} 章`
  return `${w.wordCount || 0} 字`
}

const countWord = computed(() => (isImage.value ? '浏览' : isMusic.value ? '播放' : '阅读'))

async function onRemove(w) {
  try {
    await ElMessageBox.confirm(`确定删除${label.value}「${w.title}」吗？删除后不可恢复。`, `删除${label.value}`, {
      type: 'warning'
    })
  } catch {
    return
  }
  try {
    await deleteWork(type.value, w.id)
    works.value = works.value.filter((x) => x.id !== w.id)
    query.total = Math.max(0, query.total - 1)
    ElMessage.success('已删除')
  } catch {
    // request.js 已弹过提示
  }
}

/* ---------- 图片：图集弹层 ---------- */
const albumVisible = ref(false)
const albumWork = ref(null)
const albumIndex = ref(0)
const albumSrc = computed(() => {
  const urls = albumWork.value?.imageUrls || []
  const raw = urls[albumIndex.value]
  return raw ? mediaUrl(raw) : ''
})

function openAlbum(w) {
  albumWork.value = w
  albumIndex.value = 0
  albumVisible.value = true
  reportWorkPlay(type.value, w.id)
  recordHistory({ board: 'image', targetId: w.id })
  w.playCount = (w.playCount || 0) + 1
}

function albumStep(delta) {
  const total = (albumWork.value?.imageUrls || []).length
  if (!total) return
  // 循环翻页：末张再点下一张回到第一张，比 disabled 到底更顺手
  albumIndex.value = (albumIndex.value + delta + total) % total
}

/* ---------- 音乐：网格上方播放条 ---------- */
const playingMusic = ref(null)
const audioEl = ref(null)
const audioSrc = computed(() => (playingMusic.value ? mediaUrl(playingMusic.value.fileUrl) : ''))
const playingMeta = computed(() => {
  const w = playingMusic.value
  if (!w) return ''
  return [w.uploaderName, fmtDuration(w.duration), `${w.playCount || 0} 次播放`, fmtSize(w.size)]
    .filter(Boolean)
    .join(' · ')
})

function openPlayer(w) {
  const changed = playingMusic.value?.id !== w.id
  playingMusic.value = w
  if (changed) {
    reportWorkPlay(type.value, w.id)
    recordHistory({ board: 'music', targetId: w.id })
    w.playCount = (w.playCount || 0) + 1
  }
}

function closePlayer() {
  playingMusic.value = null
}

/** 上一曲 / 下一曲：在当前页作品列表内循环切换（与图集翻页同一手感） */
function musicStep(delta) {
  if (!playingMusic.value) return
  const total = works.value.length
  if (!total) return
  const idx = works.value.findIndex((w) => w.id === playingMusic.value.id)
  const base = idx === -1 ? 0 : idx
  openPlayer(works.value[(base + delta + total) % total])
}

/** 全屏播放层键盘：Esc 退出、←/→ 切曲 */
function onMusicKey(e) {
  if (!isMusic.value || !playingMusic.value) return
  if (e.key === 'Escape') closePlayer()
  else if (e.key === 'ArrowLeft') musicStep(-1)
  else if (e.key === 'ArrowRight') musicStep(1)
}
onMounted(() => window.addEventListener('keydown', onMusicKey))
onBeforeUnmount(() => window.removeEventListener('keydown', onMusicKey))

// mediaUrl 是异步的：src 还是空串时 autoplay 不会重试，所以 blob 到位后再驱动一次
watch(audioSrc, (src) => {
  if (src && audioEl.value) {
    audioEl.value.load?.()
    audioEl.value.play?.().catch(() => {})
  }
})

/**
 * 卡片点击分发：图片开图集、音乐起播放条；
 * 小说不再就地开弹层——单篇直进阅读页、整书进章节页，都是独立全屏路由（浏览器可收藏/后退）。
 */
function onCardClick(w) {
  if (isImage.value) openAlbum(w)
  else if (isMusic.value) openPlayer(w)
  else if (w.novelId) router.push({ name: 'novel-read', params: { chapterId: w.novelId } })
  else router.push({ name: 'novel-book', params: { bookId: w.bookId } })
}

/* ---------- 互动（V1.0.21）：卡片 board、评论弹层、收藏/历史点击回看 ---------- */
/** 卡片对应的互动 board：小说书卡片是真书（novel_book）或单篇（novel），其余板块即 type */
function cardBoard(w) {
  if (!isNovel.value) return type.value
  return w.novelId ? 'novel' : 'novel_book'
}

const cmtVisible = ref(false)
const cmtBoard = ref('')
const cmtId = ref(null)
const cmtTitle = ref('')

function openComments(board, id, title) {
  cmtBoard.value = board
  cmtId.value = id
  cmtTitle.value = `评论 · ${title || ''}`
  cmtVisible.value = true
}

/**
 * 收藏/历史行点击：先现查目标的打开字段（快照不含 imageUrls/fileUrl），再就地开弹层；
 * 小说两级由 WorkCollectList 自己走路由，article/video 归属其它组件管，提示后不强行跨板弹。
 * 目标已删（NOT_FOUND）时提示并刷新列表，死行不再留着误导用户。
 */
async function onCollectOpen(item) {
  try {
    const t = await fetchTarget(item.board, item.targetId)
    if (item.board === 'image' && isImage.value) {
      albumWork.value = { id: t.id, title: t.title, coverUrl: t.coverUrl, imageUrls: t.imageUrls || [], playCount: 0 }
      albumIndex.value = 0
      albumVisible.value = true
      recordHistory({ board: 'image', targetId: t.id })
    } else if (item.board === 'music' && isMusic.value) {
      openPlayer({ id: t.id, title: t.title, coverUrl: t.coverUrl, fileUrl: t.fileUrl, duration: t.duration, playCount: 0 })
    } else {
      ElMessage.info('该内容属于其它板块，请切到对应板块页再打开')
    }
  } catch {
    collectRef.value?.reload()
  }
}

/** 收藏列表行上的 ✕：取消收藏后就地刷新列表 */
async function onCollectRemove(item) {
  try {
    await toggleFavorite(item.board, item.targetId)
    ElMessage.success('已取消收藏')
    collectRef.value?.reload()
  } catch {
    // request.js 已弹过提示
  }
}

/**
 * 书卡续读提示：本机书签记过这本书「读到第几章」就在卡上标出来。
 * 点卡仍进章节页（页内有续读条），这里只是让用户不用记自己上次读到哪本。
 * 读 localStorage 不发额外请求；无痕模式读不到就不显示。
 */
function resumeHint(w) {
  if (!isNovel.value || !w.bookId) return ''
  const bm = getBookmark(auth.userId, w.bookId)
  return bm ? `读到第 ${bm.index} 章` : ''
}

/**
 * 卡片上的编辑/删除只对「可管理的条目」露出：
 * 小说的整本书不支持在此编辑/删除（书的管理走后台，删除仍走章节级），
 * 只有单篇（novelId 非空，此时 id 即章节 id）才允许作者就地编辑/删除。
 */
function canManage(w) {
  if (!w.mine) return false
  if (isNovel.value) return !!w.novelId
  return true
}

/**
 * 自助下架只对小说「整本书」开放（真书：有 bookId 且非单篇）：
 * 下架后连本人也看不到且不能自助恢复，单篇/图片/音乐不提供这个重量级操作（删除即可）。
 */
function canOffline(w) {
  return isNovel.value && !!w.mine && !!w.bookId && !w.novelId
}

/** 「我的」卡片右上角设置菜单的命令分发：编辑/改分类/隐藏/下架/删除收进一个下拉，
 *  公开流（精选/热门）不渲染这个下拉，于是无论本人还是别人的作品都只展示内容本身。 */
function onSettingCommand(cmd, w) {
  if (cmd === 'edit') openEdit(w)
  else if (cmd === 'category') openCategory(w)
  else if (cmd === 'hidden') onToggleHidden(w)
  else if (cmd === 'offline') onOfflineBook(w)
  else if (cmd === 'delete') onRemove(w)
}

/**
 * 隐藏/取消隐藏：书走书端点（级联章节），单篇/图片/音乐走各自作品端点。
 * 成功后就地改 w.hidden，不重拉整页（避免翻页位置丢失）。
 */
async function onToggleHidden(w) {
  const hide = w.hidden !== 1
  const tip = hide
    ? '隐藏后其他人看不到，你自己仍能在「我的」里看到并随时取消隐藏。'
    : '取消隐藏后作品重新对所有人可见。'
  try {
    await ElMessageBox.confirm(tip, hide ? `隐藏${label.value}` : `取消隐藏${label.value}`, { type: 'warning' })
  } catch {
    return
  }
  try {
    if (isNovel.value && w.bookId && !w.novelId) {
      await updateNovelBookHidden(w.bookId, hide)
    } else if (isNovel.value && w.novelId) {
      await updateWorkHidden('novel', w.novelId, hide)
    } else {
      await updateWorkHidden(type.value, w.id, hide)
    }
    w.hidden = hide ? 1 : 0
    ElMessage.success(hide ? '已隐藏' : '已取消隐藏')
  } catch {
    // request.js 已弹过提示
  }
}

/** 自助下架整本书：不可自助恢复，下架后从列表移除 */
async function onOfflineBook(w) {
  try {
    await ElMessageBox.confirm(
      '下架整本书后，连你自己在前台也看不到了，且不能自助恢复（如需重新上架请联系管理员）。确定下架吗？',
      '下架书籍',
      { type: 'warning', confirmButtonText: '确定下架' }
    )
  } catch {
    return
  }
  try {
    await offlineNovelBook(w.bookId)
    works.value = works.value.filter((x) => x.id !== w.id)
    query.total = Math.max(0, query.total - 1)
    ElMessage.success('已下架')
  } catch {
    // request.js 已弹过提示
  }
}

/* ---------- 改分类（作者自助，覆盖图片/音乐/小说单篇/整本书） ----------
 * 与「编辑」分开走一条轻量路径：只改 category 一列，不用把整份表单（含正文/图集）拉回来再 PUT。
 * 整本书尤其需要它——书不支持就地编辑（canManage 对书返回 false），改分类是作者唯一能自助调整书归属的入口。
 * 分类选项复用本板块已加载的 categories（后端 requireEnabledName 会再校验一次，停用/孤儿分类被拒）。 */
const catVisible = ref(false)
const catSaving = ref(false)
const catWork = ref(null)
const catValue = ref('')

/** 改分类入口对本人所有作品开放（含小说整本书）：书不支持就地编辑，改分类是作者唯一能自助调整书归属的入口之一。 */

function openCategory(w) {
  catWork.value = w
  catValue.value = w.category || '综合'
  catVisible.value = true
}

async function submitCategory() {
  const w = catWork.value
  if (!w || catSaving.value) return
  if (!catValue.value) {
    ElMessage.warning('请选择分类')
    return
  }
  // 幂等：没改就不发请求，直接关层
  if (catValue.value === w.category) {
    catVisible.value = false
    return
  }
  catSaving.value = true
  try {
    if (isNovel.value && w.bookId && !w.novelId) {
      await updateNovelBookCategory(w.bookId, catValue.value)
    } else if (isNovel.value && w.novelId) {
      await updateWorkCategory('novel', w.novelId, catValue.value)
    } else {
      await updateWorkCategory(type.value, w.id, catValue.value)
    }
    w.category = catValue.value
    ElMessage.success('已修改分类')
    catVisible.value = false
  } catch {
    // request.js 已弹过提示
  } finally {
    catSaving.value = false
  }
}

/* ---------- 发布 / 编辑 ---------- */
const editVisible = ref(false)
const saving = ref(false)
const saveHint = ref('')
const editingId = ref(null)
const form = reactive({ title: '', category: '综合', summary: '', content: '' })
/** 图集条目：{ file } 未上传（新选）| { fileId, rawUrl } 已上传（历史） */
const album = ref([])
/** 音频本体与封面，形状同上（音乐板块 fileId 只有一个，故不成数组） */
const audioItem = ref(null)
const coverItem = ref(null)
/** 隐藏 input 的句柄：点按钮代它开文件选择框，选完立刻清 value 以便重选同一文件 */
const albumInput = ref(null)
const audioInput = ref(null)
const coverInput = ref(null)
const bookInput = ref(null)
/**
 * TXT 整本导入结果：{ fileName, pieces: [{ title, content, words }], submitted }。
 *
 * <p>submitted 既是已发布篇数也是断点：中途失败后再点发布从这一篇续发，不重发前面的。
 * 解析出来的正文刻意<b>不进 form.content</b>：几百万字塞进 textarea 会把整个弹层连实时预览
 * 一起拖死（MarkdownView 是同步整篇解析），而且那个长度也没人会在框里手工改。
 */
const book = ref(null)
const bookParsing = ref(false)
/** 篇章清单只列前这么多条：三百章的书没必要渲三百个 div，剩下的用一行计数代替 */
const PIECES_PREVIEW = 120
const bookWords = computed(() => (book.value ? book.value.pieces.reduce((s, p) => s + p.words, 0) : 0))
const visiblePieces = computed(() => (book.value ? book.value.pieces.slice(0, PIECES_PREVIEW) : []))
/** 导入进度：逐篇发布的完成百分比（submitted/总篇数），发布中驱动进度条 */
const bookProgress = computed(() => {
  const b = book.value
  if (!b || !b.pieces.length) return 0
  return Math.min(100, Math.round(((b.submitted || 0) / b.pieces.length) * 100))
})
/** 文件大小上限（MB）：从 novelImport 的字节常量换算，改上限只动一处 */
const importMaxMb = Math.round(IMPORT_MAX_BYTES / 1024 / 1024)
/** 编辑时留下的原 size/ext/contentType：图集没有逐张字节数，未增删图片时沿用原值 */
const originMeta = reactive({ size: null, ext: '', contentType: '' })
const objectUrls = new Set()

function rememberUrl(url) {
  objectUrls.add(url)
  return url
}

function releaseUrls() {
  objectUrls.forEach((u) => URL.revokeObjectURL(u))
  objectUrls.clear()
}

function resetForm() {
  editingId.value = null
  form.title = ''
  form.category = '综合'
  form.summary = ''
  form.content = ''
  book.value = null
  album.value = []
  audioItem.value = null
  coverItem.value = null
  originMeta.size = null
  originMeta.ext = ''
  originMeta.contentType = ''
  saveHint.value = ''
  releaseUrls()
}

function openCreate() {
  resetForm()
  form.category = filter.category !== '全部' ? filter.category : '综合'
  editVisible.value = true
}

/** 编辑回填：小说要先取详情（列表没正文），另两个板块列表里的字段就够铺表单 */
async function openEdit(w) {
  resetForm()
  try {
    const detail = isNovel.value ? await fetchWorkDetail(type.value, w.id) : w
    editingId.value = detail.id
    form.title = detail.title || ''
    form.category = detail.category || '综合'
    form.summary = detail.summary || ''
    // 小说纯文本编辑：回填正文；旧版导入首行拼的 `## 篇名` 标题行剩掉，不留 Markdown 痕迹在纯文本框里
    if (isNovel.value) {
      form.content = (detail.content || '').replace(/^#{1,6}[^\n]*\n*/, '')
    }
    originMeta.size = detail.size ?? null
    originMeta.ext = detail.ext || ''
    originMeta.contentType = detail.contentType || ''
    if (isImage.value) {
      const ids = detail.imageIds || []
      const urls = detail.imageUrls || []
      album.value = ids.map((id, i) => ({ fileId: id, rawUrl: urls[i] || '' }))
    } else if (isMusic.value) {
      audioItem.value = {
        fileId: detail.fileId,
        rawUrl: detail.fileUrl || '',
        size: detail.size,
        ext: detail.ext || '',
        contentType: detail.contentType || '',
        duration: detail.duration || null
      }
    }
    if (detail.coverFileId) {
      coverItem.value = { fileId: detail.coverFileId, rawUrl: detail.coverUrl || '' }
    }
    editVisible.value = true
  } catch {
    // 拉不到详情（非本人 / 已删除），错误提示已由拦截器弹出
  }
}

/** 图集与封面的缩略图地址：新选的用本地 objectURL 预览，历史图走受控地址转 blob */
function itemSrc(item) {
  if (!item) return ''
  if (item.preview) return item.preview
  return item.rawUrl ? mediaUrl(item.rawUrl) : ''
}

function onAlbumChange(e) {
  const files = Array.from(e.target.files || [])
  e.target.value = ''
  if (!files.length) return
  if (album.value.length + files.length > ALBUM_MAX) {
    ElMessage.warning(`一次最多 ${ALBUM_MAX} 张图，当前已选 ${album.value.length} 张`)
    return
  }
  files.forEach((file) => {
    album.value.push({ file, preview: rememberUrl(URL.createObjectURL(file)) })
  })
  if (!form.title) {
    form.title = files[0].name.replace(/\.[^.]+$/, '').slice(0, 60)
  }
}

function removeAlbumItem(index) {
  const item = album.value[index]
  if (item?.preview) {
    URL.revokeObjectURL(item.preview)
    objectUrls.delete(item.preview)
  }
  album.value.splice(index, 1)
}

/** 点缩略图把它挪到首位：首图就是卡片封面，作者总想挑一张最好看的 */
function makeFirst(index) {
  if (index <= 0) return
  const [item] = album.value.splice(index, 1)
  album.value.unshift(item)
}

function pickAudio(e) {
  const file = e.target.files && e.target.files[0]
  e.target.value = ''
  if (!file) return
  if (audioItem.value?.preview) {
    URL.revokeObjectURL(audioItem.value.preview)
    objectUrls.delete(audioItem.value.preview)
  }
  // 时长与字节数要等上传前才读得出来，这里先只记 File
  audioItem.value = { file, preview: '' }
  if (!form.title) {
    form.title = file.name.replace(/\.[^.]+$/, '').slice(0, 60)
  }
}

function removeAudio() {
  if (audioItem.value?.preview) {
    URL.revokeObjectURL(audioItem.value.preview)
    objectUrls.delete(audioItem.value.preview)
  }
  audioItem.value = null
}

function pickCover() {
  if (coverInput.value) {
    coverInput.value.click()
  }
}
function onCoverChange(e) {
  const file = e.target.files && e.target.files[0]
  e.target.value = ''
  if (!file) return
  coverItem.value = { file, preview: rememberUrl(URL.createObjectURL(file)) }
}

function removeCover() {
  if (coverItem.value?.preview) {
    URL.revokeObjectURL(coverItem.value.preview)
    objectUrls.delete(coverItem.value.preview)
  }
  // 置空即可：PUT 是整条替换，coverFileId 传 null 就是清封面
  coverItem.value = null
}

/**
 * 上传一张图片类文件前先过内容闸门（与视频封面同一条链路）：
 * 命中违规就整体中止发布，不把剩下的文件继续往上传——拦下来的图不该在 im_file 里留副本。
 */
async function uploadImage(file, bizType, scene) {
  const guard = await guardImage(file, { scene })
  if (!guard.pass) {
    throw new Error(guard.message)
  }
  return uploadFileSmart(file, bizType, null, () => {})
}

/** 图集按顺序逐张上传，顺序即展示顺序；并发会打乱顺序，这里要的是可预期的第 N 张 */
async function publishAlbum() {
  const ids = []
  const sizes = []
  let firstExt = ''
  let firstType = ''
  let added = 0
  for (const item of album.value) {
    if (item.fileId) {
      ids.push(item.fileId)
      continue
    }
    added++
    saveHint.value = `上传第 ${ids.length + 1} 张…`
    const vo = await uploadImage(item.file, 'image_work', 'image_work')
    ids.push(vo.fileId)
    sizes.push(vo.size || 0)
    if (!firstExt) {
      firstExt = vo.ext || ''
      firstType = vo.contentType || ''
    }
  }
  if (ids.length < ALBUM_MIN || ids.length > ALBUM_MAX) {
    throw new Error(`一次要发 ${ALBUM_MIN}~${ALBUM_MAX} 张图`)
  }
  // 没有新增图片时拿不到逐张字节数（库里只存合计），沿用原值比填 0 诚实
  const size = added > 0 ? sizes.reduce((a, b) => a + b, 0) : originMeta.size || 0
  return {
    imageIds: ids,
    title: form.title.trim(),
    category: form.category || '综合',
    size,
    ext: firstExt || originMeta.ext,
    contentType: firstType || originMeta.contentType
  }
}

async function publishMusic() {
  const body = { title: form.title.trim(), category: form.category || '综合' }
  if (audioItem.value?.file) {
    saveHint.value = '上传音频中…'
    const duration = await readAudioDuration(audioItem.value.file)
    const vo = await uploadFileSmart(audioItem.value.file, 'music', duration, () => {})
    Object.assign(body, {
      fileId: vo.fileId,
      duration,
      size: vo.size,
      ext: vo.ext,
      contentType: vo.contentType
    })
  } else if (audioItem.value?.fileId) {
    Object.assign(body, {
      fileId: audioItem.value.fileId,
      duration: audioItem.value.duration,
      size: audioItem.value.size,
      ext: audioItem.value.ext,
      contentType: audioItem.value.contentType
    })
  } else {
    throw new Error('请先选择音频文件')
  }
  return body
}

function publishNovel() {
  if (!form.content.trim()) {
    throw new Error('请填写正文')
  }
  if (form.content.length > CONTENT_MAX) {
    throw new Error(`正文超过 ${CONTENT_MAX} 字符，长篇请分篇发布`)
  }
  return {
    content: form.content,
    title: form.title.trim(),
    category: form.category || '综合',
    summary: form.summary.trim() || undefined
  }
}

/**
 * 选 TXT 并解析成待发布篇章。解码 + 逐行判章节是同步的大头，几 MB 文本要占住主线程
 * 上百毫秒，所以先让出一帧把「解析中」画出来，否则按钮看着像没反应。
 */
async function onBookChange(e) {
  const file = e.target.files && e.target.files[0]
  e.target.value = ''
  if (!file) {
    return
  }
  if (file.size > IMPORT_MAX_BYTES) {
    ElMessage.warning(`文件超过 ${Math.round(IMPORT_MAX_BYTES / 1024 / 1024)}MB，请确认选的是纯文本`)
    return
  }
  bookParsing.value = true
  saveHint.value = '解析中…'
  try {
    const text = decodeText(await file.arrayBuffer())
    await new Promise((resolve) => setTimeout(resolve, 0))
    const pieces = splitIntoPieces(text)
    if (!pieces.length) {
      ElMessage.warning('没解析出可发布的正文（文件可能是空的）')
      return
    }
    book.value = { fileName: file.name, pieces, submitted: 0 }
    if (!form.title.trim()) {
      // 书名退而求其次用文件名：标题列宽 60，超长的文件名在这里就剪好，不留给后端去截
      form.title = file.name.replace(/\.[^.]+$/, '').slice(0, 60)
    }
    ElMessage.success(`识别出 ${pieces.length} 章 / ${bookWords.value} 字，点「发布」导入为一本书`)
  } catch {
    ElMessage.error('解析失败，请确认文件是 TXT 纯文本')
  } finally {
    bookParsing.value = false
    saveHint.value = ''
  }
}

function clearBook() {
  book.value = null
}

function pickBook() {
  if (bookInput.value) {
    bookInput.value.click()
  }
}

/**
 * 整本导入：建书一次 → 按累计正文长度分批追加章节，绕开逐章 createWork 的 10/60s 限流。
 *
 * <p>断点续传：bookId 一旦建好就记在 book.bookId、已追加章数记在 book.submitted；
 * 中途网络抖动失败后再点一次发布，会跳过建书、从断点那章继续追加，不重建一本书、不重传前面的章。
 * 章节顺序即 pieces 顺序（后端按雪花 id 升序回放），所以必须串行分批、不能并发。
 */
async function publishBook() {
  const pieces = book.value.pieces
  const start = book.value.submitted || 0
  if (start >= pieces.length) {
    ElMessage.info('这次导入的章节已经传完了，请清除导入或重新选文件')
    return
  }
  if (start === 0 && pieces.length > IMPORT_CONFIRM_COUNT) {
    try {
      await ElMessageBox.confirm(
        `将导入《${form.title.trim()}》共 ${pieces.length} 章，中途请勿关闭页面。继续？`,
        '整本导入',
        { confirmButtonText: '导入', cancelButtonText: '再想想', type: 'warning' }
      )
    } catch {
      return
    }
  }
  saving.value = true
  try {
    let bookId = book.value.bookId || null
    if (!bookId) {
      // 封面只挂书壳一次：书封面就代表整本书，不必每章顶同一张图
      let coverFileId = null
      if (coverItem.value?.file) {
        saveHint.value = '上传封面中…'
        const vo = await uploadImage(coverItem.value.file, 'novel_cover', 'novel_cover')
        coverFileId = vo.fileId
      }
      saveHint.value = '创建书籍…'
      bookId = await createNovelBook({
        title: form.title.trim(),
        category: form.category || '综合',
        summary: form.summary.trim() || undefined,
        coverFileId
      })
      book.value.bookId = bookId
    }
    // 分批：按累计正文字符数切，并硬顶住后端单请求 500 章的上限（留余量取 400）
    let appended = start
    let batch = []
    let batchChars = 0
    const flush = async () => {
      if (!batch.length) return
      saveHint.value = `上传章节 ${appended + 1}-${appended + batch.length}/${pieces.length}`
      await appendNovelChapters(bookId, batch)
      appended += batch.length
      book.value.submitted = appended
      batch = []
      batchChars = 0
    }
    for (let k = start; k < pieces.length; k++) {
      const piece = pieces[k]
      // 章标题直接用拆出来的篇名，不再前缀书名（书名已由书卡片与章节网格的标题栏承载）
      batch.push({ title: piece.title, content: piece.content })
      batchChars += piece.content.length
      if (batch.length >= 400 || batchChars >= BATCH_CHARS) await flush()
    }
    await flush()
    ElMessage.success(`《${form.title.trim()}》已导入 ${pieces.length - start} 章`)
    editVisible.value = false
    query.current = 1
    await loadWorks()
  } catch (err) {
    const done = book.value.submitted || 0
    ElMessage.error(
      `导入中断于第 ${done + 1} 章：${(err && err.message) || '请求失败'}；已导入 ${done} 章，再点一次「导入」从断点续传`
    )
  } finally {
    saving.value = false
    saveHint.value = ''
  }
}

async function submitWork() {
  if (saving.value) return
  if (!form.title.trim()) {
    ElMessage.warning(isImage.value ? '请填写图集标题' : '请填写标题')
    return
  }
  // 小说整本走另一条路：它不是一条 body，而是一串 createWork
  if (isNovel.value && book.value) {
    await publishBook()
    return
  }
  saving.value = true
  try {
    let body
    if (isImage.value) {
      body = await publishAlbum()
    } else if (isMusic.value) {
      body = await publishMusic()
    } else {
      body = publishNovel()
    }
    // 封面排在本体之后：被内容闸门拦下时只是不发封面，已经传好的本体不至于白等一轮上传
    if (coverItem.value?.file) {
      saveHint.value = '上传封面中…'
      const scene = isMusic.value ? 'music_cover' : 'novel_cover'
      const vo = await uploadImage(coverItem.value.file, scene, scene)
      body.coverFileId = vo.fileId
    } else if (coverItem.value?.fileId) {
      body.coverFileId = coverItem.value.fileId
    } else {
      body.coverFileId = null
    }
    if (editingId.value) {
      await updateWork(type.value, editingId.value, body)
    } else {
      await createWork(type.value, body)
    }
    ElMessage.success(editingId.value ? '已保存' : '发布成功')
    editVisible.value = false
    query.current = 1
    await loadWorks()
  } catch (err) {
    ElMessage.error((editingId.value ? '保存失败：' : '发布失败：') + ((err && err.message) || '上传中断'))
  } finally {
    saving.value = false
    saveHint.value = ''
  }
}

/* ---------- 首次挂载：组件只在切到本 tab 时才创建，所以直接拉，不必等 watch ---------- */
loadCategories()
loadWorks()
onBeforeUnmount(releaseUrls)
</script>

<template>
  <div class="work-feed">
    <!-- 左侧一级频道：精选（最新）/ 热门（按计数）/ 我的（本人） -->
    <aside class="work-feed__nav">
      <div
        v-for="ch in CHANNELS"
        :key="ch.key"
        class="work-feed__nav-item"
        :class="{ 'is-active': channel === ch.key }"
        @click="switchChannel(ch.key)"
      >
        {{ ch.label }}
      </div>
    </aside>

    <div class="work-feed__main">
      <!-- 顶部：搜索 + 发布 -->
      <div class="work-feed__top">
        <el-input
          v-model="filter.keyword"
          class="work-feed__search"
          :placeholder="`搜索${label}标题`"
          clearable
          @keyup.enter="onSearch"
          @clear="onSearch"
        >
          <template #prefix><el-icon><Search /></el-icon></template>
        </el-input>
        <el-button type="primary" @click="openCreate">发布{{ label }}</el-button>
      </div>

      <!-- 二级分类：'全部' 不带 category 参数，其余精确命中 -->
      <div class="work-feed__cats">
        <span
          class="work-feed__cat"
          :class="{ 'is-active': filter.category === '全部' }"
          @click="switchCategory('全部')"
        >全部</span>
        <span
          v-for="cat in categories"
          :key="cat"
          class="work-feed__cat"
          :class="{ 'is-active': filter.category === cat }"
          @click="switchCategory(cat)"
        >{{ cat }}</span>
      </div>

      <!-- 「我的」子页签：我的作品 / 收藏 / 历史记录（V1.0.21 全板块通用互动） -->
      <div v-if="channel === 'mine'" class="work-feed__subtabs">
        <span
          v-for="t in MINE_TABS"
          :key="t.key"
          class="work-feed__subtab"
          :class="{ 'is-active': mineTab === t.key }"
          @click="switchMineTab(t.key)"
        >{{ t.label }}</span>
      </div>

      <!-- 音乐全屏播放层：与视频板块同一形态——模糊封面满屏背景 + 居中前景，X 退出 + 上一曲/下一曲 -->
      <Teleport to="body">
        <div v-if="isMusic && playingMusic" class="music-stage">
          <img v-if="coverSrc(playingMusic)" :src="coverSrc(playingMusic)" class="music-stage__bg" alt="" />
          <div v-else class="music-stage__bg music-stage__bg--empty"></div>
          <span class="music-stage__close" title="退出（Esc）" @click="closePlayer">✕</span>
          <span class="music-stage__nav music-stage__nav--prev" title="上一曲（←）" @click="musicStep(-1)">‹</span>
          <span class="music-stage__nav music-stage__nav--next" title="下一曲（→）" @click="musicStep(1)">›</span>
          <div class="music-stage__center">
            <img v-if="coverSrc(playingMusic)" :src="coverSrc(playingMusic)" class="music-stage__cover" alt="" />
            <div v-else class="music-stage__cover music-stage__cover--empty">♪</div>
            <div class="music-stage__title im-ellipsis">{{ playingMusic.title }}</div>
            <div class="music-stage__meta">{{ playingMeta }}</div>
            <audio ref="audioEl" :src="audioSrc" controls autoplay class="music-stage__audio"></audio>
          </div>
        </div>
      </Teleport>

      <!-- 内容网格：「我的」切到收藏/历史子页签时换成通用列表（跨板块快照行） -->
      <div v-if="channel !== 'mine' || mineTab === 'works'" v-loading="loading" class="work-feed__grid">
        <div v-for="w in works" :key="w.id" class="work-card" @click="onCardClick(w)">
          <div class="work-card__cover">
            <img v-if="coverSrc(w)" :src="coverSrc(w)" alt="" />
            <div v-else class="work-card__placeholder">
              <el-icon v-if="isImage" :size="34"><Picture /></el-icon>
              <el-icon v-else-if="isNovel" :size="34"><Document /></el-icon>
              <span v-else class="work-card__note">♪</span>
            </div>
            <span class="work-card__play">👁 {{ w.playCount || 0 }}</span>
            <span class="work-card__badge">{{ badgeText(w) }}</span>
            <span v-if="isMusic && playingMusic && playingMusic.id === w.id" class="work-card__playing">播放中</span>
            <span v-if="w.hidden === 1" class="work-card__hidden">已隐藏</span>
            <!-- 设置入口只在「我的」频道出现：公开流（精选/热门）不露任何管理操作，只展示作品本身 -->
            <el-dropdown
              v-if="channel === 'mine'"
              trigger="click"
              class="work-card__set"
              @command="(cmd) => onSettingCommand(cmd, w)"
            >
              <span class="work-card__set-btn" title="设置" @click.stop>
                <el-icon><Setting /></el-icon>
              </span>
              <template #dropdown>
                <el-dropdown-menu>
                  <el-dropdown-item v-if="canManage(w)" command="edit">编辑</el-dropdown-item>
                  <el-dropdown-item command="category">改分类</el-dropdown-item>
                  <el-dropdown-item command="hidden">{{ w.hidden === 1 ? '取消隐藏' : '隐藏' }}</el-dropdown-item>
                  <el-dropdown-item v-if="canOffline(w)" command="offline">下架</el-dropdown-item>
                  <el-dropdown-item v-if="canManage(w)" command="delete" divided>删除</el-dropdown-item>
                </el-dropdown-menu>
              </template>
            </el-dropdown>
          </div>
          <div class="work-card__info">
            <div class="work-card__title">{{ w.title }}</div>
            <div v-if="resumeHint(w)" class="work-card__resume">🔖 {{ resumeHint(w) }}</div>
            <div v-if="isNovel" class="work-card__summary">{{ w.summary || '暂无摘要' }}</div>
            <div class="work-card__uploader">
              <UserAvatar :src="w.uploaderAvatar" :name="w.uploaderName" :size="20" />
              <span class="im-ellipsis work-card__name">{{ w.uploaderName }}</span>
              <span v-if="w.category" class="work-card__cat">{{ w.category }}</span>
            </div>
            <div class="work-card__interact" @click.stop>
              <WorkInteractBar
                :board="cardBoard(w)"
                :id="w.id"
                :like-label="isNovel && !w.novelId ? '推荐' : '点赞'"
                @comment="openComments(cardBoard(w), w.id, w.title)"
              />
            </div>
          </div>
        </div>
        <el-empty v-if="!loading && !works.length" :description="`该频道下还没有${label}`" class="work-feed__empty" />
      </div>
      <WorkCollectList
        v-else
        ref="collectRef"
        :mode="mineTab"
        :board="listBoard"
        @open="onCollectOpen"
        @remove="onCollectRemove"
      />

      <div v-if="(channel !== 'mine' || mineTab === 'works') && query.total > query.size" class="work-feed__pager">
        <el-pagination
          layout="prev, pager, next"
          :total="query.total"
          :page-size="query.size"
          :current-page="query.current"
          @current-change="(p) => { query.current = p; loadWorks() }"
        />
      </div>
    </div>

    <!-- 图集弹层：左右翻页 + 底部缩略图条 -->
    <el-dialog v-model="albumVisible" :title="albumWork?.title" width="860px" top="5vh" class="work-album__dialog">
      <div v-if="albumWork" class="work-album">
        <div class="work-album__stage">
          <span class="work-album__nav work-album__nav--prev" @click="albumStep(-1)">‹</span>
          <img v-if="albumSrc" :src="albumSrc" class="work-album__image" alt="" />
          <div v-else class="work-album__image work-album__image--empty">加载中…</div>
          <span class="work-album__nav work-album__nav--next" @click="albumStep(1)">›</span>
          <span class="work-album__counter">{{ albumIndex + 1 }} / {{ (albumWork.imageUrls || []).length }}</span>
        </div>
        <div class="work-album__thumbs">
          <img
            v-for="(u, i) in albumWork.imageUrls || []"
            :key="u + i"
            :src="mediaUrl(u)"
            class="work-album__thumb"
            :class="{ 'is-active': i === albumIndex }"
            alt=""
            @click="albumIndex = i"
          />
        </div>
        <div class="work-album__meta">
          <UserAvatar :src="albumWork.uploaderAvatar" :name="albumWork.uploaderName" :size="24" />
          <span class="work-album__author">{{ albumWork.uploaderName }}</span>
          <span class="work-album__count">{{ countWord }} {{ albumWork.playCount || 0 }}</span>
          <span v-if="albumWork.category" class="work-album__cat">{{ albumWork.category }}</span>
        </div>
      </div>
    </el-dialog>

    <!-- 改分类弹层：仅作者本人，把作品改挂到本板块另一个启用分类下 -->
    <el-dialog v-model="catVisible" title="修改所属分类" width="400px" :close-on-click-modal="false">
      <div class="work-cat">
        <div class="work-cat__title im-ellipsis">{{ catWork?.title }}</div>
        <el-select v-model="catValue" placeholder="选择分类" class="work-cat__select">
          <el-option v-for="cat in categories" :key="cat" :label="cat" :value="cat" />
        </el-select>
        <div class="work-cat__hint">当前：{{ catWork?.category || '综合' }}；只能选本板块已启用的分类</div>
      </div>
      <template #footer>
        <el-button :disabled="catSaving" @click="catVisible = false">取消</el-button>
        <el-button type="primary" :loading="catSaving" @click="submitCategory">保存</el-button>
      </template>
    </el-dialog>

    <!-- 评论弹层：全板块通用（board + targetId 定位），嵌套场景已由组件内 append-to-body 兜住 -->
    <WorkCommentDialog v-model="cmtVisible" :board="cmtBoard" :target-id="cmtId" :title="cmtTitle" />

    <!-- 发布 / 编辑弹窗：按板块分支 -->
    <el-dialog
      v-model="editVisible"
      :title="`${editingId ? '编辑' : '发布'}${label}`"
      :width="isNovel ? '760px' : '620px'"
      top="5vh"
      :close-on-click-modal="false"
      class="work-edit__dialog"
    >
      <div class="work-edit">
        <el-input v-model="form.title" maxlength="60" show-word-limit placeholder="标题（必填，最多 60 字）" />
        <el-select v-model="form.category" placeholder="分类" class="work-edit__cat">
          <el-option v-for="cat in categories" :key="cat" :label="cat" :value="cat" />
        </el-select>

        <!-- 图片：多选 1~9，首图自动作封面 -->
        <template v-if="isImage">
          <div class="work-edit__hint">选 1~9 张图，第一张作封面；点缩略图上的「首」可调整顺序</div>
          <div class="work-edit__album">
            <div v-for="(item, i) in album" :key="(item.fileId || 'new') + '-' + i" class="work-edit__thumb">
              <img :src="itemSrc(item)" alt="" />
              <span class="work-edit__thumb-first" title="移到首图" @click="makeFirst(i)">首</span>
              <span class="work-edit__thumb-del" title="移除" @click="removeAlbumItem(i)">✕</span>
              <span v-if="i === 0" class="work-edit__thumb-tag">封面</span>
            </div>
            <div class="work-edit__thumb work-edit__thumb--add" @click="albumInput && albumInput.click()">
              <el-icon :size="22"><Plus /></el-icon>
            </div>
          </div>
          <input ref="albumInput" type="file" accept="image/*" multiple hidden @change="onAlbumChange" />
        </template>

        <!-- 音乐：单个音频 + 可选封面，时长客户端读 -->
        <template v-else-if="isMusic">
          <div class="work-edit__row">
            <el-button :icon="Picture" @click="audioInput.click()">
              {{ audioItem ? '更换音频' : '选择音频' }}
            </el-button>
            <span class="work-edit__name">
              {{ audioItem ? (audioItem.file ? audioItem.file.name : `已上传音频 #${audioItem.fileId}`) : '未选择（mp3 / wav / flac / aac / m4a / ogg…）' }}
            </span>
            <el-button v-if="audioItem && !editingId" text type="danger" @click="removeAudio">清空</el-button>
            <input ref="audioInput" type="file" accept="audio/*" hidden @change="pickAudio" />
          </div>
          <div class="work-edit__row">
            <el-button :icon="Picture" @click="pickCover">
              {{ coverItem ? '更换封面' : '上传封面（选填）' }}
            </el-button>
            <img v-if="coverItem" :src="itemSrc(coverItem)" class="work-edit__cover-img" alt="" />
            <el-button v-if="coverItem" text type="danger" @click="removeCover">移除封面</el-button>
            <input ref="coverInput" type="file" accept="image/*" hidden @change="onCoverChange" />
          </div>
        </template>

        <!-- 小说：摘要 + 封面 + 正文（手写走 Markdown 双栏，整本走 TXT 导入出篇章清单） -->
        <template v-else>
          <el-input
            v-model="form.summary"
            type="textarea"
            :rows="2"
            maxlength="255"
            show-word-limit
            resize="none"
            placeholder="摘要（选填，空则由服务端从正文截取）"
            class="work-edit__summary"
          />
          <div class="work-edit__row">
            <el-button :icon="Picture" @click="pickCover">
              {{ coverItem ? '更换封面' : '上传封面（选填）' }}
            </el-button>
            <img v-if="coverItem" :src="itemSrc(coverItem)" class="work-edit__cover-img" alt="" />
            <el-button v-if="coverItem" text type="danger" @click="removeCover">移除封面</el-button>
            <input ref="coverInput" type="file" accept="image/*" hidden @change="onCoverChange" />
          </div>
          <!-- 导入整本与手写正文是二选一：进了整本就收起正文框，几百万字塞进 textarea
               会把弹层连实时预览一起卡死（MarkdownView 是同步整篇解析） -->
          <div class="work-edit__row">
            <el-button :icon="Document" :loading="bookParsing" :disabled="!!editingId" @click="pickBook">
              {{ book ? '重新导入 TXT' : '导入 TXT 整本' }}
            </el-button>
            <span class="work-edit__name">
              {{
                book
                  ? `${book.fileName} · ${book.pieces.length} 章 / ${bookWords} 字`
                  : editingId
                    ? '编辑单篇不提供导入整本'
                    : `按「第X章」自动拆章，导入为一本书（纯文本，≤ ${importMaxMb}MB）`
              }}
            </span>
            <el-button v-if="book" text type="danger" :disabled="saving" @click="clearBook">清除导入</el-button>
            <input ref="bookInput" type="file" accept=".txt,text/plain" hidden @change="onBookChange" />
          </div>
          <div v-if="!book" class="work-edit__plain">
            <div class="work-edit__pane-bar">
              <span>纯文本正文（小说不走 Markdown 渲染，换行即段落）</span>
              <span>{{ form.content.length }} 字</span>
            </div>
            <el-input
              v-model="form.content"
              type="textarea"
              :autosize="{ minRows: 16, maxRows: 26 }"
              placeholder="纯文本：一段一段写，换行即段落；不需要 Markdown 语法…"
            />
          </div>

          <div v-if="book" class="work-edit__pieces">
            <div class="work-edit__pieces-bar">
              <span>将导入为《{{ form.title.trim() || '未命名' }}》的 {{ book.pieces.length }} 章，顺序即章节顺序；篇名进章标题、正文纯文本</span>
              <span v-if="book.submitted" class="work-edit__pieces-done">
                已导入 {{ book.submitted }} 章，再点发布从第 {{ book.submitted + 1 }} 章继续
              </span>
            </div>
            <!-- 导入进度条：逐篇发布是串行长过程，光看文字提示不知道走到哪，这里给个百分比 -->
            <el-progress
              v-if="saving"
              class="work-edit__pieces-progress"
              :percentage="bookProgress"
              :stroke-width="10"
              striped
              striped-flow
            />
            <div class="work-edit__pieces-list">
              <div v-for="(piece, i) in visiblePieces" :key="i" class="work-edit__piece">
                <span class="work-edit__piece-no">{{ i + 1 }}</span>
                <span class="work-edit__piece-title">{{ piece.title }}</span>
                <span class="work-edit__piece-words">{{ piece.words }} 字</span>
              </div>
              <div v-if="book.pieces.length > PIECES_PREVIEW" class="work-edit__piece-more">
                …其余 {{ book.pieces.length - PIECES_PREVIEW }} 篇同上
              </div>
            </div>
          </div>
        </template>
      </div>
      <template #footer>
        <span v-if="saveHint" class="work-edit__hint">{{ saveHint }}</span>
        <el-button :disabled="saving" @click="editVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="submitWork">
          {{ editingId ? '保存' : book ? `导入 ${book.pieces.length - (book.submitted || 0)} 章` : '发布' }}
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
/* 布局与视频板块同构，只是类名换成 work-feed：两边可以各自演化而不互相牵连 */
.work-feed {
  display: flex;
  align-items: flex-start;
  gap: 16px;
}

.work-feed__nav {
  flex: none;
  width: 96px;
  display: flex;
  flex-direction: column;
  gap: 4px;
  position: sticky;
  top: 12px;
}

.work-feed__nav-item {
  padding: 9px 14px;
  border-radius: 8px;
  font-size: 15px;
  color: #18191c;
  cursor: pointer;
  transition: background 0.15s, color 0.15s;
}

.work-feed__nav-item:hover {
  background: rgba(0, 0, 0, 0.05);
}

.work-feed__nav-item.is-active {
  background: #fff2f5;
  color: #fe2c55;
  font-weight: 600;
}

.work-feed__main {
  flex: 1;
  min-width: 0;
}

.work-feed__top {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-bottom: 12px;
  flex-wrap: wrap;
}

.work-feed__search {
  max-width: 360px;
}

.work-feed__cats {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-bottom: 16px;
}

.work-feed__cat {
  padding: 5px 14px;
  border-radius: 16px;
  background: #f2f3f5;
  font-size: 13px;
  color: #4e5969;
  cursor: pointer;
  transition: background 0.15s, color 0.15s;
}

.work-feed__cat:hover {
  background: #e5e6eb;
}

.work-feed__cat.is-active {
  background: #fe2c55;
  color: #fff;
}

.work-feed__subtabs {
  display: flex;
  gap: 18px;
  margin: -6px 0 12px;
  border-bottom: 1px solid #e5e6eb;
  padding-left: 2px;
}

.work-feed__subtab {
  position: relative;
  padding: 6px 2px 8px;
  font-size: 13px;
  color: #4e5969;
  cursor: pointer;
}

.work-feed__subtab.is-active {
  color: #fe2c55;
  font-weight: 600;
}

.work-feed__subtab.is-active::after {
  content: '';
  position: absolute;
  left: 0;
  right: 0;
  bottom: -1px;
  height: 2px;
  border-radius: 2px;
  background: #fe2c55;
}

.work-feed__grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(220px, 1fr));
  gap: 16px 12px;
  min-height: 120px;
}

.work-feed__empty {
  grid-column: 1 / -1;
}

.work-feed__pager {
  display: flex;
  justify-content: center;
  margin-top: 20px;
}

/* 音乐全屏播放层（Teleport 到 body，模糊封面满屏背景 + 居中前景） */
.music-stage {
  position: fixed;
  inset: 0;
  z-index: 3000;
  background: #000;
  display: flex;
  align-items: center;
  justify-content: center;
  overflow: hidden;
}

.music-stage__bg {
  position: absolute;
  inset: 0;
  width: 100%;
  height: 100%;
  object-fit: cover;
  filter: blur(26px) brightness(0.5);
  transform: scale(1.1);
}

.music-stage__bg--empty {
  background: radial-gradient(circle at 50% 40%, #2b3242, #0b0d12);
}

.music-stage__close {
  position: absolute;
  top: 18px;
  right: 22px;
  z-index: 2;
  color: #fff;
  font-size: 26px;
  line-height: 1;
  padding: 6px;
  cursor: pointer;
  opacity: 0.85;
}

.music-stage__close:hover {
  opacity: 1;
}

.music-stage__nav {
  position: absolute;
  top: 50%;
  transform: translateY(-50%);
  z-index: 2;
  color: #fff;
  font-size: 44px;
  line-height: 1;
  padding: 10px 16px;
  cursor: pointer;
  user-select: none;
  opacity: 0.7;
}

.music-stage__nav:hover {
  opacity: 1;
}

.music-stage__nav--prev {
  left: 12px;
}

.music-stage__nav--next {
  right: 12px;
}

.music-stage__center {
  position: relative;
  z-index: 1;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 14px;
  width: min(420px, 86vw);
}

.music-stage__cover {
  width: min(300px, 60vw);
  aspect-ratio: 1 / 1;
  object-fit: cover;
  border-radius: 14px;
  box-shadow: 0 12px 40px rgba(0, 0, 0, 0.5);
}

.music-stage__cover--empty {
  display: flex;
  align-items: center;
  justify-content: center;
  color: #8b93a7;
  font-size: 64px;
  background: #171a21;
}

.music-stage__title {
  color: #fff;
  font-size: 20px;
  font-weight: 600;
  max-width: 100%;
}

.music-stage__meta {
  color: rgba(255, 255, 255, 0.7);
  font-size: 13px;
}

.music-stage__audio {
  width: 100%;
}

/* 卡片 */
.work-card {
  display: flex;
  flex-direction: column;
  cursor: pointer;
}

.work-card__cover {
  position: relative;
  width: 100%;
  /* padding-top 撑 16:9：与视频卡片同款兼容写法，旧内核 aspect-ratio 不可靠 */
  padding-top: 56.25%;
  border-radius: 6px;
  overflow: hidden;
  background: #1f2329;
  transition: box-shadow 0.2s;
}

.work-card:hover .work-card__cover {
  box-shadow: 0 4px 12px rgba(0, 0, 0, 0.15);
}

.work-card__cover img {
  position: absolute;
  left: 0;
  top: 0;
  width: 100%;
  height: 100%;
  object-fit: cover;
  display: block;
}

.work-card__placeholder {
  position: absolute;
  left: 0;
  top: 0;
  width: 100%;
  height: 100%;
  display: flex;
  align-items: center;
  justify-content: center;
  color: #4b5563;
}

.work-card__note {
  font-size: 30px;
  line-height: 1;
}

.work-card__badge {
  position: absolute;
  right: 0;
  bottom: 0;
  padding: 2px 6px;
  border-radius: 0 0 6px 0;
  background: rgba(0, 0, 0, 0.6);
  color: #fff;
  font-size: 12px;
  line-height: 16px;
}

.work-card__play {
  position: absolute;
  left: 6px;
  top: 6px;
  padding: 1px 6px;
  border-radius: 4px;
  background: rgba(0, 0, 0, 0.5);
  color: #fff;
  font-size: 12px;
}

.work-card__playing {
  position: absolute;
  left: 6px;
  bottom: 6px;
  padding: 1px 6px;
  border-radius: 4px;
  background: #fb7299;
  color: #fff;
  font-size: 12px;
}

.work-card__hidden {
  position: absolute;
  left: 6px;
  top: 6px;
  padding: 1px 6px;
  border-radius: 4px;
  background: rgba(0, 0, 0, 0.62);
  color: #ffd591;
  font-size: 12px;
}

/* 「我的」卡片右上角的设置按钮：公开流不渲染，故无需 hover 淡入，常显更直观 */
.work-card__set {
  position: absolute;
  right: 6px;
  top: 6px;
  z-index: 2;
}

.work-card__set-btn {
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

.work-card__set-btn:hover {
  background: rgba(0, 0, 0, 0.75);
}

.work-card__info {
  padding: 8px 2px 0;
}

.work-card__title {
  font-size: 14px;
  line-height: 20px;
  color: #18191c;
  margin-bottom: 4px;
  display: -webkit-box;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 2;
  overflow: hidden;
  word-break: break-all;
}

.work-card:hover .work-card__title {
  color: var(--el-color-primary, #409eff);
}

.work-card__summary {
  font-size: 12px;
  line-height: 18px;
  color: #909399;
  margin-bottom: 6px;
  display: -webkit-box;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 2;
  overflow: hidden;
}

.work-card__resume {
  color: #fe2c55;
  font-size: 12px;
  margin-bottom: 4px;
}

.work-card__uploader {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  color: #909399;
}

.work-card__name {
  flex: 1;
  min-width: 0;
}

.work-card__cat {
  flex: none;
  padding: 0 6px;
  border-radius: 8px;
  background: #f2f3f5;
  color: #4e5969;
}

.work-card__interact {
  margin-top: 6px;
}

/* 图集弹层 */
.work-album__stage {
  position: relative;
  background: #000;
  border-radius: 6px;
  display: flex;
  align-items: center;
  justify-content: center;
  min-height: 320px;
}

.work-album__image {
  max-width: 100%;
  max-height: 60vh;
  display: block;
}

.work-album__image--empty {
  color: #c9cdd1;
  font-size: 13px;
  padding: 60px 0;
}

.work-album__nav {
  position: absolute;
  top: 50%;
  transform: translateY(-50%);
  width: 36px;
  height: 60px;
  line-height: 60px;
  text-align: center;
  font-size: 28px;
  color: #fff;
  background: rgba(0, 0, 0, 0.35);
  border-radius: 4px;
  cursor: pointer;
  user-select: none;
}

.work-album__nav:hover {
  background: rgba(0, 0, 0, 0.6);
}

.work-album__nav--prev {
  left: 8px;
}

.work-album__nav--next {
  right: 8px;
}

.work-album__counter {
  position: absolute;
  right: 10px;
  bottom: 10px;
  padding: 2px 8px;
  border-radius: 10px;
  background: rgba(0, 0, 0, 0.55);
  color: #fff;
  font-size: 12px;
}

.work-album__thumbs {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 10px;
}

.work-album__thumb {
  width: 56px;
  height: 56px;
  object-fit: cover;
  border-radius: 4px;
  cursor: pointer;
  border: 2px solid transparent;
  background: #1f2329;
}

.work-album__thumb.is-active {
  border-color: #fe2c55;
}

.work-album__meta {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-top: 12px;
  font-size: 12px;
  color: #909399;
}

.work-album__author {
  color: #303133;
}

/* 改分类弹层 */
.work-cat {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.work-cat__title {
  font-size: 14px;
  color: #18191c;
}

.work-cat__select {
  width: 100%;
}

.work-cat__hint {
  font-size: 12px;
  color: #909399;
}

/* 发布弹窗 */
.work-edit {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.work-edit__cat {
  width: 180px;
}

.work-edit__hint {
  font-size: 12px;
  color: #909399;
}

.work-edit__row {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.work-edit__name {
  color: #606266;
  font-size: 13px;
  word-break: break-all;
}

.work-edit__cover-img {
  width: 96px;
  height: 60px;
  object-fit: cover;
  border-radius: 4px;
  background: #1f2329;
}

.work-edit__album {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
}

.work-edit__thumb {
  position: relative;
  width: 88px;
  height: 88px;
  border-radius: 6px;
  overflow: hidden;
  background: #f2f3f5;
}

.work-edit__thumb img {
  width: 100%;
  height: 100%;
  object-fit: cover;
  display: block;
}

.work-edit__thumb--add {
  display: flex;
  align-items: center;
  justify-content: center;
  border: 1px dashed #c9cdd1;
  color: #86909c;
  cursor: pointer;
}

.work-edit__thumb--add:hover {
  border-color: var(--el-color-primary, #409eff);
  color: var(--el-color-primary, #409eff);
}

.work-edit__thumb-first,
.work-edit__thumb-del {
  position: absolute;
  top: 2px;
  width: 20px;
  height: 20px;
  line-height: 20px;
  text-align: center;
  border-radius: 4px;
  background: rgba(0, 0, 0, 0.55);
  color: #fff;
  font-size: 12px;
  cursor: pointer;
  opacity: 0;
  transition: opacity 0.15s;
}

.work-edit__thumb-first {
  left: 2px;
}

.work-edit__thumb-del {
  right: 2px;
}

.work-edit__thumb:hover .work-edit__thumb-first,
.work-edit__thumb:hover .work-edit__thumb-del {
  opacity: 1;
}

.work-edit__thumb-tag {
  position: absolute;
  left: 0;
  bottom: 0;
  width: 100%;
  text-align: center;
  background: rgba(254, 44, 85, 0.8);
  color: #fff;
  font-size: 11px;
  line-height: 16px;
}

.work-edit__plain {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.work-edit__pane-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 13px;
  color: #4e5969;
}

/* 篇章清单只用来核对「切得对不对」，不是正文预览，所以限高自己滚 */
.work-edit__pieces {
  border: 1px solid var(--im-border, #e4e7ed);
  border-radius: 4px;
  overflow: hidden;
}

.work-edit__pieces-bar {
  background: #f7f8fa;
  color: #4e5969;
  display: flex;
  flex-wrap: wrap;
  font-size: 13px;
  gap: 8px;
  justify-content: space-between;
  padding: 8px 12px;
}

/* 断点提示用告警色：它意味着上一轮没跑完，库里已经有前半本了 */
.work-edit__pieces-done {
  color: var(--el-color-warning, #e6a23c);
}

/* 导入进度条：贴在篇章清单上方，发布中才出现 */
.work-edit__pieces-progress {
  padding: 8px 12px;
}

.work-edit__pieces-list {
  max-height: 260px;
  overflow-y: auto;
}

.work-edit__piece {
  align-items: center;
  border-top: 1px solid #f2f3f5;
  display: flex;
  font-size: 13px;
  gap: 10px;
  padding: 6px 12px;
}

.work-edit__piece-no {
  color: #86909c;
  flex: none;
  font-variant-numeric: tabular-nums;
  text-align: right;
  width: 34px;
}

.work-edit__piece-title {
  color: #1d2129;
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.work-edit__piece-words {
  color: #86909c;
  flex: none;
}

.work-edit__piece-more {
  border-top: 1px solid #f2f3f5;
  color: #86909c;
  font-size: 12px;
  padding: 6px 12px;
}

</style>
