import http from './request'

/**
 * 直播页「图片 / 音乐 / 小说」三板块 REST 接口（作者侧）。
 *
 * 后端三个控制器各占一个前缀（/api/live/image|music|novel，request.js 的 baseURL 已含 /api，
 * 这里只写 /live/xxx/*），形状完全一致，所以这里用 type -> 路径段的映射收成一套函数，
 * 前端新增板块只改 PREFIX 一处。板块标识在服务端写死，不随请求传 type：否则一条
 * type=novel 就能把图集发到小说栏去。
 *
 * 文件本体仍走通用文件接口（api/file.js 的 uploadFileSmart，bizType 传 image_work /
 * music / music_cover / novel_cover）：先上传拿 fileId，再把 ID 提交给本模块建记录。
 * 返回的 fileUrl / coverUrl / imageUrls 都是长期受控地址，前端经 utils/media.js 的
 * mediaUrl 取 blob 渲染，绝不落票据直链。
 *
 * 与文章板块的差别：这里没有草稿与审核状态机，发布即 status=1 可见（2 为后台下架）。
 * 小说列表响应刻意不含正文，点开时另调 fetchWorkDetail 现取（同一次调用服务端已把阅读数 +1，
 * 所以小说不要再补一次 reportWorkPlay，计数会翻倍）。
 */

/** 板块 -> 后端路径段；键就是 WorkFeed.vue 的 type prop */
const PREFIX = {
  image: 'live/image',
  music: 'live/music',
  novel: 'live/novel'
}

function pathOf(type, suffix = '') {
  const prefix = PREFIX[type]
  if (!prefix) {
    throw new Error(`未知的作品板块：${type}`)
  }
  return `/${prefix}${suffix}`
}

/**
 * 作品分页：仅正常状态；列表不含小说正文。
 * @param {'image'|'music'|'novel'} type
 * @param {{ current?: number, size?: number, category?: string, keyword?: string,
 *           sort?: 'hot', mine?: boolean }} params
 */
export function fetchWorkPage(type, params) {
  return http.get(pathOf(type, '/page'), { params })
}

/**
 * 分类列表：本板块顶部分类栏与发布分类下拉的数据源（后台可增删改，不硬编码）。
 * @param {'image'|'music'|'novel'} type
 * @returns {Promise<string[]>} 启用分类名，按 sort 升序
 */
export function fetchWorkCategories(type) {
  return http.get(pathOf(type, '/categories'), { silent: true })
}

/**
 * 发布作品：body 形状按板块不同（图片传 imageIds、音乐传 fileId+coverFileId、小说传 content）。
 * @param {'image'|'music'|'novel'} type
 * @param {object} body
 */
export function createWork(type, body) {
  return http.post(pathOf(type, ''), body)
}

/**
 * 编辑作品：仅作者本人；整表单替换（漏传字段即清空，不是「不改」）。
 * @param {'image'|'music'|'novel'} type
 * @param {string|number} id
 * @param {object} body
 */
export function updateWork(type, id, body) {
  return http.put(pathOf(type, `/${id}`), body)
}

/** 删除作品：仅作者本人可删（逻辑删除）；记录不存在后端幂等返回成功 */
export function deleteWork(type, id) {
  return http.delete(pathOf(type, `/${id}`))
}

/**
 * 隐藏/取消隐藏作品：仅作者本人；隐藏后公开信息流与详情对非作者不可见，本人「我的」仍可见。
 * @param {'image'|'music'|'novel'} type
 * @param {string|number} id
 * @param {boolean} hidden true 隐藏 / false 取消隐藏
 */
export function updateWorkHidden(type, id, hidden) {
  return http.put(pathOf(type, `/${id}/hidden`), null, { params: { hidden } })
}

/**
 * 修改作品所属分类：仅作者本人；把图片/音乐/小说单篇改挂到另一个启用分类下。
 * category 须是 fetchWorkCategories(type) 里的启用项，停用/孤儿分类后端拒；分类未变幂等。
 * @param {'image'|'music'|'novel'} type
 * @param {string|number} id
 * @param {string} category
 */
export function updateWorkCategory(type, id, category) {
  return http.put(pathOf(type, `/${id}/category`), null, { params: { category } })
}

/**
 * 作品详情（含小说正文）：只有小说板块有对应端点，且服务端顺手把阅读数 +1。
 * @param {'novel'} type
 * @param {string|number} id
 */
export function fetchWorkDetail(type, id) {
  return http.get(pathOf(type, `/${id}`))
}

/** 打开 / 播放上报：静默失败，不打扰观看 */
export function reportWorkPlay(type, id) {
  return http.post(pathOf(type, `/${id}/play`), {}, { silent: true })
}

/* ---------- 小说「书籍维度」：书城按书展示 + 章节网格 + 批量导入 ----------
 * 挂在 /live/novel/book/**，与上面章节级的 /live/novel/** 分开。书城列表走 fetchNovelBookPage
 * （返回的是「书」而不是「章」），点书取章节走 fetchNovelBookChapters，点某一章读正文仍走
 * fetchWorkDetail('novel', 章节id)。整本 TXT 导入改成「createNovelBook 建壳一次 →
 * appendNovelChapters 按累计正文长度分批追加」，绕开逐章 createWork 的 10/60s 限流。 */

const BOOK_PREFIX = '/live/novel/book'

/**
 * 书城分页：真正的书 ∪ 单篇（book_id=0 伪装成单章书）；响应不含正文。
 * @param {{ current?: number, size?: number, category?: string, keyword?: string,
 *           sort?: 'hot', mine?: boolean }} params
 */
