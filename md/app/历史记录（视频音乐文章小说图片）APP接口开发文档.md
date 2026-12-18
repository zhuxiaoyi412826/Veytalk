# APP 端对接指南：历史记录（最近观看 / 阅读）

> 面向对象：im-android（原生安卓）开发，同时给出网页端 im-ui 的统一入口实现指引（见 §9）。
> 覆盖范围：**视频 / 音乐 / 文章 / 小说（含书籍） / 图片** 五个板块的「我最近看过什么」——即用户点开过的内容按最近浏览时间倒序汇总，可分板块筛选、可清空、点击可重新打开，小说还兼作跨设备续读进度。
>
> **★ 重要前提：后端接口已全部实现，本功能零后端改动、零 DDL。** 历史记录复用「全板块互动」模块（`/api/live/interaction`）在 V1.0.21 已落地的 `im_work_history` 表与四个端点（上报 / 分页 / 清空 / 现查目标）。APP 按本文契约对接即可；网页端各板块「我的 → 历史」子页签也已在用同一套接口，本次网页端要补的只是**一个跨板块的统一历史入口**（§9），后端同样不用动。
>
> 本文与《内容板块（文章图片音乐小说）APP接口开发文档.md》§7.4 是同一套接口的**专题展开**：那份文档把历史当互动的一小节带过，本文把它抽成一个独立功能讲透，并补上该文档没展开的**视频板块**历史。

---

## 0. 通用约定（所有接口都适用）

| 项 | 说明 |
|---|---|
| Base URL | 后端根地址，例：`http://<host>:8080`。下文路径都带 `/api` 前缀。 |
| 认证头 | **本文所有接口都需登录**，请求头带 `satoken: <APP当前登录token>`（头名以后端下发的 `tokenName` 为准，默认 `satoken`）。 |
| Content-Type | 全部为 JSON 接口，`application/json`。 |
| 统一响应体 | 所有接口都返回 **HTTP 200** + JSON 信封：`{ "code": 200, "success": true, "data": ..., "message": "...", "traceId": "...", "timestamp": ... }`。判断成功只看 `code == 200`（或 `success == true`），**不要用 HTTP 状态码判断业务成败**。 |
| 分页信封 | 分页接口的 `data` 是 MyBatis-Plus `Page`：`{ "records": [...], "total": 123, "size": 15, "current": 1, "pages": 9 }`。**列表取 `data.records`，总条数取 `data.total`**；`current` 从 1 开始。 |
| ID 精度 | `id`、`targetId`、`bookId`、`fileId` 等是雪花 ID（19 位，JSON 里是数字）。Android 侧**一律用 `Long` 或 `String` 承接，切勿用 32 位 `int`**，避免精度丢失。 |
| 时间字段 | `time`（历史行的最近浏览时间）为 `LocalDateTime`，JSON 形如 `"2026-12-17T08:30:00"`。 |
| 未登录/失效 | `code == 1002`（登录失效）、`code == 2010`（被顶下线）→ APP 跳登录。`code == 1003` 无权限。 |

### 0.1 常用错误码

| code | 含义 | 历史功能里的触发点 | APP 处理建议 |
|---|---|---|---|
| 200 | 成功 | — | — |
| 1001 | 请求参数有误 | 上报时 `board` 不在白名单、`targetId` 非法（≤0） | 上报是静默接口，正常不会触发；触发说明代码传错了 board |
| 1002 | 未登录 / 登录失效 | 任意接口 | 跳登录 |
| 1004 | 资源不存在 | **点击历史行「现查目标」时目标已被作者删除/下架** | 提示「内容不存在或已下架」并刷新历史列表（该行已成死行） |
| 1010 | 操作过于频繁 | 命中限流 `@RateLimit`（上报 300/分、清空 10/分） | 弹 `message`，清空按钮置灰几秒 |
| 2010 | 账号已在其他设备登录 | 任意接口 | 跳登录 |

> **上报（§3）与进度查询（§7）都设计为「静默失败」**：浏览历史是附属数据，拉不到/报不上都不该打扰用户看内容。APP 侧对这两个接口用 `try/catch` 吞掉异常即可，不弹 toast。真正需要处理错误的是**查询列表**（§4）、**点击打开**（§5）、**清空**（§6）。

### 0.2 板块码 board（历史功能的主键之一）

历史行用 `board` + `targetId` 唯一定位一个被浏览对象。`board` 取值固定为下表六个，**上报与查询都必须用这套枚举**：

