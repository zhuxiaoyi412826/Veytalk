# 手机开播（RTMP）后端开发与对接文档

> 面向对象：后端（`im-live`）、运维（SRS / Nginx）。
> 客户端现状：`im-android` 的手机开播已完成，入口「我的 → 手机开播」，代码在
> `app/src/main/java/com/im/nativeapp/ui/live/GoLiveScreen.kt`、`GoLiveViewModel.kt`、
> `core/live/LiveStreamManager.kt`、`core/live/RtmpStreamService.kt`。
> 本文只描述**后端需要补什么**，客户端不再改动即可对接（`rtmpPushUrl` 字段已按此约定读取）。

---

## 1. 结论与取舍

| 项 | 结论 |
|---|---|
| 手机开播协议 | **两种可选**：RTMP 推流到 SRS 或 WHIP/WebRTC over HTTPS（两者客户端均已实现，设置里切换，见 §11） |
| 推流鉴权 | SRS `on_publish` 回调后端，校验 `streamKey` + 单流占用（两种方案通用） |
| 播放地址 | 沿用 `LiveUrlSigner.sign()` 的签名体系，路径新增 `rtmp/` 前缀，Nginx 仍用 `secure_link_md5` 校验 |
| 断流处理 | 双保险：SRS `on_unpublish` 回调关播 + 现有「心跳超时巡检」自动关播 |
| 结束直播 | 后端调 SRS HTTP API `DELETE /api/v1/clients/{client_id}` 主动踢流 |
| 是否需要改表 | **不需要**，零 DDL；只需在 Redis 里存 SRS 的 `client_id` |
| 对桌面端影响 | 无。`sourceType=screen` 继续走原 HLS-PUT，`sourceType=camera` 才下发推流地址 |

为什么不用「App 里自己切 HLS 分片再 PUT」：需要自研 MediaCodec + fMP4 切片器 + m3u8 滚动，
切片还必须严格 IDR 对齐，实现量和踩坑成本远高于引入 SRS；且 HLS 延迟下限 3~6s，RTMP+SRS 的
HTTP-FLV 可以做到 1~3s。

---

## 2. 两种方案对比（先选型，再动手）

> 背景：当前服务器只暴露 `8088`（HTTP/媒体口），后端 `start` 还没有下发 `rtmpPushUrl`，
> 说明 **RTMP 服务尚未部署**。此时无论填 `http://IP:8088` 还是 `rtmp://IP:8088` 都必然失败
> （前者会被客户端直接拒绝，后者是端口上没有 RTMP 服务）。先把方案定下来，再决定运维动作。

### 2.1 一张表看清差别

| 维度 | 方案 A：RTMP + SRS | 方案 B：WHIP（WebRTC over HTTPS） |
|---|---|---|
| 传输/端口 | 1935/TCP（可选 RTMPS 1936） | 443 或 8088/HTTPS，复用现有入口 |
| 加密 | 默认明文，需 RTMPS 才加密 | 强制 DTLS-SRTP，天然加密 |
| 推流延迟 | 1~3s（HTTP-FLV）/ 3~6s（HLS） | <1s（WHEP 观看）/ 2~4s（转 FLV） |
| 弱网表现 | TCP 重传会累积延迟，弱网易卡顿 | NACK/FEC/拥塞控制，明显更好 |
| 客户端改动 | **已完成**（RootEncoder `RtmpCamera2`） | 需新写 WHIP 推流器（libwebrtc，已集成；RootEncoder 2.8.0 的 whip 模块要求 compileSdk 37） |
| 服务端改动 | 部署 SRS（1935/8080/1985）+ 回调 | 部署 SRS 6（RTC + `rtc_to_rtmp`）+ Nginx 反代 `/rtc/v1/whip/` |
| 端口要求 | 必须额外放通 1935（云安全组/企业网常拦非 Web 端口） | 只用到已开放的 443/8088，最容易过网络策略 |
| 观看端 | 现有 HLS 播放不变 | 现有 HLS 不变；想 <1s 则再改 WHEP 播放 |
| 带宽/CPU | 低（纯转发，不转码） | 较高（WebRTC 无 B 帧、码率更高，需 remux） |
| 运维复杂度 | 低：容器 + 一份 conf | 中高：RTC 配置、候选 IP、NAT/UDP 可达性 |
| 典型故障 | 1935 被防火墙拦、URL 被拼错 | UDP 被封（部分企业网）、候选地址配错导致连不上 |
| 适用场景 | 局域网、能开 1935、想最快上线 | 只允许 Web 端口、要求低延迟/更好弱网 |

### 2.2 方案 A（RTMP）利弊

