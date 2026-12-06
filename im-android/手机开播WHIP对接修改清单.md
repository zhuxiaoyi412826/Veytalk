# 手机开播（WHIP / WebRTC）后端对接修改清单

> 面向对象：后端（`im-live`）、运维（SRS / Nginx）。
> 客户端状态：`im-android` 已完成方案 B（WHIP）推流，**默认推流方式为 WHIP**，
> 也保留 RTMP 作为可切换的降级路径；后端改完本文即可联调。
> 方案对比与 RTMP 细节见 [手机开播RTMP后端对接文档.md](./手机开播RTMP后端对接文档.md)。
> 本文只列**需要改什么、改在哪、怎么验收**，可直接当工单用。

---

## 0. 一句话结论

后端只需做 6 件事：**放行配置 → 下发 `whipUrl` → 改 `playUrl` 路径 → 加回调接口 → 关播踢流 → SRS/Nginx 配置**。
表结构零改动；心跳、弹幕、房间列表、封禁、回放、桌面端 HLS-PUT 全部不动。

---

## 1. 客户端现状（已实现，无需再改）

| 项 | 行为 |
|---|---|
| 推流方式 | 设置 → 高级设置 → 推流方式：`whip`（默认）/ `rtmp`；`SharedPreferences: im_live/uplink` |
| WHIP 地址 | 优先用 `start` 返回的 `whipUrl`；为空时用本地 `im_live/whip_base` 拼 `?app=live&stream={roomId}_{streamKey}&token={streamKey}` |
| 推流实现 | [WhipStreamManager.kt](./app/src/main/java/com/im/nativeapp/core/live/WhipStreamManager.kt)：Camera2 采集 → PeerConnection → `POST application/sdp` → 等 ICE gathering（≤3s）→ `setRemoteDescription(answer)` |
| 心跳 | 每 `heartbeatSeconds` 调 `POST /api/live/{roomId}/heartbeat`（15s 一次） |
| 结束后 | 真播过 → `POST /api/live/{roomId}/stop`；从未推流 → `POST /api/live/{roomId}/abort`（删空房） |
| 观看 | 仍用 `start/detail` 返回的 `playUrl`（HLS），不依赖 WebRTC 播放 |

**当前联调阻塞点**（来自手机日志）：

```
start 响应 roomId=... rtmpPushUrl=（空） whipUrl=（空） playUrl=/hls/{roomId}/{streamKey}/index.m3u8?...
```

1. 后端还没下发 `whipUrl`（客户端可用本地地址兜底，但必须配 SRS/Nginx）；
2. `playUrl` 还是桌面端 HLS-PUT 的旧布局 `/hls/{roomId}/{streamKey}/index.m3u8`，
   SRS 落盘是 `{roomId}_{streamKey}.m3u8`，**不改的话推流成功也 404**。

---

## 2. 后端改动（6 项）

### 2.1 `LiveProperties`：新增 WHIP 配置

文件：`im-live/src/main/java/com/im/live/config/LiveProperties.java`

```java
/** 手机开播（WHIP）总开关 */
private boolean whipEnabled = false;
/** WHIP 信令基址（经 Nginx 反代到 SRS 1985）：https://host:8088/whip */
private String whipBase = "";
/** SRS HTTP API 基址（内网）：http://127.0.0.1:1985，用于关播踢流 */
private String rtmpApiBase = "";
/** 回调校验密钥：SRS hook URL 上带 ?secret=xxx */
private String rtmpHookSecret = "";
```

`application.yml`：

```yaml
im:
  live:
    enabled: true
    play-base-url: https://im.example.com/live     # 不变
    push-base-url: http://im.example.com/push/live # 不变（桌面端用）
    sign-secret: ${IM_LIVE_SIGN_SECRET}
    whip-enabled: true
    whip-base: https://im.example.com/whip
    rtmp-api-base: http://127.0.0.1:1985
    rtmp-hook-secret: ${IM_LIVE_RTMP_HOOK_SECRET}
```

### 2.2 `start()`：校验放行 + 下发 `whipUrl`

文件：`im-live/.../service/impl/LiveRoomServiceImpl.java`（`start` 约 79~140 行）