| board | 含义 | targetId 指向 | 点击后打开 |
|---|---|---|---|
| `video` | 视频 | 视频作品 ID | 视频播放页 |
| `image` | 图片（图集） | 图集作品 ID | 图集弹层 |
| `music` | 音乐 | 音乐作品 ID | 音频播放器 |
| `article` | 文章 | 文章 ID | 文章详情页 |
| `novel` | 小说的**章节 / 单篇** | 章节行 ID（`im_live_novel.id`） | 阅读器 |
| `novel_book` | 小说的**整本书** | 书籍 ID（bookId） | 章节网格页 |

- 用户口头的「小说历史」在数据上分两种：读过**某一章**记 `novel`（带 `bookId` + `progress`，用于续读），把**整本书加入书架/点开书**记 `novel_book`。做「小说」筛选时通常两个都要（见 §4.2 的逗号多板块）。
- 传白名单外的 board，上报回 `1001`，查询/清空回 `1001`。

### 0.3 受控媒体地址（历史行的封面 / 点击后打开的图音视频）

历史行里的 `coverUrl`，以及 §5「现查目标」返回的 `coverUrl` / `imageUrls[]` / `fileUrl`，都是**长期受控地址**，形如：

```
/api/file/download/{fileId}
```

这类地址**不能直接塞进 `<img src>` / 播放器 URL**（无登录头会 401）。APP 有两种正确取字节方式（与内容板块文档 §0.2 一致）：

- **方式 A（推荐，能带请求头时）**：用带 `satoken` 头的请求 `GET {BASE}/api/file/download/{fileId}` 拿字节流，再交给 Glide（图片/封面）/ ExoPlayer（音频、视频）渲染。支持 `If-None-Match` 协商缓存（内容未变回 HTTP 304）。
- **方式 B（加载器不便加头时）**：先 `GET {BASE}/api/file/{fileId}/url` 换一条**带短时票据的临时直链**（`data` 是完整 URL 字符串），票据在 query 上，可直接交给加载器；**票据会过期，勿落库、勿长期缓存**。

> `coverUrl` 可能为 `null`（作者没传封面的音乐/小说、无封面文章）：APP 用板块名做占位图（如「音乐」「小说」文字块），不要拿 null 去请求。

---

## 1. 功能全景与现状

### 1.1 这个功能长什么样

一个「历史记录」页（或弹窗），展示当前登录用户**最近点开看过的内容**，形态类似 B 站/抖音的「观看历史」：

```
┌─────────────────────────────────────────────┐
│  历史记录              [全部|视频|音乐|文章|小说|图片]  清空 │  ← 顶部分板块筛选 + 清空
├─────────────────────────────────────────────┤
│ ┌────┐ 周末的山间                              │
│ │封面│ 图片 · 12-17 08:30                       │  ← 一行一条，封面+标题+板块+时间
│ └────┘                                          │
│ ┌────┐ 雨夜即兴                                 │
│ │封面│ 音乐 · 12-16 21:05                       │
│ └────┘                                          │
│ ┌────┐ 第一章 长夜            读至 35%          │  ← 小说章节行带续读进度
│ │封面│ 小说 · 12-16 20:40                       │
│ └────┘                                          │
│              （上拉加载下一页）                    │
└─────────────────────────────────────────────┘
```

- **排序**：按最近浏览时间（`update_time`）倒序，刚看过的在最上面。
- **去重**：同一个内容反复看只留一行，时间顶到最新（数据库唯一键 `uk_user_board_target` 保证，见 §10）。
- **点击**：任意行点击 → 重新打开那个内容（视频播放、图集弹层、音频播放、文章/小说阅读）。
- **清空**：一键清空（可按当前筛选的板块清，也可全清），物理删除、不可恢复。

### 1.2 三端现状（谁已经做了、谁还要做）

| 端 | 现状 | 本次要做什么 |
|---|---|---|
| **后端 im-live** | ✅ **已全部实现**：`im_work_history` 表 + 上报/分页/清空/现查目标/续读进度五个端点，V1.0.21 上线 | 无需改动 |
| **网页端 im-ui** | ⚠️ **部分实现**：历史能力已接入，但入口**分散在各板块「我的 → 历史」子页签**（视频在直播页、图片/音乐/小说在信息流页、文章在文章页），各自只看本板块，**没有跨板块的统一「历史记录」入口** | 补一个统一入口（board 传空即全板块），见 §9 |
| **APP 端 im-android** | ❌ 未实现 | 按本文 §3~§8 对接：浏览各板块内容时上报历史，做一个历史页查询/展示/点击/清空 |

