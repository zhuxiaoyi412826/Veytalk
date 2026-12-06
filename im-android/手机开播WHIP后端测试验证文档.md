# 手机开播（WHIP）后端测试与修改验证文档

> 适用环境：`im-android` 客户端（默认 WHIP）、后端 `im-live`、SRS 6、Nginx。
> 本文用于**逐阶段验收**：每一步都有命令、期望结果、失败判定和修复动作。
> 修改项清单见 [手机开播WHIP对接修改清单.md](./手机开播WHIP对接修改清单.md)，
> 方案对比见 [手机开播RTMP后端对接文档.md](./手机开播RTMP后端对接文档.md)。

---

## 1. 环境现状（2026-11-29 实测）

| 探测项 | 结果 | 结论 |
|---|---|---|
| `10.84.51.197:8088` TCP | 可连接 | 端口有服务 |
| `http://127.0.0.1:8088/` | `404 not found`，带 `Access-Control-Allow-Methods: GET, HEAD, PUT, OPTIONS` | 8088 是 **HTTP 静态/媒体服务**，不是 Nginx、不是 SRS |
| `http://127.0.0.1:8088/whip` | 404 `not found` | 该服务没有 WHIP 路由，**不能作为 WHIP 入口** |
| `127.0.0.1:1985` | `Connection refused` | **SRS 未运行** |
| `10.84.51.197:443` | 无法连接 | 当前没有 HTTPS 入口 |
| 客户端表现 | `Unable to parse TLS packet header` → 改 http 后 `404 not found` | 与上表一致：地址指向了 8088，且没有 SRS |

**目标状态**：SRS 6 在跑（1935/8080/1985/8000udp），`1985/rtc/v1/whip/` 可用；
App 推流地址指向 SRS；后端 `start` 返回 `whipUrl` 与新的 `playUrl`。

---

## 2. 测试前置：SRS 部署检查

### 2.1 最小 `srs.conf`

```conf
listen              1935;
max_connections     1000;
srs_log_tank        console;

http_server { enabled on; listen 8080; dir ./objs/nginx/html; }
http_api    { enabled on; listen 1985; }

rtc_server {
    enabled     on;
    listen      8000;
    candidate   10.84.51.197;     # 手机可达的地址，不能是 127.0.0.1
}

vhost __defaultVhost__ {
    rtc { enabled on; rtmp_to_rtc on; rtc_to_rtmp on; }
    hls {
        enabled       on;
        hls_path      /data/hls;
        hls_fragment  2;
        hls_window    10;
        hls_m3u8_file [stream].m3u8;
        hls_ts_file   [stream]-[seq].ts;
    }
    # 第一轮先关闭，跑通推流/播放后再开启（见 Phase 5）
    http_hooks { enabled off; }
}
```

### 2.2 启动（Windows + Docker Desktop）

```powershell
docker run -d --name srs --restart unless-stopped `
  -p 1935:1935 -p 1985:1985 -p 8080:8080 -p 8000:8000/udp `
  -v D:\srs\srs.conf:/usr/local/srs/conf/srs.conf `
  -v D:\srs\hls:/data/hls `
  ossrs/srs:6 ./objs/srs -c conf/srs.conf
```

### 2.3 防火墙（必做，否则信令 201 但画面连不上）

```powershell
New-NetFirewallRule -DisplayName "SRS RTC 8000 UDP" -Direction Inbound -Protocol UDP -LocalPort 8000 -Action Allow
New-NetFirewallRule -DisplayName "SRS RTMP 1935" -Direction Inbound -Protocol TCP -LocalPort 1935 -Action Allow
```

---

## 3. 分阶段验收

> 每阶段通过后再进入下一阶段；失败时不要跳步。
> PowerShell 5 注意：URL 不要带反引号；空 body 用 `-d "x"`（PS5 会丢弃空字符串参数）。

### Phase 0：端口与进程

```powershell
docker ps
netstat -ano | findstr ":1985"
Test-NetConnection 10.84.51.197 -Port 1985 -InformationLevel Quiet
Test-NetConnection 10.84.51.197 -Port 8080 -InformationLevel Quiet
```

