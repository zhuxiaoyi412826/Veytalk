# TRTC 小程序音视频通话实现规范（im-miniprogram）

> 模块：`im-miniprogram`（Taro 4 + React 18 + TS）
> 适用范围：**仅微信小程序**。Web / 桌面 / Android 仍走自建 WebRTC，两条链路并存、互不替代。
>
> **当前仓库状态**：本模块的通话页与来电监听已实现；后端签名接口 `/api/call/trtc-user-sig` 与 `im.call.trtc` 配置项**不在本仓库**（已按约束回滚）。未部署该接口时，点通话会提示「服务器端未部署通话接口」并自动退出通话页。
> 本文第 4 节是后端需要实现的契约，供后续单独实现时对齐。

---

## 1. 硬边界

| 约束 | 说明 |
|---|---|
| 只能小程序 ↔ 小程序 | 媒体经 TRTC 房间交换；Web/App 端不进这个房间，跨端通话必然单向无声无画 |
| 必须开通直播类目 | 小程序后台未开「直播」类目时 `live-pusher` / `live-player` 不渲染，表现为黑屏且无报错 |
| SecretKey 只在服务端 | 前端只拿 `userSig`；任何形式的前端自算签名都不允许 |
| 同 userId 同房间只保留一路 | 同账号多端同时进房会互踢，不做多端合流 |
| 群通话不开放 | 会话 `type === 2` 时直接提示「群通话暂未开放」 |

---

## 2. 端到端链路

```
主叫（chat 页）                          服务端                          被叫（任意页）
 点击语音/视频
 → GET /api/call/config（查开关）
 → WS 发送 call/invite ─────────────────▶ 转发 ─────────────────▶ 全局来电弹窗
 → 跳转 /pages/call（role=caller）                                点击接听
                                     ◀───────────── WS call-signal ─┘
 → GET /api/call/trtc-user-sig          签发 UserSig            → GET /api/call/trtc-user-sig
 → live-pusher（userId=自己）                                     → 回 accept
                                     ◀────────── call-signal ────┘
 ←────────────── accept ─────────────                                 
 → live-player（userId=对端），通话中                               → live-player（对端）
 挂断：accepted ? hangup : caller ? cancel : reject
```

信令类型固定为 `call`，动作取值：`invite` / `accept` / `reject` / `cancel` / `hangup` / `busy` / `timeout`。

---

## 3. 小程序端实现

相关文件：

| 文件 | 职责 |
|---|---|
| `src/pages/chat/index.tsx` | 入口：查配置 → 发 `invite` → 跳通话页 |
| `src/services/incoming-call.ts` | 全局来电监听，任意页面弹接听框 |
| `src/pages/call/index.tsx` | 通话页：取签名、进房、推拉流、挂断 |
| `src/services/websocket.ts` | 信令通道；`send()` 返回 `false` 表示未连接 |
| `src/services/api.ts` | `callApi.config()` / `callApi.userSig()` |
| `src/app.tsx` | 启动时安装来电监听 |

### 3.1 房间号派生（不靠网络透传）

```ts
function roomIdFromCallId(callId: string): number {
  let hash = 0
  for (let i = 0; i < callId.length; i++) hash = (hash * 31 + callId.charCodeAt(i)) >>> 0
  return (hash % 2000000000) + 1   // 必须落在 1 ~ 4294967295
}
```

主被叫各算一次必然一致；不改后端 `WsCallPayload`，也不与 Web/App 信令字段产生歧义。

### 3.2 推拉流地址

```
room://cloud.tencent.com/rtc?sdkappid={sdkAppId}&roomId={roomId}&userId={userId}&userSig={userSig}
```

- 推流 `userId` 填**自己**（来自签名响应）。
- 拉流 `userId` 填**对端**（路由参数 `peerUserId`），且只在收到 `accept` 后才渲染。

### 3.3 通话页参数

`/pages/call/index?role=caller|callee&callId=..&mediaType=audio|video&peerUserId=..&peerName=..&peerAvatar=..`

被叫进页面即视为接受：先取签名，成功后立刻回 `accept`，并把状态置为「通话中」。

### 3.4 组件与交互

| 组件 | 关键属性 |
|---|---|
| `LivePusher` | `url`、`mode='RTC'`、`autopush`、`enableMic`、`enableCamera`（语音通话为 `false`）、`muted`、`beauty={0}` |
| `LivePlayer` | `src`、`mode='RTC'`、`autoplay`、`objectFit='fillCrop'`、`soundMode`（`ear` / `speaker`） |

- 语音通话不渲染 `LivePlayer`，只显示对端头像与状态；`LivePusher` 用隐藏样式承载音频。
- 底部三个操作：静音 / 挂断 / 听筒扬声器切换。
- 页面底部固定提示：「小程序通话经腾讯云 TRTC 转发，仅支持与另一台小程序互通」。

### 3.5 来电弹窗

- 使用 `Taro.showModal` 而非自定义来电页，保证任意页面栈顶都能覆盖。
- 同一 `callId` 只弹一次（`ringingCallId` 去重），`invite` 重发不会堆叠。
- 收到 `cancel` / `timeout` 时清空振铃标记。
- 已知折中：系统弹窗无法被主叫 `cancel` 编程收起；被叫此时点接听会立即收到结束帧并退出。