**利**
- 客户端**已经实现并编译通过**，后端按 §5 改完即可联调，没有额外客户端风险。
- 纯转发、不转码，服务器 CPU/带宽成本最低；HLS 落盘后还能直接复用现有签名与回放。
- 生态成熟：OBS、ffmpeg、各类推流 SDK 都能推，排障资料多。
- SRS 配置简单，单容器即可跑。

**弊**
- 需要额外开放 **1935**：云服务器安全组、公司网络/校园网经常只放 80/443，这一步可能直接被卡住。
- 明文传输：`streamKey` 会出现在 URL 和 SRS 日志里，只能靠 HTTPS 播放侧兜底，推流侧不加密。
- 弱网（地铁、电梯、移动网络切换）下 TCP 重传会越积越慢，观众端表现为卡顿/延迟涨。
- HLS 延迟下限 3~6s；要低延迟必须再加 HTTP-FLV，观看端也要跟着改。

### 2.3 方案 B（WHIP）利弊

**利**
- 只走 **443/8088**，不用新开端口，最符合「服务器只开 HTTPS」的现状与安全策略。
- 端到端 DTLS-SRTP 加密，`streamKey` 不会以明文媒体流形式暴露。
- 延迟可做到 **1s 内**，弱网有 NACK/FEC/拥塞控制，直播体验最接近抖音/视频号。
- 观看端可以继续用现有 HLS（SRS 把 WebRTC 流转成 RTMP/HLS），渐进升级。

**弊**
- 客户端要重写推流层：libwebrtc 采集 + PeerConnection + WHIP 信令；工作量和真机风险都高于 A。
- 部分企业网/运营商 **封 UDP**，WebRTC 会连不上；要兜底就得加 TURN/TCP，复杂度再上一档。
- 服务端要配 RTC（候选 IP、NAT、`rtc_to_rtmp`），比 RTMP 方案更容易配错。
- CPU/带宽更高，同码率下画质略差（WebRTC 编码器限制），且没有 B 帧。

### 2.4 怎么选

```
1935 能放通吗？
├─ 能 → 方案 A（RTMP）。成本最低、代码已就绪，先跑通再谈低延迟。
└─ 不能（只能 443/8088）
   ├─ 需要 <1s 或弱网体验 → 方案 B（WHIP）
   └─ 只要能用、能接受 3~6s → 也可评估「App 内 HLS-PUT」（最重，不推荐）
```

**当前建议**：先用方案 A 在局域网/测试机把整条链路跑通（成本最低）；如果确认生产环境只允许
443/8088，再按 §11 切到 WHIP。两种方案的**后端契约、签名播放、回调校验、断流关播完全一致**，
差别只在「推流地址字段」和「SRS 的接入方式」，切换不影响房间/弹幕/HLS 体系。

---

## 3. 现有链路（必须保留，不要改坏）

```
Electron 主播 ──ffmpeg HLS-PUT──▶ Nginx(/push/live/{roomId}/{streamKey}/index.m3u8)
                                      │
                                      ▼
观众 / App ◀──签名 HLS── Nginx(/live/{roomId}/{streamKey}/index.m3u8?expire&sign)
                            ▲
                 LiveUrlSigner：base64url(md5(path + expire + secret))
```

关键事实（来自代码，改造时必须对齐）：

1. `POST /api/live/start`（`LiveController#start`）新建房间，`streamKey` 为 24 位随机串，**只下发一次**；
   返回 `roomId / streamKey / pushUrl / playUrl / heartbeatSeconds / danmakuWs / replayEnabled`。
2. 房间状态：`1 直播中 / 2 已结束 / 3 已封禁`；`maxLivingRoomsPerUser` 默认 1。
3. 心跳：`POST /api/live/{roomId}/heartbeat`，默认 `heartbeatSeconds=15`，超时倍数 4（60s 无心跳判超时关播）；
   心跳只认主播本人（`SecurityUtil.getUserId()`）。
4. 关播：`POST /api/live/{roomId}/stop` 幂等；`closeRoom()` 会把 `streamKey` 置空 —— 置空后
   `playUrl()` 拼不出来，这是「关播即黑屏」的实现方式，不要绕过。
5. 播放签名：`LiveUrlSigner.sign(relativePath)`，对 **URL path** 计算，编码必须是 **base64url 无填充**；
   Nginx 侧 `secure_link_md5 "$uri$arg_expire<secret>"` 必须逐字一致。
6. 直播开关：`im.live.enabled`；`play-base-url`、`push-base-url` 缺一即 `LIVE_NOT_CONFIGURED`。

---

## 4. 目标链路（方案 A）

