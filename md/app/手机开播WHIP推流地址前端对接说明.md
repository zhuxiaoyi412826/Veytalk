# 手机开播 WHIP 推流地址 · 前端对接修改说明

> 面向 `im-android` 手机开播（摄像头推流）功能。媒体服务器已由 SRS 更换为 **MediaMTX**，推流地址的取用方式相应变化。本文件说明**改什么、怎么改、以及为什么**。

## 一、现象

手机点「开播」后推流失败，日志：

```
[LIVE] 选用推流地址（WHIP）url=http://10.84.51.197:8889/live/{roomId}_{streamKey}/whip/?app=live&stream=...&token=...
[LIVE] WHIP 信令响应 http=404 bytes=18
[LIVE] ! WHIP 推流失败：WHIP 信令失败 HTTP 404：404 page not found
```

## 二、根因

后端 `POST /live/room/start` 的响应里**已经返回了完整、可直接使用的 `whipUrl`**（真实 roomId、streamKey 都已代入）：

```json
{
  "roomId": "2126973265509388289",
  "streamKey": "knJkEoxQgc92xX2NOyr0JEjy",
  "whipUrl": "http://10.84.51.197:8889/live/2126973265509388289_knJkEoxQgc92xX2NOyr0JEjy/whip",
  "playUrl": "/hls/live/2126973265509388289_knJkEoxQgc92xX2NOyr0JEjy/index.m3u8?expire=...&sign=...",
  "heartbeat": 15
}
```

但 App **没有使用这个 `whipUrl`**，而是沿用了 SRS 时代的模板自行拼接，拼出来的地址有三处错误：

```
http://10.84.51.197:8889/live/{roomId}_{streamKey}/whip/?app=live&stream=...&token=...
                              └─────┬─────┘        └┬┘ └──────────┬──────────┘
                        ①占位符没替换成真实值      ③多了斜杠   ②残留 SRS 的 query
```

1. **`{roomId}_{streamKey}` 是字面量**，没代入真实值 → MediaMTX 上不存在该路径；
2. **残留 `?app=live&stream=...&token=...`** → 这是 SRS 的查询串写法，MediaMTX 不识别；
3. **`/whip` 后多了 `/`**。

`404 page not found` 是 MediaMTX 对未知路径的原生返回。

## 三、正确格式，以及为什么

MediaMTX 的 WHIP 只认**路径式**端点：

```
http://{IP}:8889/{path}/whip        // path = live/{roomId}_{streamKey}
```

即后端下发的：`http://{IP}:8889/live/{roomId}_{streamKey}/whip`

**为什么和以前不一样**：SRS 的 WHIP 走 `?app=live&stream=xxx` 这种查询参数；MediaMTX 把每一路流建模成一个「路径（path）」，WHIP 端点是 `/{path}/whip`，流身份体现在**URL 路径**里而非查询串。所以凡是 `?app=`、`?token=`、`?stream=` 这类 SRS 查询参数，在 MediaMTX 上都会导致路由不到 → 404。

## 四、前端必须改的逻辑

1. **直接用后端返回的 `whipUrl` 字段**作为 WHIP 的 POST 目标，**不在前端自行拼模板**。
2. **删除所有 SRS 风格拼接代码**：`"/?app=live&stream=" + ... + "&token=" + ...`、写死的 `/live/v1/whip/` 等一律去掉。
3. **不写死地址**：`roomId`、`streamKey` 每场直播都由后端重新生成、每场都变，必须每次开播从 `start` 响应现取 `whipUrl`。
4. **`whipUrl` 为空时直接报错**，提示「后端未下发推流地址」，**严禁回退去拼 SRS 串**（那样必然 404，反而掩盖真实原因）。

### 参考实现（Kotlin，按你们代码结构调整）

```kotlin
// 1) 解析开播响应
val obj = JSONObject(startResponse)
val whipUrl = obj.optString("whipUrl", "")   // 后端已代入真实 roomId/streamKey、无 query

// 2) 校验：拿不到就报错，绝不回退拼 SRS 串
if (whipUrl.isBlank()) {
    error("后端未下发推流地址（whipUrl 为空），请确认后端已开启手机开播")
}

// 3) WHIP 信令：直接对 whipUrl POST 本地 offer SDP，成功应返回 201
val req = Request.Builder()
    .url(whipUrl)                                             // 原样使用，不追加任何 query
    .post(offerSdp.toRequestBody("application/sdp".toMediaType()))
    .build()
```

## 五、鉴权与 token（前端无需处理）

