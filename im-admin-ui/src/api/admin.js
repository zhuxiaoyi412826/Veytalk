import http from './request'
import axios from 'axios'
import { getToken, getTokenName } from '@/utils/token'

/**
 * 管理后台的接口封装：看板、用户管理、举报工单、角色分配，以及三期的
 * 视频管理 / 直播管理 / 监控告警 / 日志管理。
 *
 * 形状对齐 im-admin 的各 Controller，一处不改：
 *  - /api/admin/dashboard      GET，refresh 为 query 参数
 *  - /api/admin/user/page      GET，入参 keyword / status / current / size
 *  - /api/admin/user/{id}      GET
 *  - /api/admin/user/{id}/disable  POST，reason 是 <b>@RequestParam 而不是 JSON body</b>
 *  - /api/admin/user/{id}/enable   POST
 *  - /api/admin/report/page    GET，入参 status / targetType / reasonCode / keyword / current / size
 *  - /api/admin/report/{id}    GET
 *  - /api/admin/report/{id}/accept   POST，无 body
 *  - /api/admin/report/{id}/reject   POST，body { remark }
 *  - /api/admin/report/{id}/handle   POST，body { action, remark }
 *  - /api/report/config        GET，字典（后台侧同样能读，不为后台另开一份）
 *
 * 三期新增（同样一处不改）：
 *  - /api/admin/video/page     GET，入参 keyword / status / uploaderId / current / size
 *  - /api/admin/video/{id}/offline  POST，reason 是 @RequestParam（与 disable 同一口径）
 *  - /api/admin/video/{id}/online   POST，无 body
 *  - /api/admin/video/{id}          DELETE，无 body
 *  - /api/admin/live/page    GET，入参 keyword / status / anchorId / current / size
 *  - /api/admin/live/{roomId}       GET
 *  - /api/admin/live/{roomId}/stop  POST，无 body（原因服务端固定为 ban）
 *  - /api/admin/monitor/overview    GET；/api/admin/monitor/slow  GET
 *  - /api/admin/log/files           GET；/api/admin/log/content  GET，key / tail / keyword
 *
 * 四期新增：
 *  - /api/admin/config/sensitive-filter  GET / PUT，enabled 是 @RequestParam（与 disable 的
 *    reason 同一口径），不是 JSON body。这两个端点原先在用户侧 /api/message/sensitive-filter
 *    上只要求登录，任何账号都能关掉全服遮罩，现已搬进后台并校 system:config。
 *
 * 四期第四批新增（系统配置页扩充，全部走 system:config，只有公告那一组走新的 system:announcement）：
 *  - /api/admin/config/item       GET，一次回全部目录项（服务端枚举，不分页也不传筛选条件）
 *  - /api/admin/config/item       PUT，key / value 都是 @RequestParam，value 一律字符串
 *  - /api/admin/config/item       DELETE，同上；「恢复默认」是物理删库里的这一行
 *  - /api/admin/sensitive-word/page  GET，入参 keyword / current / size（PageQuery 本体，无子类字段）
 *  - /api/admin/sensitive-word    POST，body { word, remark }；word 可以是分隔符隔开的一批词
 *  - /api/admin/sensitive-word/{id}   DELETE
 *  - /api/admin/announcement/page GET，入参 status / keyword / current / size
 *  - /api/admin/announcement/{id}     GET；POST 新建；PUT/{id} 编辑（仅草稿）
 *  - /api/admin/announcement/{id}/publish | /revoke  POST，无 body
 *  - /api/admin/announcement/{id}     DELETE，仅草稿
 *  这一批与前面几批最大的不同是【新增了一个权限点 118 system:announcement】：跑完 SQL
 *  必须清一次 Redis 的 im:auth:* 缓存，否则已登录的 admin 仍看不到这一屏（详见那份 migration）。
 *
 * 四期第二批新增（远程控制审计，<b>四个端点全是 GET</b>，一个写动作都没有）：
 *  - /api/admin/remote/page      GET，入参 keyword / status / userId / current / size
 *  - /api/admin/remote/{sessionId}      GET，会话不存在回 9005
 *  - /api/admin/remote/audit/page       GET，入参 sessionId / actor / action / dangerOnly / keyword
 *    / current / size；sessionId 不传就是跨会话的全局检索（单页上限因此只有 50）
 *  - /api/admin/remote/overview         GET
 *  两个分页接口的入参是一个 DTO 对象（不是 @RequestParam 一个个接），所以 params 里
 *  多一个未知字段不会报错、只会静默忽略；这里只传后端真认的那几个。
 *
 * 四期第三批（封禁时长）：/admin/user/{id}/disable 多一个可选 minutes，
 *  /admin/report/{id}/handle 的 body 多一个可选 disableMinutes；两者不传都是永久封禁，
 *  所以存量调用不传也不会错——新参数全部向后兼容。
 *
 * 四期第五批新增（钱包与礼物 / AI 面试记录 / 群组管理 / 消息管理，四个屏各一个权限点）：
 *  - /api/admin/wallet/overview | /page | /{userId} | /tx/page   GET；/{userId}/adjust  POST，
 *    delta 与 reason 都是 @RequestParam
 *  - /api/admin/wallet/gifts    GET（全量不分页）；/gift/{giftId}/status  POST，onShelf 是 query
 *  - /api/admin/wallet/gift-record/page  GET（数据在 im-live，由后端跨模块装配）
 *  - /api/admin/interview/page | /{sessionId} | /overview   GET，<b>三个端点全是读</b>
 *  - /api/admin/group/page | /{groupId} | /member/page      GET；/{groupId}/dismiss  POST 无 body；
 *    /{groupId}/mute-all  POST，muteAll 是 query
 *  - /api/admin/message/page | /{messageId} | /overview     GET；/{messageId}/recall  POST 无 body
 *  本批<b>零 DDL</b>（四屏读的全是既有的表），但新增四个权限点 119~122：跑完 SQL 必须清一次
 *  im:auth:* 缓存，理由与上一批相同。消息那一屏服务端有一道与权限无关的硬闸：
 *  带 keyword 必须同时带 conversationId / fromUserId / 时间范围之一，否则回 1001（见 MessageView）。
 *
 * 本批新增（法定文本与同意留痕，一个屏两个权限面）：
 *  - /api/admin/agreement/page        GET，入参 code / status / keyword / current / size
 *  - /api/admin/agreement/{id}        GET（含正文）；POST /draft 起草；PUT /{id} 改草稿
 *  - /api/admin/agreement/{id}/publish POST，remark 是 @RequestParam
 *  - /api/admin/agreement/consent/page      GET，入参 userId / agreementId / code / action / startTime / endTime
 *  - /api/admin/agreement/consent/user/{userId} GET，个人同意链，不分页（服务端硬截 200 条）
 *  这一批与公告那一屏长得像，但【没有删除也没有改已发布版本】：那两个动作在语义上等于
 *  销毁一份对用户生效过的合同原件，所以后端根本不开这两个端点，前端也就没有对应按钮（见 AgreementView）。
 * 新的权限点 125 system:agreement:manage：跑完 SQL 必须清一次 im:auth:* 缓存，否则已登录的 admin 看不到这一屏。
 *
 * 直播三板块新增（图片 / 音乐 / 小说，一套端点按 type 分发）：
 *  - /api/admin/work/{type}/page | /{id}   GET；POST /{type} 代建；PUT /{type}/{id} 编辑
 *  - /api/admin/work/{type}/{id}/offline | /online  POST，reason 是 @RequestParam；/{type}/{id}  DELETE
 *  - /api/admin/work/{type}/category/list | POST | /{id}(PUT|DELETE)   分类字典，与视频那组同形状
 *  - /api/file/upload       媒体先上传拿 fileId 再提交表单（bizType=image_work / music / music_cover / novel_cover）
 *  新的三个权限点 129~131（system:image:manage / system:music:manage / system:novel:manage）：
 *  跑完 V1.0.6 同样必须清一次 im:auth:perm:*。权限是在方法体里按 URL 的 {type} 动态校的
 *  （注解里的权限串必须是编译期常量），所以三个薄壳页面共用一组端点（见 components/WorkManage.vue）。
 *
 * 交友三屏新增（V1.0.7，三个权限点 132~134）：
 *  - /api/admin/dating/profile/page  GET；/profile/{userId}/hide | /reveal | /quality  POST，
 *    reason 与 flag 都是 @RequestParam；/api/admin/dating/photo/page | /{id}/approve |
 *    /{id}/reject  POST | /{id}  DELETE
 *  - /api/admin/dating/dict/tag/*   标签字典（list 不分页）；/icebreaker/*  破冰文案
 *  - /api/admin/moment/page | /{id}  GET；/{id}/offline | /online  POST；/{id}  DELETE；
 *    /comment/page | /comment/{id}/offline | /online  POST | /comment/{id}  DELETE
 *  学历 / 收入 / 婚恋 / 交友目的这四处码表<b>复用用户侧的 /api/dating/dict</b>（只要登录态，
 *  与 /api/report/config 同一做法）：同一份枚举开两个端点，两份就会开始漂移。
 *  跑完 V1.0.7 必须清一次 im:auth:perm:*，否则已登录的 admin 三屏全是 1003。
 *
 * 1.0.10 用户详情弹窗（零 DDL 之外的 im_user 三列由 V1.0.10 提供，但<b>不加权限点</b>所以不必清 Redis）：
 *  - /api/admin/user/{id}/login-records  GET，limit 可选（服务端夹 50）
 *  - /api/admin/user/{id}/profile        PUT，body { account, phone, avatar }，null 字段不改、空串=解绑/清除
 *  - /api/admin/user/{id}/violation      POST，body { scope, reason }：昵称重置随机用户名/头像清除+推 notify 帧
 *  积分继续走 wallet adjust（system:wallet），没有因为详情弹窗顺手能调就把两道门合一道。
 *
 * disable 的 reason 用 params 而不是 data 传：后端没写 @RequestBody，
 * 发一个 JSON body 过去它会当成「reason 为空」而打回「请填写禁用事由」，
 * 而前端看到的是一句看不出问题的 400 提示。
 * 本批的 adjust / giftStatus / muteAll 三个写动作同样是 @RequestParam，同一个坑同一个避法。
 */