```
手机 App(RootEncoder) ──RTMP:1935──▶ SRS ──HTTP-FLV / HLS──▶ 观众、App 观看端
                                     │
                                     ├─ on_publish   ──▶ 后端 /api/live/rtmp/on_publish   （校验+占位）
                                     ├─ on_unpublish ──▶ 后端 /api/live/rtmp/on_unpublish （关播）
                                     └─ HTTP API 1985 ◀── 后端 /api/live/{roomId}/stop    （踢流）
后端仍然只碰控制面：房间状态、签名、弹幕；媒体字节全在 SRS。
```

推流地址约定（App 直接使用后端下发的 `rtmpPushUrl`，不再拼接）：

```
rtmp://{rtmp-host}:1935/live/{roomId}_{streamKey}?token={streamKey}
```

- `stream` 用 `{roomId}_{streamKey}` 单段命名：SRS 的 `[stream]` 不能带斜杠，单段最稳。
- `token` 放 query：SRS 会把整个 query 原样放进 `on_publish` 的 `param` 字段，后端据此校验。
  > App 的本地兜底（后端未下发 `rtmpPushUrl`、用户在设置里手填服务器地址）生成的是
  > `rtmp://host:1935/live/{roomId}_{streamKey}`，**不带 query**——因为部分 RTMP 服务端会把
  > `?` 当流名的一部分从而报 `Endpoint malformed`。鉴权以 stream 后缀里的 `streamKey` 为准，
  > query 里的 `token` 作为可选补充，两种都要能校验通过。
- 桌面端 `sourceType=screen` 的推流地址仍是 HLS-PUT，不经过 SRS。

---

## 5. 后端改动清单（方案 A）

### 4.1 配置项（`LiveProperties` 新增）

```java
/** 手机开播总开关；关掉后 start 不再下发 rtmpPushUrl，App 会提示「后端未下发推流地址」 */
private boolean rtmpEnabled = false;
/** SRS 推流基址：rtmp://host:1935/live（不含 stream 与 query） */
private String rtmpPushBase = "";
/** 回调校验密钥：SRS 的 hook URL 上带 ?secret=xxx，防止有人直接打后端接口伪造推流/断流 */
private String rtmpHookSecret = "";
/** SRS HTTP API 基址（内网）：http://127.0.0.1:1985，用于主动踢流 */
private String rtmpApiBase = "";
```

对应 `application.yml`：

```yaml
im:
  live:
    enabled: true
    play-base-url: https://im.example.com/live      # 不变
    push-base-url: http://im.example.com/push/live  # 不变（桌面端）
    sign-secret: ${IM_LIVE_SIGN_SECRET}
    rtmp-enabled: true
    rtmp-push-base: rtmp://192.168.1.10:1935/live
    rtmp-hook-secret: ${IM_LIVE_RTMP_HOOK_SECRET}
    rtmp-api-base: http://127.0.0.1:1985
```

### 4.2 `start()` 下发 `rtmpPushUrl` 与手机播放地址

在 `LiveRoomServiceImpl#start()` 组装 `result` 的位置追加（`sourceType` 已由请求带入，
App 传的是 `camera`；为兼容老客户端，可对 `camera` 或 `rtmp-enabled` 同时成立时下发）：

```java
boolean rtmp = properties.isRtmpEnabled()
        && LiveRoom.SOURCE_CAMERA.equals(room.getSourceType());
if (rtmp) {
    String base = properties.getRtmpPushBase().replaceAll("/+$", "");
    result.put("rtmpPushUrl",
            base + "/" + room.getId() + "_" + room.getStreamKey()
                 + "?token=" + room.getStreamKey());
    // 手机端播放仍走签名 HLS：rtmp/ 子路径由 Nginx 指向 SRS 的 HLS 目录
    result.put("playUrl", signer.sign("rtmp/" + room.getId() + "_" + room.getStreamKey() + ".m3u8"));
}
```

同时 `detail()` / `LiveRoomVO` 里的 `playUrl` 必须按同一分支返回（否则后进房的观众拿到的是
`{roomId}/{streamKey}/index.m3u8`，SRS 上并不存在这个文件）。建议抽一个
`String playUrlOf(LiveRoom room)` 给 `start`、`detail`、`replay` 共用。

> 签名路径必须等于 Nginx 看到的 `$uri`：`playBaseUrl=https://host/live` + `rtmp/{stream}.m3u8`
> ⇒ Nginx `$uri=/live/rtmp/{stream}.m3u8`，与 `signer.sign("rtmp/...")` 一致。

### 4.3 SRS 回调接口（新增 `LiveRtmpHookController`）