export function fetchNovelBookPage(params) {
  return http.get(`${BOOK_PREFIX}/page`, { params })
}

/**
 * 一本书的章节网格（按自定义章序 sort 升序，同值回退创建先后；不含正文）。
 * @param {string|number} bookId
 * @returns {Promise<Array<{ id: string, title: string, wordCount: number, createTime: string }>>}
 */
export function fetchNovelBookChapters(bookId) {
  return http.get(`${BOOK_PREFIX}/${bookId}/chapters`)
}

/**
 * 单本书的书壳详情（书名/分类/摘要/封面/作者/章节数/字数，不含正文）；章节页头部与阅读页 meta 用。
 * @param {string|number} bookId
 */
export function fetchNovelBook(bookId) {
  return http.get(`${BOOK_PREFIX}/${bookId}`)
}

/**
 * 建书（只建壳：书名/分类/摘要/封面），返回新书 ID；章节随后分批追加。
 * @param {{ title?: string, category?: string, summary?: string, coverFileId?: string|number }} body
 * @returns {Promise<string>} 新书 ID
 */
export function createNovelBook(body) {
  return http.post(BOOK_PREFIX, body)
}

/**
 * 往一本书追加一批章节（仅本人），返回本批实际追加的章节数。
 * @param {string|number} bookId
 * @param {Array<{ title?: string, content: string, volume?: string, draft?: boolean,
 *                 publishAt?: string, authorNote?: string }>} chapters V1.0.21：分卷/草稿/定时发布/作者说
 * @param {string|number} [afterChapterId] 插入锚点：整批插到该章后面；缺省追加书尾
 * @returns {Promise<number>}
 */
export function appendNovelChapters(bookId, chapters, afterChapterId) {
  return http.post(`${BOOK_PREFIX}/${bookId}/chapters`, { chapters, afterChapterId: afterChapterId || null })
}

/**
 * 隐藏/取消隐藏整本书：仅作者本人；级联同步章节行，隐藏后书城/书详情/章节网格对非作者不可见，
 * 本人「我的」仍可见可进。
 * @param {string|number} bookId
 * @param {boolean} hidden true 隐藏 / false 取消隐藏
 */
export function updateNovelBookHidden(bookId, hidden) {
  return http.put(`${BOOK_PREFIX}/${bookId}/hidden`, null, { params: { hidden } })
}

/**
 * 作者自助下架整本书：仅作者本人；书与全部章节置已下架，下架后连本人也看不到；
 * 不提供自助恢复，恢复上架只能走后台。
 * @param {string|number} bookId
 */
export function offlineNovelBook(bookId) {
  return http.put(`${BOOK_PREFIX}/${bookId}/offline`)
}

/**
 * 修改整本书所属分类：仅作者本人；把书改挂到另一个启用的小说分类下（只改书壳分类）。
 * category 须是 fetchWorkCategories('novel') 里的启用项，停用/孤儿分类后端拒；分类未变幂等。
 * @param {string|number} bookId
 * @param {string} category
 */
export function updateNovelBookCategory(bookId, category) {
  return http.put(`${BOOK_PREFIX}/${bookId}/category`, null, { params: { category } })
}

/**
 * 修改已发布章节：仅作者本人；整章替换标题/正文，服务端重算该章字数并回写书壳总字数。
 * V1.0.21 另带 volume/authorNote（传空串=清除，不传=不动）；草稿章编辑不动书壳计数。
 * @param {string|number} bookId
 * @param {string|number} chapterId
 * @param {{ title?: string, content: string, volume?: string, authorNote?: string }} body
 */
export function updateNovelChapter(bookId, chapterId, body) {
  return http.put(`${BOOK_PREFIX}/${bookId}/chapters/${chapterId}`, body)
}

/**
 * 移动章节：仅作者本人；把一章挪到同书另一章的前面或后面（二选一）。
 * 章节页 ↑＝挪到上上章后面（首章上移＝挪到首章前面），↓＝挪到下一章后面。
 * @param {string|number} bookId
 * @param {string|number} chapterId
 * @param {{ beforeChapterId?: string|number, afterChapterId?: string|number }} body
 */
export function moveNovelChapter(bookId, chapterId, body) {
  return http.put(`${BOOK_PREFIX}/${bookId}/chapters/${chapterId}/move`, body)
}

/**
 * 删除章节：仅作者本人；逻辑删除（读者与作者均不再可见，误删可由后台恢复），
 * 书壳章节数/总字数由服务端回写。
 * @param {string|number} bookId
 * @param {string|number} chapterId
 */
export function deleteNovelChapter(bookId, chapterId) {
  return http.delete(`${BOOK_PREFIX}/${bookId}/chapters/${chapterId}`)
}

/**
 * 发布草稿章节（V1.0.21 草稿箱）：仅作者本人；status 0→1 并补记书壳章节数/字数。
 * 已发布幂等；不传定时时间的草稿只能从这里手动发布。
 * @param {string|number} bookId
 * @param {string|number} chapterId
 */
export function publishNovelChapter(bookId, chapterId) {
  return http.put(`${BOOK_PREFIX}/${bookId}/chapters/${chapterId}/publish`)
}

/**
 * EPUB 导入（V1.0.21）：往已建好的书里导入整本 EPUB，服务端解包分批落库。
 * 大文件解析耗时长，超时放宽到 120s；返回实际导入章数。
 * @param {string|number} bookId
 * @param {File} file
 * @returns {Promise<number>}
 */
export function importNovelEpub(bookId, file) {
  const form = new FormData()
  form.append('file', file)
  return http.post(`${BOOK_PREFIX}/${bookId}/import/epub`, form, { timeout: 120000 })
}