> 换句话说：**后端一行都不用改**。APP 端从零对接；网页端只是把已有的分散入口再聚合一个总入口（复用现成组件 `WorkCollectList.vue`）。

---

## 2. 接口清单速览

> 「登录」列全部为「是」（本文所有接口都需 `satoken` 头）。历史相关共 5 个端点，均挂 `/api/live/interaction`。

| # | 方法 | 路径 | 限流 | 用途 | 失败处理 |
|---|---|---|---|---|---|
| H1 | POST | `/api/live/interaction/history` | 300/分 | **上报浏览历史**（upsert，小说带 bookId+progress） | 静默 |
| H2 | GET | `/api/live/interaction/history?board=` | — | **浏览历史分页**（board 空=全板块，size≤50） | 提示 |
| H3 | DELETE | `/api/live/interaction/history?board=` | 10/分 | **清空浏览历史**（物理删，board 空=全清） | 提示 |
| H4 | GET | `/api/live/interaction/target/{board}/{targetId}` | — | **现查目标打开信息**（点历史行时用） | 1004→刷新列表 |
| H5 | GET | `/api/live/interaction/progress?bookId=` | — | **小说按书查续读进度**（没读过=null） | 静默 |

配套会用到的**各板块「打开/计数」接口**（点历史行重新打开内容时，与各板块正常浏览走同一条路，见 §5、§8）：

| 板块 | 打开内容要调的接口 |
|---|---|
| video | `POST /api/live/video/{id}/play`（播放量+1）+ 用 H4 拿到的 `fileUrl` 播放 |
| image | `POST /api/live/image/{id}/play`（打开+1）+ 用 H4 拿到的 `imageUrls[]` 渲染图集 |
| music | `POST /api/live/music/{id}/play`（播放+1）+ 用 H4 拿到的 `fileUrl` 播放 |
| article | `GET /api/article/{id}`（含正文，浏览量+1） |
| novel | `GET /api/live/novel/{id}`（含正文，阅读数+1，**别再调 /play**） |
| novel_book | `GET /api/live/novel/book/{bookId}/chapters`（章节网格） |

---

## 3. 上报浏览历史 H1

> **这是历史功能的数据来源**：用户每点开一个内容，APP 就静默上报一次。不上报就不会出现在历史里。

```
POST /api/live/interaction/history
Header: satoken: <token>
Content-Type: application/json
Body: {
  "board": "video",              // 必填，见 §0.2 六个枚举之一
  "targetId": 1234567890123456,  // 必填，被浏览对象 ID（novel 为章节/单篇行 ID）
  "bookId": 0,                   // 可空，仅 novel 章节有意义（章节所属书 ID）；其余板块不传或传 0
  "progress": 0                  // 可空，0~100 进度百分比；仅小说阅读用（章内滚动位置），其余板块不传
}
Resp: { "code": 200, "data": null }
```

### 3.1 上报语义（服务端做了什么）

1. **board 白名单校验**：不在六个枚举内回 `1001`。
2. **反查目标拿快照**：服务端按 `board`+`targetId` 去对应作品表查标题与封面，写进历史行的 `title`/`coverUrl` 快照；**目标不存在（已删/ID 错）回 `1004`**。所以别拿一个不存在的 targetId 上报。
3. **upsert 去重**：同一用户对同一 `(board, targetId)` **只留一行**——
   - 首次浏览：insert 新行，`create_time` = `update_time` = 现在。
   - 再次浏览：只把 `update_time` 顶到最新（列表就按它倒序，所以刚看过的浮到最上面）；**标题/封面快照不回刷**（作者后来改了标题，历史行仍是当时看到的旧标题，这是刻意的，与收藏同一口径）。
4. **progress 的智能合并**（只对小说续读有意义）：
   - 已存在的行**重复上报时，`progress` 缺省（不传/null）= 不动既有进度**；只有**显式传了** `progress` 才刷新。→ 好处：用户重开一个章节但还没滚动，不会把上次读到的 35% 清零。
   - 服务端对 `progress` 夹取到 `0~100`（传 150 存 100，传 -5 存 0）。
5. **bookId 归零**：非 `novel` 板块即使传了 `bookId` 也会被服务端置 0；`novel` 章节传对 `bookId` 才能被 §7 的「按书查续读」命中。

### 3.2 各板块「什么时候报、报什么」——APP 触发点对照

