# APP 端对接指南：多人会议（9 人 mesh WebRTC · 主持人控场 · 屏幕共享）

> 面向对象：im-android（原生安卓）开发。
> 后端与网页端（im-ui 直播页第 7 个板块「多人会议」）**均已实现**，APP 按此契约对接即可，**无需后端改动**。
> 一句话理解会议：一个**独立房间**（凭 6 位会议码 / 进行中列表加入），房间里所有人**全 mesh 直连**（人人可发言），
> 由**主持人**控场（授予发言权 / 远程静音 / 踢人），支持**屏幕共享**。会议实时态全在 Redis，**不落库、零建表**，进程重启靠 TTL 自动收敛。
>
> 事实来源（后端）：`im-websocket` 的 `MeetingController` / `MeetingSignalingService` / `WsMeetingPayload` / `WsInboundDispatcher`，
> 契约层 `im-common` 的 `WsMessageType`（`meeting` / `meeting-signal` 帧）/ `ResultCode`（12011~12014）/ `ImProperties.Meeting`；
> 网页端参照实现 `im-ui/src/{api/meeting.js, stores/meeting.js}`。

---

## 0. 通用约定（所有接口都适用）

| 项 | 说明 |
|---|---|
| Base URL | 后端根地址，例：`http://<host>:8080`。下文 REST 路径都带 `/api` 前缀；WebSocket 端点是 `/ws`（**不带** `/api`）。 |
| 认证头 | **本文所有 REST 接口都需登录**，请求头带 `satoken: <APP当前登录token>`（头名以后端下发的 `tokenName` 为准，默认 `satoken`）。 |
| Content-Type | REST 接口 `application/json`（发起会议的 `title`/`mediaType` 是 **query 参数**，不是 body，见 §2.2）。 |
| 统一响应体 | REST 都返回 **HTTP 200** + JSON 信封：`{ "code": 200, "success": true, "data": ..., "message": "...", "traceId": "..." }`（另有 `timestamp` 毫秒）。判断成功只看 `code == 200`（或 `success == true`），**不要用 HTTP 状态码判断业务成败**。 |
| ID 精度 | `hostUserId` / `floorUserId` / `toUserId` / `fromUserId` 等是雪花 ID（19 位，JSON 里是数字）。Android 侧**一律用 `Long` 或 `String` 承接，切勿用 32 位 `int`**。`meetingId` / `meetingCode` 是字符串（uuid / 6 位短码）。 |
| 未登录/失效 | `code == 1002`（登录失效）、`code == 2010`（被顶下线）→ APP 跳登录。 |

### 0.1 REST 层错误码

| code | 常量 | 含义 | APP 处理建议 |
|---|---|---|---|
| 200 | SUCCESS | 成功 | — |
| 1001 | BAD_REQUEST | 请求参数有误（WS 信令协议级非法也用它，见 §3.5） | 弹 `message` 原文 |
| 1002 | UNAUTHORIZED | 未登录 / 登录失效 | 跳登录 |
| 1010 | TOO_MANY_REQUESTS | 操作过于频繁（命中限流，见 §0.4） | 弹 `message`，按钮置灰几秒 |
| 2010 | USER_KICKED_OUT | 账号已在其他设备登录 | 跳登录 |
| 12011 | MEETING_DISABLED | 多人会议功能未开启（`im.meeting.enabled=false`） | 隐藏「会议」入口，不给点 |
| 12012 | MEETING_FULL | 会议人数已满 | 提示「会议已满」 |
| 12013 | MEETING_NOT_FOUND | 会议不存在或已结束 | 提示并刷新列表 |
| 12014 | MEETING_FORBIDDEN | 只有主持人才能执行该操作 | 提示，不重试 |

> 12011~12014 是**会议专属**码段（紧接群通话的 12008~12010 续排，语义不同源、不复用）。
> 注意：REST 层能触发的主要是 `12011`（发起时功能已关）；**满员 / 不存在 / 非主持人这些拒绝，绝大多数发生在 WebSocket 信令阶段，走 `failed` 帧的 `reason`（见 §3.5），不是这几个 REST 码**。

### 0.2 两条通道：REST 控制面 + WebSocket 信令面（**最重要的认知**）

会议和 1:1 通话、群通话是同一个取向——**静态的少数几件事走 REST，真正的实时协商全走 WebSocket**：

| 通道 | 承担什么 | 具体 |
|---|---|---|
| **REST**（`/api/meeting/**`） | 建房、拉配置、查列表、凭码校验 | 4 个端点，见 §2 |
| **WebSocket**（复用 IM 长连接） | mesh 信令：进房 / 协商 / 媒体状态 / 控场 / 散会 | 上行 `meeting`、下行 `meeting-signal`，见 §3 |

**APP 不需要为会议新建任何连接**：会议的 WS 信令复用你**收聊天消息的那条已认证 WebSocket 长连接**（握手鉴权、在线判定、心跳重连都现成）。若 APP 尚未建立这条连接，按 §0.3 先连上。

### 0.3 WebSocket 连接与鉴权（若 APP 已连聊天 WS，可跳过）

```
① 换票据（REST，需 satoken 头）
   POST /api/ws/ticket?deviceId=android:<设备实例id>
   Header: satoken: <APP登录token>
   Resp:   { "code":200, "data": { "ticket":"<jwt>", "expiresIn":60 } }

② 握手（票据走 query，浏览器/OkHttp 的 WebSocket 都不能自定义握手头）
   ws://<host>:8080/ws?ticket=<上一步的ticket>
   （生产 HTTPS 站点用 wss://<host>/ws?ticket=...）
```

- **票据默认 60 秒有效**（配置键 `im.jwt.ticket-ttl-seconds`）；**断线重连必须重新 `POST /api/ws/ticket` 取新票**，不能缓存旧票反复用。握手失败服务端直接回 **HTTP 401** 且不建连。
- **`deviceId` 必须与登录时上送的那一份一致**（形如 `android:<实例id>`；只传类型码 `android` 是老客户端写法）。否则这条连接挂在另一个设备位上，顶号时会踢不中它——会议中继帧按 `deviceId` 精确投递（见 §3.4 的 `MeetingMember.deviceId`），设备位错乱会导致收不到信令。
- 连上后按现有 IM 心跳约定发 `{"type":"ping"}` 保活（配置键 `im.websocket.heartbeat-interval-seconds` 默认 30s，超时 `heartbeat-timeout-seconds` 默认 90s 服务端主动断）。

**WS 统一帧信封**（上下行共用，`im-common` 的 `WsPacket`，空字段不序列化）：

```jsonc
{
  "type": "meeting",          // 上行会议信令固定 meeting；下行固定 meeting-signal
  "data": { /* WsMeetingPayload，见 §3.4 */ },
  "clientMsgId": "...",       // 可选，会议信令一般不用
  "timestamp": 1734422400000,
  "code": 0, "message": ""    // 仅 type=error 帧携带
}
```