**a) 配置校验放行摄像头房**（当前 85 行要求 `pushBaseUrl` 非空，手机开播用不到它）：

```java
boolean camera = LiveRoom.SOURCE_CAMERA.equalsIgnoreCase(request.getSourceType());
if (isBlank(properties.getPlayBaseUrl())
        || (isBlank(properties.getPushBaseUrl()) && !camera)
        || (camera && properties.isWhipEnabled() && isBlank(properties.getWhipBase()))) {
    throw new BusinessException(ResultCode.LIVE_NOT_CONFIGURED);
}
```

**b) 组装返回值时追加 `whipUrl`，并让 `playUrl` 走新路径**（约 127~133 行）：

```java
String dir = room.getId() + "/" + room.getStreamKey();
result.put("pushUrl", signer.absolute(properties.getPushBaseUrl(), dir + "/index.m3u8"));
result.put("playUrl", camera ? signer.cameraPlayUrl(room.getId(), room.getStreamKey())
                             : signer.playUrl(room.getId(), room.getStreamKey()));
if (camera && properties.isWhipEnabled()) {
    result.put("whipUrl", signer.absolute(properties.getWhipBase(),
            "?app=live&stream=" + room.getId() + "_" + room.getStreamKey()
            + "&token=" + room.getStreamKey()));
}
```

> `absolute()` 会吃掉基址尾部斜杠再补一个 `/`，所以 `whip-base` 配
> `https://host:8088/whip` 或 `https://host:8088/whip/` 都会得到
> `https://host:8088/whip/?app=...`，与 Nginx 的 `location /whip/` 对得上。

### 2.3 `LiveUrlSigner`：新增手机开播的播放地址

文件：`im-live/.../service/LiveUrlSigner.java`

```java
/** 手机开播（SRS 落盘）：{playBaseUrl}/rtmp/{roomId}_{streamKey}.m3u8?expire=&sign= */
public String cameraPlayUrl(Long roomId, String streamKey) {
    return sign("rtmp/" + roomId + "_" + streamKey + ".m3u8");
}
```

> 签名只对 path 计算（`md5(path + expire + secret)` → base64url 无填充），与 Nginx
> `secure_link_md5 "$uri$arg_expire<secret>"` 必须逐字一致；`$uri` 是 `/live/rtmp/{stream}.m3u8`。

### 2.4 `detail()` / VO：`playUrl` 同步分支

文件：同上，约 494 行 `vo.setPlayUrl(signer.playUrl(room.getId(), room.getStreamKey()));`

```java
boolean camera = LiveRoom.SOURCE_CAMERA.equals(room.getSourceType());
vo.setPlayUrl(camera ? signer.cameraPlayUrl(room.getId(), room.getStreamKey())
                     : signer.playUrl(room.getId(), room.getStreamKey()));
```

建议抽一个 `private String playUrlOf(LiveRoom room)` 给 `start`、`detail`、`replay` 共用，
避免三处漏改（这也是「换了路径后只有后进房观众 404」的经典原因）。

### 2.5 新增 SRS 回调接口（WHIP 与 RTMP 共用）

文件：`im-live/.../controller/LiveRtmpHookController.java`（新建）

```java
@Tag(name = "10-直播-推流回调")
@RestController
@RequestMapping("/api/live/rtmp")
@RequiredArgsConstructor
public class LiveRtmpHookController {

    private final LiveRtmpHookService hookService;

    // SRS 是匿名回调：不能挂 @SaCheckLogin，安全靠 secret + 内网 IP 白名单
    @PostMapping("/on_publish")
    public Map<String, Object> onPublish(@RequestParam(value = "secret", required = false) String secret,
                                         @RequestBody Map<String, Object> body) {
        return hookService.onPublish(secret, body);
    }

    @PostMapping("/on_unpublish")
    public Map<String, Object> onUnpublish(@RequestParam(value = "secret", required = false) String secret,
                                           @RequestBody Map<String, Object> body) {
        return hookService.onUnpublish(secret, body);
    }
}
```

`LiveRtmpHookService` 要点：