SRS 的 `http_hooks` 是匿名 POST，**不能挂 `@SaCheckLogin`**；安全靠 URL 上的 `secret` + 内网 IP 白名单。

```java
@Tag(name = "10-直播-RTMP 回调")
@RestController
@RequestMapping("/api/live/rtmp")
@RequiredArgsConstructor
public class LiveRtmpHookController {

    private final LiveRtmpHookService hookService;

    @PostMapping("/on_publish")
    public Map<String, Object> onPublish(@RequestParam(value = "secret", required = false) String secret,
                                         @RequestBody Map<String, Object> body) {
        return hookService.onPublish(secret, body);   // 失败返回 {"code":1}
    }

    @PostMapping("/on_unpublish")
    public Map<String, Object> onUnpublish(@RequestParam(value = "secret", required = false) String secret,
                                           @RequestBody Map<String, Object> body) {
        return hookService.onUnpublish(secret, body);
    }
}
```

服务实现要点：

```java
public Map<String, Object> onPublish(String secret, Map<String, Object> body) {
    if (!properties.getRtmpHookSecret().equals(secret)) return reject("bad secret");
    if (!"on_publish".equals(body.get("action")))        return reject("bad action");

    String stream = String.valueOf(body.get("stream"));   // 形如 123456_AbC...xyz
    String clientId = String.valueOf(body.get("client_id"));
    String param  = String.valueOf(body.get("param"));    // "?token=AbC...xyz"
    int idx = stream.indexOf('_');
    if (idx <= 0) return reject("bad stream");

    Long roomId;
    try { roomId = Long.parseLong(stream.substring(0, idx)); }
    catch (NumberFormatException e) { return reject("bad roomId"); }
    String token = parseQuery(param, "token");

    LiveRoom room = roomMapper.selectById(roomId);
    if (room == null || !room.isLiving())                 return reject("room not living");
    if (!LiveRoom.SOURCE_CAMERA.equals(room.getSourceType())) return reject("not camera room");
    if (!Objects.equals(token, room.getStreamKey()))      return reject("bad token"); // 关播后 streamKey=null
    if (!stream.equals(roomId + "_" + room.getStreamKey())) return reject("stream mismatch");

    // 单流占用：同一房间同时只允许一个推流端；TTL 用心跳超时兜底，进程崩了也会自动释放
    boolean ok = redisUtil.setIfAbsent(
            RedisKeys.liveRtmpPublisher(roomId), clientId,
            Duration.ofSeconds((long) properties.getHeartbeatSeconds() * properties.getHeartbeatTimeoutFactor()));
    if (!ok) return reject("already publishing");

    redisUtil.set(RedisKeys.liveRtmpClient(roomId), clientId, Duration.ofHours(12));
    return Map.of("code", 0);
}

public Map<String, Object> onUnpublish(String secret, Map<String, Object> body) {
    if (!properties.getRtmpHookSecret().equals(secret)) return Map.of("code", 0); // 不因鉴权失败干扰 SRS
    Long roomId = parseRoomId(body);
    String clientId = String.valueOf(body.get("client_id"));
    String current = redisUtil.get(RedisKeys.liveRtmpClient(roomId));
    // 关键：只有「当前推流者」的断流才关播。否则旧连接迟到的 on_unpublish 会把刚重连的新流杀掉
    if (current != null && !current.equals(clientId)) return Map.of("code", 0);

    redisUtil.delete(RedisKeys.liveRtmpPublisher(roomId));
    redisUtil.delete(RedisKeys.liveRtmpClient(roomId));
    // 内部关播：不能走 stop()（它校验 SecurityUtil 当前用户），抽一个 closeRoomInternal(roomId, "rtmp-unpublish")
    closeRoomInternal(roomId, "rtmp-unpublish");
    return Map.of("code", 0);
}
```

实现上建议把 `LiveRoomServiceImpl#closeRoom` 暴露成包内方法或新增 `LiveRoomLifecycleService`，
在无登录上下文时也能关播；`ban` 分支的审计逻辑保持不变。

### 4.4 主播主动结束 → 主动踢流

`stop()`/`abort()` 已经能做到「关播 + streamKey 置空」，但 SRS 上的连接不会自己断，
主播端若没收到停止信号会继续推一段时间（浪费带宽、且 `on_unpublish` 迟到会再触发一次关播）。

在 `closeRoom()` 结束前追加：

```java
String clientId = (String) redisUtil.get(RedisKeys.liveRtmpClient(roomId));
if (clientId != null && properties.isRtmpEnabled() && !TextUtil.isBlank(properties.getRtmpApiBase())) {
    // SRS 5/6：DELETE /api/v1/clients/{client_id}，幂等，失败只记日志不阻断关播
    srsClient.kick(properties.getRtmpApiBase(), clientId);
}
redisUtil.delete(RedisKeys.liveRtmpClient(roomId));
redisUtil.delete(RedisKeys.liveRtmpPublisher(roomId));
```

