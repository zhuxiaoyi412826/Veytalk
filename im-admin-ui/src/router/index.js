import { createRouter, createWebHistory } from 'vue-router'
import { getToken } from '@/utils/token'

/**
 * 后台路由表。
 *
 * 顶部只 import utils/token，不 import api 与 store，和 im-ui 的路由是同一条规矩：
 * api/request.js 要在登录态失效时把用户送回登录页，它 import 了本文件，
 * 这里反向依赖 api 就会形成循环（Vite 下表现为其中之一拿到 undefined）。
 * 守卫里确实需要 auth store，用的是<b>函数内动态 import</b>——模块求值阶段不存在这条边，
 * 循环就组不起来。
 *
 * 内页全部懒加载：登录后首屏只要看板那一个 chunk，
 * 其余页面的代码等点到菜单再下。
 */
const routes = [
  {
    path: '/login',
    name: 'login',
    component: () => import('@/views/LoginView.vue'),
    meta: { public: true, title: '登录' }
  },
  {
    path: '/',
    component: () => import('@/layout/AdminLayout.vue'),
    children: [
      { path: '', redirect: { name: 'dashboard' } },
      {
        path: 'dashboard',
        name: 'dashboard',
        component: () => import('@/views/DashboardView.vue'),
        meta: { title: '数据看板', perm: 'system:dashboard' }
      },
      {
        path: 'users',
        name: 'users',
        component: () => import('@/views/UsersView.vue'),
        meta: { title: '用户管理', perm: 'system:user:manage' }
      },
      {
        path: 'reports',
        name: 'reports',
        component: () => import('@/views/ReportsView.vue'),
        meta: { title: '举报工单', perm: 'system:report:handle' }
      },
      {
        path: 'roles',
        name: 'roles',
        component: () => import('@/views/RolesView.vue'),
        meta: { title: '角色管理', perm: 'system:role:manage' }
      },
      {
        path: 'videos',
        name: 'videos',
        component: () => import('@/views/VideosView.vue'),
        meta: { title: '视频管理', perm: 'system:video:manage' }
      },
      {
        path: 'articles',
        name: 'articles',
        component: () => import('@/views/ArticlesView.vue'),
        meta: { title: '文章管理', perm: 'system:article:manage' }
      },
      // 直播页新增的三个内容板块：一屏一个权限点（129/130/131，种子在 sql/versions/V1.0.6），
      // 三页共用 WorkManage，所以这里也只是三条同形路由，别再往各自页面里塞逻辑。
      {
        path: 'images',
        name: 'images',
        component: () => import('@/views/ImagesView.vue'),
        meta: { title: '图片管理', perm: 'system:image:manage' }
      },
      {
        path: 'musics',
        name: 'musics',
        component: () => import('@/views/MusicsView.vue'),
        meta: { title: '音乐管理', perm: 'system:music:manage' }
      },
      {
        path: 'novels',
        name: 'novels',
        component: () => import('@/views/NovelsView.vue'),
        meta: { title: '小说管理', perm: 'system:novel:manage' }
      },
      {
        path: 'lives',
        name: 'lives',
        component: () => import('@/views/LivesView.vue'),
        meta: { title: '直播管理', perm: 'system:live:manage' }
      },
      // 交友三屏（V1.0.7）：三个权限点 132~134，各自一个菜单页。
      // 不并成一个「交友」页再做页内权限判定：后端本来就是按三个权限点拆的三个 Controller，
      // 菜单跟着一屏一条，才能做到「只给动态权限、不给照片审核」。
      {
        path: 'dating',
        name: 'dating',
        component: () => import('@/views/DatingView.vue'),
        meta: { title: '交友管理', perm: 'system:dating:manage' }
      },
      {
        path: 'moments',
        name: 'moments',
        component: () => import('@/views/MomentsView.vue'),
        meta: { title: '动态管理', perm: 'system:moment:manage' }
      },
      {
        // 全板块作品评论治理（V1.0.22）：权限点 136。与动态评论分屏——那是 im_moment_comment、
        // 这是 im_work_comment（挂在六板块作品上），两张表两套处置逻辑，并一屏会让值班人看不清在处理哪一份
        path: 'work-comments',
        name: 'work-comments',
        component: () => import('@/views/WorkCommentsView.vue'),
        meta: { title: '评论管理', perm: 'system:comment:manage' }
      },
      {
        path: 'dating-dict',
        name: 'dating-dict',
        component: () => import('@/views/DatingDictView.vue'),
        meta: { title: '交友字典', perm: 'system:tag:manage' }
      },
      {
        path: 'groups',
        name: 'groups',
        component: () => import('@/views/GroupView.vue'),
        meta: { title: '群组管理', perm: 'system:group:manage' }
      },
      {
        path: 'messages',
        name: 'messages',
        component: () => import('@/views/MessageView.vue'),
        meta: { title: '消息管理', perm: 'system:message:manage' }
      },
      {
        path: 'wallet',
        name: 'wallet',
        component: () => import('@/views/WalletView.vue'),
        meta: { title: '资金管理', perm: 'system:wallet' }
      },
      {
        path: 'interviews',
        name: 'interviews',
        component: () => import('@/views/InterviewView.vue'),
        meta: { title: 'AI 面试记录', perm: 'system:interview' }
      },
      {
        path: 'ai-guard',
        name: 'ai-guard',
        component: () => import('@/views/AiGuardView.vue'),
        meta: { title: 'AI 用量管控', perm: 'system:ai:guard' }
      },
      {
        path: 'monitor',
        name: 'monitor',
        component: () => import('@/views/MonitorView.vue'),
        meta: { title: '监控告警', perm: 'system:monitor' }
      },
      {
        path: 'logs',
        name: 'logs',
        component: () => import('@/views/LogsView.vue'),
        meta: { title: '日志管理', perm: 'system:log' }
      },
      {
        // 审核记录复用 system:log 而不单设权限点：日志页本来就能读 moderation.log 原文，
        // 这一屏只是同一份现场的结构化版本（五期·路线 2），拆两个点只会制造半个现场看不到
        path: 'moderation-logs',
        name: 'moderation-logs',
        component: () => import('@/views/ModerationView.vue'),
        meta: { title: '审核记录', perm: 'system:log' }
      },
      {
        path: 'config',
        name: 'config',
        component: () => import('@/views/ConfigView.vue'),
        meta: { title: '系统配置', perm: 'system:config' }
      },
      {
        path: 'remote',
        name: 'remote',
        component: () => import('@/views/RemoteView.vue'),
        meta: { title: '远程控制', perm: 'system:remote' }
      },
      {
        path: 'announcements',
        name: 'announcements',
        component: () => import('@/views/AnnounceView.vue'),
        meta: { title: '全服公告', perm: 'system:announcement' }
      },
      {
        // 法定文本与同意留痕：单独一个权限点 125，不并进 system:announcement——
        // 公告可以随时撤，协议发出去就改不了，而且这一屏带着可举证的个人信息留痕
        path: 'agreements',
        name: 'agreements',
        component: () => import('@/views/AgreementView.vue'),
        meta: { title: '法定文本', perm: 'system:agreement:manage' }
      },
      {
        // 客户端版本管理：单独一个权限点 126，不并进 system:config——
        // 启用的那一行会成为官网的匿名下载口，「往公网递一个 exe」与「调一个内部旋钮」
        // 不是一个风险量级，应当可以授权给不同的人
        path: 'releases',
        name: 'releases',
        component: () => import('@/views/ReleasesView.vue'),
        meta: { title: '版本管理', perm: 'system:release' }
      },
      {
        // 意见反馈：单独一个权限点 127，处置的是用户主动递上来的台账，
        // 与举报（system:report:handle）不并：举报是「他人指控某人」，反馈是「用户说产品的事」
        path: 'feedbacks',
        name: 'feedbacks',
        component: () => import('@/views/FeedbackView.vue'),
        meta: { title: '意见反馈', perm: 'system:feedback' }
      },
      {
        // 移动端：一个入口吃三个页签，所以这里用 perms（任一命中即放行）而不是单个 perm。
        // 不新设 system:mobile:manage：能发 APK 的人未必该能改分类，合并成一个点只会逼人整套打包授权。
        // 旧那三屏（版本管理 / 意见反馈 / 视频管理·分类管理）的路由一律不动，两处入口同一批数据。
        // 下面那个兜底名单里没有 mobile：它没有 meta.perm，而兜底只按 meta.perm 选落点；
        // 真能落到这一屏的人，前面那些单权限屏早就命中了，加进来只会多一行读不懂的代码
        path: 'mobile',
        name: 'mobile',
        component: () => import('@/views/MobileView.vue'),
        meta: { title: '移动端', perms: ['system:release', 'system:video:manage', 'system:feedback'] }
      },
      {
        // 操作审计（台账 1.0.12）：权限点 135，只读 + 验链，无任何删除入口；
        // 种子只绑 admin——它是「对着管理员的屏」，默认不给 moderator/operator 看
        path: 'audit',
        name: 'audit',
        component: () => import('@/views/AuditView.vue'),
        meta: { title: '操作审计', perm: 'system:audit' }
      },
      {
        // SQL 版本管理（台账 1.0.5）：权限点 128，全后台唯一能直接改库结构的页面，
        // 种子只授 admin；与应用/回滚按钮的二次确认一起构成「人点按钮才动库」的闸门
        path: 'schema',
        name: 'schema',
        component: () => import('@/views/SchemaView.vue'),
        meta: { title: 'SQL 版本', perm: 'system:schema:manage' }
      }
    ]
  },
  // 手输错地址一律回看板：给一个 404 空壳不如把人送回有数字的地方
  { path: '/:pathMatch(.*)*', redirect: { name: 'dashboard' } }
]