```java
public Map<String, Object> onPublish(String secret, Map<String, Object> body) {
    if (!properties.getRtmpHookSecret().equals(secret)) return Map.of("code", 1);
    if (!"on_publish".equals(body.get("action")))     return Map.of("code", 1);

    String app     = String.valueOf(body.get("app"));     // 期望 live
    String stream  = String.valueOf(body.get("stream"));  // {roomId}_{streamKey}
    String clientId= String.valueOf(body.get("client_id"));
    String param   = String.valueOf(body.get("param"));   // ?app=live&stream=..&token=..

    int idx = stream.indexOf('_');
    if (!"live".equals(app) || idx <= 0) return Map.of("code", 1);
    Long roomId = Long.parseLong(stream.substring(0, idx));
    String token = parseQuery(param, "token");

    LiveRoom room = roomMapper.selectById(roomId);
    if (room == null || !room.isLiving())                     return Map.of("code", 1);
    if (!LiveRoom.SOURCE_CAMERA.equals(room.getSourceType())) return Map.of("code", 1);
    if (!Objects.equals(token, room.getStreamKey()))          return Map.of("code", 1); // 关播置空
    if (!stream.equals(roomId + "_" + room.getStreamKey()))   return Map.of("code", 1);

    // 单流占用：同一房间只允许一路推流，TTL 用心跳超时兜底，进程崩了也会释放
    boolean ok = redisUtil.setIfAbsent(RedisKeys.liveRtmpPublisher(roomId), clientId,
            Duration.ofSeconds((long) properties.getHeartbeatSeconds() * 4));
    if (!ok) return Map.of("code", 1);

    redisUtil.set(RedisKeys.liveRtmpClient(roomId), clientId, Duration.ofHours(12));
    return Map.of("code", 0);   // 必须 0，否则 SRS 断开推流
}

public Map<String, Object> onUnpublish(String secret, Map<String, Object> body) {
    if (!properties.getRtmpHookSecret().equals(secret)) return Map.of("code", 0);
    Long roomId = parseRoomId(body);
    String clientId = String.valueOf(body.get("client_id"));
    String current = redisUtil.get(RedisKeys.liveRtmpClient(roomId));
    // 只有当前推流者的断流才关播，否则旧连接迟到的 unpublish 会杀掉刚重连的新流
    if (current != null && !current.equals(clientId)) return Map.of("code", 0);

    redisUtil.delete(RedisKeys.liveRtmpPublisher(roomId));
    redisUtil.delete(RedisKeys.liveRtmpClient(roomId));
    closeRoomInternal(roomId, "rtmp-unpublish");   // 不能走 stop()：没有登录上下文
    return Map.of("code", 0);
}
```

配套：

- `LiveRoomServiceImpl#closeRoom` 目前是 private，需暴露成包内方法或抽
  `LiveRoomLifecycleService.closeRoomInternal(roomId, reason)`（`ban` 分支审计逻辑保持不变）。
- `RedisKeys` 新增 `liveRtmpPublisher(roomId)`、`liveRtmpClient(roomId)` 两个 key。

### 2.6 关播时踢流（推荐，非阻塞项）

文件：`LiveRoomServiceImpl#closeRoom`（约 415 行）结束前

```java
String clientId = (String) redisUtil.get(RedisKeys.liveRtmpClient(roomId));
if (clientId != null && properties.isWhipEnabled() && !isBlank(properties.getRtmpApiBase())) {
    // SRS 5/6：DELETE /api/v1/clients/{client_id}，幂等；失败只记日志，不影响关播
    srsClient.kick(properties.getRtmpApiBase(), clientId);
}
redisUtil.delete(RedisKeys.liveRtmpClient(roomId));
redisUtil.delete(RedisKeys.liveRtmpPublisher(roomId));
```

`SrsClient` 新建即可：OkHttp/WebClient 发 DELETE，超时 1s，异常吞掉。

---

## 3. 运维改动（SRS 6 + Nginx）

### 3.1 SRS 6 配置

