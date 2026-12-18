# IM 系统 · ICE restart 与弱网码率自适应测试文档

> 版本：Unreleased（本轮功能专项验收）　编写日期：2026-12-17　轮次：功能专项
> 适用范围：PC 网页浏览器 / Electron 桌面 / Android APK / 手机浏览器（HTTPS）
> 覆盖功能：① ICE restart（1v1 通话 / 群通话 / 多人会议）② 弱网码率自适应（同三场景）
> 通信拓扑：一对一（1v1）、多对多（群通话 mesh ≤6 / 会议 mesh ≤9）
> 后端改动：**无**（信令复用既有 `offer/answer/ice` 中继，后端 0 改动、无需重启）

---

## 0. 本轮改动摘要与验收口径

### 0.1 改了什么

| 功能 | 旧行为 | 新行为 |
|---|---|---|
| ICE restart（1v1） | `failed` 后给 5s 重连窗口，未救回**直接 hangup** | `failed` → 主动 `restartIce()`（1/2）→ 5s 观察 → 仍 failed → 再 restart（2/2）→ 5s 观察 → 仍 failed 才 hangup |
| ICE restart（群通话/会议） | 单路 `failed` 直接标该格为「连不上」，需用户手动重拨 | 单路 `failed` → 该路独立 `restartIce()`（1/2）→ 5s 观察 → 仍 failed → 再 restart（2/2）→ 上限用完才标该格 failed，其余 N-2 路不受影响 |
| 弱网码率自适应 | 无，视频恒按 720p30 / ~1.2Mbps 发送 | 每 2s 采 `getStats()`，弱网信号（fps<15 或 `qualityLimitationReason==='bandwidth'` 或 `availableOutgoingBitrate` < 当前档位 × 0.6）连续 3 次 → 降一档；良好信号连续 5 次 → 升一档。4 档预设：高清 1200k/1x/30fps、标清 600k/1.5x/24fps、流畅 300k/2x/15fps、极弱网 150k/3x/10fps |

### 0.2 涉及文件

- `im-ui/src/utils/webrtc.js` — 新增 `restartIce()` / `getVideoSender()` / `restartCount` getter；`handleDescription` 加 perfect-negotiation（polite/impolite）分支；`createCallPeer` 新增 `polite` 参数
- `im-ui/src/utils/bandwidthAdapt.js` — **新建**，导出 `createBandwidthAdapt(engine, options)` / `LEVELS` / `describeLevel(level)`
- `im-ui/src/stores/call.js` — `onConnectionState` 里 `failed` 走 `handleIceFailed()`；`connected` 走 `startBandwidthAdapt()`；新增 `qualityLevel` ref
- `im-ui/src/stores/groupcall.js` — 每路 peer 独立 `handlePeerFailed(uid)` / `startPeerAdapt(uid)`；新增 `peerQuality` shallowRef
- `im-ui/src/stores/meeting.js` — 同 groupcall 结构；`ensurePeer(uid, polite)` 加 polite 参数
- **后端 0 改动**：`CallSignalingService.handleRelay` / `GroupCallSignalingService` / `MeetingSignalingService` 已经能透传 `offer/answer/ice`，ICE restart 复用同一条中继链路

### 0.3 验收口径

- **P0 冒烟必过**：三个场景各自的「网络切换后自动恢复」用例全绿；
- **P1 主流程**：弱网降档与恢复升档能观察到；
- **P2 边界**：撞车（两端同时 restart）、上限用完、纯语音、纯音频会议等边缘场景不崩；
- **构建门槛**：`im-ui` 目录 `npm run build` EXIT=0（本轮实测 24.59s，已通过）。

---

## 1. 测试环境与前置准备

### 1.1 服务端就绪

沿用 [`手动测试文档.md` §1.1](./手动测试文档.md) 的检查表。本轮**不涉及后端改动**，无需重启后端进程；只需前端 `npm run build` 后覆盖 `im-ui/dist` 或 `npm run dev` 起本地开发服务器。

### 1.2 客户端与账号

| 项 | 要求 |
|---|---|
| 浏览器 | Chrome / Edge 最新版（Safari 与 Firefox 作跨浏览器一致性抽测） |
| 手机浏览器 | **必须 HTTPS**（自签证书装根 CA，见 `手动测试文档.md` §1.1 注），非安全上下文下 `getUserMedia` 被禁、通话直接失败 |
| Electron 桌面 | 内置 Chromium，与 PC 网页同口径 |
| 账号 | A（主测，admin userId=1000）、B（对端）、C~I（群通话 6 人 / 会议 9 人凑数用） |