### 3.6 失败处理

| 情况 | 前端行为 |
|---|---|
| `config.enabled === false` | toast「通话服务未开启」 |
| `send()` 返回 `false`（WS 未连接） | 弹窗显示连接诊断，不跳转 |
| `sdkAppId <= 0` 或 `userSig` 为空 | 提示「后端未配置 TRTC」，退出通话页 |
| 接口返回 `code === 1004` | 提示「服务器端未部署通话接口，请更新后端」，退出通话页 |

### 3.7 权限声明

`app.config.ts` 与小程序后台需同时具备：`scope.camera`（视频通话、扫码）、`scope.record`（语音采集）。

---

## 4. 后端需实现的契约（当前不在本仓库）

### 4.1 接口

```http
GET /api/call/trtc-user-sig
需要登录态（satoken 请求头）
```

已配置：

```json
{ "code": 200, "data": { "sdkAppId": 1600134873, "userId": "雪花ID字符串", "userSig": "..." } }
```

未配置（**属于正常降级，不报错**）：

```json
{ "code": 200, "data": { "sdkAppId": 0, "userId": "...", "userSig": "" } }
```

禁止：响应中回传 `secretKey`；提供前端自算签名的备用路径；把该接口塞进 `/api/call/config`（Web/桌面用不到）。

### 4.2 配置项（建议命名）

```yaml
im:
  call:
    trtc:
      sdk-app-id: ${IM_TRTC_SDK_APP_ID:0}
      secret-key: ${IM_TRTC_SECRET_KEY:}
      user-sig-expire-seconds: 604800
```

改完必须重启 Java 进程才会重新读取；外挂 YAML 的值不要用反引号包裹。

### 4.3 UserSig 算法（TLS 2.0，JDK 标准库即可）

1. 拼签名原文（字段名与换行逐字一致）：
   ```
   TLS.identifier:{userId}\n
   TLS.sdkappid:{sdkAppId}\n
   TLS.time:{currTime}\n
   TLS.expire:{expireSeconds}\n
   ```
2. 以 `secretKey` 为密钥做 HMAC-SHA256，结果标准 Base64，得到 `TLS.sig`。
3. 组装 JSON：`TLS.ver`（固定 `"2.0"`）、`TLS.identifier`、`TLS.sdkappid`、`TLS.expire`、`TLS.time`、`TLS.sig`。
4. zlib deflate 压缩后 Base64，再做三处替换：`+ → *`、`/ → -`、`= → _`。

约定：`identifier` 用雪花 ID 的字符串形式；每次请求现签，不缓存；TTL 默认 7 天。

---

## 5. 部署与验证（后端实现后）

```bash
# 1) 构建后端并上传（由后端维护者执行）
mvn -pl im-bootstrap -am package -DskipTests
scp im-bootstrap/target/im-server.jar <user>@<host>:/opt/im-docker/app/im-server.jar

# 2) 服务器重建容器
cd /opt/im-docker
docker compose build im-server && docker compose up -d im-server

# 3) 填入 im.call.trtc 配置后
docker compose restart im-server
```

验证顺序：接口不再 1004 → 返回 `sdkAppId > 0` → 小程序进房有画面/声音 → 挂断后双方都退出。

小程序侧改动后的验证：重新生成二维码 → 删除微信里已缓存的旧包 → 重新扫码（微信会长期复用旧包）。

---

## 6. 排错对照表

| 现象 | 原因 | 处理 |
|---|---|---|
| 提示「服务器端未部署通话接口」 | 后端缺 `/api/call/trtc-user-sig`，返回码 1004 | 按第 5 节部署新后端 |
| 提示「后端未配置 TRTC」 | `sdkAppId = 0` | 补 `im.call.trtc` 配置并重启 |
| 点通话提示「实时连接未就绪」 | WS 未连接 | 看诊断弹窗；确认 ticket 成功、`SocketTask` 形态兼容 |
| 进房黑屏 | 未开通直播类目 / 组件未渲染 | 开通类目后重新编译小程序 |
| 一方有声一方无声 | 对端未回 `accept` 就拉流，或 `userId` 填错 | 检查信令时序与推/拉流各自的 `userId` |
| 与 Web/App 通话无声 | 跨端不互通 | 只能小程序 ↔ 小程序 |
| 通话被踢 | 同账号多端进同一房间 | 退出其他端 |
| 微信里看不到最新代码 | 微信缓存旧包 | 重新生成二维码 + 删除旧小程序后再扫 |

---

## 附录：调试栈里的 `app-service.js:18148` 不是端口

```
at Generator.next (https://usr/app-service.js:18088:25)
at n (https://usr/app-service.js:17834:21)
```

这是 Taro 编译产物里的「行号:列号」，用于定位打包后的 JS，与端口无关。

本项目真实端口：

| 用途 | 端口 |
|---|---|
| HTTPS / WSS 对外 | `443`（nginx 终止 TLS） |
| nginx 反代后端 | `8080`（仅内网） |
| TRTC 媒体 | 不经过本服务，走腾讯云 RTC |