**期望**：`docker ps` 有 `ossrs/srs:6`；1985、8080 均为 `True`。

**失败**：1985 不通 → `docker logs srs`；容器没起 → 检查 `srs.conf` 路径与挂载。

### Phase 1：SRS API 存活

```powershell
curl.exe -i "http://127.0.0.1:1985/api/v1/versions"
curl.exe -i "http://127.0.0.1:1985/api/v1/streams/"
```

**期望**：`HTTP/1.1 200`，JSON 含 `"code":0`。

### Phase 2：WHIP 端点可达

```powershell
curl.exe -i -X POST "http://127.0.0.1:1985/rtc/v1/whip/?app=live&stream=test&token=test" -H "Content-Type: application/sdp" -d "x"
```

| 返回 | 判定 | 动作 |
|---|---|---|
| `400` + JSON（SDP 解析错误） | ✅ 端点正常 | 进入 Phase 3 |
| `404` | ❌ 未开 RTC | 检查 `rtc_server.enabled on`、`vhost rtc.enabled on` |
| 连接失败 | ❌ SRS 未起 | 回 Phase 0 |

### Phase 3：手机推流（WHIP，直连 SRS）

App 设置：

```
推流方式：WHIP
WHIP 服务地址：http://10.84.51.197:1985/rtc/v1/whip
```

保存后**退出并重新进入「手机开播」**（模式在进入页面时读取）。

**期望日志顺序**：

```
选用推流地址（WHIP）url=http://10.84.51.197:1985/rtc/v1/whip/?app=live&stream=...
WHIP 采集就绪：1280x720@30
WHIP createOffer 成功，等待 ICE 收集
WHIP 信令响应 http=201
WHIP 连接状态=CONNECTED
```

**失败对照**：

| 日志 | 原因 | 动作 |
|---|---|---|
| `WHIP 信令失败 HTTP 404` | 地址少 `/whip` 或指向 8088 | 改正地址；确认安装最新 APK |
| `Unable to parse TLS packet header` | https 打了明文端口 | 改用 `http://`（内网）或换 443 |
| `Connection refused` | SRS 未起 | 回 Phase 0 |
| `WebRTC 连接失败` | 8000/udp 未放通 / candidate 错误 | 查防火墙与 `candidate` |
| `idle` 且无 CONNECTED | ICE 未连通 | `curl 1985/api/v1/clients/` 看是否在握手 |

### Phase 4：SRS 侧确认流已进来

```powershell
curl.exe "http://127.0.0.1:1985/api/v1/streams/"
```

**期望**：返回的 JSON 里能看到 `stream` 为 `{roomId}_{streamKey}`、`app` 为 `live`。

### Phase 5：播放（Nginx 之前先用 SRS 8080 验证）

SRS 直接出 HLS：

```powershell
curl.exe -i "http://127.0.0.1:8080/live/{roomId}_{streamKey}.m3u8"
```

**期望**：`200` + m3u8 文本，包含 `#EXTINF` 与 `.ts` 分片。

浏览器直接打开该地址应能播放（延迟 3~6s 属正常）。
这一步通过，说明 `rtc_to_rtmp` + HLS 正常，剩下的只是 Nginx 路径与签名。

### Phase 6：后端接口验收

用 App 日志或带 `satoken` 的请求检查 `POST /api/live/start` 返回值：

| 字段 | 期望 |
|---|---|
| `whipUrl` | `http(s)://.../whip/?app=live&stream={roomId}_{streamKey}&token={streamKey}`（或为空、由客户端本地拼接） |
| `playUrl` | `.../live/rtmp/{roomId}_{streamKey}.m3u8?expire=..&sign=..`（**不能**再是 `/hls/{roomId}/{streamKey}/index.m3u8`） |
| `streamKey` | 24 位，只下发一次 |
| `heartbeatSeconds` | 15 |

再验 `GET /api/live/{roomId}`（detail）返回的 `playUrl` 与 start 完全一致（否则后进房观众 404）。

### Phase 7：签名与 Nginx 转发

Nginx 配置生效后：

```powershell
$u = "<start 返回的 playUrl>"
curl.exe -i $u                      # 期望 200 + m3u8
curl.exe -i ($u -replace "sign=.*","sign=bad")   # 期望 403
```