> ⚠️ **不要**用 `npm run dev:lan`（http）做通话测试：非安全上下文下浏览器不暴露 `navigator.mediaDevices`，通话秒关（见记忆「非安全上下文下手机接听WebRTC通话秒关」）。

### 1.3 弱网模拟工具（任选其一）

| 工具 | 平台 | 用法 |
|---|---|---|
| Chrome DevTools → Network → Custom throttling | 全平台 | 自定义下行/上行/RTT，例：上行 300kbps、RTT 300ms 模拟弱网 |
| clumsy | Windows | 勾选 Lag / Drop / Throttle，可精确到 IP:端口过滤 |
| tc + netem | Linux | `tc qdisc add dev eth0 root netem delay 300ms loss 5% rate 300kbit` |
| Network Link Conditioner | macOS / iOS | 系统偏好设置里选「3G」「Very Bad Network」等预设 |
| 物理拔网线 / 关 WiFi 切 4G | 全平台 | 最真实的 IP 变化场景，ICE restart 的主战场 |

### 1.4 观察点（怎么知道功能生效了）

| 观察项 | 位置 | 期望 |
|---|---|---|
| hint 文案 | 通话浮层顶部提示条 | ICE restart 时显示「网络变化，正在重连（1/2）…」；降档时显示「弱网降级：标清（600kbps·480p·24fps）」 |
| console 日志 | DevTools Console | `[call] pc connectionState failed` → `[call] restartIce 1 ok= true` → `[call] pc connectionState connected` |
| `qualityLevel`（1v1） | Vue DevTools → call store | 降档后从「高清（1200kbps·720p·30fps）」变到「标清/流畅/极弱网」 |
| `peerQuality`（群通话/会议） | Vue DevTools → groupcall/meeting store | uid → 档位描述的映射 |
| sender 实际参数 | Console 手动跑 `pc.getSenders().find(s=>s.track?.kind==='video').getParameters().encodings[0]` | `maxBitrate` / `scaleResolutionDownBy` / `maxFramerate` 与档位表对齐 |
| `peerStates[uid]` | Vue DevTools | `restarting` 是新增的中间态，表示正在 restart |

---

## 2. P0 冒烟（先跑这 6 条，全绿才继续）

| 编号 | 冒烟点 | 操作 | 预期 | 实测 |
|---|---|---|---|---|
| SMOKE-R1 | 1v1 视频通话建立 | A 拨视频给 B，B 接听 | 双向有像、`qualityLevel='高清（1200kbps·720p·30fps）'` | □ |
| SMOKE-R2 | 1v1 WiFi→4G 切换自动恢复 | A 用笔记本 WiFi 与 B 通话中，A 关 WiFi 切手机热点 | 5-10s 内画面恢复，hint 曾显示「网络变化，正在重连（1/2）…」，最终显示「已重连（共 1 次）」，**不挂断** | □ |
| SMOKE-R3 | 1v1 弱网降档 | Chrome DevTools 上行限到 300kbps | 6-10s 内 `qualityLevel` 从高清降到流畅/极弱网，画面变糊但**不断** | □ |
| SMOKE-R4 | 群通话单路 restart | 6 人群通话中，A 关 WiFi 切 4G | A 的 5 路 peer 各自 restart，B~F 看到 A 的宫格短暂显示「重连中」后恢复，**其余 4 人之间不受影响** | □ |
| SMOKE-R5 | 会议 floor 弱网降档 | 9 人会议，主持人给 A floor，A 上行限到 300kbps | A 的 `peerQuality[uid_B]` 降到流畅，B~I 看到 A 的画面变糊但**不断**，其余非 floor 成员 `peerQuality` 保持高清（track.enabled=false 时暂停采样） | □ |
| SMOKE-R6 | 网络恢复后升档 | 承接 R3/R5，取消 DevTools 限速 | 10-15s 内 `qualityLevel` 逐级升回高清（升档比降档慢，需连续 5 次良好采样，防抖动） | □ |

---

## 3. ICE restart 详细用例

### 3.1 1v1 通话（CallSignalingService，polite=被叫 / impolite=主叫）