/** 看板数据；refresh=true 会绕过服务端 60s 缓存真跑一遍聚合，只能人手点，不做定时轮询 */
export function fetchDashboard(refresh = false) {
  return http.get('/admin/dashboard', { params: { refresh } })
}

export function fetchUserPage(params) {
  return http.get('/admin/user/page', { params })
}

export function fetchUserDetail(userId) {
  return http.get(`/admin/user/${userId}`)
}

/**
 * 禁用账号，必须写事由（服务端校验），后端会顺手踢掉该用户的全部长连接。
 *
 * minutes 不传（或传 null）就是永久封禁；传了则到期由 im-user 的定时任务自动解封。
 * 已禁用的账号再调一次是「改期」而不是报错，所以恢复后再禁与直接改时长两条路都能走。
 */
export function disableUser(userId, reason, minutes) {
  return http.post(`/admin/user/${userId}/disable`, null, { params: { reason, minutes } })
}

export function enableUser(userId) {
  return http.post(`/admin/user/${userId}/enable`)
}

/* ==================== 用户详情弹窗与违规处置（1.0.10，仍挂 system:user:manage） ====================
 *
 * 三个端点都复用既有的「管人」权限点，没另开 RBAC 权限位（也就不需要清 im:auth:* 缓存）。
 * 登录记录只到 IP 不到城市（服务端没有归属地库，后端不会编城市名）。
 * 代改资料与违规标记的入参都是 <b>@RequestBody JSON</b>（与 disableUser 的 @RequestParam 相反），
 * 所以这里用第二个参数传 body 而不是 params。积分调整不在本组——它继续走上面的
 * adjustWalletBalance（system:wallet），管钱与管人刻意拆开做风险隔离。
 */

/** 历史登录记录：时间倒序，limit 默认 20、服务端夹到 50；返回行含 event/eventDesc/deviceType/deviceTypeDesc/deviceName/ip/detail/createTime */
export function fetchUserLoginRecords(userId, limit) {
  return http.get(`/admin/user/${userId}/login-records`, { params: { limit } })
}

/**
 * 代改用户资料（账号/手机号/头像）：<b>不传的字段保持 null 即不改动</b>；
 * 空串对手机号=解绑、头像=清除。不含昵称（昵称只走违规标记链路，代填等于绕过敏感词校验）。
 * 返回处置后的最新档案，调用方就地刷新详情，不必再拉一次。
 */
export function updateUserProfile(userId, { account, phone, avatar } = {}) {
  return http.put(`/admin/user/${userId}/profile`, { account, phone, avatar })
}

/**
 * 违规标记：昵称重置为随机用户名（1）/ 头像清除（2）/ 两者（3），事由随 notify 帧送达本人。
 * 解除由用户本人重设资料触发，后台没有撤销标记的端点（能一键恢复违规原文的话「不保留」就白说了）。
 */
export function markUserViolation(userId, scope, reason) {
  return http.post(`/admin/user/${userId}/violation`, { scope, reason })
}

export function fetchReportPage(params) {
  return http.get('/admin/report/page', { params })
}

export function fetchReportDetail(id) {
  return http.get(`/admin/report/${id}`)
}

/** 待处理 → 已受理，纯人工推进，不写处理时间 */
export function acceptReport(id) {
  return http.post(`/admin/report/${id}/accept`)
}

/** 判定举报不成立：只改工单状态，不动被举报对象 */
export function rejectReport(id, remark) {
  return http.post(`/admin/report/${id}/reject`, { remark })
}

/**
 * 执行处置动作并置为已处置；动作由对象归属模块执行，失败时工单停在原状态。
 *
 * minutes 只被 {@code ban_user} 读（其它动作传了也不报错也不生效），留空为永久封禁。
 * 它走 JSON body 而不是 query：本接口的入参是一个 @RequestBody DTO，
 * 拿 params 送后端收不到（与 {@link disableUser} 恰好相反，那边后端用的是 @RequestParam）。
 */
export function handleReport(id, action, remark, minutes) {
  return http.post(`/admin/report/${id}/handle`, { action, remark, disableMinutes: minutes })
}

/** 举报字典：状态/理由/对象类型/处置动作的中文名都从这里出，前端不复制一份码表 */
export function fetchReportConfig() {
  return http.get('/report/config')
}

/* ==================== 角色分配（二期） ==================== */

/** 可分配的角色列表（启用且未删除），给「配角色」下拉与角色目录页用 */
export function fetchRoles() {
  return http.get('/admin/role/list')
}

/** 某用户当前持有的角色对象列表，弹框据此勾选复选框 */
export function fetchUserRoles(userId) {
  return http.get(`/admin/role/user/${userId}`)
}

/**
 * 整体重设用户角色：roleIds 就是该用户最终应持有的角色，空数组=清空全部后台角色。
 * 后端会拒三种调用：改自己、摘掉最后一个可用管理员、包含未知/停用角色。
 */
export function assignUserRoles(userId, roleIds) {
  return http.put(`/admin/role/user/${userId}`, { roleIds })
}

/* ==================== 视频管理（三期） ==================== */

/** 视频列表：含已下架（status=2），删除后的行整体隐身；固定按发布时间倒序 */
export function fetchVideoPage(params) {
  return http.get('/admin/video/page', { params })
}

/** 下架视频：reason 走 query 参数进服务端审计日志，与 disableUser 同一口径 */
export function offlineVideo(id, reason) {
  return http.post(`/admin/video/${id}/offline`, null, { params: { reason } })
}

/** 恢复上架，幂等 */
export function onlineVideo(id) {
  return http.post(`/admin/video/${id}/online`)
}

/** 逻辑删除，不可自助恢复——前端必须二次确认 */
export function deleteVideo(id) {
  return http.delete(`/admin/video/${id}`)
}

/** 修改视频分类：category 必须是启用字典项（与分类管理页签同一份），返回更新后的档案 */
export function setVideoCategory(id, category) {
  return http.put(`/admin/video/${id}/category`, null, { params: { category } })
}

/* ==================== 视频二级分类字典（控制栏可增删改） ==================== */

/** 分类列表：含停用项，按 sort 升序 */
export function fetchVideoCategories() {
  return http.get('/admin/video/category/list')
}