const router = createRouter({
  // 后台只在浏览器里跑（不做 Electron 打包），history 模式足够；
  // 但部署时子路径要在 nginx 上配 try_files，否则刷新内页会 404，细节见 README
  history: createWebHistory(),
  routes,
  scrollBehavior: () => ({ top: 0 })
})

router.beforeEach(async (to) => {
  if (to.meta.public) {
    // 已登录还访问登录页（后退按钮、收藏夹）时送回看板
    return getToken() && to.name === 'login' ? { name: 'dashboard' } : true
  }
  if (!getToken()) {
    return { name: 'login', query: to.fullPath === '/' ? {} : { redirect: to.fullPath } }
  }
  // 有凭证不代表有权限：刷新页面时必须先问一次 /auth/me 才能确认这个账号仍持有
  // 至少一个后台权限点（伞权限或任意细粒度点）。这一步是 await 的，代价是首屏多等一个请求，
  // 换来的是不会先进看板刷一屏 1003 再被踢回登录页
  const { useAuthStore } = await import('@/stores/auth')
  const auth = useAuthStore()
  const info = await auth.ensureLoaded()
  if (!info || !auth.allowed) {
    auth.teardown()
    return { name: 'login', query: to.fullPath === '/' ? {} : { redirect: to.fullPath } }
  }
  // 进了后台不代表能看每一屏：二三四期按细粒度权限点逐路由放行。
  // 缺这一屏权限时送回他能访问的第一屏（而不是弹回登录页——他确实是合法的后台用户，只是不该看到这一页）。
  // 没有 meta.perm 的路由（如根路径 redirect）不拦。
  // meta.perms 是给「移动端」那种一个入口多个权限点的屏用的：任一命中即放行，
  // 具体哪个页签能看由页面自己逐个判（进去后看不见的页签不渲染，而不是渲染出来点了报错）。
  //
  // 下面这个兜底顺序是有意义的：把「只看数字」的看板放最前，把能动手的屏放后面，
  // 于是只持低风险点的账号不会刚进后台就落在一个带危险按钮的页面上。
  // 四期第五批的四项插在直播之后、监控之前：群组与消息是「治理」，钱包与面试是「经营与招聘」，
  // 它们都比那四张运维表更接近业务现场，也更接近需要被单独授权的那一档。
  if (
    (to.meta.perm && !auth.can(to.meta.perm)) ||
    (to.meta.perms && !to.meta.perms.some((code) => auth.can(code)))
  ) {
    const fallback = [
      'dashboard',
      'reports',
      'users',
      'roles',
      'videos',
      'articles',
      'images',
      'musics',
      'novels',
      'lives',
      'dating',
      'moments',
      'work-comments',
      'dating-dict',
      'groups',
      'messages',
      'wallet',
      'interviews',
      'ai-guard',
      'monitor',
      'logs',
      'moderation-logs',
      'config',
      'remote',
      'announcements',
      'agreements',
      'releases',
      'feedbacks',
      'audit',
      'schema'
    ].find((name) => {
      const target = routes[1].children.find((child) => child.name === name)
      return target?.meta?.perm && auth.can(target.meta.perm)
    })
    // 兜底：理论上 allowed 已保证至少命中一个点，找不到就退回登录，避免原地打转
    return fallback && fallback !== to.name ? { name: fallback } : { name: 'login' }
  }
  return true
})