| 编号 | 场景 | 操作 | 预期 | 优先级 | 实测 |
|---|---|---|---|---|---|
| IR-1v1-01 | WiFi→4G 切换（主叫侧） | A（主叫）用 WiFi 与 B 通话中，A 关 WiFi 切手机 4G | A 端 pc 进 `disconnected` → `failed`，hint 显示「网络变化，正在重连（1/2）…」；5-10s 内恢复 `connected`，hint 变「已重连（共 1 次）」；B 端几乎无感（最多画面卡 1-2s） | P0 | □ |
| IR-1v1-02 | WiFi→4G 切换（被叫侧） | 同上，切换方为 B（被叫） | B 端 restart，A 端被动接受 rollback；恢复后 A 端 hint 也可能显示「已重连」 | P0 | □ |
| IR-1v1-03 | 拔网线（有线→WiFi） | A 用有线网通话中，拔网线让系统自动切 WiFi | 同 IR-1v1-01，IP 变化触发 restart | P1 | □ |
| IR-1v1-04 | 路由器重启 | 通话中重启路由器（约 30-60s 断网） | 第 1 次 restart 大概率失败（网络还没恢复），第 2 次 restart 时网络恢复 → 成功；若两次都失败则 hangup 并 toast「通话已重连 2 次仍无法恢复」+ 诊断 | P1 | □ |
| IR-1v1-05 | 双端同时切换（撞车） | A、B 同时关 WiFi 切 4G | 两端都发 restart offer，polite/impolite 收敛：A（主叫 impolite）坚持自己的 offer，B（被叫 polite）rollback 接受；最终恢复，console 可能有 `[webrtc] rollback 失败` 警告但不影响恢复 | P2 | □ |
| IR-1v1-06 | 上限用完仍失败 | A 通话中拔网线且**不插回**（永久断网） | 第 1 次 restart 失败 → 第 2 次 restart 失败 → hangup，toast「通话已重连 2 次仍无法恢复，已挂断。本端候选 X · 对端候选 Y · 状态 …」 | P1 | □ |
| IR-1v1-07 | 纯语音通话 restart | A 拨语音给 B，通话中切网 | 同 IR-1v1-01，但**不启动码率自适应**（mediaType='audio'）；`qualityLevel` 恒为空串 | P1 | □ |
| IR-1v1-08 | restart 期间挂断 | A 切网触发 restart 过程中，B 主动 hangup | A 端收到 hangup 信令立即 teardown，`failTimer` 被 clear，不会再触发第 2 次 restart | P2 | □ |
| IR-1v1-09 | disconnected 自愈 | A 端网络短暂抖动（<5s） | pc 进 `disconnected` → hint 显示「网络拖动，正在恢复…」→ 浏览器自己恢复到 `connected`，**不触发 restart**（restart 只在 failed 时启动） | P2 | □ |
| IR-1v1-10 | 屏幕共享中 restart | A 与 B 视频通话中 A 开启屏幕共享，然后 A 切网 | restart 后屏幕共享轨保持不变（sender.replaceTrack 不受 restart 影响），B 端恢复后仍看到 A 的共享画面 | P1 | □ |

### 3.2 群通话（GroupCallSignalingService，mesh ≤6，polite=先到者 / impolite=后进房者）

| 编号 | 场景 | 操作 | 预期 | 优先级 | 实测 |
|---|---|---|---|---|---|
| IR-gc-01 | 单路 restart 不影响其余 | 6 人群通话，A 切网 | A 的 5 路 peer 各自独立 restart；B~F 之间**互不影响**（mesh 隔离性），B~F 看到 A 的宫格短暂显示「重连中」后恢复 | P0 | □ |
| IR-gc-02 | 后进房者 restart | A、B、C 已在房，D 后进房（D 是 impolite），D 切网 | D 对 A/B/C 三路各自 restart，D 坚持自己的 offer；A/B/C（polite）rollback 接受 | P1 | □ |
| IR-gc-03 | 先到者 restart | A、B、C 已在房，D 后进房，A 切网 | A 对 B/C/D 三路各自 restart；A 是先到者（对 D 而言 polite），对 B/C 也是先到者（polite）；D（后进房 impolite）坚持自己的 offer，A rollback | P1 | □ |
| IR-gc-04 | 单路上限用完 | A 与 B 之间链路永久断（其余人正常） | A 的 `peerStates[B]` 经 `restarting` → `failed`；hint 显示「与部分成员连接失败（已重连 2 次）…」；A 与 C/D/E/F 仍正常通话 | P1 | □ |
| IR-gc-05 | 多人同时切网 | A、B 同时切网（C~F 正常） | A 与 B 之间的链路两端都 restart，撞车靠 polite 收敛；A/B 与 C~F 各自独立 restart | P2 | □ |
| IR-gc-06 | 纯语音群通话 | 6 人语音群通话，A 切网 | restart 正常，**不启动码率自适应**（mediaType='audio'） | P1 | □ |
| IR-gc-07 | 中途加入者遇到 restart | A、B、C 在房，A 切网中，D 此时点「加入」 | D 进房后对 A 发 offer，A 端在 restart 中可能撞车；靠 polite 收敛（D 是后进房 impolite，A 是先到者 polite） | P2 | □ |

