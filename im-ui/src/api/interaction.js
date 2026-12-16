import http from './request'

/**
 * 全板块互动 REST 接口（V1.0.21）：收藏 / 点赞 / 评论 / 浏览历史 / 小说跨设备续读。
 *
 * 后端一套 /api/live/interaction/** 吃五个板块，board 走路径段：
 * video / image / music / article / novel（章节或单篇）/ novel_book（书壳，「书架」即它）。
 * request.js 的 baseURL 已含 /api，这里只写 /live/xxx。
 *
 * 信息流卡片渲染完一页后调一次 fetchInteractStatus 批量补互动态（后端刻意不在各板块分页里
 * join 互动表）；历史上报与进度上报都是静默失败——看不见的内容不该打扰浏览。
 */

const BASE = '/live/interaction'

/** 合法板块（与后端 BOARDS 同口径），组件里下拉/守卫用 */
export const BOARDS = ['video', 'image', 'music', 'article', 'novel', 'novel_book']

/**
 * 收藏/取消收藏（toggle）。
 * @param {string} board video/image/music/article/novel/novel_book
 * @param {string|number} targetId
 * @returns {Promise<boolean>} 操作后是否已收藏
 */
export function toggleFavorite(board, targetId) {
  return http.put(`${BASE}/${board}/${targetId}/favorite`)
}

/**
 * 点赞/取消点赞（toggle）；novel_book 即「推荐票」。
 * @returns {Promise<boolean>} 操作后是否已赞
 */
export function toggleLike(board, targetId) {
  return http.put(`${BASE}/${board}/${targetId}/like`)
}

/**
 * 批量查当前用户对一页目标的互动态。
 * @param {string} board
 * @param {Array<string|number>} ids ≤100
 * @returns {Promise<Object<string, { favorited: boolean, liked: boolean, likeCount: number }>>} key 为目标 ID
 */
export function fetchInteractStatus(board, ids) {
  return http.get(`${BASE}/status`, { params: { board, ids }, silent: true })
}

/**
 * 发表评论/回复：回复传被评论的 id（楼中楼由后端归一到顶层）。
 * @param {{ content: string, parentId?: string|number }} body
 * @returns {Promise<object>} 带昵称头像的完整评论行
 */
export function addComment(board, targetId, body) {
  return http.post(`${BASE}/${board}/${targetId}/comments`, body)
}

/**
 * 评论区分页（时间升序，一级与楼中楼一起返回，前端按 parentId 分组）。
 * @param {{ current?: number, size?: number }} params
 */
export function fetchComments(board, targetId, params) {
  return http.get(`${BASE}/${board}/${targetId}/comments`, { params })
}

/** 删除自己的评论（逻辑删；后端对不存在的 ID 幂等成功） */
export function deleteComment(id) {
  return http.delete(`${BASE}/comments/${id}`)
}

/**
 * 浏览历史上报（upsert）：静默。小说章节带 bookId + progress 兼作跨设备续读。
 * @param {{ board: string, targetId: string|number, bookId?: string|number, progress?: number }} body
 */
export function recordHistory(body) {
  return http.post(`${BASE}/history`, body, { silent: true })
}

/**
 * 我的收藏分页（board 空则全板块），按收藏时间倒序。
 * @param {{ board?: string, current?: number, size?: number }} params
 */
export function fetchFavorites(params) {
  return http.get(`${BASE}/favorites`, { params })
}

/** 我的浏览历史分页（board 空则全板块），按最近浏览时间倒序 */
export function fetchHistory(params) {
  return http.get(`${BASE}/history`, { params })
}

/** 清空浏览历史（物理删；board 空则全板块清） */
export function clearHistory(board) {
  return http.delete(`${BASE}/history`, { params: board ? { board } : {} })
}

/**
 * 现查目标打开信息（收藏/历史点击用）：快照不含 imageUrls/fileUrl 等字段。
 * @returns {Promise<{ board: string, id: string, title: string, coverUrl?: string,
 *                     imageUrls?: string[], fileUrl?: string, duration?: number,
 *                     bookId?: string, status?: number }>}
 */
export function fetchTarget(board, targetId) {
  return http.get(`${BASE}/target/${board}/${targetId}`)
}

/**
 * 小说按书查续读进度（跨设备一致）：最近一次浏览的章节行与章内百分比。
 * @returns {Promise<{ targetId: string, bookId: string, progress: number, title: string }|null>} 没读过回 null
 */
export function fetchNovelProgress(bookId) {
  return http.get(`${BASE}/progress`, { params: { bookId }, silent: true })
}