**失败**：403 → `secure_link_md5` 密钥与 `sign-secret` 不一致，或签名用了十六进制（必须 base64url 无填充）；
404 → `alias` 目录与 SRS `hls_path` 不一致。

### Phase 8：回调、鉴权、关播（开启 http_hooks 后）

1. `srs.conf` 打开 `http_hooks`，填后端 `on_publish/on_unpublish`（带 `secret`）；
2. 重推：`on_publish` 日志应 `code=0`；把 `token` 改错应被拒（SRS 日志 `on_publish failed`）；
3. 手机点「结束直播」：后端 `stop` → 踢流 → SRS `on_unpublish`（`endReason=rtmp-unpublish`），房间变已结束；
4. 直接断网/停推：`on_unpublish` 应关房；后端心跳超时（60s）作为兜底；
5. 重复推流：同房间第二路应被 `already publishing` 拒绝。

### Phase 9（可选）：HTTPS 收敛

- 在 443 上启用 Nginx（自签证书按 `md/开发/手机真机调试HTTPS配置指南.md`）；
- `location /whip/ { proxy_pass http://127.0.0.1:1985/rtc/v1/whip/; proxy_buffering off; }`；
- App 地址改 `https://10.84.51.197/whip`；重复 Phase 3~5。
- 注意：媒体仍走 **8000/udp**，与 443 无关。

---

## 4. 修改项验收清单（对应后端改动）

| # | 修改项 | 验收方法 | 通过标准 |
|---|---|---|---|
| 1 | `LiveProperties` 新增 whip 配置 | 启动日志/配置中心 | `whip-enabled=true`、`whip-base` 非空 |
| 2 | `start()` 下发 `whipUrl` | App 日志 `start 响应` | `whipUrl=` 非空且格式正确 |
| 3 | `LiveUrlSigner.cameraPlayUrl()` | 看返回值 | `.../live/rtmp/{roomId}_{streamKey}.m3u8?...` |
| 4 | `detail()` playUrl 同步 | 调 `GET /api/live/{roomId}` | 与 start 的 `playUrl` 一致 |
| 5 | `on_publish/on_unpublish` | 推错 token / 断流 | 错 token 被拒；断流后房间已结束 |
| 6 | 关播踢流 | 点结束直播 | SRS clients 列表里会话消失 |
| 7 | 零 DDL | 数据库检查 | 无新增表/字段 |

---

## 5. 日志定位速查

| 来源 | 关键日志 | 含义 |
|---|---|---|
| App | `选用推流地址（WHIP）url=...` | 实际使用的地址，先看这里 |
| App | `WHIP 信令响应 http=201` | SDP 被 SRS 接受 |
| App | `WHIP 连接状态=CONNECTED` | 媒体通道已建立 |
| App | `WHIP ICE gathering=COMPLETE` | 本地候选收集完成（正常必经） |
| SRS | `on_publish ... code=0` | 回调放行 |
| SRS | `rtc ... publish` / `RTC publisher` | WebRTC 推流已注册 |
| 后端 | `开播: roomId=..., source=camera` | 房间创建成功 |
| 后端 | `endReason=rtmp-unpublish` | 断流触发的关播 |

---

## 6. 回归项（改完必须复测）

- [ ] 桌面端 `sourceType=screen` 的 HLS-PUT 开播仍正常（不受 WHIP 改动影响）
- [ ] App 设置切回 RTMP 后，SRS 1935 推流仍可用（降级路径）
- [ ] 心跳 15s 正常，超时 60s 关播生效
- [ ] 弹幕 WS 正常（`/ws/live/danmaku/{roomId}`）
- [ ] 观看列表/详情/回放/封禁不受影响
- [ ] 关播后 `playUrl` 立即失效（`streamKey` 置空）

---

## 7. 交付判定

以下全部满足才算「手机开播对接完成」：

1. Phase 1~5 全绿（SRS 可推、可看）；
2. 后端 `start` 返回 `whipUrl` 且 `playUrl` 为新路径，`detail` 一致；
3. Phase 8 回调鉴权与断流关播生效；
4. 回归项 6 条全部通过。