`SrsClient` 用现有 OkHttp/WebClient 发 DELETE 即可；超时 1s，异常吞掉（关播是主流程，踢流是尽力而为）。

### 4.5 心跳不冲突

App 仍按 `heartbeatSeconds` 调 `/heartbeat`（15s 一次）。这与 SRS 回调是两条独立链路：

- App 正常结束 → `stop` → 踢流 → SRS 回调 `on_unpublish` → 幂等关播（第二次直接返回）。
- App 崩溃/断网 → 心跳停止，60s 后巡检自动关播；SRS 因 TCP 断开触发 `on_unpublish`，可能更早关播。
- SRS 被运维重启 → 心跳还在但流已断；`on_unpublish` 不会来，靠心跳超时关播（最多 60s 黑屏）。可接受。

---

## 6. SRS 部署（方案 A，运维）

### 5.1 docker-compose

```yaml
services:
  srs:
    image: ossrs/srs:6
    restart: unless-stopped
    ports:
      - "1935:1935"   # RTMP 推流（公网/局域网可达）
      - "8080:8080"   # HTTP-FLV / HLS（公网）
      - "1985:1985"   # HTTP API（只给后端内网访问，不要暴露公网）
    volumes:
      - ./srs.conf:/usr/local/srs/conf/srs.conf:ro
      - ./media:/data/hls          # HLS 落盘目录，Nginx 也挂这个目录
    command: ["./objs/srs", "-c", "conf/srs.conf"]
```

### 5.2 `srs.conf`

```conf
listen              1935;
max_connections     1000;
srs_log_tank        console;

http_server {
    enabled         on;
    listen          8080;
    dir             ./objs/nginx/html;
}

http_api {
    enabled         on;
    listen          1985;
}

vhost __defaultVhost__ {
    http_hooks {
        enabled         on;
        on_publish      http://im-server:8080/api/live/rtmp/on_publish?secret=CHANGE_ME;
        on_unpublish    http://im-server:8080/api/live/rtmp/on_unpublish?secret=CHANGE_ME;
    }

    # 低延迟：给 App 观看端可选 HTTP-FLV
    http_remux {
        enabled     on;
        mount       [vhost]/[app]/[stream].flv;
    }

    hls {
        enabled         on;
        hls_path        /data/hls;
        hls_fragment    2;
        hls_window      10;
        hls_m3u8_file   [stream].m3u8;
        hls_ts_file     [stream]-[seq].ts;
    }

    play {
        gop_cache       on;
        queue_length    10;
        mw_latency      100;
    }
}
```

落盘结果（`app=live`、`stream={roomId}_{streamKey}`）：

```
/data/hls/{roomId}_{streamKey}.m3u8
/data/hls/{roomId}_{streamKey}-0.ts …
```

### 5.3 Nginx 对外播放（沿用现有签名）

```nginx
# 手机开播的 HLS：路径 /live/rtmp/{stream}.m3u8，与 signer.sign("rtmp/{stream}.m3u8") 一致
location /live/rtmp/ {
    alias /data/hls/;
    # 只对清单验签；TS 分片名含 24 位随机 streamKey，靠不可猜性保护
    location ~ \.m3u8$ {
        secure_link $arg_sign,$arg_expire;
        secure_link_md5 "$uri$arg_expire<IM_LIVE_SIGN_SECRET>";
        if ($secure_link = "") { return 403; }
        if ($secure_link = "0") { return 410; }
        add_header Cache-Control "no-cache";
    }
    expires 10s;
}
```

注意：

1. `secure_link_md5` 的密钥必须与 `im.live.sign-secret` 完全一致，且是 **base64url 无填充** 比对。
2. `alias` 末尾斜杠不能丢；`$uri` 含 `/live/rtmp/` 前缀，签名就是这么算的。
3. 如果 SRS 与 Nginx 不在同一台机器，用共享存储或 Nginx 直接反代 SRS 的 8080（`proxy_pass http://srs:8080/hls/`），
   此时 `hls_path` 与 `alias` 要对应同一目录。

### 5.4 端口与安全

| 端口 | 暴露范围 | 说明 |
|---|---|---|
| 1935 | 公网/局域网 | RTMP 推流；**明文**，token 会出现在 URL 与 SRS 访问日志 |
| 8080 | 公网 | HTTP-FLV / HLS；只读 |
| 1985 | 仅内网 | SRS HTTP API，能踢流，绝不能暴露公网 |
| 8080(后端) | 仅内网 | SRS 回调后端；用 `secret` + IP 白名单双保险 |