router.afterEach((to) => {
  document.title = to.meta.title ? `${to.meta.title} · 管理后台` : '管理后台'
})

/**
 * 后台每一屏各自要的那个权限点，从上面路由表里现取。
 *
 * 存在这条导出是因为<b>登录那道门</b>需要它：以前 stores/auth 里手抄了一份名单来判
 * 「这个账号到底能不能进后台」，那份名单从发版（system:release）上线起就没再动过，于是一连串
 * 只持有新点的账号（发版 / 反馈 / 图片音乐小说 / 交友与动态 / 字典 / 法定文本 / SQL 版本）
 * 登录时直接被挡在后台外——明明每一屏都点得动，却连门都进不来。
 *
 * 改成从路由表派生后，<b>新增一屏就自动算进门理由</b>，不必记得去第二处补登记；
 * 语义也更准：能进后台 = 至少有一屏是你看得动的，而不是「名字恰好写在某张名单上」。
 * meta.perms（移动端那种一个入口吃多个点的屏）同样计入。
 *
 * 只计子路由的 meta，/login 与拦截路由本来就没有 perm。
 */
export const ADMIN_SCREEN_PERMS = routes.flatMap((item) =>
  (item.children || []).flatMap((child) =>
    [child.meta?.perm, ...(child.meta?.perms || [])].filter(Boolean)
  )
)

export default router