推流鉴权由 **MediaMTX ↔ 后端内部回调**完成（MediaMTX 每次 publish 前 POST 后端 `/api/live/mtx/auth` 校验路径与密钥）。**App 侧不需要在 URL 里带 `token`，也不需要加 `Authorization` 请求头**，只要用后端下发的 `whipUrl` 原样推即可。

## 六、地址里的两个值是什么（帮助理解，前端无需自己拼）

| 占位符 | 含义 | 谁生成 | 是否每场变化 |
|---|---|---|---|
| `roomId` | 房间号（雪花 ID） | 后端开播时创建 | 是，每场不同 |
| `streamKey` | 24 位随机推流密钥 | 后端每次开播生成 | 是，每场重新生成 |

两者都随 `start` 响应返回，且**已被后端拼进 `whipUrl`**。前端只管用 `whipUrl`，不必关心它们如何变化。

## 七、为什么以后前端不用再手动拼接

改对之后，流程固定为：

```
开播 → 调 /live/room/start → 取响应里的 whipUrl → 直接对它发 WHIP POST
```

- 换一场直播：后端返回新的 `whipUrl`，前端代码不动；
- 服务器换 IP / 换密钥 / 换端口：全部在后端配置（`im.live.mtx-*`）与 MediaMTX 侧维护，**前端 APK 无需重新编译**；
- 前端唯一要做的，就是「后端给什么 `whipUrl`，就推什么」。

## 八、验收标准（改完后日志应满足）

1. 「选用推流地址」打印的是后端返回的**完整 whipUrl**（含真实 `roomId_streamKey`，**无 `{}`、无 `?app=`、无结尾斜杠**），例如：
   `http://10.84.51.197:8889/live/2126973265509388289_knJkEoxQgc92xX2NOyr0JEjy/whip`
2. WHIP 信令响应由 `404` 变为 **`201`**（推流会话建立），`ICE gathering=COMPLETE` 后连接保持、不秒断。
3. 若变为 `401`：说明地址格式已正确、也已到达 MediaMTX 并触发鉴权，只是该房间未通过校验（多为已结束或后端密钥不一致），此时把日志发后端排查，**不再是前端拼 URL 的问题**。

## 九、视频编码必须选 H.264（否则观众黑屏）

MediaMTX 收到 WHIP 推流后**不转码**，直接将协商到的轨道转封装成 HLS。
而 **MediaMTX 的 HLS 封装器不支持 VP8 视频轨**（其文档明确支持的 HLS 视频编码只有 H.264/H.265/VP9/AV1），
协商到 VP8 时 HLS 主清单里不会出现 video 变体，只有 `CODECS="opus"` 的音频轨——
观众房间状态显示「直播中」，点进去**画面全黑**，因为媒体面根本没有产出视频 HLS。

Android WebRTC 的 `PeerConnection.createOffer()` 默认 codec 列表以 **VP8 优先**。
App 侧必须在 `createOffer()` 之前调用 `setCodecPreferences`，将视频 MType 的 H.264 钉到首位：

```kotlin
// WhipStreamManager 建好 PeerConnection 之后、createOffer 之前
val videoTransceiver = peerConnection.addTransceiver(VideoCapturer.track(videoMimeTypes),
    RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.SEND_ONLY))
val h264Preferred = RtpCapabilities.VideoCodecs
    .filter { it.name.equals("H264", ignoreCase = true) }
    + RtpCapabilities.VideoCodecs   // H264 排前，其余保留做 fallback
videoTransceiver.setCodecPreferences(h264Preferred.map { RtpCapabilities.CodecCapability(it, ...) })
```

> 实际上 `setCodecPreferences` 是 `RtpTransceiver` 的方法，具体写法以你们 WebRTC 库版本为准。
> 核心要求：**SDP m=video 的 payload type 顺序里 H264 必须排在 VP8 之前**。

验收：开播后 MediaMTX 日志出现 `is converting into HLS, 2 tracks (H264, Opus)` 即为正确；
若仍是 `(VP8, Opus)` 则 `setCodecPreferences` 未生效（APK 未重新打包，或那台手机硬件不支持 H264 导致 offer 里根本没有 H264 选项）。

## 十、观众端 HLS 拉流代理（服务端 / 前端配套，App 不改）

观众播放地址为 `/hls/live/{roomId}_{streamKey}/index.m3u8?expire=&sign=`，
这个路径**不能**由静态文件服务响应（MediaMTX 的 HLS 是内存实时生成，磁盘上没有这些文件）。