### 3.3 多人会议（MeetingSignalingService，mesh ≤9，floor 强降级）

| 编号 | 场景 | 操作 | 预期 | 优先级 | 实测 |
|---|---|---|---|---|---|
| IR-mt-01 | floor 切网 | 9 人会议，主持人给 A floor，A 切网 | A 的 8 路 peer 各自 restart；B~I 看到 A 的画面短暂卡住后恢复，**floor 不丢**（服务端权威状态不因 restart 改变） | P0 | □ |
| IR-mt-02 | 非 floor 切网 | A 非 floor（只传音频），A 切网 | A 的 8 路 peer restart；因为 A 的视频轨 enabled=false，B~I 几乎无感（只听到 A 的音频短暂中断） | P1 | □ |
| IR-mt-03 | 主持人切网 | 主持人 A 切网 | 同 IR-mt-01；**会议不散**（host 短暂断连不触发 end，服务端靠 TTL 与心跳判定） | P1 | □ |
| IR-mt-04 | 屏幕共享中切网 | A 正在屏幕共享，A 切网 | restart 后 screen 轨保持（setVideoTrack 不受 restart 影响），B~I 恢复后仍看到 A 的共享画面 | P1 | □ |
| IR-mt-05 | 上限用完单路 failed | A 与 B 之间链路永久断 | A 的 `peerStates[B]` 经 `restarting` → `failed`；A 仍能看到/听到 C~I，B 那格显示「连不上」；会议继续 | P1 | □ |
| IR-mt-06 | 纯音频会议 | mediaType='audio' 的会议，A 切网 | restart 正常，**不启动码率自适应** | P1 | □ |
| IR-mt-07 | 9 人满员多路同时 restart | 9 人会议，A、B、C 同时切网 | 三人各自对 8 路 restart，撞车靠 polite 收敛；D~I 之间不受影响；CPU 观察：9 人 × 8 路 = 72 路 peer，每路 2s 一次 getStats，总采样频率 36Hz，Chromium 单进程可承受 | P2 | □ |

---

## 4. 弱网码率自适应详细用例

### 4.1 通用判据（适用三个场景）

| 信号 | 阈值 | 动作 |
|---|---|---|
| 弱网 | 连续 3 次采样满足任一：fps<15 / `qualityLimitationReason==='bandwidth'` / `availableOutgoingBitrate` < 当前档位 maxBitrate × 0.6 | 降一档 |
| 良好 | 连续 5 次采样满足全部：fps>=24 / `qualityLimitationReason` 为 'none' 或 'cpu' / `availableOutgoingBitrate` 不低于当前档位 × 0.6 | 升一档 |
| 中性 | 既非弱网也非良好 | 两个 streak 清零，档位不动 |

### 4.2 1v1 通话