> 与网页端现有行为逐一对齐（网页端已在这些时机上报，APP 照抄即可）。**核心原则：用户真正「打开看」了才报，列表曝光不报。**

| 板块 | 触发时机 | 上报 body | 备注 |
|---|---|---|---|
| **video** | 点开视频进入播放页时 | `{ board:"video", targetId: 视频id }` | 同时调 `POST /api/live/video/{id}/play` 计播放量 |
| **image** | 点开图集弹层时 | `{ board:"image", targetId: 图集id }` | 同时调 `POST /api/live/image/{id}/play` 计打开数 |
| **music** | 开始播放一首音乐时 | `{ board:"music", targetId: 音乐id }` | 同时调 `POST /api/live/music/{id}/play` 计播放数 |
| **article** | 打开文章详情时 | `{ board:"article", targetId: 文章id }` | 文章详情 `GET /api/article/{id}` 已使浏览量+1 |
| **novel** | 阅读某章/某篇时，**滚动节流上报** | `{ board:"novel", targetId: 章节id, bookId: 所属书id, progress: 章内百分比 }` | 详情 `GET /api/live/novel/{id}` 已使阅读数+1，**别再调 /play**；progress 随滚动更新，节流 3~5 秒报一次即可 |

- **小说的 progress 怎么算**：`progress = 当前滚动位置 / 正文总高度 × 100`，取整 0~100。它是**章内百分比**（不是整本书百分比）。用途见 §7 跨设备续读。
- **上报频率**：视频/图片/音乐/文章「打开即报一次」就够；小说因为要维护续读进度，阅读中按滚动节流多次报（服务端 upsert，多次报只是反复顶 `update_time` 和刷新 `progress`，不会产生多行）。
- **限流**：上报按用户维度 300 次/分钟，正常浏览远不会触发；挡的是脚本刷。超限回 `1010`，静默忽略即可。

### 3.3 上报示例（伪代码，Android）

```kotlin
// 通用上报（静默失败）
fun recordHistory(board: String, targetId: Long, bookId: Long? = null, progress: Int? = null) {
    scope.launch {
        runCatching {
            api.postHistory(HistoryReq(board, targetId, bookId ?: 0, progress))
        } // 失败吞掉，不打扰用户
    }
}

// 点开视频
recordHistory("video", video.id)
// 阅读小说某章，滚动到 35%
recordHistory("novel", chapter.id, bookId = chapter.bookId, progress = 35)
```

---

## 4. 查询浏览历史 H2

```
GET /api/live/interaction/history?board=&current=1&size=15
Header: satoken: <token>
Resp: { "code":200, "data": { "records":[ ...WorkInteractItemVO... ], "total":58, "size":15, "current":1, "pages":4 } }
```

| 参数 | 类型 | 默认 | 说明 |
|---|---|---|---|
| board | string | 空 | **空 = 全板块汇总**（统一历史入口就用这个）；单板块传 `video`/`image`/... 之一；**支持逗号多板块**（如 `novel,novel_book` 一次拉小说章节+书籍） |
| current | long | 1 | 页码，从 1 开始 |
| size | long | 15 | 每页条数，**上限 50**（超出服务端夹到 50） |

- **排序固定按最近浏览时间（`update_time`）倒序**，不接受外部排序参数。
- **同一内容只出现一行**（upsert 去重的结果）。
- 只返回**当前登录用户自己**的历史（服务端按 token 里的 userId 过滤，查不到别人的）。

### 4.1 WorkInteractItemVO 字段（历史行）

| 字段 | 类型 | 说明 |
|---|---|---|
| board | String | 板块：`video`/`image`/`music`/`article`/`novel`/`novel_book`（据此决定点击行为与占位图） |
| targetId | Long | 目标 ID（`novel` 为章节/单篇行 ID；`novel_book` 为 bookId） |
| bookId | Long | 小说续读：章节所属书 ID（**0 = 非小说章节**，其余板块恒 0） |
| progress | Integer | 阅读/观看进度百分比 0~100（**未维护为 0**；目前只有小说章节会 >0） |
| title | String | **快照标题**（上报当时定格，作者改名不回刷；可能为空串） |
| coverUrl | String | **快照封面**受控地址（见 §0.3），**可空** |
| time | LocalDateTime | 最近浏览时间（列表就是按它倒序排的） |

### 4.2 三种查询用法

```bash
# ① 全板块统一历史（推荐做「历史记录」总入口）
GET /api/live/interaction/history?current=1&size=20

# ② 只看视频历史
GET /api/live/interaction/history?board=video&current=1&size=20

# ③ 小说维度一次拉全（章节 + 书籍两种 board）
GET /api/live/interaction/history?board=novel,novel_book&current=1&size=20
```