/** 新增分类：name 必填，sort 为空则排最后 */
export function createVideoCategory(name, sort) {
  return http.post('/admin/video/category', null, { params: { name, sort } })
}

/** 修改分类：改名 / 调序 / 启停，不传的项不改 */
export function updateVideoCategory(id, { name, sort, status } = {}) {
  return http.put(`/admin/video/category/${id}`, null, { params: { name, sort, status } })
}

/** 删除分类（逻辑删除）：不动历史视频的分类文本，幂等 */
export function deleteVideoCategory(id) {
  return http.delete(`/admin/video/category/${id}`)
}

/* ==================== 作品管理（图片 / 音乐 / 小说，新权限点 129~131） ====================
 *
 * 一套端点按 type 分发：/api/admin/work/{type}/**。视频板块仍走上面那组 /api/admin/video/**，
 * 传 type=video 会被后端守卫拒（400），不是权限问题而是路由归属。
 * 三个板块共用一个 AdminWorkDTO：不适用的字段为 null（图集只有 imageUrls、音乐只有 fileUrl、
 * 小说只有 content），列表格时按板块取自己那一列。
 *
 * 权限点是动态的（后端 WorkAuthGuard 把 type 映射到 129/130/131 之一），所以
 * 「只有图片权限」的管理员换个 type 请求会拿到 1003，与一屏一个权限点的约定对齐。
 */

/** 作品列表：含已下架（status=2）；纯数字关键词额外认作品 ID / 作者 ID；小说列表不含正文 */
export function fetchWorkPage(type, params) {
  return http.get(`/admin/work/${type}/page`, { params })
}

/** 作品详情：不拒已下架的行；小说带 Markdown 正文，供编辑弹窗回填 */
export function fetchWorkDetail(type, id) {
  return http.get(`/admin/work/${type}/${id}`)
}

/** 代建作品：发布即可见，归属记在当前管理员名下 */
export function createWork(type, body) {
  return http.post(`/admin/work/${type}`, body)
}

/** 编辑作品：只改传了值的字段（null 即不改），不改归属不改状态；coverFileId 传 0 表示去掉封面 */
export function updateWork(type, id, body) {
  return http.put(`/admin/work/${type}/${id}`, body)
}

/** 下架作品：reason 走 query 参数进服务端审计日志，与下架视频同一口径 */
export function offlineWork(type, id, reason) {
  return http.post(`/admin/work/${type}/${id}/offline`, null, { params: { reason } })
}

/** 恢复上架，幂等 */
export function onlineWork(type, id) {
  return http.post(`/admin/work/${type}/${id}/online`)
}

/** 逻辑删除，不可自助恢复——前端必须二次确认 */
export function deleteWork(type, id) {
  return http.delete(`/admin/work/${type}/${id}`)
}

/* ---------- 小说「书籍维度」（仅 novel 板块，端点 /api/admin/novel/book/**，权限复用 system:novel:manage） ----------
 * 书是小说独有的一层：书城按书展示，一本书下挂多章。后台这里做书籍列表 / 查看某书章节 /
 * 编辑书籍（改名/改分类/上下架）。刻意不做书籍级删除：下架走 PUT status=2，真要删内容仍走上面章节级 deleteWork。 */

/** 书籍列表：含已下架（status=2）；keyword 按书名模糊、纯数字时额外认书 ID / 作者 ID；不含正文 */
export function fetchNovelBooks(params) {
  return http.get('/admin/novel/book/page', { params })
}

/** 某本书的章节：按导入顺序（雪花 ID 升序），含已下架章节，不含正文 */
export function fetchNovelBookChapters(bookId) {
  return http.get(`/admin/novel/book/${bookId}/chapters`)
}

/** 编辑书籍：只改传了值的字段（null 不改）——书名 / 分类 / 上下架（status 1 上架 2 下架） */
export function updateNovelBook(id, body) {
  return http.put(`/admin/novel/book/${id}`, body)
}

/* ---------- 作品分类字典（四板块共用一张表，按 type 取本板块那一段） ---------- */

/** 分类列表：含停用项，按 sort 升序；type 也认 video，所以视频那一屏不必改调用 */
export function fetchWorkCategories(type) {
  return http.get(`/admin/work/${type}/category/list`)
}

/** 新增分类：name 必填，sort 为空则排最后（同板块内同名才拒，跨板块可重名） */
export function createWorkCategory(type, name, sort) {
  return http.post(`/admin/work/${type}/category`, null, { params: { name, sort } })
}

/** 修改分类：改名 / 调序 / 启停，不传的项不改；id 不属于该板块时后端拒绝 */
export function updateWorkCategory(type, id, { name, sort, status } = {}) {
  return http.put(`/admin/work/${type}/category/${id}`, null, { params: { name, sort, status } })
}

/** 删除分类（逻辑删除）：不动历史作品的分类文本，幂等 */
export function deleteWorkCategory(type, id) {
  return http.delete(`/admin/work/${type}/category/${id}`)
}

/**
 * 代建/编辑作品时的媒体上传：走通用单请求上传，bizType 必传 image_work / music /
 * music_cover / novel_cover 之一（服务端按 bizType 收扩展名白名单，传错会被拒）。
 *
 * 不移植 im-ui 那套分片秒传：后台这一屏传的是几十 MB 以内的图与曲，而分片通道要额外的
 * MD5 计算与三个往返，收益不抵多一处要维护的失效逻辑；安装包那条大文件通道见 utils/releaseUpload.js。
 */
export function uploadWorkFile(file, bizType, duration) {
  const form = new FormData()
  // 后端用 @RequestPart("file") 接收，字段名必须是 file；Content-Type 交给浏览器生成 boundary
  form.append('file', file)
  return http.post('/file/upload', form, {
    params: { bizType, duration },
    timeout: 300000
  })
}

/* ==================== 直播管理（三期） ==================== */

/** 场次列表：含全部历史与已封禁场次；直播中恒排最前，响应绝不含 streamKey */
export function fetchLivePage(params) {
  return http.get('/admin/live/page', { params })
}

export function fetchLiveDetail(roomId) {
  return http.get(`/admin/live/${roomId}`)
}

/**
 * 强制关播（ban）：终态，没有解封接口。对已结束的场次幂等跳过，
 * 响应带回处置后的最新档案，前端就地刷那一行。
 */
export function stopLive(roomId) {
  return http.post(`/admin/live/${roomId}/stop`)
}

/* ==================== 监控告警（三期） ==================== */

/** 监控总览：JVM/HTTP/连接池/健康/慢接口一屏取数，取不到的指标为 null（显示「—」） */
export function fetchMonitorOverview() {
  return http.get('/admin/monitor/overview')
}

/** 只回慢接口分组，比整屏总览便宜，供想高频刷新的场景 */
export function fetchMonitorSlow() {
  return http.get('/admin/monitor/slow')
}

/** 错误聚合：读 error.log 尾部按归一签名聚类，同因异常归一簇，按命中条数倒序（被动查看，不判定不通知） */
export function fetchErrorClusters() {
  return http.get('/admin/monitor/error-clusters')
}

/** 系统告警翻页：type / status 可空过滤，缺省按最近命中时刻倒序（只看未确认传 status=FIRING） */
export function fetchAlerts(params) {
  return http.get('/admin/monitor/alerts', { params })
}

/** 未确认（FIRING）告警条数：监控页红点用，比翻整页便宜 */
export function fetchAlertsFiringCount() {
  return http.get('/admin/monitor/alerts/firing-count')
}

/** 确认一条 FIRING 告警（置 ACK，记确认人/时刻）；已处置或非 FIRING 后端拒绝 */
export function ackAlert(id) {
  return http.post('/admin/monitor/alert/' + id + '/ack')
}

/** 日志磁盘水位：总占用对照 im.log.total-size-cap 的占比与分档明细（后端短 TTL 缓存） */
export function fetchLogDisk() {
  return http.get('/admin/monitor/log-disk')
}

/* ==================== 日志管理（三期） ==================== */

/** 七个逻辑档的存在性、大小与最后修改时间；前端只认 key，永远不传路径 */
export function fetchLogFiles() {
  return http.get('/admin/log/files')
}

/** 尾读日志：tail 行服务端夹上限，关键词只在尾读窗口内过滤（不是全文件搜索）；
 * 带 date（yyyy-MM-dd）读对应归档、index 选同日分段（五期·路线 1），不带则读当天活动文件 */