> 会议只走 **JSON 文本帧**，服务端 `TextWebSocketHandler` 会拒绝二进制帧。文本缓冲区默认 64KB（配置键 `im.websocket.max-text-message-bytes`），SDP 原文较长也在其内，无需分片。

### 0.4 限流

| 通道 | 配额 | 超限表现 |
|---|---|---|
| WS 会议信令（`meeting` 帧） | **900 帧 / 60 秒 / 用户**（配置键 `im.rate-limit.ws-meeting-count` / `ws-meeting-seconds`） | 服务端回 `type=error` 帧，`code=1010`；正常开会远达不到，挡的是脚本刷帧 |
| REST `/api/meeting/**` | 无方法级注解，走**全局按 IP 兜底**（配置键 `im.rate-limit.global-*`） | `code=1010` |

> 9 人 mesh 每人要建 N-1 条 PeerConnection，协商帧（offer/answer/ice）量天然比 1:1 高，所以会议信令闸门（900/60s）比照群通话放宽，正常用户不会触发。

---

## 1. 会议是什么 · 能力边界（一眼看完）

```
        REST 控制面                          WebSocket 信令面（复用 IM 长连接）
  ┌─────────────────────┐            ┌──────────────────────────────────────────┐
  │ GET  /meeting/config │  拉开关/上限 │  上行 type=meeting                        │
  │ POST /meeting        │  建房拿码   │   join/leave/offer/answer/ice             │
  │ GET  /meeting/active │  进行中列表 │   state/floor/mute/kick                   │
  │ GET  /meeting/info   │  凭码校验   │  下行 type=meeting-signal                 │
  └─────────────────────┘            │   roster/member-join/member-leave         │
                                      │   floor-changed/state/offer/answer/ice    │
                                      │   failed/end                              │
                                      └──────────────────────────────────────────┘
                                                 │
                                                 ▼  按 toUserId 精确中继 SDP/ICE
                            ┌──────────── 全 mesh：两两直连 ────────────┐
                            │  A ═══ B ═══ C ═══ D ...（最多 9 人）      │
                            │  媒体流不经服务端，服务端只转发信令        │
                            └───────────────────────────────────────────┘
```

**必须理解的 5 条硬约束：**

1. **人数上限 9，服务端硬夹 `[2,9]`**：`GET /meeting/config` 下发的 `maxSlots` 是夹过的真实值（配置键 `im.meeting.max-slots`，默认 9）。两端只有一个出处，APP 不要用本地常量。
2. **强降级口径（决定 mesh 能不能站住）**：**所有人恒传音频；只有「当前发言人 floor」与「屏幕共享者」允许开视频轨**。9 人若全开视频，每人 8 路上行必然打穿手机带宽——靠这条把同时传视频压到 1~2 路才可行。详见 §5。
3. **主持人即房主，离开即散会**：`floor`/`mute`/`kick` 只有主持人能用（服务端也判，非主持人回 `failed:not-host`）；主持人 `leave` 直接散会，全员收 `end:host-left`。其余成员离开只是 `member-leave`，房间留到最后一人走空或超时。
4. **Redis 瞬态、零建表**：会议态存 `im:mtg:state:{meetingId}`、忙线指针 `im:mtg:user:{userId}`、会议码索引 `im:mtg:code:{code}`；**不写任何数据库表**。进程重启后靠 TTL（`max-duration-seconds + 120` 秒）自动收敛，APP 无需关心持久化。
5. **四类媒体会话互斥**：`call`（1:1）/ `groupcall`（群通话）/ `linkmic`（连麦）/ `meeting`（会议）在服务端是**四套互不相认的忙线键**，同刻只能进行一种。跨类型互斥**靠 APP 前端自己拦**（进入会议前检查其它三类是否在进行），服务端不代劳。

**会议 vs 其它多方能力的区别（别混用信令）：**

| 能力 | 拓扑 | 成员资格 | 上限 | 信令 type |
|---|---|---|---|---|
| 1:1 通话 | 点对点 | 指定对端 | 2 | `call` |
| 群通话 | 全 mesh | 绑群（查群成员） | 6 | `groupcall` |
| 直播连麦 | 星型合成 | 主播 + 嘉宾 | 主播+4 | `linkmic` |
| **多人会议** | **全 mesh** | **登录 + 房间未满（凭码即入，不查好友/群）** | **9（夹[2,9]）** | **`meeting`** |

---

## 2. REST 控制面（4 个端点）

> 全部 `@SaCheckLogin`（需登录），knife4j 分组「24-多人会议」，路径前缀 `/api/meeting`。
> 只有这 4 件静态事走 REST；mesh 信令一律走 WS（§3）。

### 2.1 获取会议配置

```
GET /api/meeting/config
Header: satoken: <token>
```

响应 `data`（`MeetingConfigVO`）：

| 字段 | 类型 | 说明 |
|---|---|---|
| `enabled` | boolean | 会议总开关（`im.meeting.enabled`）。`false` 时 APP **隐藏「会议」入口**。 |
| `maxSlots` | int | 人数上限（含主持人），服务端已夹过 `[2,9]`。 |
| `iceServers` | array | `RTCConfiguration.iceServers`，形状见下；**开关关闭时为空数组**。 |

```jsonc
{ "code":200, "data": {
  "enabled": true,
  "maxSlots": 9,
  "iceServers": [
    { "urls": "stun:<host>:3478" },
    { "urls": "turn:<host>:3478", "username": "<临时用户>", "credential": "<临时口令>" }
  ]
} }
```

> `iceServers` 与 1:1 通话同一出处（`CallSignalingService.buildIceServers`）：**TURN 临时凭据按当前登录用户现签**，不落前端、每次拉取都可能不同。APP 把它原样喂给 `PeerConnectionFactory` / `RTCConfiguration` 即可，**不要缓存复用**（凭据会过期）。
>
> ★ **入口显隐依赖 `enabled`，必须在进入「会议」板块时预热拉一次**，不能等用户点「发起」才拉——否则会出现「功能全在但入口永不显示」的自锁（网页端踩过这个坑）。

### 2.2 发起一场会议（建房）

```
POST /api/meeting?title=<可选>&mediaType=<可选>
Header: satoken: <token>
```

- **`title`、`mediaType` 是 query 参数，不是 JSON body**（body 传 `null`）。
- `title` 空 → 服务端落 `"未命名会议"`。
- `mediaType`：**只有精确传 `video` 才是视频会议**；传其它值或不传 → 服务端落 `audio`。APP 要开视频会议**必须显式传 `mediaType=video`**。
- 建房只写 Redis、**不落库**；返回 `meetingId` 与 6 位会议码后，**主持人自己还要走 WS `join` 才真正进 mesh**（见 §8.1）。

响应 `data`（`Map`）：