| 编号 | 场景 | 操作 | 预期 | 优先级 | 实测 |
|---|---|---|---|---|---|
| BA-1v1-01 | 高清→标清 | 通话建立后 DevTools 上行限到 800kbps | 6-10s 内 `qualityLevel` 从「高清」变「标清（600kbps·480p·24fps）」，hint 显示「弱网降级：标清…」 | P0 | □ |
| BA-1v1-02 | 标清→流畅 | 承接 01，上行进一步限到 400kbps | 再 6-10s 降到「流畅（300kbps·360p·15fps）」 | P1 | □ |
| BA-1v1-03 | 流畅→极弱网 | 承接 02，上行限到 150kbps | 再 6-10s 降到「极弱网（150kbps·240p·10fps）」，画面明显糊但**不断** | P1 | □ |
| BA-1v1-04 | 逐级升回 | 承接 03，取消限速 | 10-15s 内逐级升回：极弱网→流畅→标清→高清（每级需连续 5 次良好采样，约 10s） | P0 | □ |
| BA-1v1-05 | 纯语音不启动 | A 拨语音给 B | `qualityLevel` 恒为空串，console 无 bandwidthAdapt 采样日志 | P1 | □ |
| BA-1v1-06 | 视频轨关闭时暂停采样 | 视频通话中 A 点「关摄像头」（track.enabled=false） | bandwidthAdapt 采样暂停（streak 清零），`qualityLevel` 保持关摄像头前的档位；重新开摄像头后采样恢复 | P2 | □ |
| BA-1v1-07 | 屏幕共享时降档 | 视频通话中 A 开屏幕共享，DevTools 限速 | 屏幕共享轨也参与降档（sender 是同一条，replaceTrack 后 setParameters 仍生效）；共享画面变糊但不断 | P2 | □ |

### 4.3 群通话

| 编号 | 场景 | 操作 | 预期 | 优先级 | 实测 |
|---|---|---|---|---|---|
| BA-gc-01 | 逐格独立降档 | 6 人视频群通话，A 对 B 的链路上行限到 300kbps（对 C~F 不限） | A 的 `peerQuality[B]` 降到流畅，`peerQuality[C..F]` 保持高清；**每路独立采样独立降档** | P0 | □ |
| BA-gc-02 | 全员弱网 | 6 人都在弱网下 | 每人的 5 路 peer 各自降档，`peerQuality` 全部档位可能不同（取决于每路链路的实际质量） | P1 | □ |
| BA-gc-03 | 纯语音群通话 | mediaType='audio' | **不启动**任何 adapt 实例，`peerQuality` 恒为空对象 | P1 | □ |
| BA-gc-04 | 关摄像头时暂停 | A 关摄像头（共享轨 enabled=false） | A 的 5 路 adapt 全部暂停采样，`peerQuality[A→*]` 保持关摄像头前的档位 | P2 | □ |

### 4.4 多人会议（floor 强降级交互）

| 编号 | 场景 | 操作 | 预期 | 优先级 | 实测 |
|---|---|---|---|---|---|
| BA-mt-01 | 非 floor 不降档 | 9 人视频会议，A 非 floor（track.enabled=false），A 上行弱网 | A 的 `peerQuality[*]` 全部保持「高清」，**不误降**（bandwidthAdapt.sampleOnce 卡 sender.track.enabled） | P0 | □ |
| BA-mt-02 | 成为 floor 后降档 | 承接 01，主持人给 A floor（track.enabled=true） | A 的 adapt 恢复采样，若链路仍弱则 6-10s 内降档 | P0 | □ |
| BA-mt-03 | floor 交回后暂停 | A 是 floor 且已降到流畅，主持人收回 floor | A 的 track.enabled=false，adapt 暂停，`peerQuality` 保持在流畅（不清零，避免下次成 floor 时又从高清开始降） | P1 | □ |
| BA-mt-04 | 屏幕共享者降档 | A 非 floor 但开启屏幕共享（sharing=true → videoWanted=true → track.enabled=true） | A 的 adapt 采样有效，共享画面弱网时降档 | P1 | □ |
| BA-mt-05 | 纯音频会议 | mediaType='audio' | **不启动**任何 adapt 实例 | P1 | □ |
| BA-mt-06 | 9 人满员 CPU 观察 | 9 人视频会议全员 floor 轮换 | 每人 8 路 adapt × 2s/次 = 4Hz/人，9 人总 36Hz getStats；任务管理器观察 Chromium 渲染进程 CPU 占用，应 < 5%（待实测） | P2 | □ |

---

## 5. 跨浏览器 / 跨端一致性