export function fetchLogContent(key, tail, keyword, date, index) {
  return http.get('/admin/log/content', {
    params: {
      key,
      tail,
      keyword: keyword || undefined,
      date: date || undefined,
      index: date ? index ?? 0 : undefined
    }
  })
}

/** 某档已滚存的带日期归档清单：只回 date+index 结构化值，前端永远不拿文件名去拼路径 */
export function fetchLogArchives(key) {
  return http.get('/admin/log/archives', { params: { key } })
}

/** traceId 全链路检索：traceId 与 userId 至少一个（都在时 AND 收窄），跨五档按行首时间戳升序归并；
 * 带 date 则扫该天归档分段；每档只扫尾部 trace-scan-lines 行，总数超上限后端截断并回 truncated */
export function fetchLogTrace(traceId, userId, date, scanLines) {
  return http.get('/admin/log/trace', {
    params: {
      traceId: traceId || undefined,
      userId: userId || undefined,
      date: date || undefined,
      scanLines: scanLines || undefined
    }
  })
}

/** 审核命中流水分页（im_moderation_log，五期·路线 2）：userId / scene / hitClass / startTime / endTime 都可空 */
export function fetchModerationLogs(params) {
  return http.get('/admin/log/moderation/page', { params })
}

/* ==================== 文字审核记录（im_text_moderation_log，需 system:message:manage） ==================
 *
 * 与图片审核分属两张表、两套权限：这一屏吐的是敏感词遮罩<b>前的聊天原文</b>，读它 = 读聊天正文，
 * 门是 system:message:manage 而非图片记录的 system:log。写侧与读侧都在 im-message，im-admin 经 SPI 取数。
 */

/** 文字命中流水分页：userId / scene(chat_send|chat_edit) / startTime / endTime 都可空；列表正文截断 */
export function fetchTextModerationLogs(params) {
  return http.get('/admin/text-moderation/page', { params })
}

/** 单条全文（遮罩前后正文不截断，供并排比对）；后端读一次留一行只读审计 */
export function fetchTextModerationDetail(id) {
  return http.get(`/admin/text-moderation/${id}`)
}

/** 经客服好友向该记录用户下发内容警告（content 留空走后端默认模板）；回写后的那一行 */
export function sendTextModerationWarn(id, content) {
  return http.post(`/admin/text-moderation/${id}/warn`, { content: content || undefined })
}

/* ==================== 中间件运行体检（Redis / MySQL 实时查询，非日志文件） ==================
 *
 * 数据来自应用<b>已有的连接</b>：Redis 走 Lettuce（INFO / CONFIG GET / SLOWLOG GET），MySQL 走
 * JDBC（SHOW GLOBAL VARIABLES / STATUS / SHOW FULL PROCESSLIST，log_output 含 TABLE 时再读 mysql.slow_log）。
 * 之所以不读它们的服务器日志文件：MySQL/Redis 在独立容器里，应用容器看不到那些文件，而读文件要引路径参数
 * （越权面）还得区分 dev/prod 落盘位置——运行时查询这条路零 DDL、零文件依赖。权限沿用日志页的 system:log。
 * 两个面板都是「点一次查一次」的手动刷新，不常驻轮询（SLOWLOG/PROCESSLIST 每次都真打一趟中间件）。
 */

/** Redis 运行体检：返回 RedisRuntimeVO（available / note / info / config / slowCommands），取不到不报错只标 available=false */
export function fetchMiddlewareRedis() {
  return http.get('/admin/log/redis')
}

/** MySQL 运行体检：返回 MySqlRuntimeVO（available / note / variables / status / slowLogReadable / slowQueries / processList / processTruncated） */
export function fetchMiddlewareMysql() {
  return http.get('/admin/log/mysql')
}

/* ==================== 系统配置（四期） ==================== */

/**
 * 敏感词过滤运行态：{ enabled, ready, wordCount }。
 *
 * ready 与 wordCount 是开关之外必须一起看到的两个字段：词库装载失败时
 * enabled 仍可能是 true，但一个词都不会遮，只看开关会误判成「过滤没生效」。
 */
export function fetchSensitiveFilter() {
  return http.get('/admin/config/sensitive-filter')
}

/**
 * 切换敏感词过滤开关（全服生效、不需重启）。
 *
 * enabled 走 params：后端是 @RequestParam，发 JSON body 会被当成没传值。
 * 返回服务端切换后的运行态，前端用它回填而不是相信自己点下去的那个值。
 *
 * 与四期第一批相比多了一句：<b>这一笔现在落库了</b>。重启后盖回来的是库里那一行，
 * 不再是配置文件的值；要退回配置文件语义得用「恢复默认」把行删掉（见 resetConfigItem）。
 */
export function setSensitiveFilter(enabled) {
  return http.put('/admin/config/sensitive-filter', null, { params: { enabled } })
}

/* ==================== 运行期配置目录（四期第四批） ==================== */

/**
 * 可改的配置项全量：一次回 27 项（当前值 / 启动默认值 / 是否已覆盖 / 分组与说明）。
 *
 * 不分页也不传筛选：这个清单的长度由代码里的枚举决定，不是由数据决定，
 * 而页面需要一次拿到全量才能按 group 分区、按 overridden 统计「改过几项」。
 */
export function fetchConfigItems() {
  return http.get('/admin/config/item')
}

/**
 * 修改一个配置项：key 与 value 都是 @RequestParam，value 一律送字符串
 * （"true" / "120"）——服务端按白名单里声明的类型解释并校范围，前端不先转成 boolean/number
 * 再拼回去，少一次翻译就少一种能出错的形式。
 */
export function updateConfigItem(key, value) {
  return http.put('/admin/config/item', null, { params: { key, value } })
}

/**
 * 恢复默认：物理删掉 im_config 里那一行并把运行态写回启动那一刻的快照。
 * 未覆盖的项调它也是幂等的（没有行可删），但界面只在 overridden 为真时才给这个按钮。
 */
export function resetConfigItem(key) {
  return http.delete('/admin/config/item', { params: { key } })
}

/* ==================== 在线敏感词库（四期第四批） ==================== */

/**
 * 词库分页：<b>只列后台加的词</b>，classpath 那 19643 条不在表里（它们没有 ID，也没法在这里删）。
 *
 * keyword 由服务端先按同一口径折叠再做模糊匹配，所以输全角也能命中半角的入库形式。
 */
export function fetchSensitiveWordPage(params) {
  return http.get('/admin/sensitive-word/page', { params })
}

/**
 * 新增词条。word 这一个字段同时装得下「一个词」和「顿号/逗号/换行分隔的一批词」，
 * 拆开成两个接口只会让前端先判一次「该走哪一个」，而后端本来就在拆。
 *
 * 响应带回 total/added/duplicated/invalid 与重建后的生效总数，四个数都得显示：
 * 只报一句「成功」，贴进 300 个词的人无从知道实际长了几个。
 */
export function addSensitiveWords(word, remark) {
  return http.post('/admin/sensitive-word', { word, remark })
}

/** 按 ID 删而不是按词删：删掉的是后台那一行，文件词库里的词不受影响（也不在这里显示） */
export function deleteSensitiveWord(id) {
  return http.delete(`/admin/sensitive-word/${id}`)
}

/* ==================== 全服公告（四期第四批，新权限点 system:announcement） ==================== */

export function fetchAnnouncementPage(params) {
  return http.get('/admin/announcement/page', { params })
}

export function fetchAnnouncementDetail(id) {
  return http.get(`/admin/announcement/${id}`)
}

/**
 * 新建公告。form.publishNow 为真时同一个调用里落库为已发布并向全部在线连接广播，
 * 不是「先存草稿再调发布」两次请求——中间那次失败会在库里留下一条谁也不知道的草稿。
 */
export function createAnnouncement(form) {
  return http.post('/admin/announcement', form)
}

/** 编辑草稿（已发布的不可编辑，后端回 14012） */
export function updateAnnouncement(id, form) {
  return http.put(`/admin/announcement/${id}`, form)
}

/** 草稿 → 已发布：先落库再广播，广播失败只记日志、状态仍是已发布，离线用户靠补拉拿到 */
export function publishAnnouncement(id) {
  return http.post(`/admin/announcement/${id}/publish`)
}