| 字段 | 类型 | 说明 |
|---|---|---|
| `meetingId` | string | 会议 uuid（去横线），整场会议所有信令共享它。 |
| `meetingCode` | string | 6 位会议码（大写，字符集去掉易混的 `0/O/1/I`），口头传达 / 凭码加入用。 |
| `title` | string | 会议标题。 |
| `mediaType` | string | `video` / `audio`。 |
| `hostUserId` | string/number | 主持人（= 发起人）用户 ID；**服务端建房即把首任 floor 定给主持人**。 |

```jsonc
{ "code":200, "data": {
  "meetingId": "3f2a9c1b7d4e4f6a8b9c0d1e2f3a4b5c",
  "meetingCode": "K7M2QP",
  "title": "周会",
  "mediaType": "video",
  "hostUserId": 123456789012345678
} }
```

> 功能已关时发起 → `code=12011`。会议码生成极小概率撞车，服务端内部重摇 5 次；仍失败才回 `SYSTEM_ERROR`，APP 重试即可。

### 2.3 进行中的会议列表

```
GET /api/meeting/active
Header: satoken: <token>
```

响应 `data` 是 `MeetingSummary[]`（扫 Redis 得到，**最多 50 条**，空房已顺手回收）。任何登录用户可见基础信息（房间本就凭码可入，无泄密面）。字段见 §2.5。

### 2.4 凭会议码查询会议

```
GET /api/meeting/info?code=<6位会议码>
Header: satoken: <token>
```

- 加入前用它校验会议**是否存在 / 是否已满**，返回精简信息。
- `code` **大小写不敏感**（服务端统一转大写）。
- **不存在或已散会时 `data` 为 `null`**（不是错误码），APP 据此提示「会议不存在或已结束」。

响应 `data`（`MeetingSummary`，字段同 §2.5）。APP 加入前应判 `data != null` 且 `memberCount < maxSlots`。

### 2.5 `MeetingSummary` 字段（列表 / 凭码查询共用）

| 字段 | 类型 | 说明 |
|---|---|---|
| `meetingId` | string | 会议 uuid。 |
| `meetingCode` | string | 6 位会议码。 |
| `title` | string | 标题。 |
| `hostUserId` | string/number | 主持人用户 ID（判断「我是不是主持人」的锚点）。 |
| `mediaType` | string | `video` / `audio`。 |
| `floorUserId` | string/number \| null | 当前发言人；`null` = 无人持有（全员只传音频）。 |
| `memberCount` | int | 当前在场人数（含主持人），用于「是否已满」判断。 |
| `createdAt` | long | 建房时间戳（毫秒）。 |

> 昵称 / 头像**不在会议信令里搬运**：APP 拿到 `userId` 后按本地已有的用户信息（好友 / 群成员缓存，或用户接口）自行补全展示。

---

## 3. WebSocket 信令面（核心）

> 上行 `type = "meeting"`，下行 `type = "meeting-signal"`，`data` 都是同一个 `WsMeetingPayload` 形状。
> 合法性（会议是否存在、满员、发送方在不在花名册、是不是主持人）**全在服务端判**：协议级非法（缺字段、未知 action）→ 回 `type=error` 帧；业务级拒绝（忙线 / 满员 / 非主持人 / 已散会）→ 回 `meeting-signal` 的 `failed` 帧（**不断连**）。

### 3.1 上行 action 总表（客户端 → 服务端，`type=meeting`）

| action | 何时发 | 关键字段 | 服务端行为 |
|---|---|---|---|
| `join` | 进房（发起后主持人自己也发、列表 / 凭码加入） | `meetingId` 或 `meetingCode` | 校验忙线 / 满员 → 给本人 `roster`、给其余人 `member-join` |
| `leave` | 主动退房 | `meetingId`、可选 `reason` | 主持人 → 散会 `end`；其余 → 广播 `member-leave` |
| `offer` | mesh 协商：我发起 | `meetingId`、`toUserId`、`sdpType=offer`、`sdp` | 按 `toUserId` 精确中继给对方设备 |
| `answer` | mesh 协商：我应答 | `meetingId`、`toUserId`、`sdpType=answer`、`sdp` | 同上 |
| `ice` | 采集到 ICE 候选 | `meetingId`、`toUserId`、`candidate` | 同上（原样透传 candidate） |
| `state` | 自报媒体状态变更 | `meetingId`、`muted` / `cameraOff` / `sharing`（改哪项传哪项） | 写花名册 → 广播 `state` 给其余人。★ 投屏闸门：非主持人自报 `sharing=true` 而花名册里 `shareAllowed` 未批准时**拒写**，只回 `failed:share-not-allowed`（人不会被踢出会议） |
| `floor` | **仅主持人**：授予 / 收回发言权 | `meetingId`、`floorUserId`（`null`=收回） | 校验主持人 → 广播 `floor-changed` 给全员 |
| `mute` | **仅主持人**：远程静音 / 解除 | `meetingId`、`toUserId`、`muted` | 校验主持人 → 写花名册 → 广播 `state`（含被操作者本人） |
| `kick` | **仅主持人**：移出成员 | `meetingId`、`toUserId` | 校验主持人 → 移除 → 其余人 `member-leave`、被踢者 `failed:kicked` |
| `request` | **非主持人**向主持人申请发言 / 开视频 / 投屏 | `meetingId`、`kind`（`floor`/`video`/`share`） | 定向转发一帧 `request` 给主持人设备；不入花名册不排队 |
| `approve` | **仅主持人**批复申请（也可主动授予/收回，不等成员先申请） | `meetingId`、`toUserId`、`kind`、`allow` | `kind=floor` 且同意 → 直接授发言权（广播 `floor-changed`）；`kind=video`/`share` → 写花名册许可位并广播 `permission`；拒绝 floor → 只给申请人发 `permission(allow=false)` |

### 3.2 下行 action 总表（服务端 → 客户端，`type=meeting-signal`）

| action | 含义 | 关键字段 | APP 该怎么处理 |
|---|---|---|---|
| `roster` | **我刚进房**，这是先到者花名册 | `members[]`、`floorUserId` | 对每个 `members` 里的人**发起 offer**（后进房者恒为 caller） |
| `member-join` | 别人进房 | `members[]`（只带新来那一名） | 为新人**建 peer 等对方 offer**（不要主动 offer，否则撞车） |
| `member-leave` | 别人离开 / 被踢 | `fromUserId`、`reason`（`user-leave`/`kicked`/自定义） | 关闭与该成员的 peer、移出花名册 |
| `floor-changed` | 发言人变更 | `floorUserId`（`null`=收回） | 重算「我是否该开视频轨」（§5） |
| `state` | 某成员媒体状态变更 | `fromUserId`、`muted`/`cameraOff`/`sharing` | `fromUserId` 是自己 → **就地执行**（主持人远程静音我）；否则更新该成员格子 |
| `offer` | 对端 SDP offer | `fromUserId`、`sdpType`、`sdp` | `setRemoteDescription` → 回 `answer` |
| `answer` | 对端 SDP answer | `fromUserId`、`sdpType`、`sdp` | `setRemoteDescription` |
| `ice` | 对端 ICE 候选 | `fromUserId`、`candidate` | `addIceCandidate` |
| `failed` | 业务拒绝 | `reason`（见 §3.5） | 按 reason 提示；**只有会话级拒绝（`gone`/`full`/`self-busy`/`kicked`）才退出会议 UI**，操作级拒绝（`not-host`/`not-needed`/`already`/`share-not-allowed` 等）人还在会里只提示 |
| `end` | 散会 | `reason`（`host-left`/`max-duration`） | 关闭全部 peer、停采集、退出会议 UI |
| `request` | 成员向主持人发来的申请（**只发给主持人**） | `fromUserId`、`kind` | 弹审批 UI，同意/拒绝都发 `approve`；同一 `fromUserId+kind` 建议去重 |
| `permission` | 主持人批复 video/share 的结果广播（floor 同意走 `floor-changed`，floor 拒绝才走这里） | `toUserId`、`kind`、`allow` | 更新该成员许可位；`toUserId` 是自己 → `kind=video` 且同意则自动开摄像头并重报 `state`，`kind=share` 同意则提示用户再点一次共享（屏幕采集必须在用户手势内发起） |