- 自签 HTTPS 与本方案无关：RTMP 不走 TLS。若要求加密推流，需 RTMPS（SRS 配 `rtmp_server` + 证书）或把推流限制在局域网/VPN。
- SRS 日志会记录完整推流 URL（含 token）。生产建议 `srs_log_level warn`，并把访问日志做脱敏，避免 `streamKey` 泄露。
- `streamKey` 关播即置空，泄露的旧地址无法再推流；但直播期间泄露等于别人能抢推（`on_publish` 的单流占用会挡住第二个连接）。

---

## 7. App 端对接契约（已实现）

| 环节 | App 行为 |
|---|---|
| 开播 | `POST /api/live/start`，body：`{title, cover?, notice?, sourceType:"camera", resolution:"720p", bitrateKbps:2000}` |
| 推流地址 | 优先用响应里的 `rtmpPushUrl`（必须 `rtmp(s)://host/app/stream`，多余斜杠/缺 stream 会被拒绝）；为空或不合法时读本地设置 `im_live/rtmp_base`，自动补 scheme、去重复 `/live`；**填成 `http(s)://` 会直接拒绝并说明原因**。WHIP 模式见下一行 |
| 推流方式 | 设置 → 高级设置 → 推流方式（`im_live/uplink` = `whip` / `rtmp`，**默认 WHIP**）。WHIP 模式优先读响应 `whipUrl`，其次本地 `im_live/whip_base` 拼 `?app=live&stream=..&token=..`；预览改用 `SurfaceViewRenderer` |
| 开播失败收尾 | 从未推流成功 → 调 `POST /api/live/{roomId}/abort` 直接删房（列表与后台都不会留下「已结束」空房间）；真播过再断开 → 调 `POST /api/live/{roomId}/stop` 保留记录 |
| 推流参数 | 720p/1080p、1500/2500/4000 kbps；H.264 + AAC；前后摄像头可切；离开页面即停播 |
| 心跳 | 每 `heartbeatSeconds` 调 `POST /api/live/{roomId}/heartbeat`；返回 `false` 视为直播被结束，立即停推并提示 |
| 结束 | 用户点结束 → 停推 → `POST /api/live/{roomId}/stop` |
| 观看 | 依旧用 `playUrl`（HLS）拉起 ExoPlayer；签名过期重新拉房间详情 |
| 失败兜底 | `start` 失败展示后端 `message`；`rtmpPushUrl` 为空且未配置服务器地址时提示去「设置 → 高级设置 → RTMP 服务器地址」填写 |

错误码（后端已有，App 直接展示 `message`）：`LIVE_DISABLED`、`LIVE_NOT_CONFIGURED`、
`LIVE_ALREADY_LIVING`、`LIVE_ROOM_NOT_FOUND`、`LIVE_FORBIDDEN`（心跳/关播非主播本人）。

---

## 8. 联调步骤与验证命令（方案 A）

1. **只验后端**（不需要手机）：用 ffmpeg 模拟推流
   ```bash
   ffmpeg -re -i test.mp4 -c:v libx264 -preset veryfast -g 50 -c:a aac \
     -f flv "rtmp://192.168.1.10:1935/live/{roomId}_{streamKey}?token={streamKey}"
   ```
   预期：`on_publish` 返回 `code:0`；`/data/hls/` 出现 `.m3u8` 与 `.ts`。
   推错 token 应被拒绝（SRS 日志 `on_publish failed`）。
2. **验播放签名**：把 `start` 返回的 `playUrl` 用 curl 拉一次，应 200 且内容是 m3u8；
   把 `sign` 改掉应 403。
3. **验踢流**：对直播中的房间调 `POST /api/live/{roomId}/stop`，ffmpeg 应立即报错退出；
   1~3s 内房间变 `已结束`。
4. **验断流关播**：直接 Ctrl+C 杀掉 ffmpeg，不发 stop；`on_unpublish` 应把房间关成已结束
   （日志里 `endReason=rtmp-unpublish`）。
5. **看 SRS 状态**：
   ```bash
   curl http://127.0.0.1:1985/api/v1/streams/ | jq
   curl http://127.0.0.1:1985/api/v1/clients/ | jq
   ```
6. **手机端全链路**：我的 → 手机开播 → 开始直播 → 用另一账号进房间看画面/弹幕 → 结束直播。

---

## 9. 常见问题

