# VeyTalk 微信小程序（im-miniprogram）

基于 Taro 4 + React 18 + TypeScript 的微信小程序端，功能以 `im-android` 为事实源对齐，后端复用线上 Java 服务（`https://im.dsaol.asia`，HTTPS 443，nginx 反代 8080）。

- 构建产物：原生微信小程序代码（`dist/`）
- 预览方式：在 IDE 内的预览服务启动（端口复用 `.pai/pai-preview-server.lock`，重启后不要删除该文件）
- 样式：SCSS Modules（`*.module.scss`，类名 `[name]__[local]___[hash:base64:5]`）

---

## 一、目录结构

```
im-miniprogram/
├── config/                    # Taro 构建配置（webpack5、375 设计稿、CSS Modules）
├── src/
│   ├── app.tsx                # 挂载实时事件、来电监听；前后台切换时连接/断开 WS
│   ├── app.config.ts          # 页面清单、原生 tabBar（消息/好友/视频/AI/我的）、权限
│   ├── config/runtime.ts      # 服务器地址策略、API/WS 基址、相对 URL 补全
│   ├── services/
│   │   ├── http.ts            # 请求封装：ApiEnvelope、token 头、traceId、401 处理
│   │   ├── websocket.ts       # WS 连接：ticket、心跳、重连、上行 send、界面化诊断
│   │   ├── realtime.ts        # 下行事件分发：消息/未读/在线状态/踢下线
│   │   ├── incoming-call.ts   # 全局来电弹窗
│   │   ├── ai.ts              # AI 流式响应（自写 UTF-8 增量解码）
│   │   ├── upload.ts          # 文件上传（按 bizType 区分场景）
│   │   └── cloud.ts           # 微信云开发能力（非 weapp 环境走本地 mock）
│   ├── pages/                 # 22 个页面（见下）
│   ├── store/useAppStore.ts   # Zustand 全局状态：用户、会话、消息、好友、连接态
│   ├── components/            # Avatar / EmptyState / Loading / PageHeader / RemoteImage
│   ├── utils/                 # 格式化、会话存储、UI 小工具
│   ├── styles/                # 主题、变量、兼容样式
│   └── types/im.ts            # 接口与 WS 事件类型
├── TRTC小程序音视频通话实现规范.md
└── README.md
```

页面：`index`（启动）、`login`、`register`、`conversations`、`friends`、`videos`、`ai`、`profile`、`chat`、`friend-requests`、`add-friend`、`groups`、`group-create`、`group-detail`、`live`、`live-room`、`scan`、`profile-edit`、`settings`、`article`、`call`。

---

## 二、当前实现

### 1. 启动与登录态

- `pages/index` 是启动页：调用 `bootstrap()` → `authApi.me()`
  - 成功：写入本地用户缓存并连接 WS
  - 失败：清空本地会话
  - 结束后 `Taro.reLaunch` 到会话页或登录页
- 登录凭证存 `Taro.getStorageSync('veytalk.token')`，请求头名默认 `satoken`（登录响应会回传 `tokenName`，不硬编码）。

### 2. 网络层（`services/http.ts`）

- 统一响应 `ApiEnvelope<T>`：`code === 200` 才算成功，返回 `data`。
- 每个请求带 `X-Trace-Id`（便于按 traceId 查后端日志）。
- GET 查询参数先过滤 `undefined` / `null` / `''` 再发出。
- 业务码 `1002`、`2010` 视为登录失效，触发 `unauthorizedHandler` → `expireSession()` → 回登录页。
- `ApiError` 用 `Object.setPrototypeOf` 修复原型链，保证 `instanceof` 与 `message` 可靠。

### 3. 实时通道（`services/websocket.ts`）

连接流程：

```
POST /api/ws/ticket（12s 超时）
  → wss://im.dsaol.asia/ws?ticket=...
  → onOpen 置为 connected
  → 每 30s 发 ping，超过 2 个周期没收到 pong 主动断开
  → 断线后指数退避重连（1s 起，上限 30s，附带随机抖动）
```

要点：

- `connectSocket` 的返回值做了双形态兼容：`SocketTask` 或 `Promise<SocketTask>` 都支持；拿到任务后再判断 `readyState === 1` 补一次 open。
- `send(payload)` 返回 `boolean`，`false` 表示未连接，调用方必须提示用户，不能静默丢信令。
- 收到 `notify/connected` 时采用服务端下发的 `heartbeatSeconds`；收到 `kickout` 停止重连。
- `getDiagnostic()` 输出「状态 + 当前步骤 + 上次失败原因」，在小程序界面内可见，不依赖 vConsole。

### 4. 下行事件（`services/realtime.ts`）

`installRealtime()` 只安装一次，负责：

- 新消息去重后写入 store，更新会话摘要、未读数
- 在线状态变更、未读总数同步
- 被踢下线时清理会话并跳登录页

### 5. 状态管理（`store/useAppStore.ts`）

- Zustand 单 store，保存用户、会话、好友、群、按会话分组的消息、未读数、连接状态。
- 消息统一做 `uniqueMessages`：按 `clientMsgId` / `messageId` 去重，按 `seq` 或 `sendTime` 排序；自己发的消息用 `clientMsgId` 做乐观更新，收到服务端回执后合并。

### 6. 视频 / 直播 / 文章

- `pages/videos` 三个 Tab：视频、直播、文章。
- 视频播放前先调 `/api/file/{fileId}/url` 换**带签名直链**，再交给播放器；直接使用 `/api/file/download/{fileId}` 会因无法携带鉴权头而拿不到数据。
- 直播列表可直达 `live-room`；文章走 `/api/article/page`、`/api/article/{id}`，页面内做轻量 Markdown 渲染。