> ★ **每个下行帧都带服务端权威的 `floorUserId`**（`frame()` 统一填充）。APP 收到**任何** `meeting-signal` 帧都应顺手对齐本地 floor 态并重算视频轨口径，不要只在 `floor-changed` 时才更新——这样即便漏收一帧也能被下一帧纠正。

### 3.3 一帧长什么样

**上行 `join`（凭会议码加入）：**
```jsonc
{ "type": "meeting", "data": { "action": "join", "meetingCode": "K7M2QP" } }
```

**上行 `offer`（中继给房间里某一位）：**
```jsonc
{ "type": "meeting", "data": {
  "action": "offer", "meetingId": "3f2a...4b5c",
  "toUserId": 123456789012345678,
  "sdpType": "offer", "sdp": "v=0\r\no=-..."
} }
```

**下行 `roster`（我刚进房，拿到先到者名单）：**
```jsonc
{ "type": "meeting-signal", "data": {
  "action": "roster", "meetingId": "3f2a...4b5c", "meetingCode": "K7M2QP",
  "title": "周会", "hostUserId": 111, "mediaType": "video", "floorUserId": 111,
  "fromUserId": 111,
  "members": [
    { "userId": 222, "status": "ACTIVE", "muted": false, "cameraOff": true, "sharing": false, "joinedAt": 1734422400000 },
    { "userId": 333, "status": "ACTIVE", "muted": true,  "cameraOff": true, "sharing": true,  "joinedAt": 1734422410000 }
  ]
} }
```

**下行 `failed`（满员）：**
```jsonc
{ "type": "meeting-signal", "data": { "action": "failed", "meetingId": "3f2a...4b5c", "reason": "full" } }
```

### 3.4 `WsMeetingPayload` 字段字典（上下行共用，空字段不出现）

| 字段 | 类型 | 出现于 | 说明 |
|---|---|---|---|
| `action` | string | 全部 | 信令子类型（见 §3.1 / §3.2） |
| `meetingId` | string | 几乎全部 | 会议 uuid，整场共享 |
| `meetingCode` | string | create/join/info/roster | 6 位短码；`join` 可只带它而不带 `meetingId` |
| `title` | string | 下行帧 | 会议标题（展示用） |
| `hostUserId` | Long | 下行帧 | 主持人 ID，控场权限锚点 |
| `toUserId` | Long | offer/answer/ice/mute/kick | **这帧发给房间里哪一位**；中继帧必填且不能等于自己 |
| `fromUserId` | Long | 下行帧 | 信令发起方，**服务端按连接身份填充，客户端上行填了会被丢弃**（杜绝冒充） |
| `mediaType` | string | 下行帧 | `video`/`audio`；强降级下只决定「允许开视频」 |
| `sdpType` | string | offer/answer | `offer` / `answer` |
| `sdp` | string | offer/answer | SDP 原文 |
| `candidate` | object | ice | `{candidate, sdpMid, sdpMLineIndex}`，服务端原样搬运不理解内部 |
| `muted` | Boolean | state/mute | `null` 表示本帧不改这一项 |
| `cameraOff` | Boolean | state | 同上 |
| `sharing` | Boolean | state | 同上；进花名册，新来者据此知道该向谁要共享画面 |
| `floorUserId` | Long | floor / 所有下行帧 | 当前发言人；`null`=无人持有 |
| `kind` | string | request/approve/permission | 申请类型：`floor`（发言）/ `video`（开视频）/ `share`（投屏）；其余值一律协议错误 |
| `allow` | Boolean | approve/permission | 主持人的批复结果 |
| `reason` | string | leave/member-leave/failed/end | 原因文案锚点（见 §3.5） |
| `members` | array | roster/member-join | 花名册；`roster` 给全部先到者，`member-join` 只给新来那一名 |
| `calleeUserIds` | array | （预留） | 定向邀请预留字段，当前阶段以凭码 / 列表加入为主，APP 可忽略 |

**`members[]` 里的 `MeetingMember`：**

| 字段 | 类型 | 说明 |
|---|---|---|
| `userId` | Long | 成员用户 ID |
| `deviceId` | string | 该成员**进房那台设备**的 deviceId；中继帧按它精确投递（同一人多端只有一端在会）。**下行 `roster`/`member-join` 里通常不含它**（服务端 `copy` 时省略），APP 无需关心，只按 `userId` 建 peer |
| `status` | string | 恒 `ACTIVE`（会议无振铃态，凭码即入） |
| `muted` | Boolean | 是否被静音 |
| `cameraOff` | Boolean | 摄像头是否关闭（进房初始 `true`） |
| `sharing` | Boolean | 是否在屏幕共享 |
| `videoAllowed` | Boolean | 主持人已批准的开视频许可（非 floor 也能传画面）；进房初始 `false` |
| `shareAllowed` | Boolean | 主持人已批准的投屏许可；未批准者自报 `sharing=true` 会被服务端拒收；进房初始 `false` |
| `joinedAt` | long | 进房时间戳（毫秒），可用于「谁先进房」排序 |

### 3.5 `reason` 字典（失败 / 结束 / 离开文案锚点）

**`failed` 帧的 `reason`（业务拒绝，APP 据此提示 + 决定是否退出 UI）：**

| reason | 含义 | 建议文案 |
|---|---|---|
| `gone` | 会议不存在 / 已散会 | 会议不存在或已结束 |
| `self-busy` | 本人已在另一场会议 | 你已在另一场会议中 |
| `full` | 房间已满（≥ maxSlots） | 会议已满（上限 N 人） |
| `forbidden` | 非成员却做了需成员身份的操作 | 无权操作该会议 |
| `not-host` | 非主持人却发了 floor/mute/kick | 只有主持人才能执行该操作 |
| `not-member` | 控场目标不在花名册 | 该成员不在会议中 |
| `kicked` | **被主持人移出**（被踢者收到的是 `failed`，不是 `member-leave`） | 主持人已将你移出会议 |
| `not-needed` | 主持人自己发了 `request`（三项天然允许） | 主持人无需申请 |
| `already` | 已持有发言权还申请发言 | 你已持有发言权 |
| `share-not-allowed` | 未获主持人批准就自报 `sharing=true`（服务端拒写花名册） | 主持人尚未批准你的屏幕共享 |