/** 已发布 → 已撤回：只影响之后的补拉，<b>已经弹出去的那条通知收不回来</b> */
export function revokeAnnouncement(id) {
  return http.post(`/admin/announcement/${id}/revoke`)
}

/** 删除，仅草稿：已发布与已撤回的行留下，它们是「什么时候说过什么话」的台账 */
export function deleteAnnouncement(id) {
  return http.delete(`/admin/announcement/${id}`)
}

/* ==================== 远程控制审计（四期第二批） ==================== */

/**
 * 会话台账：含已拒接与已结束的历史，进行中的恒排最前。
 *
 * keyword 只匹配设备标识与设备名，不认昵称也不认用户 ID——用户维度用 userId 精确筛，
 * 把昵称塞进 keyword 需要一次跨模块反查，重名用户上还会给出别人家的会话。
 */
export function fetchRemoteSessionPage(params) {
  return http.get('/admin/remote/page', { params })
}

/** 单会话档案；进行中的 bytes 是内存中继累计值（该列只在收尾时落库） */
export function fetchRemoteSessionDetail(sessionId) {
  return http.get(`/admin/remote/${sessionId}`)
}

/**
 * 审计流水。sessionId 不传即跨会话全局检索，那是本页唯一的重查询（实现侧单页夹 50）。
 *
 * dangerOnly 的高危词表在服务端，响应里每条带一个 dangerous 布尔，前端不自己判。
 */
export function fetchRemoteAuditPage(params) {
  return http.get('/admin/remote/audit/page', { params })
}

/** 顶部四个数字，无服务端缓存；本页不对它做轮询，只给人手点刷新 */
export function fetchRemoteOverview() {
  return http.get('/admin/remote/overview')
}

/* ==================== 钱包与礼物（四期第五批，权限点 system:wallet） ==================== */

/**
 * 概览数字。那几个 SUM 是对 im_user_wallet 的全表扫描（这张表除主键无索引），
 * 后端不缓存也不轮询，所以只有人手点一次「刷新数字」才会打过去。
 */
export function fetchWalletOverview() {
  return http.get('/admin/wallet/overview')
}

/** 钱包台账：排序固定「余额高的在前」，前端没有排序参数可传 */
export function fetchWalletPage(params) {
  return http.get('/admin/wallet/page', { params })
}

/**
 * 单人钱包档案（含最近 10 条流水）。
 *
 * <b>data 为 null 是合法结果</b>：那个号从未开过钱包行，读它不该顺手往库里插一行。
 * 调用方必须按 null 走「未开户」空态，不能 `res.balance || 0` 把「没账户」显示成「0 余额」。
 */
export function fetchWalletDetail(userId) {
  return http.get(`/admin/wallet/${userId}`)
}

/** 账本流水：userId 留空即全站检索，实现侧把全站口径的单页夹到 50（那张表只有 idx_user_time） */
export function fetchWalletTxPage(params) {
  return http.get('/admin/wallet/tx/page', { params })
}

/**
 * 调整余额：delta 正数入账、负数扣减、0 被后端拒。
 *
 * reason 必填（服务端校验），并连同操作人一起写进流水备注。它不受
 * im.wallet.recharge-max 约束——那个上限管的是「用户能自己往口袋里塞多少」。
 * 返回调整后的最新档案，前端就地刷那一行，不需要再拉一次列表。
 */
export function adjustWalletBalance(userId, delta, reason) {
  return http.post(`/admin/wallet/${userId}/adjust`, null, { params: { delta, reason } })
}

/** 礼物目录全量（含已下架——后台要能看到它并把它重新上架），按 sort 升序 */
export function fetchGiftCatalog() {
  return http.get('/admin/wallet/gifts')
}

/** 上/下架，只改状态：这里没有改价、改名、删行的入口，后端也不给 */
export function setGiftStatus(giftId, onShelf) {
  return http.post(`/admin/wallet/gift/${giftId}/status`, null, { params: { onShelf } })
}

/** 送礼流水（只读账本）：每行带双方昵称与房间标题，房间已清理则标题为 null */
export function fetchGiftRecordPage(params) {
  return http.get('/admin/wallet/gift-record/page', { params })
}

/* ==================== 资金运营台（V1.0.11，沿用权限点 system:wallet） ==================== */

/**
 * 批量调整余额：userIds 是逗号分隔串（后端去重、单批上限 200）。
 *
 * 每人一个独立事务，失败不整批回滚——响应 AdminBatchAdjustResultDTO 里
 * successCount / failureCount / failures（"userId: 原因"），前端把失败行摊开给人看。
 */
export function adminWalletBatchAdjust(userIds, delta, reason) {
  return http.post('/admin/wallet/batch-adjust', null, { params: { userIds, delta, reason } })
}

/** 冻结/解冻钱包总闸：on=true 冻结后充值、送礼、转账、后台调账全被 13015 拦下；reason 必填 */
export function adminWalletSetFrozen(userId, on, reason) {
  return http.post(`/admin/wallet/${userId}/frozen`, null, { params: { on, reason } })
}

/** 流水异常标记：status 0撤销 / 1疑似异常 / 2已核实（非撤销时 reason 必填），upsert 到 im_wallet_tx_flag */
export function adminWalletTxFlag(txId, status, reason) {
  return http.post(`/admin/wallet/tx/${txId}/flag`, null, { params: { status, reason } })
}

/**
 * CSV 导出账本流水：走裸 axios 拿原始响应——拦截器会把 blob 拆包，而这里需要
 * 两样拦截器给不了的东西：响应头 X-Export-Truncated（撞 5 万行上限的截断告知），
 * 以及「HTTP 200 + JSON 错误体」的识别（后端业务失败同样回 200，responseType=blob
 * 时 axios 不拆 JSON，不判就会把错误 JSON 存成 .csv 文件）。上限内浏览器侧内存可接受。
 */
export async function adminWalletTxExport(params) {
  const resp = await axios.get('/api/admin/wallet/tx/export', {
    params,
    responseType: 'blob',
    timeout: 120000,
    headers: { [getTokenName()]: getToken() }
  })
  const blob = resp.data
  if (blob && typeof blob.type === 'string' && blob.type.includes('application/json')) {
    throw new Error('导出失败：服务端返回了错误信息')
  }
  return { blob, truncated: resp.headers['x-export-truncated'] === '1' }
}

/* ==================== AI 积分与充值套餐（V1.0.14，沿用权限点 system:wallet） ==================
 *
 * AI 积分使用按人聚合钱包里 type∈{ai_text,ai_voice,ai_video} 的扣分流水（数据在 im-user 账本），
 * 与「大模型消耗」（token 口径，数据在 im-ai 的 im_ai_usage）是两个视角：这里看「扣了多少钱」。
 * 时间入参同样 yyyy-MM-ddTHH:mm:ss（后端 @DateTimeFormat 定的），不传即全历史。
 * 套餐三个写动作走 @RequestBody / @RequestParam，saveRechargePackage 传 body、setRechargePackageStatus 传 query。
 */

/** AI 积分使用（按人聚合，总扣分倒序）：params startTime / endTime / current / size */
export function fetchWalletAiPage(params) {
  return http.get('/admin/wallet/ai', { params })
}

/** AI 积分使用概览：全站总扣分/今日/三类/流水条数/扣费人数 + 全站充值与余额合计 */
export function fetchWalletAiOverview() {
  return http.get('/admin/wallet/ai/overview')
}

/** 充值套餐列表（含已下架），按 sort 升序 */
export function fetchRechargePackages() {
  return http.get('/admin/wallet/package')
}

/** 新增 / 修改充值套餐：dto { id?, name, price, points, bonus, tag, sort, status }；id 为空则新增 */
export function saveRechargePackage(dto) {
  return http.post('/admin/wallet/package', dto)
}

/** 套餐上 / 下架：只改 status，onShelf 走 query */
export function setRechargePackageStatus(packageId, onShelf) {
  return http.post(`/admin/wallet/package/${packageId}/status`, null, { params: { onShelf } })
}

/* ==================== 钱包内部自洽对账（V1.0.23，沿用权限点 system:wallet） ==================== */