```conf
listen              1935;          # 保留 RTMP（降级路径 / 桌面端）
max_connections     1000;
srs_log_tank        console;

http_server { enabled on; listen 8080; dir ./objs/nginx/html; }
http_api    { enabled on; listen 1985; }        # 只对内网/本机开放

rtc_server {
    enabled     on;
    listen      8000;              # ★ UDP 媒体端口，必须公网可达
    candidate   10.84.51.197;      # ★ 必须是手机能访问到的 IP（不能写 127.0.0.1）
}

vhost __defaultVhost__ {
    rtc {
        enabled     on;
        rtmp_to_rtc on;
        rtc_to_rtmp on;            # ★ 关键：WebRTC 推流转出 RTMP/HLS，观看端不用改
    }

    http_hooks {
        enabled      on;
        on_publish   http://后端内网:8080/api/live/rtmp/on_publish?secret=CHANGE_ME;
        on_unpublish http://后端内网:8080/api/live/rtmp/on_unpublish?secret=CHANGE_ME;
    }

    hls {
        enabled       on;
        hls_path      /data/hls;
        hls_fragment  2;
        hls_window    10;
        hls_m3u8_file [stream].m3u8;   # → /data/hls/{roomId}_{streamKey}.m3u8
        hls_ts_file   [stream]-[seq].ts;
    }

    play { gop_cache on; queue_length 10; mw_latency 100; }
}
```

docker-compose 端口：

```yaml
ports:
  - "1935:1935"   # RTMP（降级）
  - "8080:8080"   # HTTP-FLV / HLS（可选）
  - "8000:8000/udp"  # ★ WHIP 媒体
  - "1985:1985"   # 仅内网，不要暴露公网
volumes:
  - ./srs.conf:/usr/local/srs/conf/srs.conf:ro
  - ./media:/data/hls       # Nginx 也要挂同一目录
```

### 3.2 Nginx（443/8088 复用现有 HTTPS 入口）

```nginx
# WHIP 信令：/whip/ → SRS 1985 /rtc/v1/whip/
location /whip/ {
    proxy_pass http://127.0.0.1:1985/rtc/v1/whip/;
    proxy_http_version 1.1;
    proxy_set_header Host $host;
    proxy_buffering off;          # ★ 必须，否则 SDP 响应被缓冲导致握手失败
    client_max_body_size 2m;
    proxy_read_timeout 30s;
}

# 手机开播 HLS：/live/rtmp/{roomId}_{streamKey}.m3u8（与 signer.cameraPlayUrl 一致）
location /live/rtmp/ {
    alias /data/hls/;
    location ~ \.m3u8$ {
        secure_link $arg_sign,$arg_expire;
        secure_link_md5 "$uri$arg_expire<IM_LIVE_SIGN_SECRET>";
        if ($secure_link = "")  { return 403; }
        if ($secure_link = "0") { return 410; }
        add_header Cache-Control "no-cache";
    }
    expires 10s;
}
```

### 3.3 端口清单

| 端口 | 范围 | 用途 |
|---|---|---|
| 443 / 8088 | 公网 | WHIP 信令（`/whip/`）、HLS 与 API |
| **8000/udp** | 公网 | WebRTC 媒体（SRTP），**不放通就一定连不上** |
| 1985 | 内网 | SRS HTTP API（踢流），禁止公网 |
| 8080（SRS） | 可选 | HTTP-FLV / HLS 直出 |
| 1935 | 可选 | RTMP 降级路径 |
| 8080（后端） | 内网 | SRS 回调 |

---

## 4. 接口契约

### 4.1 `POST /api/live/start`（camera + WHIP）

```json
{
  "roomId": "2126932134956417025",
  "streamKey": "nhS2rbcKurcnMHVCwFPtbxnB",
  "whipUrl": "https://10.84.51.197:8088/whip?app=live&stream=2126932134956417025_nhS2rbcKurcnMHVCwFPtbxnB&token=nhS2rbcKurcnMHVCwFPtbxnB",
  "playUrl": "https://10.84.51.197:8088/live/rtmp/2126932134956417025_nhS2rbcKurcnMHVCwFPtbxnB.m3u8?expire=1795956712&sign=nX5RYNDnZIG_P0PCfqtBmA",
  "heartbeatSeconds": 15,
  "danmakuWs": "/ws/live/danmaku/2126932134956417025",
  "replayEnabled": false
}
```