### 7. 音视频通话（受限能力）

- 入口：聊天页语音/视频按钮 → 查 `/api/call/config` → WS 发 `call/invite` → 跳 `pages/call`。
- 被叫：`installIncomingCall()` 在任意页面弹 `showModal`，接听后以 `role=callee` 进通话页并回 `accept`。
- 房间号由 `callId` 本地哈希派生（1~2000000001），主被叫各算一次，无需后端透传。
- 媒体：`live-pusher` / `live-player` + `room://cloud.tencent.com/rtc?...` 标准 TRTC 地址。
- 接口契约、UserSig 算法与部署说明见 `TRTC小程序音视频通话实现规范.md`。

**当前状态**：后端签名接口已由服务端维护者单独部署；小程序侧是否可用取决于小程序后台的 `live-pusher` / `live-player` 接口权限与直播类目审核。

### 8. 服务器地址策略（`config/runtime.ts`）

- 默认 `https://im.dsaol.asia`。
- 拒绝纯 IP 地址：线上证书 `CN=im.dsaol.asia` 不含 IP SAN，用 IP 直连必然 `ERR_CERT_COMMON_NAME_INVALID`；读到历史 IP 配置会就地清除并回退域名。
- WS 基址由 HTTP 基址推导（`https → wss`）。

---

## 三、遇到的问题与处理

| 问题 | 根因 | 处理 |
|---|---|---|
| `ERR_CERT_COMMON_NAME_INVALID` | 用 IP 直连，证书不含 IP | `runtime.ts` 禁用 IP、自动回退域名 |
| 后端报「参数 beforeSeq 类型不正确」 | `wx.request` 把 `undefined` 序列化成字符串 `"undefined"` | GET 参数发出前过滤空值 |
| 视频 `MEDIA_ERR_DECODE(-11102)` | 播放器直接请求需鉴权的下载接口，拿不到 403 响应体 | 先换签名直链再播放 |
| **实时连接永远建不起来** | `Taro.connectSocket` 在真机返回 `Promise<SocketTask>`，代码按 `SocketTask` 调 `onOpen` → `TypeError: d.onOpen is not a function` | 兼容两种返回形态；`close` 前判存在；`readyState === 1` 补 open |
| 真机看不到新增日志 | 微信运行环境吞日志，且真机 vConsole 没有 Network 面板 | 登录页/会话页显示构建号与连接状态，点击弹诊断，聊天页错误直接弹窗 |
| 重新生成二维码仍是旧代码 | 微信长期复用缓存的小程序包 | 扫码前删除微信里的旧版小程序；用构建号确认版本 |
| `live-pusher`/`live-player` 报 `fail:access denied` | 小程序未开通直播类目与实时音视频接口权限（个人主体不可开通） | 组件绑定 `onError`，明确提示「当前小程序未开通直播权限，请联系管理员」并退出；根本解决需后台开通权限 |
| H5 预览登录报 `Failed to fetch` | 预览域名不在后端 CORS 白名单 | 仅影响 H5 调试，真机不受影响；不为临时预览域名改生产白名单 |
| 预览服务重启后地址失效 | 每次启动端口会变 | 保留 `.pai/pai-preview-server.lock` 复用端口，不删除 |
| 群通话无法发起 | 多路混流不在小程序端能力范围 | 会话 `type === 2` 时提示「群通话暂未开放」 |

---

## 四、已知限制

1. **实时音视频受微信平台限制**：`live-pusher` / `live-player` 需企业/组织主体 + 直播类目 + 接口权限审核；个人主体不可开通。1v1 通话同样走这两个组件，没有豁免。
2. **只能小程序 ↔ 小程序**：TRTC 房间只容纳小程序端；与 Web/Android（自建 WebRTC）不互通。
3. **不支持群通话**：未做多路混流。
4. **真机日志不可靠**：排障依赖界面化构建标记与诊断弹窗，而不是控制台。
5. **H5 预览仅用于看界面**：跨域受限，接口联调以真机为准。
6. **长连接依赖前后台切换**：`useDidHide` 会主动断开，回到前台再重连，期间消息依赖后端补拉。

---

## 五、后续扩展

按优先级排列：

1. **通话能力落地（视资质）**
   - 类目与接口权限开通后，验证推拉流、静音、扬声器切换、弱网重连。
   - 资质不可用时，降级为语音消息 / 视频消息，或通话入口引导至 App 端。
2. **群音视频**：需要 SFU 或 TRTC 房间多路合流，涉及后端信令扩展，不在本模块单独完成。
3. **消息能力补齐**：已读回执、消息撤回、@提醒、草稿、图片/语音消息的发送与播放。
4. **离线通知**：接入微信订阅消息，弥补后台断连期间的消息触达。
5. **性能与体积**：按 Tab 分包、图片懒加载与压缩、首屏骨架屏。
6. **多平台构建**：`package.json` 已含 `build:alipay`、`build:tt` 等脚本，但实时通话能力在三端的开放程度不同，需分别评估（支付宝端缺少同级推拉流组件，抖音端审核更严）。
7. **可观测性**：把 `getDiagnostic()` 的最近失败原因上报后端，便于定位线上连接问题。

---

## 六、开发约定

1. 雪花 ID 一律按字符串处理，不做数值转换。
2. 后端返回 `code === 200` 才有 `data`，其余按业务错误处理。
3. 上行 WS 信令必须检查 `send()` 返回值，失败要提示用户。
4. 修改本模块后，通过 IDE 预览服务刷新；云端沙箱异常时优先排查预览服务日志，而不是改代码。
5. 本模块的改动范围仅限 `im-miniprogram`；后端与部署配置不在本模块内。