**必须有一层 HTTP 代理**，将 `/hls/live/...` 转发到 MediaMTX 的 HLS 口（`http://127.0.0.1:8888/live/...`），
同时改写 MediaMTX 返回的 `Location: /live/...` 重定向头和 `Set-Cookie Path=/live/`，否则
MediaMTX 的 cookieCheck 会话建立会失败。

| 环境 | 代理位置 | 说明 |
|---|---|---|
| 局域网自测（Electron/Node） | `electron/live-media-server.js` | 检测 `/hls/live/` 前缀即代理到 8888，无需额外操作 |
| 开发期（vite） | `im-ui/vite.config.js` `/hls/live` 规则 | 直连 MediaMTX 8888，绕过 8088 静态文件服务 |
| 生产 | Nginx `location /hls/live/ { proxy_pass http://127.0.0.1:8888/live/; proxy_redirect /live/ /hls/live/; }` | 见 `md/直播.md` §10 |

## 十一、MediaMTX WebRTC ICE 连通性排障（服务端配置）

手机通过 WHIP 推流时，WebRTC 媒体面需要 ICE 打洞，依赖以下三项配置正确：

1. **`webrtcAdditionalHosts`**（或 `webrtcIPsFromInterfaces: true`）：
   必须包含手机可路由到的 PC 局域网 IP（如 `10.84.51.197`）。`127.0.0.1` 手机永远连不上。
   多网卡时建议 `webrtcIPsFromInterfaces: false` + 显式 `webrtcAdditionalHosts`，去掉无关候选。

2. **`webrtcLocalUDPAddress: :8189`** + **`webrtcLocalTCPAddress: :8443`**：
   UDP 8189 是标准 ICE 打洞端口；TCP 8443 是 ICE-over-TCP 兜底（手机处于某些 NAT 时 UDP 封禁，TCP 仍可建连）。

3. **Windows 防火墙**：必须放行 `TCP 8443`、`TCP 8889`（WHIP 信令）、`TCP 8888`（HLS）、`UDP 8189` 的入站。
   可用 `New-NetFirewallRule` 命令脚本批量添加。

**特殊现象：手机开热点给 PC 上网时 ICE FAILED**

当 Android 手机作为 WiFi 热点 AP、PC 连接该热点时，手机处于自身热点子网的「网关」角色，
部分机型（尤其是 Magic5 Pro 等）不会向本网段子网发起 ICE Binding 请求，导致 MediaMTX 收到信令 201 后
始终等不到 ICE 包，约 20s 后报 `deadline exceeded while waiting connection`。
这是 Android 热点 AP 侧的 WebRTC 实现限制，服务端无法绕过。
**解决**：把手机连到与 PC 同一路由器 WiFi，或改用电脑开热点让手机连接，而不是手机自己开热点。

## 十二、服务端配置键与端口汇总

| 配置 / 端口 | 值 | 说明 |
|---|---|---|
| `mtx-whip-base` | `http://{PC_IP}:8889/live` | WHIP 信令基址；`{PC_IP}` 必须是手机可路由的局域网 IP |
| `mtx-play-prefix` | `live/` | 播放路径前缀，与 Nginx/代理的 location 逐字一致 |
| `mtx-hook-secret` | `application.yml` 与 `mediamtx.yml` 的 `?secret=` 必须相同 | 鉴权回调校验 |
| MediaMTX 信令口 | **TCP 8889** | App POST offer 的目标 |
| MediaMTX HLS 口 | **TCP 8888** | 代理转发目标，浏览器观众拉流 |
| MediaMTX ICE UDP | **UDP 8189** | WebRTC 媒体打洞 |
| MediaMTX ICE TCP 兜底 | **TCP 8443** | ICE-over-TCP passive |
| MediaMTX 管理 API | TCP 9997（仅内网） | 踢流用，不能暴露公网 |
| 换 IP 操作 | `scripts/set-live-ip.ps1` | 一键改写 `mediamtx.yml` 的 `webrtcAdditionalHosts` 和 `application.yml`，随后重启后端与 MediaMTX |

## 十三、开播链路全景（便于理解各段职责）

```
手机 App                          后端 (im-live)           MediaMTX            代理(8088/Nginx)       观众
─────────                        ──────────────           ────────            ────────────────       ────
POST /live/room/start  ────────► 建房间、生成
                        ◄──────── whipUrl + playUrl
WHIP POST offer  ─────────────────────────────────────► 201 answer
ICE 打洞 (UDP 8189 / TCP 8443) ────────────────────────► 媒体通道建立
H264+Opus RTP 流  ─────────────────────────────────────► 转封装 HLS
                                                                       ◄── GET /hls/live/... ──  hls.js
``