| 现象 | 排查点 |
|---|---|
| App 提示「后端未下发 rtmpPushUrl」 | `im.live.rtmp-enabled=false` 或没配 `rtmp-push-base`；或 `sourceType` 不是 `camera` |
| 推流被立即拒绝 | `on_publish` 校验失败：`secret` 不匹配、房间非直播中、`token` 与 `streamKey` 不一致、同房间已有推流（Redis 占位未过期） |
| 推流成功但观看 404 | Nginx `alias` 指向的目录与 SRS `hls_path` 不一致；或 `playUrl` 仍是旧路径（`detail()` 未按分支返回） |
| 观看 403 | `secure_link_md5` 密钥与 `sign-secret` 不一致；或密钥写成十六进制（必须 base64url） |
| 首帧黑屏 3~5s | HLS 切片延迟属正常；要更快就改用 `http_remux` 的 HTTP-FLV：`http://host:8080/live/{stream}.flv` |
| 结束后画面还活着 | `stop` 未踢流（`rtmp-api-base` 未配/不可达），等 SRS 推流端 TCP 超时或心跳巡检 |
| 声音缺失 | App 端未授予 `RECORD_AUDIO`；或 SRS 配置未开音频转码（纯 RTMP 转发不需要转码，默认透传） |
| 断流后房间立刻变已结束，但主播重连失败 | 重连必须重新走 `start` 拿新 `roomId/streamKey`；旧 `streamKey` 已置空，不能复用 |

---

## 10. 需要后端确认的 3 件事

1. `rtmpPushUrl` 的字段名是否就按本文约定（App 已按此读取；若改名需要同步改 App）。
2. `playUrl` 是否接受 `rtmp/` 子路径（本文方案），还是希望 SRS 直接输出到旧的
   `{roomId}/{streamKey}/index.m3u8`（后者 SRS 做不到，需要额外软链/改名服务）。
3. SRS 与 Nginx 是否同机部署（决定 `hls_path` 用共享目录还是 Nginx 反代 8080）。

---

## 11. 方案 B：WHIP（WebRTC over HTTPS）实现要点

> 适用前提：**1935 不能放通，只能走 443/8088**，且希望延迟 <1s 或弱网体验更好。
> 客户端当前**不支持**此方案，落地需要新增一个推流实现（见 11.4）。

### 11.1 链路

```
手机 App(libwebrtc) ──HTTPS POST SDP──▶ Nginx(/whip/) ──▶ SRS 1985 /rtc/v1/whip/
                                                    │
                                                    ├─ DTLS-SRTP(媒体走 UDP 8000)
                                                    ├─ rtc_to_rtmp ─▶ HLS/FLV（沿用现有 playUrl）
                                                    └─ http_hooks  on_publish / on_unpublish
```

- 信令走 HTTPS（443/8088），媒体走 UDP（SRS `rtc_server.listen 8000`），必须放通 8000/udp。
- 观看端可以不改：SRS `rtc_to_rtmp on` 把 WebRTC 流转成 RTMP，再落 HLS，现有签名 `playUrl` 直接可用。
- 想观看也 <1s，再单独提供 `whepUrl`（SRS `/rtc/v1/whep/`），客户端换 WebRTC 播放器。

### 11.2 SRS 6 配置增量

```conf
rtc_server {
    enabled     on;
    listen      8000;                  # UDP 媒体端口
    candidate   192.168.1.10;          # ★ 必须填客户端可达的 IP/域名，否则 ICE 连不上
}

vhost __defaultVhost__ {
    rtc {
        enabled     on;
        rtmp_to_rtc on;
        rtc_to_rtmp on;                # WebRTC 推流 → RTMP/HLS，观看端无需改动
    }
    http_hooks {
        enabled         on;
        on_publish      http://im-server:8080/api/live/rtmp/on_publish?secret=CHANGE_ME;
        on_unpublish    http://im-server:8080/api/live/rtmp/on_unpublish?secret=CHANGE_ME;
    }
}
```

Nginx 反代（避免把 SRS 1985 暴露公网；`proxy_buffering off` 必须加）：

```nginx
location /whip/ {
    proxy_pass http://127.0.0.1:1985/rtc/v1/whip/;
    proxy_http_version 1.1;
    proxy_set_header Host $host;
    proxy_buffering off;
    proxy_read_timeout 30s;
    client_max_body_size 2m;
}
```

### 11.3 后端契约（与方案 A 的差异）

`start` 在 `sourceType=camera` 时改为下发 **`whipUrl`**（保留 `rtmpPushUrl` 作为降级，App 优先 `whipUrl`）：