- 顶部分板块筛选（§1.1 的 `[全部|视频|音乐|文章|小说|图片]`）：选「全部」→ board 传空；选「视频」→ `board=video`；选「小说」→ `board=novel,novel_book`（这样单篇章节和整本书都能出现）。
- 切换筛选时 `current` 重置为 1 重新拉。

---

## 5. 点击历史行 → 重新打开内容 H4

> 历史行的快照**只有 title/coverUrl**，不含打开内容所需的 `imageUrls`/`fileUrl`/正文。所以点击某行时，先按 `board`+`targetId` 调 H4「现查目标」拿到打开字段，再进对应页面。

```
GET /api/live/interaction/target/{board}/{targetId}
Header: satoken: <token>
Resp: { "code":200, "data": { ...按 board 返回最小打开集... } }
```

### 5.1 各板块 H4 返回字段

所有板块都先返回公共两字段：`board`（原样回显）、`id`（= targetId）。此外按板块附带：

| board | 附带字段 | 点击后怎么用 |
|---|---|---|
| `video` | `title`, `coverUrl`, **`fileUrl`**, `duration` | 用 `fileUrl`（受控，§0.3 取字节）喂 ExoPlayer 播放；进播放页同时 `POST /api/live/video/{id}/play` |
| `image` | `title`, `coverUrl`, **`imageUrls[]`** | 用 `imageUrls[]` 渲染图集弹层；同时 `POST /api/live/image/{id}/play` |
| `music` | `title`, `coverUrl`, **`fileUrl`**, `duration` | 用 `fileUrl` 播放音频；同时 `POST /api/live/music/{id}/play` |
| `article` | `title`, `coverUrl`, `status` | 走文章详情 `GET /api/article/{targetId}` 取正文（浏览量+1）；`status` 可先判是否仍已发布 |
| `novel` | `title`, **`bookId`**, `status` | 走阅读页 `GET /api/live/novel/{targetId}` 取正文（阅读+1）；`bookId>0` 时头部可给「回到本书目录」入口 |
| `novel_book` | `title`, `coverUrl`, `status` | 走章节网格 `GET /api/live/novel/book/{targetId}/chapters` |

- **目标已被删除/下架** → H4 回 `1004`：APP 提示「内容不存在或已下架」，并把该行从列表移除或刷新列表（它已是死行）。
- H4 返回的是 `Map`（键值对），不是固定 VO：APP 用宽松解析（如 `Map<String,Object>` 或按需取字段），不同 board 取的键不同。

### 5.2 点击分发（伪代码）

```kotlin
fun onHistoryRowClick(row: WorkInteractItemVO) {
    scope.launch {
        val r = runCatching { api.getTarget(row.board, row.targetId) }
        if (r.isFailure) { toast("内容不存在或已下架"); reloadHistory(); return@launch }
        val t = r.getOrThrow()
        when (row.board) {
            "video"      -> openVideoPlayer(t.fileUrl, t.title, row.targetId)   // 内部再 POST /play
            "image"      -> openImageGallery(t.imageUrls, t.title, row.targetId) // 内部再 POST /play
            "music"      -> openMusicPlayer(t.fileUrl, t.coverUrl, t.title, row.targetId)
            "article"    -> openArticleDetail(row.targetId)     // GET /api/article/{id}
            "novel"      -> openNovelReader(row.targetId, t.bookId) // GET /api/live/novel/{id}
            "novel_book" -> openBookChapters(row.targetId)      // GET /api/live/novel/book/{bookId}/chapters
        }
    }
}
```

---

## 6. 清空浏览历史 H3

```
DELETE /api/live/interaction/history?board=
Header: satoken: <token>
Resp: { "code":200, "data": null }
```

| 参数 | 说明 |
|---|---|
| board | **空 = 清空全部板块历史**；传 `video` 只清视频历史；支持逗号多板块（`novel,novel_book`） |

- **物理删除，不可恢复**（历史是用户隐私数据，清空即真删，不进回收站）。
- 只清**当前登录用户自己**的历史。
- 限流 10 次/分钟/用户，超限回 `1010`。
- **清空前务必二次确认弹窗**（「确定清空这些浏览记录吗？清空后不可恢复」），避免误触。
- **没有「单条删除」端点**：想删某一条目前只能整板块/全清。若产品需要「长按删单条」，需要后端加端点（属新功能，本文范围外，见 §11 备注）。