**`end` 帧的 `reason`（散会）：**

| reason | 含义 | 建议文案 |
|---|---|---|
| `host-left` | 主持人离开 → 散会 | 主持人已离开，会议结束 |
| `max-duration` | 达时长上限（`im.meeting.max-duration-seconds`，定时清扫触发） | 会议已达时长上限 |

**`member-leave` 帧的 `reason`：** `user-leave`（默认主动离开）、`kicked`（他人被踢，通知其余人）、或客户端 `leave` 时自带的自定义 reason。

> `leave` 上行时可带 `reason`（网页端主持人发 `host-leave`、成员发 `user-leave`）；不带时服务端广播 `member-leave` 用 `user-leave`。

---

## 4. mesh 建连规则（WebRTC）——**重点**

会议是**全 mesh**：房间里每两个人之间都有一条独立的 `PeerConnection`，媒体流**不经服务端**，服务端只按 `toUserId` 转发 SDP / ICE。9 人时每人要维护 8 条连接。

### 4.1 谁向谁发 offer（**必须严格遵守，否则两侧同时 offer 撞车**）

| 我是 | 触发帧 | 动作 | perfect-negotiation 角色 |
|---|---|---|---|
| **后进房者** | 收到 `roster`（我刚进房，拿到先到者名单） | 对 `members[]` 里**每一个**先到者：建 peer → `createOffer` → 发 `offer` 帧 | **impolite**（`polite=false`）：ICE restart 撞车时坚持自己的 offer |
| **先到者** | 收到 `member-join`（别人进房） | 只为新人**建 peer 等着**，**不主动 offer**；offer 由后进房者发 | **polite**（`polite=true`）：撞车时 `rollback` 接受对端的 offer |

> 一句话：**谁后进房谁发 offer**。这条与网页端 `stores/meeting.js` 的 `roster`/`member-join` 分支逐字对齐。方向反了就会出现两侧同时 `createOffer` 的 glare，协商卡死。

### 4.2 offer / answer / ice 精确中继

- 每个协商帧都必须带 `toUserId`（这帧发给房间里哪一位），且 `toUserId` **不能等于自己**（否则服务端回 `error:1001`）。
- 收发双方都必须是 `ACTIVE` 成员，否则回 `failed:forbidden`。
- `ice` 帧的 `candidate` 用 `RTCIceCandidate.toJSON()` 的形状 `{candidate, sdpMid, sdpMLineIndex}`，服务端**原样透传**、不理解内部结构。
- 每次协商会给会议态**续 TTL**，活跃会议不会中途过期。

```
后进房者 D                          服务端                         先到者 A
  │  offer {toUserId:A, sdp}          │                               │
  │──────────────────────────────────▶│  meeting-signal offer         │
  │                                    │  {fromUserId:D, sdp}          │
  │                                    │──────────────────────────────▶│
  │                                    │  meeting-signal answer        │  setRemote(offer)
  │  answer {toUserId:D... }           │  {fromUserId:A, sdp}          │  createAnswer
  │◀───────────────────────────────────│◀──────────────────────────────│
  │  ice  {toUserId:A, candidate}      │                               │
  │◀═══════════════ 双向 trickle ICE ═══════════════════════════════▶│
  │                                                            PeerConnection connected
```

### 4.3 iceServers 来自 config

建 `PeerConnection` 用的 `iceServers` 取自 `GET /api/meeting/config`（§2.1），**TURN 临时凭据按用户现签、会过期，不要缓存复用**。局域网直连场景 STUN 可为空，但跨网必须靠 TURN 中继兜底。

### 4.4 本地流只采集一次，共享给全部 N-1 路 peer（**别每路各自采集**）

- **音频恒开**（除非 `muted`），采集参数建议 `echoCancellation` / `noiseSuppression` / `autoGainControl` 全开。
- **视频按 `mediaType`**：`video` 会议采 `720p30`（`width:1280, height:720, frameRate:30`）；摄像头拿不到（被占 / 无设备）时**降级为纯音频会议**，而不是整场开不起来。
- 关键：**本地流由会议会话统一持有**，`addTrack` 到每一条 peer；某一路 peer `close` 时**绝不能 stop 轨**（否则其余 N-2 路全哑）。Android 侧对应「一个 `VideoCapturer` + 一条 `VideoTrack`/`AudioTrack`，`addTrack` 到多个 `PeerConnection`」。

### 4.5 perfect negotiation + ICE restart

- 按 §4.1 给每条 peer 定 `polite`/`impolite` 角色，处理 `onNegotiationNeeded` 与 offer 撞车（impolite 坚持、polite `rollback`）。
- **单路 `connectionState=failed` 时先尝试 `restartIce`（`createOffer({iceRestart:true})`），最多 2 次**，仍没救回才把这一格标 `failed`。会议场景这一路可能正是 floor，重连价值比群通话更高。
- WiFi ↔ 蜂窝切换导致的短暂 `disconnected` 一般会自愈；5 秒内没回 `connected` 再走 restart。

### 4.6 mesh 隔离性：单路挂掉不影响整场

某条 peer `failed` 只是「与那一位的画面/声音断了」，其余连接照常。APP 的宫格 UI 应**逐格**反映各自 `connectionState`（connecting/connected/restarting/failed），不要因为一路失败就拆整场会议。

---

## 5. 强降级媒体口径——**重点**

> 这是 9 人 mesh 能站住的根本前提，**不是可选优化**。APP 必须实现，否则多人开视频会瞬间打穿手机上行带宽。

### 5.1 视频轨该不该对我开着

```
videoWanted = (我是当前 floor 且 我没关摄像头) || 我正在屏幕共享
            = (iAmFloor && !cameraOff) || sharing
```

- **音频**：`audioTrack.enabled = !muted`（恒开，除非静音）。
- **视频**：`videoTrack.enabled = videoWanted`。
- **屏幕共享轨**：`screenTrack.enabled = sharing`。

即：**默认人人只传音频**；只有「当前发言人」和「屏幕共享者」这两个例外开视频轨。

### 5.2 用 `track.enabled` 控制，不要摘轨 / 重建连接

- mesh 的 N-1 路视频 `RtpSender` 都指向**同一条本地视频轨**，改一次 `setEnabled(bool)` **全房生效**。
- 每次 `floor-changed` / `state` / 本地 `toggleMute` / `toggleCamera` / 共享开关后，都要**重算 `videoWanted` 并落到轨的 `enabled`**（网页端 `applyMediaState()` 就是这件事）。
- Android 侧对应 `VideoTrack.setEnabled(false)`（暂停推流但保留连接）；**不要** `removeTrack`/`addTrack` 或重建 `PeerConnection`。

