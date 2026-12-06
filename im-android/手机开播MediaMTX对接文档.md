# 手机开播（WHIP + MediaMTX）后端设置与对接文档

> 适用：Windows 开发环境（无 Docker、无法运行 SRS），用 **MediaMTX 单文件**接收 **WHIP/WebRTC** 推流。
> **本方案只启用 WHIP，不启用 RTMP**；RTMP、RTSP、SRT 相关端口全部关闭，减少暴露面。
> 客户端：`im-android` 已实现 WHIP 推流（默认地址是 SRS 的 `1985/rtc/v1/whip`，切到 MediaMTX 只需改设置一行，见 §4）。
> 相关文档：[手机开播WHIP对接修改清单.md](./手机开播WHIP对接修改清单.md)、
> [手机开播WHIP后端测试验证文档.md](./手机开播WHIP后端测试验证文档.md)。

---

## 1. 链路与角色

```
手机 App（采集 + 编码）
   │ ① WHIP 信令：HTTP POST SDP  → 8889/tcp
   │ ② WebRTC 媒体：SRTP 音视频  → 8189/udp（双向）
   ▼
MediaMTX（收流 → 转封装）
   ├─ HLS 输出  8888/tcp  /{path}/index.m3u8
   ├─ HTTP-FLV  8888/tcp  /{path}            （低延迟可选）
   └─ HTTP API  9997/tcp  （踢流、查会话，仅内网）
   ▲
   │ ③ authHTTPAddress：推流鉴权（200 放行 / 401 拒绝）
后端 im-live（Java 控制面：建房、签名、关播、踢流）
```

要点：MediaMTX 只做媒体转发与转封装；房间状态、推流地址、播放签名、关播逻辑仍然后端负责。

---

## 2. 部署 MediaMTX（Windows）

### 2.1 下载运行

1. 到 GitHub Releases 下载 `mediamtx_vX.Y.Z_windows_amd64.zip`；
2. 解压得到 `mediamtx.exe` 与 `mediamtx.yml`；
3. 同目录执行：

```powershell
.\mediamtx.exe
```

---

### 2.2 端口说明（本方案只开 4 个）

| 端口 | 协议 / 方向 | 必需 | 谁连它 | 作用 | 不开的后果 |
|---|---|---|---|---|---|
| **8889** | TCP，入站 | ✅ | 手机（WHIP 推流）、观众（WebRTC 播放/WHEP）、浏览器测试页 | **WHIP 信令**：交换 SDP/ICE，不含音视频 | 推流直接失败：`404` 或连接被拒，一帧都推不上去 |
| **8189** | **UDP，双向** | ✅ | 手机（上传媒体包）、观众（下发媒体包） | **真正的音视频数据**（DTLS-SRTP） | 信令会返回 `201` 成功，但 `WHIP 连接状态=FAILED`，黑屏无画面 |
| **8888** | TCP，入站 | ✅ | 观众：App 的 ExoPlayer、浏览器、VLC | **HLS / HTTP-FLV 输出**：m3u8 与 TS 分片 | 推流正常但没人能看，播放地址 `404` |
| **9997** | TCP，仅内网 | ⭕ 建议 | 后端 im-live（不是手机） | **管理 API**：查会话、踢流、看状态 | 推流/观看不受影响，但后台无法主动关流 |

为什么不只用 8889？**WebRTC 的信令与媒体是两条通道**：
SDP 在 TCP 8889 上交换，画面和声音在 UDP 8189 上传输。只开 8889 → 握手成功但无画面。

为什么 9997 不能暴露公网？它可以直接踢掉任何直播会话。

### 2.3 明确关闭的端口

本方案不需要，配置里全部关掉，避免误开：