| 编号 | 端 | 场景 | 预期 | 优先级 | 实测 |
|---|---|---|---|---|---|
| XB-01 | PC Chrome | IR-1v1-01 + BA-1v1-01 | 基线通过 | P0 | □ |
| XB-02 | PC Edge | 同上 | 与 Chrome 一致（同 Chromium 内核） | P1 | □ |
| XB-03 | PC Firefox | IR-1v1-01 | Firefox 支持 `pc.restartIce()` 与 `setParameters`，行为一致；`qualityLimitationReason` 字段可能略有差异 | P2 | □ |
| XB-04 | macOS Safari | IR-1v1-01 + BA-1v1-01 | Safari 14+ 支持 `restartIce()`；`setParameters` 在 encodings 为空数组时可能拒绝，bandwidthAdapt 已做「跳过本轮」处理 | P2 | □ |
| XB-05 | Electron 桌面 | IR-1v1-01 + BA-1v1-01 | 与 PC Chrome 一致（同 Chromium） | P0 | □ |
| XB-06 | Android APK（Capacitor） | IR-1v1-01 | WebView 内核版本决定行为；Chrome WebView 90+ 应一致 | P1 | □ |
| XB-07 | iOS Safari | IR-1v1-01 | iOS 15+ 支持 restartIce；注意 iOS 对 `getStats` 的 `availableOutgoingBitrate` 可能不给，bandwidthAdapt 已做「拿到才当判据」处理 | P2 | □ |
| XB-08 | 手机浏览器（HTTPS） | IR-1v1-01 + BA-1v1-01 | 与 Android APK 同口径，必须 HTTPS | P1 | □ |

---

## 6. 端端互通矩阵（本轮新增功能）

> 每格验证「一端切网 / 弱网 → 另一端能感知到 restart 或降档，且链路不断」。

### 6.1 ICE restart 互通

| 切换端↓ 对端→ | PC 网页 | Electron | Android APK | 手机浏览器(HTTPS) |
|---|---|---|---|---|
| PC 网页 | — | □ | □ | □ |
| Electron | □ | — | □ | □ |
| Android APK | □ | □ | — | □ |
| 手机浏览器(HTTPS) | □ | □ | □ | — |

### 6.2 弱网降档互通

| 弱网端↓ 对端→ | PC 网页 | Electron | Android APK | 手机浏览器(HTTPS) |
|---|---|---|---|---|
| PC 网页 | — | □ | □ | □ |
| Electron | □ | — | □ | □ |
| Android APK | □ | □ | — | □ |
| 手机浏览器(HTTPS) | □ | □ | □ | — |

---

## 7. 边界与已知问题

| 编号 | 场景 | 现状 | 备注 |
|---|---|---|---|
| EDGE-01 | Safari `setParameters` 在 encodings 为空时抛错 | bandwidthAdapt 已做「跳过本轮」处理，下次采样再试 | 不会崩，只是首档降级可能延迟 2s |
| EDGE-02 | 双端同时 restart 撞车 | perfect-negotiation 收敛（polite rollback / impolite 坚持） | console 可能出现 `[webrtc] rollback 失败` 警告，不影响恢复 |
| EDGE-03 | restart 上限用完仍失败 | 1v1 主动 hangup + toast 诊断；群通话/会议只标该格 failed，不影响其余 | 与旧行为一致，只是多了 2 次挽救机会 |
| EDGE-04 | 纯语音 / 纯音频会议 | 不启动码率自适应（mediaType!=='video' 直接 return） | 省 setInterval，音频 Opus 40kbps 不参与降级 |
| EDGE-05 | 视频轨关闭（关摄像头 / 非 floor） | bandwidthAdapt 卡 sender.track.enabled 暂停采样 | 避免 fps=0 误判为弱网一路降到最低档 |
| EDGE-06 | 9 人会议 CPU 占用 | 每人 8 路 × 2s/次 getStats，总 36Hz；Chromium 单进程可承受 | 待真机实测，若 CPU > 10% 可调 intervalMs 到 3000 |
| EDGE-07 | `availableOutgoingBitrate` 部分浏览器不给 | bandwidthAdapt 已做「拿到才当判据」，靠 fps + qualityLimitationReason 兜底 | Safari / 老版 Firefox 常见 |
| EDGE-08 | ICE restart 期间用户主动挂断 | teardown 清 failTimer，不会再触发第 2 次 restart | 已处理 |
| EDGE-09 | 连麦（linkmic）场景 | **本轮未接入**，连麦是星型合成（主播+嘉宾），嘉宾之间不直连，ICE restart 价值有限 | 待后续评估 |
| EDGE-10 | UI 层未消费 `qualityLevel` / `peerQuality` | store 已暴露 ref，但 CallOverlay / GroupCallTile / MeetingStage 尚未在画面上显示档位标签 | hint 文案已能提示降档；逐格档位标签属可选增强，本轮不做 |