### 5.3 floor 是服务端权威，客户端不自封

- `floorUserId` 由服务端在 `floor` action 里裁决并广播 `floor-changed`；**每个下行帧都带 `floorUserId`**（§3.2）。
- APP 判断「我是不是 floor」= `floorUserId == 我的 userId`。收到任何帧都顺手对齐本地 floor 态并重算 §5.1，漏一帧也会被下一帧纠正。
- `floorUserId == null` 表示**无人持有发言权**，此时全员只传音频（连主持人也不开视频，除非在共享）。

### 5.4 媒体状态变更要 `state` 自报

本地 `muted` / `cameraOff` / `sharing` 一变，就发 `state` 帧（**改哪项传哪项，不改的项传 `null`/不传**）：

```jsonc
{ "type":"meeting", "data":{ "action":"state", "meetingId":"3f2a...4b5c", "muted": true } }
```

服务端写进花名册并广播 `state` 给其余人，新来者也能从 `roster` 里看到每个人的 `muted`/`cameraOff`/`sharing` 初始态。

---

## 6. 屏幕共享（**APP 原生专属能力**）——重点

### 6.1 网页端做不了，APP 反而能做

移动端浏览器**无法**整屏采集（iOS Safari 至今不支持 `getDisplayMedia`，Android Chrome 极不稳定），所以网页端直接拦掉了手机的屏幕共享。**原生 APP 是唯一能在手机上共享屏幕的入口**：

- **Android**：用 `MediaProjection`（`ScreenCapturerAndroid`）采集整屏，需先 `MediaProjectionManager.createScreenCaptureIntent()` 拿到用户授权。
- **iOS**：用 `ReplayKit`（`Broadcast Upload Extension`）。

### 6.2 采集后经 `replaceTrack` 分发给全部 peer（不要每路各采一份）

- 屏幕共享**只采一路** screen 流，然后对**每一条** peer 的视频 `RtpSender` 调 `replaceTrack(screenTrack)`（对应网页端的 `setVideoTrack`）。
- **不要**为每路 peer 各起一个 `MediaProjection`（会采出 N-1 份重复流、且 Android 通常只允许一个活动 projection）。
- 停止共享时 `replaceTrack(cameraTrack)` 换回摄像头轨（或 `null` 摘掉），并 `stop` 掉 screen 采集。

### 6.3 非 floor 也能共享（强降级的第二个例外）

即使我**不是**发言人，只要在共享，我的视频轨也要开着把屏幕画面送出去（`videoWanted` 里的 `|| sharing`）。共享与发言权互不干扰。

### 6.4 `sharing` 必须进花名册

开始 / 停止共享都要发 `state` 帧带 `sharing`：

```jsonc
{ "type":"meeting", "data":{ "action":"state", "meetingId":"3f2a...4b5c", "sharing": true } }
```

这样后进房者能从 `roster` 里知道「谁在共享」，第一帧就给共享者摆大窗；其余人收到 `state:sharing` 也知道该向谁要共享画面。

### 6.5 接收端识别共享者

收到某成员 `state` 帧 `sharing=true`（或 `roster` 里该成员 `sharing=true`）→ 把 TA 的远端流在宫格里放大 / 标「正在共享」。共享画面通常是竖屏手机上要看宽的桌面内容，接收端建议提供「横屏观看」入口（对齐 1:1 通话共享的做法）。

> 边界：会议共享是「整屏」，本期**不做**会议录制 / 转推直播（那是另立项的阶段 B）。APP 只需实现采集 + `replaceTrack` + `state:sharing` 三件事。

---

## 7. 主持人控场

> `floor` / `mute` / `kick` **只有主持人能发**（`hostUserId == 我`）。服务端也会校验，非主持人发这些 → 回 `failed:not-host`（双保险，APP 侧也应只在 `isHost` 时放开按钮）。

### 7.1 授予 / 收回发言权 `floor`

```jsonc
// 授予给某成员
{ "type":"meeting", "data":{ "action":"floor", "meetingId":"3f2a...", "floorUserId": 222 } }
// 收回（全员只传音频）
{ "type":"meeting", "data":{ "action":"floor", "meetingId":"3f2a...", "floorUserId": null } }
```

- `floorUserId` 只能授给**在场成员**或**自己**（主持人自兼发言人）或 `null`（收回）；授给不在场的人 → `failed:not-member`。
- 服务端广播 `floor-changed` 给**全员含主持人自己**，各界面同步。APP **不要本地自改** floor，一切以广播回来的为准。
- 建房时服务端已把首任 floor 定给主持人。

### 7.2 远程静音 / 解除 `mute`

```jsonc
{ "type":"meeting", "data":{ "action":"mute", "meetingId":"3f2a...", "toUserId": 333, "muted": true } }
```

- 缺 `toUserId` 或 `muted` → `error:1001`；目标不在花名册 → `failed:not-member`。
- 服务端写花名册后**广播 `state` 帧给全员，且 `fromUserId=被操作者`**。**被操作者本人也收到这帧**，其 APP 发现 `fromUserId == 我` 就**就地静音本地麦克风**并更新按钮态（对应网页端 §3.2 的 state 分支）。

### 7.3 踢人 `kick`

```jsonc
{ "type":"meeting", "data":{ "action":"kick", "meetingId":"3f2a...", "toUserId": 444 } }
```

- `toUserId` 不能为空或等于自己 → 否则 `error:1001`；不在花名册 → `failed:not-member`。
- 被踢者若正持有 floor，服务端顺手收回。
- **被踢者收到 `failed:kicked`**（不是 `member-leave`）；**其余人收到 `member-leave`（`reason=kicked`）**。APP 对被踢者要退出会议 UI 并提示「主持人已将你移出会议」。

### 7.4 主持人离开即散会

主持人发 `leave` → 服务端 `terminate`：全员收 `end:host-left`，清所有 Redis 键（含各成员忙线指针）。APP 收到 `end` 一律关闭全部 peer、停采集、退出会议 UI。

---

## 8. 端到端流程（时序）

### 8.1 发起会议（主持人）

```
1. GET  /api/meeting/config         → enabled? maxSlots? iceServers（进板块时预热）
2. 采集本地流（audio 恒开；video 会议采 720p30）
3. POST /api/meeting?title=&mediaType=video → {meetingId, meetingCode, hostUserId=我}
4. 本地 floorUserId = hostUserId（我就是首任发言人）；status=active
5. WS 上行 {type:meeting, data:{action:join, meetingId}}
6. WS 下行 roster（members 为空，因为我是第一个）→ 无人可 offer，等别人加入
7. 展示会议码 meetingCode，等人凭码 / 从列表加入
```

