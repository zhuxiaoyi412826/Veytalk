import { createRouter, createWebHistory, createWebHashHistory } from 'vue-router'
import { getToken } from '@/utils/token'
import { setSectionTitle } from '@/utils/title'
import { isNativeShell } from '@/utils/env'

/**
 * 路由表。
 *
 * 本文件刻意只依赖 utils/token，不 import 任何 api 或 store：
 * api/request.js 需要在登录态失效时把用户送回登录页，它 import 了本文件，
 * 这里再反向依赖 api 就会形成循环（Vite 下表现为其中之一拿到 undefined）。
 *
 * 页面全部用动态 import 懒加载，登录页因此不必等 element-plus 之外的
 * 聊天、好友相关代码下载完就能显示。
 */
const routes = [
  {
    path: '/login',
    name: 'login',
    component: () => import('@/views/Login.vue'),
    meta: { public: true, title: '登录' }
  },
  {
    path: '/legal',
    redirect: '/legal/terms',
    meta: { public: true }
  },
  // 法定文本公示页：公开整屏页，注册页勾选行、应用内设置页、官网页脚都指向这里。
  // 必须 public —— 「已公示」的前提是没登录的人也能打开全文。
  {
    path: '/legal/:code',
    name: 'legal',
    component: () => import('@/views/LegalView.vue'),
    meta: { public: true, title: '法律文本' }
  },
  // 网页端扫码登录 + 文件传输助手：公开整屏页，本机出码轮询，登录成功后跳进助手会话
  {
    path: '/transfer',
    name: 'file-transfer',
    component: () => import('@/views/FileTransfer.vue'),
    meta: { public: true, title: '文件传输助手' }
  },
  // 独立的「文件传输助手 · 网页版」：扫码后原地进入专用传文件页（拖拽上传/列表/下载），不进整套 IM
  {
    path: '/filehelper',
    name: 'file-helper',
    component: () => import('@/views/FileHelper.vue'),
    meta: { public: true, title: '文件传输助手' }
  },
  {
    path: '/',
    component: () => import('@/layout/MainLayout.vue'),
    children: [
      { path: '', redirect: { name: 'chat' } },
      {
        // 可选参数让「未选中会话」与「选中某个会话」共用一个组件实例：
        // 切换会话时 ChatHome 不会重新挂载，左侧列表的滚动位置与已加载数据都得以保留。
        path: 'chat/:conversationId?',
        name: 'chat',
        component: () => import('@/views/ChatHome.vue'),
        meta: { title: '消息' }
      },
      {
        path: 'friends',
        name: 'friends',
        component: () => import('@/views/FriendList.vue'),
        meta: { title: '好友' }
      },
      {
        path: 'friends/requests',
        name: 'friend-requests',
        component: () => import('@/views/FriendRequest.vue'),
        meta: { title: '好友申请' }
      },
      {
        path: 'profile',
        name: 'profile',
        component: () => import('@/views/Profile.vue'),
        meta: { title: '个人信息' }
      },
      {
        path: 'settings',
        name: 'settings',
        component: () => import('@/views/Settings.vue'),
        meta: { title: '设置' }
      },
      {
        path: 'interview',
        name: 'interview',
        component: () => import('@/views/Interview.vue'),
        meta: { title: '后端 Java 全栈面试' }
      },
      {
        path: 'remote',
        name: 'remote',
        component: () => import('@/views/Remote.vue'),
        meta: { title: '远程控制' }
      },
      {
        path: 'live',
        name: 'live',
        component: () => import('@/views/Live.vue'),
        meta: { title: '直播' }
      },
      {
        path: 'live/:roomId',
        name: 'live-room',
        component: () => import('@/views/Live.vue'),
        meta: { title: '直播间' }
      },
      {
        // 交友（滑动匹配）：tab 用 query 传，配对通知可以直接 ?tab=pairs 落到对应页签
        path: 'discover',
        name: 'discover',
        component: () => import('@/views/Discover.vue'),
        meta: { title: '交友' }
      },
      {
        path: 'user/:id',
        name: 'user-profile',
        component: () => import('@/views/UserProfile.vue'),
        meta: { title: '用户资料' }
      }
    ]
  },
  // 扫码 / 点邀请链接入群落地页：独立整屏，不进主布局；需登录（非 public 时守卫带 redirect 回本页）
  {
    path: '/group/join',
    name: 'group-join',
    component: () => import('@/views/GroupJoin.vue'),
    meta: { title: '申请入群' }
  },
  // 小说书籍化：章节页与阅读页都是独立整屏（不进主布局），沉浸式读书记体验，可收藏/后退深链
  {
    path: '/novel/book/:bookId',
    name: 'novel-book',
    component: () => import('@/views/NovelBook.vue'),
    meta: { title: '书籍章节' }
  },
  {
    path: '/novel/read/:chapterId',
    name: 'novel-read',
    component: () => import('@/views/NovelRead.vue'),
    meta: { title: '小说阅读' }
  },
  // 未匹配到的地址一律回主界面：手输错地址比看到一个空白 404 页更有用
  { path: '/:pathMatch(.*)*', redirect: { name: 'chat' } }
]

const router = createRouter({
  // Electron 从 file:// 加载页面，没有服务器做 URL 重写，HTML5 history 模式会让刷新/深链
  // 落到不存在的路径而白屏，必须退回 hash 模式；浏览器 Web 部署仍用 history（URL 更干净）。
  history: isNativeShell() ? createWebHashHistory() : createWebHistory(),
  routes,
  // 切换会话时不要把滚动位置带过去
  scrollBehavior: () => ({ top: 0 })
})

router.beforeEach((to) => {
  const authenticated = !!getToken()
  if (to.meta.public) {
    // 已登录还访问登录页（后退按钮、收藏夹）时送回主界面
    return authenticated && to.name === 'login' ? { name: 'chat' } : true
  }
  if (!authenticated) {
    return { name: 'login', query: to.fullPath === '/' ? {} : { redirect: to.fullPath } }
  }
  return true
})

router.afterEach((to) => {
  // 未读数那半边标题由 conversation store 维护，这里只换栏目名
  setSectionTitle(to.meta.title)
})

export default router