---

## 8. 回归清单（本轮不能破坏的既有功能）

| 编号 | 功能 | 验证点 | 实测 |
|---|---|---|---|
| REG-01 | 1v1 通话建立/挂断 | 与改动前一致，无新增 toast 或卡顿 | □ |
| REG-02 | 静音 / 关摄像头 | track.enabled 切换正常，不影响码率自适应（关闭时暂停采样） | □ |
| REG-03 | 屏幕共享 | setScreenShare / setVideoTrack 正常，restart 后共享轨保持 | □ |
| REG-04 | 通话录制 | callRecorder 不受影响（录制取的是 localStream / remoteStream，与 sender 参数无关） | □ |
| REG-05 | 群通话花名册 / 邀请 / 退出 | 与改动前一致 | □ |
| REG-06 | 会议 floor 授予 / 收回 / 主持人控场 | 与改动前一致，floor 变更触发 applyMediaState 后 adapt 采样状态正确切换 | □ |
| REG-07 | 会议屏幕共享 | 与改动前一致 | □ |
| REG-08 | 忙线互斥（call/groupcall/linkmic/meeting） | 与改动前一致 | □ |
| REG-09 | 通话记录消息（MsgType.CALL） | 与改动前一致，ICE restart 不产生额外记录消息 | □ |
| REG-10 | 后端信令中继 | `CallSignalingService.handleRelay` 透传 offer/answer/ice 正常，**无需重启后端** | □ |

---

## 9. 缺陷记录表（FAIL 用例登记）

| 缺陷号 | 用例编号 | 端 | 严重级(S1~S4) | 现象 | 复现步骤 | 期望 | 状态 | 负责人 |
|---|---|---|---|---|---|---|---|---|
| BUG-R01 | | | | | | | 待处理 | |
| BUG-R02 | | | | | | | | |

---

## 10. 签核

| 角色 | 结论（通过 / 有条件通过 / 不通过） | 签字 | 日期 |
|---|---|---|---|
| 测试负责人 | | | |
| 产品 | | | |
| 开发 | | | |

> 发布门槛建议：**§2 P0 冒烟 6 条全绿 + §3/§4 各场景 P0 用例全绿 + §8 回归无 S1/S2 缺陷**方可合入主线；
> §7 已知问题与 EDGE-10（UI 未消费档位）需在发布说明中列明。

---

## 附录 A：手动观察 sender 参数的 Console 片段

```javascript
// 在通话浮层打开时，DevTools Console 里跑：
const pc = window.__IM_DEBUG_PC__ // 若未暴露，可从 Vue DevTools 里拿 engine.peerConnection
const sender = pc.getSenders().find(s => s.track && s.track.kind === 'video')
console.table(sender.getParameters().encodings)
// 期望看到 maxBitrate / scaleResolutionDownBy / maxFramerate 三列，与 LEVELS 表对齐
```

> 注：本轮未在 store 里暴露 `window.__IM_DEBUG_PC__`，观察 sender 参数需通过 Vue DevTools
> 进入 call/groupcall/meeting store → 找 `engine` 或 `peers[uid]` → `.peerConnection`。
> 若后续需要更便捷的调试入口，可在 store 里加一行 `if (import.meta.env.DEV) window.__IM_DEBUG_PC__ = pc`。

## 附录 B：弱网模拟的 Chrome DevTools 自定义档位

| 档位名 | 下行 | 上行 | RTT | 对应 bandwidthAdapt 档位 |
|---|---|---|---|---|
| Good-3G | 1.5Mbps | 750kbps | 100ms | 高清→标清 边界 |
| Regular-4G | 4Mbps | 3Mbps | 60ms | 高清（不降档） |
| Weak-Up | 4Mbps | **300kbps** | 200ms | 流畅 |
| Very-Weak | 1Mbps | **150kbps** | 400ms | 极弱网 |

> 上行是关键：bandwidthAdapt 判据主要看出行（outbound-rtp），下行限速对发送端影响小。
> Custom throttling 里**只调上行**即可触发降档，下行保持宽松避免影响接收侧体验。