> 交互建议：清空按钮的语义跟随当前筛选——在「全部」页签点清空 = 全清；在「视频」页签点清空 = 只清视频历史（`board=video`）。清空后重新拉当前页。

---

## 7. 小说跨设备续读进度 H5

> 历史表顺带承载了「小说读到哪了」的进度。这一节只对**小说书籍**有意义，做「书架/书城点开一本书时恢复到上次阅读位置」时用。

```
GET /api/live/interaction/progress?bookId=2001
Header: satoken: <token>
Resp: { "code":200, "data": { ...WorkInteractItemVO... } }   // 没读过这本书回 data=null
```

- 返回**该书最近一次浏览的章节行**：`data.targetId` = 上次读到的章节 ID，`data.progress` = 章内百分比，`data.title` = 章节标题快照。
- **没读过这本书** → `data = null`（不是报错），APP 从第一章开始。
- 静默失败即可（拉不到进度就从頭读，不影响功能）。

### 7.1 续读时序（点开一本书恢复上次位置）

```
书城点开一本书（bookId）
  ├─ GET /api/live/novel/book/{bookId}/chapters        // 章节网格
  ├─ GET /api/live/interaction/progress?bookId={bookId} // 查续读进度
  │    ├─ data=null → 定位到第一章
  │    └─ data!=null → 定位到 data.targetId 那一章
  └─ GET /api/live/novel/{章节id}                        // 取正文进阅读器（阅读+1）
       └─ 阅读中滚动节流：POST /api/live/interaction/history
            body={ board:"novel", targetId:当前章节id, bookId, progress:章内% }
```

- **跨设备一致**：进度存在服务端（按 `userId`+`bookId`），换设备登录同一账号，`progress` 接口照样拿到上次读到的章节与百分比，直接跳转。
- 上一章/下一章：用当前章 H4 返回的 `bookId` 拉同书章节网格，按顺序定位相邻章。

---

## 8. 端到端流程

### 8.1 浏览内容时「攒」历史（五个板块通用）

```
用户在信息流/书城点开一个内容
  ① 各板块正常打开内容（同时触发计数）：
     video  → POST /api/live/video/{id}/play + 播放 fileUrl
     image  → POST /api/live/image/{id}/play + 渲染 imageUrls[]
     music  → POST /api/live/music/{id}/play + 播放 fileUrl
     article→ GET  /api/article/{id}（含正文，浏览+1）
     novel  → GET  /api/live/novel/{id}（含正文，阅读+1，勿再 /play）
  ② 静默上报历史：POST /api/live/interaction/history
     video/image/music/article → { board, targetId }
     novel                     → { board:"novel", targetId:章节id, bookId, progress }
  ③（仅小说）阅读中滚动节流重复 ② 刷新 progress
```

- ①②顺序无所谓，都在「打开」这一刻并发发出即可；②失败不影响①看内容。

### 8.2 打开「历史记录」页看历史

```
进入历史记录页
  ① GET /api/live/interaction/history?current=1&size=20        // 「全部」页签，board 传空
     → data.records 渲染列表：封面(coverUrl 走 §0.3 取字节)+标题+板块标签+时间(time)
     → 小说章节行额外显示「读至 {progress}%」（progress>0 时）
  ② 切换板块筛选（如点「视频」）：GET .../history?board=video&current=1&size=20
     切「小说」：board=novel,novel_book
  ③ 上拉加载下一页：current+1 重调 ①/②
  ④ 点某一行：GET /api/live/interaction/target/{board}/{targetId}（§5）→ 按 board 分发打开
     回 1004 → 提示「内容不存在或已下架」+ 刷新列表
  ⑤ 点「清空」：二次确认 → DELETE /api/live/interaction/history?board={当前筛选}（§6）→ 重新拉列表
```

### 8.3 小说续读（历史进度复用）

见 §7.1 时序：书城点书 → 章节网格 + `progress?bookId=` 定位上次章节 → 阅读器 → 滚动节流上报。

---

## 9. 网页端 im-ui 统一历史入口实现指引（「这里开发」）

> 本节给网页端（im-ui）开发。**后端不用改**，`WorkCollectList.vue` 组件已支持 `mode="history"`，各板块「我的 → 历史」子页签已在用它。缺的只是一个**跨板块的统一入口**。

### 9.1 现状

历史能力已接入，但入口分散、各看各的板块：