> 建房（步骤 3）与进房（步骤 5）分开：建房失败是 REST 错误（有明确码），进房失败走 `failed` 帧。若步骤 2 采集失败（用户拒权限），房已建但人没进 → 空花名册会被服务端 `closeRoom` 自动回收，不留占坑会议。

### 8.2 加入会议（成员，凭码 / 从列表）

```
凭码：
1. GET /api/meeting/info?code=K7M2QP → data==null? 提示「不存在或已结束」
                                     → memberCount >= maxSlots? 提示「已满」
2. 采集本地流
3. WS 上行 {action:join, meetingCode:"K7M2QP"}   （或带 meetingId）

从列表：
1. GET /api/meeting/active → 用户点某张卡片（拿到 meetingId / floorUserId / mediaType）
2. 采集本地流
3. WS 上行 {action:join, meetingId}

进房后（两条路径相同）：
4. WS 下行 failed? → gone/self-busy/full：提示并退出（还没进成）
   WS 下行 roster  → 拿到先到者名单 + floorUserId
5. 对 roster.members 里每一个人：建 peer（impolite）→ createOffer → 发 offer 帧
6. 陆续收 answer / ice → setRemote / addIceCandidate → 各路 PeerConnection connected
7. 按 floorUserId / 各成员 sharing 摆宫格；按 §5 决定自己视频轨开不开
```

### 8.3 新人进房时，老人的视角

```
WS 下行 member-join（members 只带新来那一名）
→ 为新人建 peer（polite），但不主动 offer，等新人给我发 offer
→ 收到新人的 offer → setRemote → createAnswer → 发 answer 帧 → 中继 ice → connected
```

### 8.4 会中媒体控制

```
我点静音   → audioTrack.enabled=false → WS {action:state, muted:true}
我关摄像头 → cameraOff=true → 重算 videoWanted → videoTrack.enabled=... → WS {action:state, cameraOff:true}
我被授予发言权（收 floor-changed，floorUserId=我）→ videoWanted=true → videoTrack.enabled=true
发言权被收回（floorUserId=null）→ videoWanted=false（除非我在共享）→ videoTrack.enabled=false
```

### 8.5 屏幕共享流程（APP 原生）

```
开始：MediaProjection 授权 → 采一路 screen 流 → 对每条 peer replaceTrack(screenTrack)
      → sharing=true → applyMediaState（screenTrack.enabled=true）→ WS {action:state, sharing:true}
停止：对每条 peer replaceTrack(cameraTrack 或 null) → stop screen 采集
      → sharing=false → WS {action:state, sharing:false}
系统层「停止共享」按钮 / 授权到期 → 走同一条停止回收路径
```

### 8.6 主持人控场流程

```
授予发言权 → WS {action:floor, floorUserId:222} → 全员收 floor-changed
远程静音   → WS {action:mute, toUserId:333, muted:true} → 全员收 state（333 本人就地静音）
踢人       → WS {action:kick, toUserId:444} → 444 收 failed:kicked、其余收 member-leave:kicked
```

### 8.7 离开 / 散会

```
成员离开   → WS {action:leave, reason:user-leave} → 其余人收 member-leave；房间留到走空或超时
主持人离开 → WS {action:leave, reason:host-leave} → 全员收 end:host-left → 散会
超时       → 服务端定时清扫（每 5s）→ 全员收 end:max-duration → 散会
被踢       → 收 failed:kicked → 退出会议 UI
收到任何 end / failed(kicked/gone) → 关闭全部 peer、停采集（此时才 stop 本地轨、设备指示灯灭）、status=ended
```

> 收尾铁律：**只有在整场会议结束（收到 `end` / 自己被踢 / 主动 leave）时才 stop 本地采集轨**；单路 peer 关闭时绝不能 stop 共享轨（见 §4.4）。

---

## 9. 速查大表

### 9.1 REST 端点（前缀 `/api/meeting`，均 `@SaCheckLogin`）

| 方法 | 路径 | 用途 | 关键参数 / 返回 |
|---|---|---|---|
| GET | `/config` | 拉开关 / 上限 / ICE | → `MeetingConfigVO{enabled,maxSlots,iceServers}` |
| POST | `/`（`?title=&mediaType=`） | 发起会议（建房） | query 参；→ `{meetingId,meetingCode,title,mediaType,hostUserId}` |
| GET | `/active` | 进行中列表 | → `MeetingSummary[]`（≤ 50） |
| GET | `/info?code=` | 凭码校验 | → `MeetingSummary`；不存在时 `data=null` |

### 9.2 WS 上行 action（`type=meeting`）

| action | 必填字段 | 权限 |
|---|---|---|
| `join` | `meetingId` 或 `meetingCode` | 任意登录用户 |
| `leave` | `meetingId`（可选 `reason`） | 成员 |
| `offer`/`answer` | `meetingId`,`toUserId`,`sdpType`,`sdp` | 成员 |
| `ice` | `meetingId`,`toUserId`,`candidate` | 成员 |
| `state` | `meetingId` + `muted`/`cameraOff`/`sharing`（改哪项传哪项） | 成员 |
| `floor` | `meetingId`,`floorUserId`（`null`=收回） | **仅主持人** |
| `mute` | `meetingId`,`toUserId`,`muted` | **仅主持人** |
| `kick` | `meetingId`,`toUserId` | **仅主持人** |

### 9.3 WS 下行 action（`type=meeting-signal`）

| action | 关键字段 | APP 动作 |
|---|---|---|
| `roster` | `members[]`,`floorUserId` | 对每个先到者发 offer（impolite） |
| `member-join` | `members[]`（新来一名） | 建 peer 等 offer（polite） |
| `member-leave` | `fromUserId`,`reason` | 关 peer、移花名册 |
| `floor-changed` | `floorUserId` | 重算视频轨 |
| `state` | `fromUserId`,`muted`/`cameraOff`/`sharing` | 自己→就地执行；他人→更新格子 |
| `offer`/`answer` | `fromUserId`,`sdpType`,`sdp` | setRemoteDescription |
| `ice` | `fromUserId`,`candidate` | addIceCandidate |
| `failed` | `reason` | 提示 + （部分 reason）退出 UI |
| `end` | `reason` | 关全部 peer、停采集、退出 UI |

### 9.4 `reason` 速查

| 帧 | reason | 含义 |
|---|---|---|
| `failed` | `gone` | 会议不存在 / 已散会 |
| `failed` | `self-busy` | 本人已在另一场会议 |
| `failed` | `full` | 房间已满 |
| `failed` | `forbidden` | 非成员做需成员身份的操作 |
| `failed` | `not-host` | 非主持人发控场帧 |
| `failed` | `not-member` | 控场目标不在花名册 |
| `failed` | `kicked` | 被主持人移出 |
| `end` | `host-left` | 主持人离开→散会 |
| `end` | `max-duration` | 达时长上限→散会 |
| `member-leave` | `user-leave`/`kicked`/自定义 | 成员离开原因 |

### 9.5 相关后端配置键（运维 / 联调参考，APP 不直接读）