| 端口 | 协议 | 用途 | 本方案 |
|---|---|---|---|
| 1935 | TCP | RTMP 推流/拉流 | ❌ 关闭（`rtmp: no`） |
| 8554 | TCP | RTSP | ❌ 关闭（`rtsp: no`） |
| 8890 | UDP | SRT | ❌ 关闭（`srt: no`） |
| 9998 | TCP | Prometheus 指标 | ❌ 关闭（`metrics: no`） |
| 9999 | TCP | pprof 调试 | ❌ 关闭（`pprof: no`） |

### 2.4 防火墙（只放行 4 个）

```powershell
# WHIP 信令 + HLS + 管理 API（管理口建议只允许本机/内网）
New-NetFirewallRule -DisplayName "MediaMTX WHIP 8889" -Direction Inbound -Protocol TCP -LocalPort 8889 -Action Allow
New-NetFirewallRule -DisplayName "MediaMTX HLS 8888"  -Direction Inbound -Protocol TCP -LocalPort 8888 -Action Allow
New-NetFirewallRule -DisplayName "MediaMTX API 9997"  -Direction Inbound -Protocol TCP -LocalPort 9997 -RemoteAddress 127.0.0.1 -Action Allow
# WebRTC 媒体（必须，否则没画面）
New-NetFirewallRule -DisplayName "MediaMTX WebRTC UDP 8189" -Direction Inbound -Protocol UDP -LocalPort 8189 -Action Allow
```

### 2.5 `mediamtx.yml`（WHIP 专用）

```yaml
logLevel: info

api: yes
apiAddress: :9997          # 仅内网，不要暴露公网

# 只保留 HLS + WebRTC，其余全部关闭
rtsp: no
rtmp: no
srt: no
metrics: no
pprof: no

hls: yes
hlsAddress: :8888
hlsVariant: lowLatency     # 低延迟 HLS；兼容性优先可改 mpegts

webrtc: yes
webrtcAddress: :8889
webrtcAllowOrigin: '*'
webrtcLocalUDPAddress: :8189
webrtcIPsFromInterfaces: yes
webrtcAdditionalHosts: [10.84.51.197]   # 手机可达的 IP，必填

# 推流鉴权走后端
authMethod: http
authHTTPAddress: http://127.0.0.1:8088/api/live/mtx/auth

paths:
  all_others: {}
```

> `authMethod: http` 时，MediaMTX 对每次 publish/read 向该地址发 POST，
> **200 放行，401 拒绝**。

---

## 3. 后端改动清单

### 3.1 配置项（`LiveProperties`）

```java
private boolean mtxEnabled = false;
private String mtxWhipBase = "";     // http://10.84.51.197:8889/live
private String mtxApiBase  = "";     // http://127.0.0.1:9997
private String mtxHookSecret = "";   // 鉴权接口校验用（可选）
```

```yaml
im:
  live:
    mtx-enabled: true
    mtx-whip-base: http://10.84.51.197:8889/live
    mtx-api-base: http://127.0.0.1:9997
    mtx-hook-secret: ${IM_LIVE_MTX_SECRET:}
```

### 3.2 `start()` 下发 `whipUrl` 与 `playUrl`

```java
String path = room.getId() + "_" + room.getStreamKey();

if (properties.isMtxEnabled() && "camera".equals(room.getSourceType())) {
    result.put("whipUrl",
        properties.getMtxWhipBase().replaceAll("/+$", "") + "/" + path + "/whip");
    // HLS：MediaMTX 的 /{path}/index.m3u8，经 Nginx 签名后对外
    result.put("playUrl", signer.sign("live/" + path + "/index.m3u8"));
}
```

`detail()` / `replay()` 必须走同一个 `playUrlOf(room)`，否则后进房观众 404。

> 客户端本地兜底：设置里填 `http://10.84.51.197:8889/live/{stream}/whip` 时，
> `{stream}` 会自动替换为 `{roomId}_{streamKey}`，不需要后端下发 `whipUrl` 也能推。

### 3.3 推流鉴权接口（MediaMTX → 后端）

MediaMTX 请求示例：