| 组件 | 位置 | 现状 |
|---|---|---|
| `Live.vue` | 直播页视频板块「我的 → 历史」 | `<WorkCollectList mode="history" board="video">`，只看视频历史 |
| `WorkFeed.vue` | 图片/音乐/小说信息流「我的 → 历史」 | `<WorkCollectList mode="history" :board="listBoard">`，只看当前板块 |
| `ArticlePanel.vue` | 文章板块「我的 → 历史」 | `<WorkCollectList mode="history" board="article">`，只看文章 |

`src/api/interaction.js` 已导出 `fetchHistory` / `clearHistory` / `fetchTarget`，与本文 H2/H3/H4 一一对应。

### 9.2 要补的统一入口

做一个「历史记录」总入口（建议放在顶部导航或个人中心），**board 传空**即拉全板块：

```vue
<!-- 复用现成组件，board 留空 = 全板块汇总 -->
<WorkCollectList mode="history" :board="activeBoard" @open="onHistoryOpen" />
```

- 顶部加一排板块筛选 tab：`全部('') / 视频('video') / 音乐('music') / 文章('article') / 小说('novel,novel_book') / 图片('image')`，切换时把值绑到 `activeBoard`（组件内 `watch` 已会自动重拉）。
- 「全部」时 `activeBoard = ''`，组件 `load()` 不带 board 参数 → 后端返回全板块历史。
- `@open` 回调按 board 分发：`novel`/`novel_book` 组件内部已直接走路由（`/novel/read/{id}`、`/novel/book/{id}`）；`video`/`image`/`music`/`article` 需父组件接住 `emit('open', item)`，调 `fetchTarget(board, targetId)` 现查后打开对应弹层（与 `WorkFeed.vue`/`ArticlePanel.vue` 现有 `onCollectOpen` 逻辑一致，可抽公用）。

### 9.3 组件已内置的行为（无需重写）

`WorkCollectList.vue` 已经做了：分页（size=20）、`el-empty` 空态、封面占位（无 coverUrl 显示板块名）、时间格式化、小说章节行显示「读至 N%」、清空按钮（仅 history 模式显示，带二次确认 `ElMessageBox`）。统一入口基本是「换个地方挂这个组件 + 加板块筛选 tab + 接 open 分发」。

---

## 10. 数据表与后端口径（附录，供后端/排查参考）

> APP/前端不直接碰表，此节仅备查与排查用。

### 10.1 表 `im_work_history`（全板块浏览历史，兼小说续读）

| 列 | 类型 | 说明 |
|---|---|---|
| id | BIGINT | 历史行 ID（雪花） |
| user_id | BIGINT | 浏览人用户 ID |
| board | VARCHAR(16) | 板块：video/image/music/article/novel/novel_book |
| target_id | BIGINT | 被浏览对象 ID（novel 为章节/单篇行 ID） |
| book_id | BIGINT | 小说续读专用：章节所属书 ID（0=非小说章节） |
| progress | INT | 阅读/观看进度 0~100（小说为章内位置，其余暂留 0） |
| title | VARCHAR(200) | 快照标题（写入时定格，不回刷） |
| cover_url | VARCHAR(1024) | 快照封面受控地址，可空 |
| create_time | DATETIME | 首次浏览时间 |
| update_time | DATETIME | 最近浏览时间（**列表按它倒序**） |

**索引**：
- `UNIQUE KEY uk_user_board_target (user_id, board, target_id)` —— **一人对一目标只留一条**，重复浏览只顶 `update_time`（这是 §4「同一内容只出现一行」的物理保证）。
- `KEY idx_user_update (user_id, update_time)` —— 「我的历史」分页主查询。
- `KEY idx_user_book (user_id, book_id)` —— 小说按书查续读进度。

### 10.2 后端归属

- 表与服务在 **im-live** 模块：`WorkInteractionServiceImpl`（`recordHistory` / `pageHistory` / `clearHistory` / `getTarget` / `getNovelProgress`），控制器 `WorkInteractionController` 挂 `/api/live/interaction`。
- 该接口组已在 knife4j 分组「10-直播」下，无需新增分组登记。
- 上报的 board 白名单、快照反查、progress 夹取（`Math.max(0, Math.min(100, ...))`）、bookId 归零等语义见 §3.1，均已在源码实现。

---

## 11. APP 开发自检清单

**通用**
- [ ] 所有请求带 `satoken` 头；`code==200` 判成功，不用 HTTP 状态码
- [ ] 所有 ID（targetId/bookId/id）用 `Long`/`String` 承接，不用 32 位 int
- [ ] 分页取 `data.records` 与 `data.total`；current 从 1 开始；size 上限 50
- [ ] `1002`/`2010` 跳登录；`1010` 弹「操作过于频繁」并短暂置灰清空按钮