/**
 * 立即对账：手动跑一轮「流水↔余额」内部自洽对账，只发现差异不改余额。
 * 已有一轮在跑时后端回 13030（接口层弹提示）。
 */
export function runWalletReconcile() {
  return http.post('/admin/wallet/reconcile/run')
}

/** 对账批次历史翻页，params { current, size } */
export function fetchReconRuns(params) {
  return http.get('/admin/wallet/reconcile/runs', { params })
}

/** 差错队列翻页，params { status?, diffType?, runId?, userId?, current, size } */
export function fetchReconDiffs(params) {
  return http.get('/admin/wallet/reconcile/diffs', { params })
}

/** 处置一条差异：action=confirm/ignore/fix，remark 可空 */
export function handleReconDiff(diffId, action, remark) {
  return http.post(`/admin/wallet/reconcile/diff/${diffId}/handle`, null, { params: { action, remark } })
}

/* ==================== AI 面试记录（四期第五批，权限点 system:interview） ==================== */

/** 场次台账：进行中的恒排最前；列表行不带问答与事件正文，细节在单场档案里 */
export function fetchInterviewPage(params) {
  return http.get('/admin/interview/page', { params })
}

/**
 * 单场档案：后台里<b>唯一</b>交出候选人作答原文的路径，读一次在后端留一条含场次 ID 的日志。
 * 所以视图只在抽屉真正打开时才调它，列表加载不顺手带。
 */
export function fetchInterviewDetail(sessionId) {
  return http.get(`/admin/interview/${sessionId}`)
}

/** 六个计数 + 违规率 + 违规榜前 10 人 */
export function fetchInterviewOverview() {
  return http.get('/admin/interview/overview')
}

/* ==================== AI 用量管控（四期第六批，权限点 system:ai:guard） ==================== */

/** 护栏运行态（开关）+ 全历史与今日的次数/耗时/token 总数/人数 + 封禁人数 */
export function fetchAiOverview() {
  return http.get('/admin/ai/overview')
}

/** 按人聚合翻页：累计耗时倒序；params: userName（模糊）/ userId / bannedOnly / current / size */
export function fetchAiUserPage(params) {
  return http.get('/admin/ai/users', { params })
}

/** 调用明细翻页：params: userId / scene / success / sort（time_desc 缺省 | time_asc | tokens_desc | tokens_asc）/ current / size */
export function fetchAiUsagePage(params) {
  return http.get('/admin/ai/usage', { params })
}

/** 封禁 AI 功能：只停付费模型调用不动登录，即时生效；reason 走 query 进审计日志 */
export function banAiUser(userId, reason) {
  return http.post(`/admin/ai/${userId}/ban`, null, { params: { reason } })
}

/** 解除 AI 封禁，幂等：没封过也回成功 */
export function unbanAiUser(userId) {
  return http.post(`/admin/ai/${userId}/unban`)
}

/**
 * 大模型 token 消耗统计（V1.0.14）：一次回总量 + 分场景 + 按人倒序（前 10）。
 * params: startTime / endTime（yyyy-MM-ddTHH:mm:ss，不传即全历史）、scene / userId / userName（模糊）可选。
 */
export function fetchAiTokens(params) {
  return http.get('/admin/ai/tokens', { params })
}

/* ==================== 群组管理（四期第五批，权限点 system:group:manage） ==================== */

/** 群台账：<b>默认含已解散的群</b>（这是台账不是收件箱，「这群什么时候没的」也得查得到） */
export function fetchGroupPage(params) {
  return http.get('/admin/group/page', { params })
}

/** 单群档案：群信息 + 最近成员快照 + 最近入群申请 + 机器人；绝不含 inviteCode 与 webhookToken */
export function fetchGroupDetail(groupId) {
  return http.get(`/admin/group/${groupId}`)
}

/** 群成员真分页（档案里的 members 只是快照）：只给在群成员，入群时间正序 */
export function fetchGroupMemberPage(params) {
  return http.get('/admin/group/member/page', { params })
}

/**
 * 强制解散：<b>不可逆</b>（成员关系要重新生成，那是造数据而不是撤销）。
 * 对已解散的群重复调用幂等返回当前档案，所以连点两次不会出现「第二次失败所以不知道到底散没散」。
 */
export function dismissGroup(groupId) {
  return http.post(`/admin/group/${groupId}/dismiss`)
}

/** 全员禁言开关，可逆；挡的是除群主与管理员以外的所有人（豁免规则沿用群内禁言） */
export function setGroupMuteAll(groupId, muteAll) {
  return http.post(`/admin/group/${groupId}/mute-all`, null, { params: { muteAll } })
}

/* ==================== 消息管理（四期第五批，权限点 system:message:manage） ==================== */

/**
 * 消息检索。服务端三道与权限无关的硬闸：带 keyword 必须同时带范围（否则 1001）、
 * 单页 50、列表正文截到 2000 字（截断标志是 contentTruncated，全文在 {@link fetchMessageDetail}）。
 */
export function fetchMessagePage(params) {
  return http.get('/admin/message/page', { params })
}

/** 单条全文档案：唯一交出完整正文的端点，读一次在后端留一条含 messageId 的日志 */
export function fetchMessageDetail(messageId) {
  return http.get(`/admin/message/${messageId}`)
}

/** 今日 / 近 7 日量、今日撤回与其中后台强撤（对后台自身的问责指标）、保留天数与库里最早一条 */
export function fetchMessageOverview() {
  return http.get('/admin/message/overview')
}

/**
 * 强制撤回：无视时限与发送者身份，但转账 / 红包与系统通知仍被后端拒绝
 * （那两条拦的不是权限，而是「撤回会把已经生效的资金凭证抹掉」这个事实）。
 */
export function recallMessage(messageId) {
  return http.post(`/admin/message/${messageId}/recall`)
}

/* ==================== 文章管理 ==================== */

/** 文章列表：含全状态（草稿/待审/已发布/驳回/已下架）；关键词按标题模糊，纯数字额外认作者 ID；列表项不含正文 */
export function fetchArticlePage(params) {
  return http.get('/admin/article/page', { params })
}

/** 文章详情：含正文，供后台预览与编辑回填 */
export function fetchArticleDetail(id) {
  return http.get(`/admin/article/${id}`)
}

/** 代写文章：publishNow=true 直接发布（免审），false 落待审；dto 含 title/summary/content/coverUrl/authorId */
export function createArticle(dto, publishNow) {
  return http.post('/admin/article', dto, { params: { publishNow } })
}

/** 编辑文章：改标题/摘要/正文/封面，不动状态 */
export function updateArticle(id, dto) {
  return http.put(`/admin/article/${id}`, dto)
}

/** 审核通过：待审(1)→已发布(2)，reason 走 query 进审计日志 */
export function approveArticle(id, reason) {
  return http.post(`/admin/article/${id}/approve`, null, { params: { reason } })
}

/** 审核驳回：待审(1)→驳回(3) 并写 rejectReason */
export function rejectArticle(id, reason) {
  return http.post(`/admin/article/${id}/reject`, null, { params: { reason } })
}

/** 下架：已发布(2)→已下架(4)，广场不再展示但记录保留 */
export function offlineArticle(id, reason) {
  return http.post(`/admin/article/${id}/offline`, null, { params: { reason } })
}

/** 恢复上架：已下架(4)→已发布(2)，幂等 */
export function onlineArticle(id) {
  return http.post(`/admin/article/${id}/online`)
}

/** 逻辑删除，不可自助恢复——前端必须二次确认 */
export function deleteArticle(id) {
  return http.delete(`/admin/article/${id}`)
}

/* ---------- 文章二级分类字典（文章管理页「分类管理」页签） ----------
 * 走 /api/admin/article/category/**（复用类级 system:article:manage），与图片/音乐/小说
 * 那组 /admin/work/{type}/category 同形状，只是 type 由服务端写死为 article、不进 URL。 */

/** 分类列表：含停用项，按 sort 升序 */
export function fetchArticleCategories() {
  return http.get('/admin/article/category/list')
}

/** 新增分类：name 必填，sort 为空则排最后 */
export function createArticleCategory(name, sort) {
  return http.post('/admin/article/category', null, { params: { name, sort } })
}