```json
{
  "user": "",
  "password": "",
  "ip": "10.84.51.120",
  "action": "publish",
  "path": "live/2126943096191148033_l18ZseTrrQdteHQx6J0ClSvv",
  "protocol": "webrtc",
  "id": "uuid",
  "query": ""
}
```

后端处理：

```java
@PostMapping("/api/live/mtx/auth")
public ResponseEntity<Void> auth(@RequestBody Map<String, Object> body) {
    String action = String.valueOf(body.get("action"));
    String path   = String.valueOf(body.get("path"));       // live/{roomId}_{streamKey}

    if ("read".equals(action)) return ResponseEntity.ok().build();   // 播放由签名地址控制

    if (!"publish".equals(action)) return ResponseEntity.status(401).build();

    String stream = path.substring(path.lastIndexOf('/') + 1);
    int idx = stream.indexOf('_');
    if (idx <= 0) return ResponseEntity.status(401).build();

    Long roomId;
    try { roomId = Long.parseLong(stream.substring(0, idx)); }
    catch (NumberFormatException e) { return ResponseEntity.status(401).build(); }

    LiveRoom room = roomMapper.selectById(roomId);
    if (room == null || !room.isLiving()) return ResponseEntity.status(401).build();
    if (!"camera".equals(room.getSourceType())) return ResponseEntity.status(401).build();
    if (!stream.equals(roomId + "_" + room.getStreamKey())) return ResponseEntity.status(401).build();

    // 可选：单流占用（Redis setIfAbsent，TTL 取心跳超时的 2 倍）
    return ResponseEntity.ok().build();
}
```

### 3.4 断流关播（二选一）

**方式 A（推荐，简单）**：不做回调，靠现有心跳。
App 崩溃/断网后 60s 无心跳自动关播；画面最多多挂 60s。

**方式 B（实时）**：MediaMTX 路径钩子调后端。

```yaml
paths:
  all_others:
    runOnUnpublish: curl.exe -s -X POST "http://127.0.0.1:8088/api/live/mtx/unpublish?path=%MTX_PATH%"
```

> Linux 下把 `%MTX_PATH%` 换成 `$MTX_PATH`。
> 后端 `/api/live/mtx/unpublish` 解析 `path` 得到 roomId，调 `closeRoomInternal(roomId, "mtx-unpublish")`，
> 并做幂等（房间已是结束态直接返回）。

### 3.5 关播踢流（可选）

```java
// GET /v3/webrtcsessions/list 找到 path 匹配的会话 id
// DELETE /v3/webrtcsessions/{id}
mtxClient.delete(properties.getMtxApiBase() + "/v3/webrtcsessions/" + sessionId);
```

不踢也能用：关播后 `streamKey` 置空，观众签名地址立即失效；只是推流端会多推一会儿。

### 3.6 播放签名（Nginx）

```nginx
location /live/ {
    secure_link $arg_sign,$arg_expire;
    secure_link_md5 "$uri$arg_expire<IM_LIVE_SIGN_SECRET>";
    if ($secure_link = "") { return 403; }
    if ($secure_link = "0") { return 410; }

    proxy_pass http://127.0.0.1:8888;   # 转发到 MediaMTX 的 HLS
    proxy_http_version 1.1;
    proxy_set_header Host $host;
}
```

- `playUrl = {play-base}/live/{roomId}_{streamKey}/index.m3u8?expire=..&sign=..`
- 签名口径与现有 `LiveUrlSigner` 一致（base64url 无填充，密钥必须与 `sign-secret` 完全相同）。

---

## 4. 客户端设置

```
推流方式：WHIP
WHIP 服务地址：http://10.84.51.197:8889/live/{stream}/whip
```

保存后**退出并重新进入「手机开播」**。日志期望：

```
选用推流地址（WHIP）url=http://10.84.51.197:8889/live/2126..._xxx/whip
WHIP 信令响应 http=201
WHIP 连接状态=CONNECTED
```