```java
if (properties.isWhipEnabled() && LiveRoom.SOURCE_CAMERA.equals(room.getSourceType())) {
    String base = properties.getWhipBase();   // https://im.example.com/whip
    result.put("whipUrl", base + "/?app=live&stream=" + room.getId() + "_" + room.getStreamKey()
            + "&token=" + room.getStreamKey());
}
```

- 回调复用同一套 `on_publish/on_unpublish`：SRS 对 WHIP 发布同样会带 `app=live`、
  `stream={roomId}_{streamKey}`、`param=?app=..&stream=..&token=..`，校验逻辑与 §5.3 完全一致。
- `playUrl` 分支不变（HLS 由 `rtc_to_rtmp` 产出），签名、防盗链、回放都不用动。
- 踢流同样用 `DELETE /api/v1/clients/{client_id}`；WHIP 会话在 SRS 的 clients 列表里可见。
- 新增配置：`im.live.whip-enabled`、`im.live.whip-base`（形如 `https://host:8088/whip`）。

### 11.4 手机端改动（已实现）

- 推流实现：[WhipStreamManager.kt](../../app/src/main/java/com/im/nativeapp/core/live/WhipStreamManager.kt)，
  复用 `WebRtcSupport` 的全局 PeerConnectionFactory 与 EGL 上下文；Camera2 采集 + 麦克风 →
  `addTrack` → `createOffer` → 等 ICE gathering（最多 3s）→ `POST application/sdp` 到 `whipUrl`
  → `setRemoteDescription(answer)`。
- UI：[GoLiveScreen.kt](../../app/src/main/java/com/im/nativeapp/ui/live/GoLiveScreen.kt) 在 WHIP 模式下用
  `SurfaceViewRenderer` 预览（RTMP 仍用 RootEncoder 的 `OpenGlView`），支持前后摄切换。
- 开关：设置 → 高级设置 → **推流方式**（RTMP / WHIP，**默认 WHIP**）+ **WHIP 服务地址**
  （`SharedPreferences: im_live / uplink`、`whip_base`）；切换后重新进入「手机开播」生效。
- 地址优先级：后端 `whipUrl` → 本地 `whip_base` 拼
  `{base}?app=live&stream={roomId}_{streamKey}&token={streamKey}`；两者都不可用时报错并弹窗。
- 降级：设置回 RTMP 即恢复原链路，两套实现互不影响（状态按当前模式分别收集）。
- 已知限制：**网络封 UDP 时 WebRTC 连不上**（需 TURN/TCP 兜底，复杂度高）；部分机型后台采集受限，
  仍要前台服务保活（与现在一致）。

### 11.5 验证

1. 用 SRS 自带的 WHIP 测试页（`http://host:8085/players/whip.html`，若启用）或 OBS 30+ 的 WHIP 输出推一路，
   确认 `on_publish` 返回 `code:0`、HLS 落盘、现有 `playUrl` 能播。
2. 手机端接入后检查：ICE 状态 `CONNECTED`、首帧时间（目标 <1.5s）、断网 3s 恢复、退出页面停流。
3. 弱网对比：同一地点用方案 A/B 各推 3 分钟，记录卡顿次数与延迟，作为最终选型依据。

---

## 12. 本次日志暴露的问题（排错必读）

日志：

```
rtmpPushUrl=（空）
选用推流地址 url=rtmp://http:10.84.51.197:8088/live/2126922234410893314_UhQR...
RTMP 连接失败：Endpoint malformed, should be: rtmp://ip:port/appname/streamname
```

结论与处理：

1. **设置里填的是 `http://10.84.51.197:8088`**。8088 是 Web/媒体端口，不是 RTMP 端口；
   旧逻辑直接加 `rtmp://` 前缀，主机名变成了 `http:`，服务端只能判 `Endpoint malformed`。
   → 已修：填 `http(s)://` 时客户端直接拒绝并说明原因；设置保存时也会拦截。
2. **后端没有下发 `rtmpPushUrl`**，说明 RTMP 功能还没上线（`rtmp-enabled=false` 或字段未加）。
   → 需要按 §5.1/§5.2 补配置与字段；在此之前只能依赖本地地址，而本地地址必须是 `rtmp://IP:1935`。
3. **后台查不到房间是预期行为**：推流从未成功 → 客户端调 `POST /api/live/{roomId}/abort` 直接删房，
   不再留下「已结束」僵尸房间。想看到房间，必须让推流真正连上。
4. 排错顺序建议：
   `设置地址是否为 rtmp://IP:1935` → `1935 是否放通/SRS 是否在跑` →
   `start 是否返回 rtmpPushUrl` → `on_publish 是否 code=0` → `streamKey 是否已被占用`。
   客户端弹窗「复制全部」已包含以上全部上下文，可直接粘贴给后端。