/** 修改分类：改名 / 调序 / 启停，不传的项不改 */
export function updateArticleCategory(id, { name, sort, status } = {}) {
  return http.put(`/admin/article/category/${id}`, null, { params: { name, sort, status } })
}

/** 删除分类（逻辑删除）：不动历史文章的分类文本，幂等 */
export function deleteArticleCategory(id) {
  return http.delete(`/admin/article/category/${id}`)
}

/* ==================== 法定文本与同意留痕 ==================== */

/** 协议版本列表：含全状态（草稿/已发布/已归档）；固定 code 升序 + version 倒序；列表项不含正文 */
export function fetchAgreementPage(params) {
  return http.get('/admin/agreement/page', { params })
}

/** 版本详情：含正文，供后台预览与草稿编辑回填 */
export function fetchAgreementDetail(id) {
  return http.get(`/admin/agreement/${id}`)
}

/**
 * 起草新版本：在同一 code 下追加一个草稿。
 *
 * version 不传也没用：服务端取「历史最大 + 1」，客户端传来的版本号一律不认。
 * 这不是防君子，是防止两个管理员同时点「新建」时各自算出一个 v3。
 */
export function createAgreementDraft(dto) {
  return http.post('/admin/agreement/draft', dto)
}

/** 编辑草稿：只能改草稿态那一行，已发布与已归档不可修改 */
export function updateAgreementDraft(id, dto) {
  return http.put(`/admin/agreement/${id}`, dto)
}

/**
 * 发布生效：全端即时生效的高危动作，没有撤回。
 *
 * remark 走 query 而不是 body（后端是 @RequestParam，与 disableUser 的 reason 同一口径）。
 * 一发新版，同 code 原生效版自动转归档，且所有只同意过旧版的人下次登录会被弹窗要求重新确认。
 */
export function publishAgreement(id, remark) {
  return http.post(`/admin/agreement/${id}/publish`, null, { params: { remark } })
}

/** 同意留痕翻页：按用户 / 版本行 / 协议标识 / 动作与时间范围组合查；拒签记录同样在这里 */
export function fetchConsentPage(params) {
  return http.get('/admin/agreement/consent/page', { params })
}

/** 某个用户的完整同意链：监管问到「他同意过哪一版」时给的就是这一份 */
export function fetchUserConsents(userId) {
  return http.get(`/admin/agreement/consent/user/${userId}`)
}

/* ==================== 客户端版本管理（新权限点 126 system:release） ====================
 *
 * 安装包字节不走这组接口：先经 utils/releaseUpload.js 的分片上传通道
 * （/file/upload/init|chunk|merge，bizType=client_release，2GB 上限、MD5 秒传）拿到 fileId，
 * 再用下面的 create/update 登记「哪个文件是哪一个版本」。
 * 同平台同时只启用一个：enable 在服务端同一事务里先压平同平台再立本行。
 * 新权限点跑完 SQL 必须清一次 im:auth:perm:* 缓存，否则 admin 也看不到这一屏。
 */

/** 平台码表（code+name）：下拉选项由服务端给出，前端不自造平台串 */
export function fetchReleasePlatforms() {
  return http.get('/admin/release/platforms')
}

/** 版本列表：启用中恒排最前，其余按创建时间倒序；入参 platform / status / keyword / current / size */
export function fetchReleasePage(params) {
  return http.get('/admin/release/page', { params })
}

/** 版本详情 */
export function fetchReleaseDetail(id) {
  return http.get(`/admin/release/${id}`)
}

/** 新建：dto { platform, version, releaseNote, fileId, enableNow }；enableNow=true 顺带完成启用互斥 */
export function createRelease(dto) {
  return http.post('/admin/release', dto)
}

/** 编辑：可改版本号/说明/换包，platform 传了也被忽略（改平台等于删旧建新） */
export function updateRelease(id, dto) {
  return http.put(`/admin/release/${id}`, dto)
}

/** 启用：同平台原启用行自动停用，官网下载页即刻换成本行 */
export function enableRelease(id) {
  return http.post(`/admin/release/${id}/enable`)
}

/** 停用：官网该平台下载卡即刻消失，是「下线一个坏包」的止损动作 */
export function disableRelease(id) {
  return http.post(`/admin/release/${id}/disable`)
}

/** 删除：仅停用态可删；物理删行不删存储字节（同 MD5 对象可能被别的行秒传复用） */
export function deleteRelease(id) {
  return http.delete(`/admin/release/${id}`)
}

/* ==================== 意见反馈（后台，权限点 127 system:feedback） ====================
 * 反馈由前台用户在设置页提交，后台只能检索 / 查看 / 回复 / 删除——
 * 没有「新建 / 编辑」：允许后台凭空造一条或改用户原文，台账就失去了凭证价值。 */

/** 类型码表（code+name）：下拉由服务端给出，前端不自造类型串 */
export function fetchFeedbackTypes() {
  return http.get('/admin/feedback/types')
}

/** 列表：params { current, size, keyword, type, status }，按创建时间倒序 */
export function fetchFeedbackPage(params) {
  return http.get('/admin/feedback/page', { params })
}

/** 详情 */
export function fetchFeedbackDetail(id) {
  return http.get(`/admin/feedback/${id}`)
}

/** 回复：dto { reply }；写入即把该条置为已回复，再次回复覆盖旧文 */
export function replyFeedback(id, dto) {
  return http.post(`/admin/feedback/${id}/reply`, dto)
}

/** 删除：物理删行（清理已处置完的台账） */
export function deleteFeedback(id) {
  return http.delete(`/admin/feedback/${id}`)
}

/* ==================== SQL 版本管理（台账 1.0.5） ==================== */

/** 整屏：台账行 × sql/versions 目录合并清单（dirFound/tableReady/LIFO 队头都在返回体标志里） */
export function fetchSchemaOverview() {
  return http.get('/admin/schema/overview')
}

/** 变更流水（倒序）：谁、何时、对哪个版本做了什么、结果如何 */
export function fetchSchemaLogs(limit = 100) {
  return http.get('/admin/schema/logs', { params: { limit } })
}

/** 查看脚本原文：undo=true 读 U 回滚脚本，否则读 V 向前脚本（历史基线无实体文件会 404） */
export function fetchSchemaScript(version, undo = false) {
  return http.get('/admin/schema/script', { params: { version, undo } })
}

/** 应用某版本的 V 脚本（version 走 query，对齐后端 @RequestParam 口径） */
export function applySchemaVersion(version) {
  return http.post('/admin/schema/apply', null, { params: { version } })
}

/** 一键回滚某版本（执行 U 脚本；服务端只认最近一次已应用版本，LIFO） */
export function rollbackSchemaVersion(version) {
  return http.post('/admin/schema/rollback', null, { params: { version } })
}

/* ==================== 交友管理（V1.0.7，权限点 132 system:dating:manage） ==================
 *
 * 后端三个屏是三个 Controller、三个权限点（Sa-Token 的类级与方法级注解是「都要过」而不是
 * 后者覆盖前者，并到一个类里只有交友权限的管理员就连字典页也进不去）。
 * reason / flag 都是 @RequestParam，与 disableUser 的 reason 同一口径。
 * 跑完 V1.0.7 必须清一次 im:auth:perm:* 与 im:auth:role:*，否则已登录的 admin 三屏全是 1003。
 */

/** 学历 / 收入 / 婚恋 / 交友目的的码表：<b>直接读用户侧那一份</b>，不为后台再开一个同形端点 */
export function fetchDatingDict() {
  return http.get('/dating/dict')
}

/** 交友资料翻页：含隐身与已降权的人；入参 keyword / userId / city / discoverable / qualityFlag / minScore / current / size */
export function fetchDatingProfilePage(params) {
  return http.get('/admin/dating/profile/page', { params })
}

/** 强制隐身：不再进推荐流与附近的人，已配对与好友关系不受影响；<b>本人也能自己再打开</b>，硬封走账号封禁 */
export function hideDatingProfile(userId, reason) {
  return http.post(`/admin/dating/profile/${userId}/hide`, null, { params: { reason } })
}

/** 恢复可被发现，幂等 */
export function revealDatingProfile(userId) {
  return http.post(`/admin/dating/profile/${userId}/reveal`)
}