| 配置键 | 环境变量 | 默认 | 说明 |
|---|---|---|---|
| `im.meeting.enabled` | `IM_MEETING_ENABLED` | true | 会议总开关 |
| `im.meeting.max-slots` | `IM_MEETING_MAX_SLOTS` | 9 | 人数上限，服务端硬夹 `[2,9]` |
| `im.meeting.max-duration-seconds` | `IM_MEETING_MAX_DURATION_SECONDS` | 3600 | 单场最长时长（秒），超时定时清扫下发 `end:max-duration` |
| `im.rate-limit.ws-meeting-count` / `-seconds` | — | 900 / 60 | WS 会议信令限流（帧 / 秒 / 用户） |
| `im.jwt.ticket-ttl-seconds` | — | 60 | WS 握手票据有效期 |
| `im.websocket.heartbeat-interval-seconds` / `-timeout-seconds` | — | 30 / 90 | 心跳间隔 / 超时 |

---

## 10. APP 落地自检清单

**连接与鉴权**
- [ ] 会议信令复用已有的聊天 WS 长连接；若未连，`POST /api/ws/ticket?deviceId=android:<实例id>` → `ws(s)://<host>/ws?ticket=`
- [ ] `deviceId` 与登录时上送的一致；断线重连重新取票（不复用旧票）
- [ ] 上行 `{type:"meeting",data:{action,...}}`；下行按 `type=="meeting-signal"` 路由到会议处理（与 `call-signal`/`groupcall-signal` 分开）

**进板块 / 建房**
- [ ] 进会议板块时预热 `GET /config`，`enabled=false` 隐藏入口（不要等点击才拉）
- [ ] 发起视频会议显式传 `mediaType=video`（不传会被当成 audio）
- [ ] `POST /meeting` 拿到 `meetingId`/`meetingCode` 后，主持人自己也发 WS `join` 才进 mesh

**mesh 协商**
- [ ] 收 `roster` → 对每个先到者 `createOffer`（impolite）；收 `member-join` → 只建 peer 等 offer（polite）
- [ ] offer/answer/ice 都带 `toUserId`；按 `fromUserId` 定位对应 peer
- [ ] `iceServers` 每次从 config 现取（TURN 凭据会过期）；本地流只采一次共享给 N-1 路
- [ ] 单路 `failed` 先 `restartIce`（≤ 2 次）；单路挂不断整场

**强降级**
- [ ] `videoWanted=(iAmFloor&&!cameraOff)||sharing`；用 `track.enabled` 控制，不摘轨 / 不重建连接
- [ ] 音频恒开（除非 `muted`）；floor 以服务端 `floorUserId` 为准，不自封
- [ ] 收到任何下行帧都顺手对齐 floor 并重算视频轨

**屏幕共享（APP 专属）**
- [ ] Android `MediaProjection` / iOS `ReplayKit` 采集；一路 screen 经 `replaceTrack` 分发全部 peer
- [ ] 开始 / 停止都发 `state:sharing`；非 floor 也能共享；接收端能识别共享者并放大

**控场 / 散会**
- [ ] `floor`/`mute`/`kick` 仅 `isHost` 时放开；被静音者收 `state`（`fromUserId=自己`）就地执行
- [ ] 收 `end`（host-left/max-duration）、`failed:kicked`/`gone` → 关全部 peer、停采集、退出 UI
- [ ] 只有整场结束才 stop 本地轨（单路 peer 关不 stop 共享轨）

**互斥**
- [ ] 进会议前检查 `call`/`groupcall`/`linkmic` 是否在进行（四套忙线键服务端互不相认，靠 APP 拦）

---

## 11. 联调示例

### 11.1 REST（curl）

```bash
BASE=http://localhost:8080
AUTH="satoken: <APP登录token>"

# 1) 拉配置（看 enabled / maxSlots / iceServers）
curl -s "$BASE/api/meeting/config" -H "$AUTH"

# 2) 发起一场视频会议（注意 title/mediaType 是 query 参）
curl -s -X POST "$BASE/api/meeting?title=周会&mediaType=video" -H "$AUTH"
# → 记下 data.meetingId 作为 MID、data.meetingCode 作为 CODE

# 3) 进行中列表
curl -s "$BASE/api/meeting/active" -H "$AUTH"

# 4) 凭码校验（另一端加入前）
curl -s "$BASE/api/meeting/info?code=K7M2QP" -H "$AUTH"
```

### 11.2 WS 信令序列（帧体，便于对照实现）

```jsonc
// —— 主持人：建房后把自己放进 mesh ——
↑ {"type":"meeting","data":{"action":"join","meetingId":"<MID>"}}
↓ {"type":"meeting-signal","data":{"action":"roster","meetingId":"<MID>","members":[],"floorUserId":"<我>"}}

// —— 成员 B：凭码加入 ——
↑ {"type":"meeting","data":{"action":"join","meetingCode":"<CODE>"}}
↓（给 B）{"type":"meeting-signal","data":{"action":"roster","members":[{"userId":"<主持人>"}],"floorUserId":"<主持人>"}}
↓（给主持人）{"type":"meeting-signal","data":{"action":"member-join","members":[{"userId":"<B>"}]}}
// B 是后进房者 → 对主持人发 offer；主持人等 offer
↑（B）{"type":"meeting","data":{"action":"offer","meetingId":"<MID>","toUserId":"<主持人>","sdpType":"offer","sdp":"v=0..."}}
↓（给主持人）{"type":"meeting-signal","data":{"action":"offer","fromUserId":"<B>","sdpType":"offer","sdp":"v=0..."}}
↑（主持人）{"type":"meeting","data":{"action":"answer","meetingId":"<MID>","toUserId":"<B>","sdpType":"answer","sdp":"v=0..."}}
// 双向 trickle ICE：{"action":"ice","toUserId":...,"candidate":{...}}

// —— 会中：主持人把发言权交给 B ——
↑（主持人）{"type":"meeting","data":{"action":"floor","meetingId":"<MID>","floorUserId":"<B>"}}
↓（全员）{"type":"meeting-signal","data":{"action":"floor-changed","meetingId":"<MID>","floorUserId":"<B>"}}

// —— 主持人远程静音 B ——
↑（主持人）{"type":"meeting","data":{"action":"mute","meetingId":"<MID>","toUserId":"<B>","muted":true}}
↓（全员含 B）{"type":"meeting-signal","data":{"action":"state","fromUserId":"<B>","muted":true}}  // B 收到后就地静音

// —— 主持人离开 → 散会 ——
↑（主持人）{"type":"meeting","data":{"action":"leave","meetingId":"<MID>","reason":"host-leave"}}
↓（全员）{"type":"meeting-signal","data":{"action":"end","meetingId":"<MID>","reason":"host-left"}}
```

> 提示：WS 握手可用 `wscat -c "ws://localhost:8080/ws?ticket=<ticket>"` 手连验证帧收发；ticket 先用 §11.1 的 curl 换（需已登录的 satoken）。
