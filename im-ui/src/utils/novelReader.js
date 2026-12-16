/**
 * 小说阅读页（独立全屏路由）的「阅读器偏好 + 书签」本地持久化。
 *
 * 字号 / 夜间 / 背景色是**设备级**偏好（不区分用户），书签是**用户级**（key 带 userId）：
 * 同一台机器换账号不该把别人的「读到第几章」露出来。全部走 localStorage 并 try/catch——
 * 无痕模式读写会抛，降级为「本次会话内生效、不记忆」，不能因为存不上就把阅读页搞崩。
 *
 * 刻意不建后端表：书签只是「本机续读位置」，不是跨设备收藏，上库反而要新增 SQL 版本与接口，
 * 收益不抵成本。真要做跨设备书架再另开一版。
 */

/* ---------- 字号 ---------- */
export const FONT_STEPS = [16, 18, 20, 22, 24]
export const FONT_DEFAULT = 18
const FONT_KEY = 'im-novel-font'

export function readFont() {
  try {
    return Number(localStorage.getItem(FONT_KEY)) || FONT_DEFAULT
  } catch {
    return FONT_DEFAULT
  }
}

export function writeFont(size) {
  try {
    localStorage.setItem(FONT_KEY, String(size))
  } catch {
    // 无痕模式写不进就不记忆
  }
}

/* ---------- 夜间模式 ---------- */
const NIGHT_KEY = 'im-novel-night'

export function readNight() {
  try {
    return localStorage.getItem(NIGHT_KEY) === '1'
  } catch {
    return false
  }
}

export function writeNight(on) {
  try {
    localStorage.setItem(NIGHT_KEY, on ? '1' : '0')
  } catch {
    // 同上
  }
}

/* ---------- 背景色（纸张主题） ---------- */
/** 与 NovelRead.vue 的 .theme-* 类一一对应；顺序即方块按钮的循环顺序 */
export const THEMES = ['paper', 'green', 'gray']
const THEME_KEY = 'im-novel-theme'

export function readTheme() {
  try {
    const t = localStorage.getItem(THEME_KEY)
    return THEMES.includes(t) ? t : THEMES[0]
  } catch {
    return THEMES[0]
  }
}

export function writeTheme(theme) {
  try {
    localStorage.setItem(THEME_KEY, theme)
  } catch {
    // 同上
  }
}

/** 循环到下一个背景色，返回新值 */
export function nextTheme(current) {
  const i = THEMES.indexOf(current)
  return THEMES[(i + 1) % THEMES.length]
}

/* ---------- 书签（用户级：记录某本书最后读到的章节） ---------- */
const bookmarkKey = (userId) => `im-novel-bookmark:${userId || 0}`

function readAll(userId) {
  try {
    return JSON.parse(localStorage.getItem(bookmarkKey(userId)) || '{}') || {}
  } catch {
    return {}
  }
}

function writeAll(userId, map) {
  try {
    localStorage.setItem(bookmarkKey(userId), JSON.stringify(map))
  } catch {
    // 同上
  }
}

/**
 * 取某本书的书签：{ chapterId, title, index, time }；没有回 null。
 * @param {string|number} userId
 * @param {string|number} bookId
 */
export function getBookmark(userId, bookId) {
  if (!bookId) return null
  return readAll(userId)[String(bookId)] || null
}

/**
 * 落下书签（覆盖式：一本书只记最后一次读到的章节）。
 * @param {string|number} userId
 * @param {string|number} bookId
 * @param {{ chapterId: string|number, title: string, index: number }} entry
 */
export function setBookmark(userId, bookId, entry) {
  if (!bookId) return
  const map = readAll(userId)
  map[String(bookId)] = { ...entry, time: Date.now() }
  writeAll(userId, map)
}