/** 推荐质量标记：0 正常 1 低质降权 2 已升权（真人认证，只有这里能写 2） */
export function setDatingQuality(userId, flag, reason) {
  return http.post(`/admin/dating/profile/${userId}/quality`, null, { params: { flag, reason } })
}

/** 照片墙翻页：默认停在 auditStatus=0 那个待审队列；上传时间正序（先传来的先审） */
export function fetchDatingPhotoPage(params) {
  return http.get('/admin/dating/photo/page', { params })
}

/** 照片通过：只有这一档对外可见，后端顺带重算作者的完资料度 */
export function approveDatingPhoto(id) {
  return http.post(`/admin/dating/photo/${id}/approve`)
}

/** 照片驳回：<b>保留行与原因</b>而不删——那是用户自己的图，他得知道哪张被拦 */
export function rejectDatingPhoto(id, reason) {
  return http.post(`/admin/dating/photo/${id}/reject`, null, { params: { reason } })
}

/** 删除照片：逻辑删，用于重复上传与明显垃圾；不可自助恢复 */
export function deleteDatingPhoto(id) {
  return http.delete(`/admin/dating/photo/${id}`)
}

/* ==================== 交友字典（权限点 134 system:tag:manage） ==================
 * 标签与破冰文案共用一个权限点与一个页面：前台本来就是同一屏（选标签 -> 出开场白），
 * 拆两个点只会多出一个「给了标签忘了给破冰」的错误授权组合。
 * 写动作全是 @RequestParam，params 传。
 */

/** 标签全量（不分页，前端要它当下拉数据源）：category 可选 */
export function fetchAdminTagList(category) {
  return http.get('/admin/dating/dict/tag/list', { params: { category } })
}

/** 新增标签：同名校验在库里，重名直接报错 */
export function createAdminTag({ name, category, icon, sort } = {}) {
  return http.post('/admin/dating/dict/tag', null, { params: { name, category, icon, sort } })
}

/** 改标签：只改传进来的字段，status=0 是停用而<b>不删用户已有的绑定</b> */
export function updateAdminTag(id, { name, category, icon, sort, status } = {}) {
  return http.put(`/admin/dating/dict/tag/${id}`, null, { params: { name, category, icon, sort, status } })
}

/** 删标签：会连带删掉绑在这个标签上的开场白文案 */
export function deleteAdminTag(id) {
  return http.delete(`/admin/dating/dict/tag/${id}`)
}

/** 破冰文案翻页：入参 type / tagId / keyword / current / size */
export function fetchAdminIcebreakerPage(params) {
  return http.get('/admin/dating/dict/icebreaker/page', { params })
}

/** 新增破冰文案：type=3（标签开场白）必须给出已存在的 tagId */
export function createAdminIcebreaker({ type, tagId, content, sort } = {}) {
  return http.post('/admin/dating/dict/icebreaker', null, { params: { type, tagId, content, sort } })
}

/** 改破冰文案：把 type 改成 1/3 时不会顺手清掉旧 tagId（对那两类是无害冗余） */
export function updateAdminIcebreaker(id, { type, tagId, content, sort, status } = {}) {
  return http.put(`/admin/dating/dict/icebreaker/${id}`, null, { params: { type, tagId, content, sort, status } })
}

/** 删破冰文案：用户端取文案是随机抽样，删一条只是候选少一条 */
export function deleteAdminIcebreaker(id) {
  return http.delete(`/admin/dating/dict/icebreaker/${id}`)
}

/* ==================== 动态管理（V1.0.7，权限点 133 system:moment:manage） ==================
 *
 * 「下架」与「删除」是两个端点而不是一个带 boolean 的：删除会连带清掉媒体 / 评论 /
 * 点赞 / 可见范围白名单四张附属表且不可恢复，误删成本远高于下架。
 * mediaUrls 与用户端一样是受控地址，必须过 fetchMedia 才能变成 <img src> / <video src>。
 * ★ mediaTypes 与 mediaUrls **同序一一对应**（1 图片 / 2 视频）：渲染时只拿地址就会把视频
 * 当图画成碎图标，后台「动态管理看不了视频」就是这么来的，所以这两个数组必须成对使用。
 */

/** 动态翻页：含已下架的；入参 keyword / userId / status / visibility / current / size */
export function fetchMomentPage(params) {
  return http.get('/admin/moment/page', { params })
}

/** 动态详情：完整正文与全部媒体，已下架的也能查（处理申诉时正是要看被藏起来的那条） */
export function fetchMomentDetail(id) {
  return http.get(`/admin/moment/${id}`)
}

/** 下架动态：作者本人仍能在自己主页看到并删掉它，别人全看不到；幂等 */
export function offlineMoment(id, reason) {
  return http.post(`/admin/moment/${id}/offline`, null, { params: { reason } })
}

/** 恢复动态，幂等 */
export function onlineMoment(id) {
  return http.post(`/admin/moment/${id}/online`)
}

/** 删除动态：连带四张附属表，不可自助恢复——前端必须二次确认 */
export function deleteMoment(id) {
  return http.delete(`/admin/moment/${id}`)
}

/** 评论翻页：不传 momentId 就是全站待处理队列，含已下架动态下的评论 */
export function fetchMomentCommentPage(params) {
  return http.get('/admin/moment/comment/page', { params })
}

/** 下架评论：<b>连带藏掉它当前的回复</b>并同步回写动态的评论数，否则计数与实条数永久对不上 */
export function offlineMomentComment(id, reason) {
  return http.post(`/admin/moment/comment/${id}/offline`, null, { params: { reason } })
}

/** 恢复评论：只恢复被点的这一条，不连带子树（子行被藏往往是它自己被单独处置过） */
export function onlineMomentComment(id) {
  return http.post(`/admin/moment/comment/${id}/online`)
}

/** 删除评论：连带删它下面的全部回复，评论数按本次真正删掉的行数回退 */
export function deleteMomentComment(id) {
  return http.delete(`/admin/moment/comment/${id}`)
}

/* ==================== 操作审计（V1.0.12，权限点 135 system:audit） ==================
 *
 * 后端只有读与验链，没有任何删除/修改端点；id 是雪花，按字符串流转（同其余模块）。
 * verify 用 POST 而不是 GET：重算整条链是 O(n) 哈希计算，不能让浏览器预取/探活误触。
 */

/** 审计翻页：入参 adminId / module / action / result / startTime / endTime / keyword / current / size */
export function fetchAdminAuditPage(params) {
  return http.get('/admin/audit/page', { params })
}

/** 审计详情：单行全字段（含 prevHash / rowHash 原文）；不存在回 1004 */
export function fetchAdminAuditDetail(id) {
  return http.get(`/admin/audit/detail/${id}`)
}

/** 哈希链验真：返回 AuditVerifyVO（ok / total / checked / brokenSeq / brokenType / message） */
export function verifyAdminAuditChain() {
  return http.post('/admin/audit/verify')
}

/* ==================== 全板块作品评论管理（V1.0.22，权限点 136 system:comment:manage） ==================
 *
 * 跨 video/image/music/article/novel/novel_book 六板块同表（im_work_comment）的治理队列。
 * 前缀是 /admin/comment，独立于 /admin/work——后者有 /{type}/page，评论并进去会与 type=comment 歧义。
 * 评论 ID 是全局雪花、跨板块唯一，故 block/unblock/delete 只收 id，不再带 board。
 * 跑完 V1.0.22 必须清 im:auth:perm:*，否则已登录的 admin 这一屏是 1003。
 */

/** 评论翻页：入参 board / targetId / userId / status / keyword / current / size；不传 board 即全站待处理 */
export function fetchWorkCommentPage(params) {
  return http.get('/admin/comment/page', { params })
}

/** 屏蔽评论：置 status=2，<b>对一级评论连带屏蔽其下全部回复</b>；reason 只进服务端审计日志 */
export function blockWorkComment(id, reason) {
  return http.post(`/admin/comment/${id}/block`, null, { params: { reason } })
}

/** 取消屏蔽：置回 status=1，连带恢复被一并屏蔽的回复；幂等 */
export function unblockWorkComment(id) {
  return http.post(`/admin/comment/${id}/unblock`)
}

/** 删除评论：逻辑删，<b>删一级评论连带删其下全部回复</b>；不可恢复 */
export function deleteWorkComment(id) {
  return http.delete(`/admin/comment/${id}`)
}