- `whipUrl` 为空时客户端会用本地「WHIP 服务地址」拼（仍需后端提供 SRS/Nginx）；
- `playUrl` 必须是 `rtmp/` 新路径，`detail()` 返回同一地址。

### 4.2 SRS 回调体（节选）

```json
{
  "action": "on_publish",
  "client_id": "abc123",
  "ip": "10.84.51.20",
  "vhost": "__defaultVhost__",
  "app": "live",
  "stream": "2126932134956417025_nhS2rbcKurcnMHVCwFPtbxnB",
  "param": "?app=live&stream=2126932134956417025_nhS2rbcKurcnMHVCwFPtbxnB&token=nhS2rbcKurcnMHVCwFPtbxnB"
}
```

返回 `{"code": 0}` 放行，非 0 拒绝（SRS 会立即断开推流）。

---

## 5. 验证步骤

1. **不接手机**：OBS 30+ 用「WHIP」输出推到 `https://IP:8088/whip?app=live&stream=测试_密钥&token=密钥`
   → `on_publish` 返回 `code:0`，`/data/hls/` 出现 `测试_密钥.m3u8`。
2. **验签名**：`curl` 拉 `playUrl` 应 200；改一个字符应 403。
3. **验断流**：Ctrl+C 停推 → `on_unpublish` → 房间变已结束（日志 `endReason=rtmp-unpublish`）。
4. **验踢流**：直播中调 `stop` → OBS 立即断开。
5. **手机端**：设置 → WHIP 服务地址 `https://10.84.51.197:8088/whip` → 重进开播页 → 开播。
   日志期望顺序：
   ```
   选用推流地址（WHIP）url=...
   WHIP 采集就绪：1280x720@30
   WHIP createOffer 成功，等待 ICE 收集
   WHIP 信令响应 http=201
   WHIP 连接状态=CONNECTED
   ```
6. **观看端**：另一个账号进房，应能拉到 HLS（延迟约 3~6s；想 <1s 再加 WHEP）。

---

## 6. 错误对照表

| 现象 | 原因 / 处理 |
|---|---|
| 信令 404 | Nginx 没配 `/whip/` 或路径与 `whip-base` 不一致（斜杠） |
| 信令 502 | SRS 1985 不可达 / 容器没起 |
| 信令 4xx 且 body 有 `code` | `on_publish` 拒绝了：secret、房间非直播中、token 不匹配、同房间已有推流 |
| 一直 `WebRTC 连接失败` | 8000/udp 未放通；`rtc_server.candidate` 填了内网/127.0.0.1；或被网络封 UDP |
| 推流成功但观看 404 | `playUrl` 未改 `rtmp/` 路径，或 Nginx `alias` 与 `hls_path` 不是同一目录 |
| 观看 403 | `secure_link_md5` 密钥与 `sign-secret` 不一致；或用了十六进制（必须 base64url 无填充） |
| 关播后画面还在 | 没配 `rtmp-api-base` / 踢流失败，等心跳超时（最长 60s） |
| 日志 `Endpoint malformed` / `Channel is already closed` | 这是把 RTMP 指到了 Web 端口（8088/443）。客户端已默认 WHIP，切回 RTMP 时必须用 1935 |

---

## 7. 不需要改的 & 兼容性

**不需要改**：表结构（零 DDL）、心跳接口、弹幕 WS、房间列表/门禁/封禁/回放、桌面端 HLS-PUT。

**兼容性**：
- 客户端升级后默认 WHIP。只部署了 RTMP 的环境，升级前请把设置切回 RTMP，否则会先报
  「未配置 WHIP 服务地址」，需要手动切换；
- 建议后端在 `start` 里同时下发 `whipUrl` 和 `rtmpPushUrl`（后者可留作降级），客户端优先 `whipUrl`；
- 若暂时不想上 SRS RTC，可先只做 §2.1~§2.4 + RTMP 部署，把客户端切回 RTMP 即可跑通，
  之后再补 WHIP 部分。