**上报历史（攒数据）**
- [ ] 五个板块「打开内容」时都调了 `POST /history`：video/image/music/article 传 `{board,targetId}`
- [ ] 小说阅读滚动节流上报 `{board:"novel", targetId:章节id, bookId, progress}`，progress 为章内 0~100
- [ ] 上报按静默失败处理（try/catch 吞异常，不弹 toast）
- [ ] 小说详情 `GET /api/live/novel/{id}` 已阅读+1，**不要再调 `/play`**（会翻倍）

**查询与展示**
- [ ] 「全部」页签 board 传空；单板块传对应 board；「小说」筛选传 `novel,novel_book`
- [ ] 封面 `coverUrl` 走 §0.3 受控取字节，不直接当 `<img>`/播放器 URL；coverUrl 为 null 用板块名占位
- [ ] 小说章节行 `progress>0` 时显示「读至 N%」
- [ ] 切换板块筛选时 current 重置为 1

**点击打开**
- [ ] 点行先 `GET /target/{board}/{targetId}` 现查打开字段（快照不含 fileUrl/imageUrls）
- [ ] target 回 `1004` → 提示「内容不存在或已下架」并刷新列表
- [ ] 按 board 分发：video→播放器、image→图集、music→播放器、article→详情、novel→阅读器、novel_book→章节目录

**清空与续读**
- [ ] 清空前二次确认；清空语义跟随当前筛选（全部=全清，视频=只清 video）
- [ ] 点开书时 `GET /progress?bookId=` 恢复上次章节；data=null 从第一章开始

**备注（超出本文范围的新需求）**
- [ ] 若产品要「长按删单条历史」：当前后端**无单条删除端点**，需新增（如 `DELETE /history/{board}/{targetId}`），属后端新功能
- [ ] 若要「历史保留期自动清理」（如只留最近 90 天）：当前**无定时清理**，需后端加计划任务

---

## 12. 最小可跑示例（curl，便于联调自测）

```bash
BASE=http://localhost:8080
TOKEN=<APP登录后的satoken>
AUTH="satoken: $TOKEN"
JSON="Content-Type: application/json"

# —— 上报几条历史（视频/图片/音乐/文章/小说章节）——
curl -X POST "$BASE/api/live/interaction/history" -H "$AUTH" -H "$JSON" \
  -d '{"board":"video","targetId":1001}'
curl -X POST "$BASE/api/live/interaction/history" -H "$AUTH" -H "$JSON" \
  -d '{"board":"image","targetId":1002}'
curl -X POST "$BASE/api/live/interaction/history" -H "$AUTH" -H "$JSON" \
  -d '{"board":"music","targetId":1003}'
curl -X POST "$BASE/api/live/interaction/history" -H "$AUTH" -H "$JSON" \
  -d '{"board":"article","targetId":1004}'
curl -X POST "$BASE/api/live/interaction/history" -H "$AUTH" -H "$JSON" \
  -d '{"board":"novel","targetId":1005,"bookId":2001,"progress":35}'

# —— 查全板块历史（统一入口）——
curl "$BASE/api/live/interaction/history?current=1&size=20" -H "$AUTH"
# —— 只看视频历史 ——
curl "$BASE/api/live/interaction/history?board=video&current=1&size=20" -H "$AUTH"
# —— 小说维度一次拉全（章节+书籍）——
curl "$BASE/api/live/interaction/history?board=novel,novel_book&current=1&size=20" -H "$AUTH"

# —— 点击某行现查目标打开信息（例：视频）——
curl "$BASE/api/live/interaction/target/video/1001" -H "$AUTH"

# —— 查小说续读进度 ——
curl "$BASE/api/live/interaction/progress?bookId=2001" -H "$AUTH"

# —— 清空视频历史（二次确认后）——
curl -X DELETE "$BASE/api/live/interaction/history?board=video" -H "$AUTH"
# —— 清空全部历史 ——
curl -X DELETE "$BASE/api/live/interaction/history" -H "$AUTH"
```

预期：上报后查询按 `time` 倒序返回刚报的几条；重复上报同一 `(board,targetId)` 只顶时间不新增行；`target` 返回对应板块的打开字段（视频/音乐含 `fileUrl`、图片含 `imageUrls`）；清空后对应板块历史消失。