> `{stream}` 是客户端占位符，会替换为 `{roomId}_{streamKey}`；也支持 `{token}`。
> 若后端已下发 `whipUrl`，优先使用后端的。

---

## 5. 验证步骤（不依赖手机）

### 5.1 端口连通

```powershell
Test-NetConnection 10.84.51.197 -Port 8889 -InformationLevel Quiet   # 期望 True
Test-NetConnection 10.84.51.197 -Port 8888 -InformationLevel Quiet   # 期望 True
```

UDP 8189 无法用 Test-NetConnection 可靠验证，以「推流后是否出画面 / MediaMTX 日志」为准。

### 5.2 WHIP 端点可达

```powershell
curl.exe -i -X POST "http://127.0.0.1:8889/live/test/whip" -H "Content-Type: application/sdp" -d "x"
```

- `400`/`415` → 端点正常（SDP 不合法属预期）；
- `404` → 路径不对或 `webrtc: yes` 没生效；
- 连接失败 → `mediamtx.exe` 没启动。

### 5.3 用 OBS 验证推流（可选，替代手机）

OBS 30+ → 设置 → 推流 → 服务选「WHIP」：
- 服务器：`http://10.84.51.197:8889/live/test/whip`
- Bearer Token：留空

开播后 MediaMTX 日志出现 publish，`http://10.84.51.197:8888/live/test/index.m3u8` 可播。

### 5.4 鉴权验证

- 推一个不存在的房间 → MediaMTX 日志 `401`，推流被拒；
- 推直播中的房间 → `200`，HLS 开始出片。

---

## 6. 常见问题

| 现象 | 排查 |
|---|---|
| WHIP 404 | 地址少了 `/{path}/whip`；或 `webrtc: yes` 未开启 |
| 信令 201 但 `WHIP 连接状态=FAILED` | **8189/udp 未放通**；或 `webrtcAdditionalHosts` 不是手机可达 IP |
| HLS 404 | `path` 不一致（App 用 `live/{roomId}_{streamKey}`，播放要带同样前缀） |
| 播放 403 | Nginx `secure_link_md5` 密钥与后端 `sign-secret` 不一致 |
| 推流被拒 401 | 鉴权接口判定房间非直播中 / streamKey 不匹配 / `sourceType` 非 camera |
| 结束直播后画面还在 | 未做踢流；`streamKey` 已置空，等推流端断开或心跳 60s |
| 延迟 3~6s | HLS 切片导致；用 `hlsVariant: lowLatency` 或改 HTTP-FLV `/{path}` |
| 跨公网连不上 | 8189/udp 需公网可达：做 UDP 端口映射，并把 `webrtcAdditionalHosts` 填公网 IP；否则需 TURN |

---

## 7. 与 SRS 方案对照

| 项 | SRS 6 | MediaMTX（本方案） |
|---|---|---|
| Windows 支持 | 仅 Docker/WSL | ✅ 单文件 exe |
| 推流协议 | WHIP / RTMP | **仅 WHIP**（本方案关闭 RTMP） |
| WHIP 路径 | `/rtc/v1/whip/?app=live&stream=...` | `/{path}/whip` |
| 推流鉴权 | `on_publish` JSON 回调 | `authHTTPAddress`（200/401） |
| 断流回调 | `on_unpublish` JSON | `runOnUnpublish` 命令 / 或心跳兜底 |
| 踢流 | `DELETE /api/v1/clients/{id}` | `DELETE /v3/webrtcsessions/{id}` |
| HLS 路径 | `/live/rtmp/{stream}.m3u8` | `/{path}/index.m3u8` |
| 必需端口 | 1985、8000/udp、8080 | 8889、8189/udp、8888（+9997 内网） |
| 后端改造量 | 6 项 | 同样 6 项，接口形态不同 |

**结论**：后端只需按 MediaMTX 形态实现「下发地址、鉴权接口、断流处理、踢流调用、播放路径」，
其余（房间状态、心跳、签名、零 DDL）完全复用。
