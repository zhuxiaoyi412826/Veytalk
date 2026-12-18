# APP 端对接指南：内容板块（文章 / 图片 / 音乐 / 小说）

> 面向对象：im-android（原生安卓）开发。
> 本文只描述 **APP 端要做什么**：后端接口与网页端（im-ui 的直播页「文章/图片/音乐/小说」四个 tab）均已实现，APP 按此契约对接即可，无需后端改动。
> 覆盖四件事：
> 1. **文章**：Markdown 长文，有「草稿 → 提交审核 → 发布」状态机。
> 2. **图片**：1~9 张的图集信息流。
> 3. **音乐**：一首音频 + 可选封面的信息流。
> 4. **小说**：两个维度——「单篇/章节」（`/api/live/novel`）与「书籍/书城」（`/api/live/novel/book`）。
>
> 四个板块共用一套**互动接口**（收藏/点赞/评论/浏览历史/小说续读），见 §7。

---

## 0. 通用约定（所有接口都适用）

| 项 | 说明 |
|---|---|
| Base URL | 后端根地址，例：`http://<host>:8080`。下文路径都带 `/api` 前缀。 |
| 认证头 | **本文所有接口都需登录**，请求头带 `satoken: <APP当前登录token>`（头名以后端下发的 `tokenName` 为准，默认 `satoken`）。 |
| Content-Type | JSON 接口 `application/json`；上传接口（文件、EPUB 导入）`multipart/form-data`。 |
| 统一响应体 | 所有接口都返回 **HTTP 200** + JSON 信封：`{ "code": 200, "success": true, "data": ..., "message": "...", "traceId": "..." }`（另有 `timestamp` 毫秒时间戳）。判断成功只看 `code == 200`（或 `success == true`），**不要用 HTTP 状态码判断业务成败**。 |
| 分页信封 | 分页接口的 `data` 是 MyBatis-Plus `Page`：`{ "records": [...], "total": 123, "size": 15, "current": 1, "pages": 9 }`。**列表取 `data.records`，总条数取 `data.total`**；`current` 从 1 开始。 |
| ID 精度 | `id`、`bookId`、`fileId`、`uploaderId` 等是雪花 ID（19 位，JSON 里是数字）。Android 侧**一律用 `Long` 或 `String` 承接，切勿用 32 位 `int`**，避免精度丢失。 |
| 时间字段 | `createTime` / `updateTime` / `publishTime` / `publishAt` 为 `LocalDateTime`，JSON 形如 `"2026-12-17T08:30:00"`。 |
| 未登录/失效 | `code == 1002`（登录失效）、`code == 2010`（被顶下线）→ APP 跳登录。`code == 1003` 无权限。 |

### 0.1 常用错误码

| code | 含义 | APP 处理建议 |
|---|---|---|
| 200 | 成功 | — |
| 1001 | 请求参数有误（业务口径拒绝，如小说正文超 20 万字、图集张数非 1~9、分类已停用） | 弹 `message` 原文 |
| 1002 | 未登录 / 登录失效 | 跳登录 |
| 1003 | 没有操作权限（编辑/删除非本人作品、删他人评论） | 弹提示，不重试 |
| 1004 | 资源不存在（详情/书/章节不存在、已下架、作者已隐藏且非本人） | 提示「内容不存在或已下架」并刷新列表 |
| 1008 | 参数校验失败（字段格式，如 `content` 为空、`title` 超长） | 表单标红对应字段 |
| 1009 | 上传内容超过大小限制 | 提示压缩/换文件 |
| 1010 | 操作过于频繁（命中限流 `@RateLimit`） | 弹 `message`，按钮置灰几秒 |
| 2010 | 账号已在其他设备登录 | 跳登录 |
| 7002 | 不支持的文件类型 | 提示允许的扩展名 |
| 7005 | 无权访问该文件 | 提示并返回 |

> 限流说明：写接口按**用户维度**限流，超限统一回 `code=1010`（`message`「操作过于频繁，请稍后再试」）。各接口的具体配额见下文标注，正常用户不会触发，挡的是脚本刷记录。

### 0.2 受控媒体地址（图片 / 音频 / 封面）——**重点**

列表与详情里的 `coverUrl`、`imageUrls[]`、`fileUrl`（音频）都是**长期受控地址**，形如：

```
/api/file/download/{fileId}
```

这类地址**不能直接塞进 `<img src>` / 播放器 URL**（浏览器场景无登录头会 401）。APP 有两种正确取字节方式：

- **方式 A（推荐，能带请求头时）**：用带 `satoken` 头的请求 `GET {BASE}/api/file/download/{fileId}` 拿到字节流，再交给 Glide（图片）/ ExoPlayer（音频）渲染。
  - 支持协商缓存：请求带 `If-None-Match`，内容未变回 **HTTP 304**（无字节体），APP 可复用本地媒体缓存。
- **方式 B（图片/音频加载器不便加头时）**：先 `GET {BASE}/api/file/{fileId}/url` 换一条**带短时票据的临时直链**（`data` 是完整 URL 字符串），票据在 query 上，可直接交给加载器；**票据会过期，勿落库、勿长期缓存**。

> 说明：作品类文件的下载默认 `Content-Disposition: attachment`，但 APP 是「取字节自己渲染」，不受影响；无需传 `inline`。

### 0.3 文件上传（发布图片/音乐/文章/小说封面都要先走这里）

内容板块**只存 fileId，不存文件本体**。发布前先把文件传到通用文件接口 `im-file`，拿到 `fileId` 再提交给板块接口。

```
POST /api/file/upload?bizType=<见下表>
Header: satoken: <APP登录token>
Body(multipart): file=<二进制>          // 字段名必须是 file

Resp: { "code": 200, "data": {
  "fileId": 987654321098765432,          // 提交给板块接口用这个
  "originalName": "cover.jpg",
  "size": 204800, "sizeText": "200.0 KB",
  "contentType": "image/jpeg", "ext": "jpg",
  "url": "/api/file/download/987654321098765432",   // 长期受控地址
  "signedUrl": "http://.../...?ticket=...",          // 带票据临时直链，勿落库
  "image": false
} }
```

- 需要 `file:upload` 权限（普通注册用户默认有）。上传有频率限制，批量上传时串行即可。
- **大文件（如整本 EPUB、大音频）走分片**：`POST /api/file/upload/init` → 逐片 `POST /api/file/upload/chunk` → `POST /api/file/upload/merge`（命中秒传时 `init` 直接返回 `uploaded=true` 的文件信息）。若 APP 已有上传封装，复用即可。
- **EPUB 导入是例外**：它不走 `/api/file/upload`，而是直接 multipart 提交给 `POST /api/live/novel/book/{bookId}/import/epub`（见 §6）。

各板块上传要传的 `bizType` 与允许的扩展名（**传错 bizType 或用白名单外扩展名会被拒 `7002`**）：

| 用途 | bizType | 允许扩展名 |
|---|---|---|
| 图片板块图集（1~9 张，首图兼封面） | `image_work` | jpg / jpeg / png / gif / webp / bmp / avif / jfif |
| 音乐板块音频本体 | `music` | mp3 / wav / flac / aac / m4a / ogg / opus / amr |
| 音乐板块封面（可选） | `music_cover` | jpg / jpeg / png / gif / webp / bmp |
| 小说封面（单篇/书籍通用，可选） | `novel_cover` | jpg / jpeg / png / gif / webp / bmp |
| 文章封面（可选） | `article_cover` | jpg / jpeg / png / gif / webp / bmp |
| 文章正文内嵌图（Markdown `![]()` 引用） | `article_img` | jpg / jpeg / png / gif / webp / bmp / avif |

> 小说**正文**不走文件上传：Markdown 原文直接随 `POST /api/live/novel` 的请求体提交（见 §5）。

### 0.4 板块码 board（互动接口用）

互动接口（§7）用 `board` 定位板块，取值固定为：

| board | 含义 |
|---|---|
| `article` | 文章 |
| `image` | 图片（图集） |
| `music` | 音乐 |
| `novel` | 小说的**章节 / 单篇**（targetId = 章节行 ID） |
| `novel_book` | 小说的**整本书**（「书架收藏」「推荐票」即它，targetId = bookId） |
| `video` | 视频板块（本文不展开，互动接口同样支持） |

---

## 1. 板块与接口地图（速览）

四个内容板块各占一个路径前缀，**板块标识由服务端写死、不接前端传值**（否则一条 `type=novel` 就能把图集发到小说栏）：

| 板块 | 前缀 | 分类 | 列表分页 | 详情 | 发布 | 编辑 | 删除 | 隐藏 | 改分类 | 计数上报 |
|---|---|---|---|---|---|---|---|---|---|---|
| 文章 | `/api/article` | ✓ | `/page`（广场）+ `/mine`（我的） | `/{id}`（含正文） | `POST /` | `PUT /{id}` | `DELETE /{id}` | `/{id}/hidden` | `/{id}/category` | 详情自动 +1 |
| 图片 | `/api/live/image` | ✓ | `/page` | —（列表即图集） | `POST /` | `PUT /{id}` | `DELETE /{id}` | `/{id}/hidden` | `/{id}/category` | `POST /{id}/play` |
| 音乐 | `/api/live/music` | ✓ | `/page` | —（列表即音频） | `POST /` | `PUT /{id}` | `DELETE /{id}` | `/{id}/hidden` | `/{id}/category` | `POST /{id}/play` |
| 小说·单篇/章节 | `/api/live/novel` | ✓ | `/page`（不含正文） | `/{id}`（含正文，阅读+1） | `POST /` | `PUT /{id}` | `DELETE /{id}` | `/{id}/hidden` | `/{id}/category` | `POST /{id}/play` |
| 小说·书籍/书城 | `/api/live/novel/book` | 复用 novel 分类 | `/page` | `/{bookId}` + `/{bookId}/chapters` | `POST /`（建书）+ `POST /{bookId}/chapters`（追加章节） | 改章节 `PUT .../chapters/{cid}` | `DELETE .../chapters/{cid}` | `/{bookId}/hidden` | `/{bookId}/category` | — |
| 全板块互动 | `/api/live/interaction` | — | 收藏/历史 `/favorites`、`/history` | — | 收藏/点赞/评论/历史上报 | — | 删评论/清历史 | — | — | — |

**四个板块的关键差异（务必先读）**：

1. **文章有审核状态机**：`status` = 0 草稿 / 1 待审 / 2 已发布 / 3 驳回 / 4 下架；发布靠 `action`（`draft` 存草稿 / `submit` 送审），**只有 status=2 才进广场**。图片/音乐/小说**落库即 `status=1` 可见**（2 = 后台下架），没有草稿与送审。
2. **列表一律不含长正文**：文章 `content`、小说 `content`（LONGTEXT）**只在详情接口返回**，分页列表恒为 `null`，靠 `summary` 展示摘要。点开某一篇/某一章时必须再调详情接口取正文。
3. **图片/音乐/小说共用一个响应 VO（`WorkVO`）**：不适用的字段留 `null`（如音乐没有 `imageUrls`、图片没有 `fileUrl`/`duration`）。文章用独立的 `ArticleVO`，书籍用 `NovelBookItemVO`，章节网格用 `NovelChapterVO`。
4. **小说有两维度**：单篇（`book_id=0`）与书籍（多章）。书城 `NovelBookItemVO` 的 `bookId` 与 `novelId` **互斥**，决定点击行为（见 §6）。
5. **`mine` 由服务端判定**：各 VO 的 `mine` 字段告诉你当前用户是否作者，据此决定给不给「编辑/删除」按钮；服务端在写接口里会**再校验一次**归属，越权回 `1003`。

---

## 2. 文章板块 `/api/article`

> 全部需登录。正文图片与封面本体先按 §0.3 上传（`article_img` / `article_cover`）拿 fileId，再写进 Markdown / 作为 `coverFileId` 提交。

### 2.1 分类列表

```
GET /api/article/categories
Header: satoken: <token>
Resp: { "code":200, "data": ["技术","生活","随笔"] }   // data = List<String>，仅启用项、按 sort 升序
```

- 顶部分类栏与撰写页分类下拉的数据源，**不要硬编码分类**。

### 2.2 广场分页 / 我的分页

```
GET /api/article/page?current=1&size=12&category=技术     // 广场：仅 status=2 且 hidden=0，按 createTime 倒序
GET /api/article/mine?current=1&size=12                    // 我的：本人全部状态（草稿/待审/驳回/已发布/下架）+ 已隐藏
Resp: { "code":200, "data": { "records":[ ...ArticleVO... ], "total":42, "size":12, "current":1, "pages":4 } }
```

| 参数 | 类型 | 默认 | 说明 |
|---|---|---|---|
| current | long | 1 | 页码，从 1 开始 |
| size | long | 12 | 每页条数，**上限 100**（超出服务端夹到 100） |
| category | string | 空 | 仅 `/page` 有；二级分类**精确**过滤，空或「全部」不限 |

- **列表不含 `content`**（正文 LONGTEXT），点开时走 §2.3 详情。

### 2.3 文章详情

```
GET /api/article/{id}
Header: satoken: <token>
Resp: { "code":200, "data": { ...ArticleVO, "content":"# Markdown 正文..." } }
```

- **含正文**；对外可见时**浏览量 `viewCount` +1**。
- 可见性：已发布且未隐藏对任何人可见；作者已隐藏（非作者/非管理员）回 `1004`；未发布仅本人与管理员可见。

### 2.4 新建 / 编辑 / 提交审核

```
POST /api/article                 // 新建（限流 10 次/分钟）
PUT  /api/article/{id}            // 编辑：仅本人且草稿/驳回态可编辑
POST /api/article/{id}/submit     // 提交审核：把本人草稿/驳回置为待审(1)（限流 10 次/分钟）
Header: satoken: <token>
Content-Type: application/json
Body(新建/编辑): {
  "title": "Markdown 排版指南",     // ≤120 字
  "category": "技术",               // ≤32 字，可空——空则服务端兜底「综合」
  "summary": "一句话摘要",          // ≤255 字，可空——空则从正文截取
  "content": "# 正文\n...",         // 必填，Markdown 原文
  "coverFileId": 987654321098765432,// 可空，先用 bizType=article_cover 上传
  "action": "submit"                // 必填：draft 存草稿 / submit 提交审核
}
Resp: { "code":200, "data": { ...ArticleVO... } }
```

- **不传 status**：状态由 `action` 与服务端规则决定，杜绝客户端把自己文章伪造成已发布。
- 编辑复用同一 body（整表单替换）；`action` 决定改完是维持草稿还是重新送审。
- `/submit` 用于把已存下的草稿/被驳回文章重新送审；非法状态或越权报错。

### 2.5 删除 / 隐藏 / 改分类

```
DELETE /api/article/{id}                      // 仅作者本人，逻辑删除；不存在幂等成功
PUT    /api/article/{id}/hidden?hidden=true   // 仅本人；隐藏后广场/详情对非作者不可见，本人「我的」仍可见
PUT    /api/article/{id}/category?category=技术 // 仅本人；category 须是 /categories 启用项，不触发重新送审
Resp: { "code":200, "data": null }
```

- `hidden`、`category` 走 **query 参数**（不是 body）。状态未变幂等。

### 2.6 ArticleVO 字段

| 字段 | 类型 | 说明 |
|---|---|---|
| id | Long | 文章 ID |
| authorId / authorName / authorAvatar | Long / String / String | 作者 ID / 昵称 / 头像（服务端补全） |
| title | String | 标题 |
| category | String | 分类 |
| summary | String | 摘要（列表展示用） |
| content | String | Markdown 正文，**仅详情接口返回，列表为 null** |
| coverUrl | String | 封面受控地址（见 §0.2），可空 |
| coverFileId | Long | 封面文件 ID，编辑回填用，可空 |
| status | Integer | 0 草稿 / 1 待审 / 2 已发布 / 3 驳回 / 4 下架 |
| hidden | Integer | 0 公开 / 1 仅本人可见 |
| rejectReason | String | 驳回事由，仅 status=3 有值 |
| viewCount | Integer | 浏览量 |
| publishTime | LocalDateTime | 发布/过审时间，未发布为 null |
| createTime | LocalDateTime | 创建时间 |
| mine | Boolean | 当前用户是否作者 |

---

## 3. 图片板块 `/api/live/image`

> 全部需登录。发布前先按 §0.3 用 `bizType=image_work` **逐张上传**（1~9 张）拿到 fileId 列表，再调发布接口。**首图自动作封面**，无需单独传封面。

### 3.1 分类列表

```
GET /api/live/image/categories
Resp: { "code":200, "data": ["风景","人像","宠物"] }   // List<String>
```

### 3.2 图集分页

```
GET /api/live/image/page?current=1&size=15&category=风景&keyword=&sort=&mine=false
Resp: { "code":200, "data": { "records":[ ...WorkVO... ], "total":88, "size":15, "current":1, "pages":6 } }
```

| 参数 | 类型 | 默认 | 说明 |
|---|---|---|---|
| current | long | 1 | 页码 |
| size | long | 15 | 每页条数，**上限 100** |
| category | string | 空 | 二级分类精确过滤 |
| keyword | string | 空 | 标题模糊搜索 |
| sort | string | 空 | `hot`=按打开次数（playCount）倒序；空/其它=按时间倒序 |
| mine | boolean | false | `true`=只看本人（含已隐藏）；`false`=公开流（过滤 hidden=1） |

- 仅正常状态作品；列表已含 `imageUrls[]`（受控地址），可直接渲染卡片。

### 3.3 发布 / 编辑

```
POST /api/live/image            // 发布（限流 10 次/分钟）
PUT  /api/live/image/{id}       // 编辑：仅本人，整表单替换（限流 30 次/分钟）
Header: satoken: <token>
Content-Type: application/json
Body: {
  "imageIds": [987654321098765432, 987654321098765433],  // 必填，1~9 个，顺序即展示顺序，首图作封面
  "title": "周末的山间",          // ≤60 字
  "category": "风景",             // ≤32 字，可空——空则落「综合」
  "size": 409600,                 // 可空，各图字节数合计，空则落 0
  "ext": "jpg",                   // 首图扩展名，不含点
  "contentType": "image/jpeg"     // 首图 MIME
}
Resp: { "code":200, "data": { ...WorkVO... } }
```

- **只传 fileId，不传地址**：受控地址由服务端拼。`imageIds` 张数不在 1~9 内回 `1001`。
- 编辑是「整条替换」：`imageIds` 是最终要展示的那 1~9 张。

### 3.4 删除 / 隐藏 / 改分类 / 打开上报

```
DELETE /api/live/image/{id}                       // 仅本人，逻辑删除，幂等
PUT    /api/live/image/{id}/hidden?hidden=true     // 仅本人，query 参数
PUT    /api/live/image/{id}/category?category=人像 // 仅本人，query 参数
POST   /api/live/image/{id}/play                   // 点开图集弹层时 +1（打开计数），静默失败即可
Resp: { "code":200, "data": null }
```

### 3.5 WorkVO 字段（图片/音乐/小说三板块共用）

> 不适用的字段留 `null`，APP 按板块取用。下表「适用」列标注每个字段在哪个板块有值。

| 字段 | 类型 | 适用 | 说明 |
|---|---|---|---|
| id | Long | 全部 | 作品 ID |
| type | String | 全部 | 板块：`image` / `music` / `novel` |
| bookId | Long | 小说 | 所属书 ID；0/空=单篇。阅读页据此拉同书章节做上一章/下一章 |
| uploaderId / uploaderName / uploaderAvatar | Long/String/String | 全部 | 作者 ID / 昵称 / 头像（服务端补全） |
| title | String | 全部 | 标题 |
| category | String | 全部 | 分类，缺省「综合」 |
| summary | String | 全部 | 摘要（小说为正文截取，其它可空） |
| imageIds | List\<Long> | 图片 | 图集文件 ID 列表（与 imageUrls 同序），编辑回填用 |
| imageUrls | List\<String> | 图片 | 图集受控地址列表（顺序即展示顺序，见 §0.2） |
| imageCount | Integer | 图片 | 图集张数（1~9） |
| fileId | Long | 音乐 | 音频文件 ID |
| fileUrl | String | 音乐 | 音频受控地址（见 §0.2，取字节后交播放器） |
| coverFileId | Long | 全部 | 封面文件 ID（图片=首图 ID），可空 |
| coverUrl | String | 全部 | 封面受控地址（图片=首图地址），可空 |
| duration | Integer | 音乐 | 时长（秒） |
| wordCount | Integer | 小说 | 正文字数（服务端算） |
| content | String | 小说 | Markdown 正文，**只有小说详情接口返回**，列表与其它板块恒 null |
| size | Long | 全部 | 字节数（图集为各图合计，小说为正文字节数） |
| ext / contentType | String | 全部 | 扩展名（不含点）/ MIME（图片为首图） |
| playCount | Integer | 全部 | 计数：图片=打开、音乐=播放、小说=阅读 |
| likeCount | Integer | 全部 | 点赞数（novel 为章节/单篇点赞） |
| authorNote | String | 小说 | 作者有话说（章末附言），可空 |
| volume | String | 小说 | 所属分卷名，空=无卷 |
| publishAt | LocalDateTime | 小说 | 草稿定时发布时间（status=0 且非空表示到点自动发布） |
| status | Integer | 全部 | 1 正常 / 2 已下架（小说章节另 0 草稿，仅作者经详情可见） |
| hidden | Integer | 全部 | 0 公开 / 1 仅本人可见 |
| createTime / updateTime | LocalDateTime | 全部 | 发布 / 更新时间 |
| mine | Boolean | 全部 | 当前用户是否作者 |

---

## 4. 音乐板块 `/api/live/music`

> 结构与图片板块**完全同构**（分类/分页/发布/编辑/删除/隐藏/改分类/播放上报），差异只在发布 body 与「一首音频 + 可选封面」的形态。发布前先按 §0.3 用 `bizType=music` 传音频、（可选）`bizType=music_cover` 传封面。

### 4.1 分类 / 分页

```
GET /api/live/music/categories                                        // List<String>
GET /api/live/music/page?current=1&size=15&category=&keyword=&sort=&mine=false
```

- 分页参数与图片板块一致（`sort=hot` 按**播放次数**倒序）。列表 `data.records` 为 `WorkVO`（取 `fileUrl`/`coverUrl`/`duration`）。

### 4.2 发布 / 编辑

```
POST /api/live/music            // 发布（限流 10 次/分钟）
PUT  /api/live/music/{id}       // 编辑：仅本人，整表单替换（限流 30 次/分钟）
Header: satoken: <token>
Content-Type: application/json
Body: {
  "fileId": 987654321098765432,   // 必填，音频文件 ID（bizType=music 上传）
  "coverFileId": 987654321098765999, // 可空（bizType=music_cover）；编辑时传 null 即清空封面
  "title": "雨夜即兴",             // ≤60 字
  "category": "纯音乐",            // ≤32 字，可空——空则落「综合」
  "duration": 214,                 // 可空，时长（秒），客户端读元数据带上，服务端只存不校验
  "size": 3456789,                 // 必填，文件字节数
  "ext": "mp3",                    // 扩展名，不含点
  "contentType": "audio/mpeg"      // MIME
}
Resp: { "code":200, "data": { ...WorkVO... } }
```

### 4.3 删除 / 隐藏 / 改分类 / 播放上报

```
DELETE /api/live/music/{id}
PUT    /api/live/music/{id}/hidden?hidden=true
PUT    /api/live/music/{id}/category?category=纯音乐
POST   /api/live/music/{id}/play     // 开始播放时 +1，静默失败即可
```

### 4.4 播放注意事项

- `fileUrl` 是受控地址（`/api/file/download/{fileId}`），**不能直接作为播放器 URL**。APP 用 §0.2 方式 A（带 satoken 头取字节 → 交 ExoPlayer）或方式 B（先换带票据临时直链再喂播放器）。
- 响应字段用 `WorkVO`（见 §3.5），音乐取：`fileUrl` / `fileId` / `coverUrl` / `duration` / `title` / `uploaderName` / `playCount` / `likeCount` / `mine`。

---

## 5. 小说板块·单篇 / 章节 `/api/live/novel`

> 全部需登录。这一维度既是「单篇小说」（`book_id=0`），也是「书里的某一章」（`book_id>0`）——**两者是同一张表、同一套接口**，靠 `WorkVO.bookId` 区分。**正文 Markdown 直接随请求体提交，不走文件上传**。封面可选，先按 §0.3 用 `bizType=novel_cover` 上传。

### 5.1 分类 / 分页

```
GET /api/live/novel/categories                                        // List<String>（与书籍维度共用同一套小说分类）
GET /api/live/novel/page?current=1&size=15&category=&keyword=&sort=&mine=false
Resp: { "code":200, "data": { "records":[ ...WorkVO（content 恒 null）... ], "total":..., ... } }
```

- 分页参数同图片/音乐（`sort=hot` 按**阅读次数**倒序；`keyword` **只搜标题**，不搜正文）。
- **列表响应不含正文**（`content` 恒 `null`），点开某一篇/某一章时走 §5.2 详情取正文。

### 5.2 阅读详情（取正文）

```
GET /api/live/novel/{id}
Header: satoken: <token>
Resp: { "code":200, "data": { ...WorkVO, "content":"# Markdown 正文..." } }
```

- **含正文**，并**顺手把阅读数 +1**（所以详情已计数，别再补调 `/play`，否则翻倍）。
- 已下架、作者已隐藏（非作者）、不存在都回 `1004`。
- `id` 来源：单篇为书城卡片的 `novelId`；书籍里的某一章为章节网格 `NovelChapterVO.id`。

### 5.3 发布 / 编辑（单篇）

```
POST /api/live/novel            // 发布单篇（限流 10 次/分钟）
PUT  /api/live/novel/{id}       // 编辑：仅本人，整表单替换（限流 30 次/分钟）
Header: satoken: <token>
Content-Type: application/json
Body: {
  "content": "# 长夜将至\n正文...",  // 必填，Markdown；上限 20 万字符，超限回 1001（拒绝不截断）
  "title": "长夜将至",               // ≤60 字
  "category": "科幻",                // ≤32 字，可空——空则落「综合」
  "summary": "一句话简介",           // ≤255 字，可空——空则从正文截取前 80 字
  "coverFileId": 987654321098765432  // 可空（bizType=novel_cover）
}
Resp: { "code":200, "data": { ...WorkVO... } }
```

- **落库即 `status=1` 可见**（无草稿/审核）。字数、字节数由服务端现算，不用前端报。
- 编辑漏传 `content` 会校验失败（`1008`），而不是清空。
- **要建「多章的书」不要用这个接口**——走 §6 的建书 + 追加章节，否则逐章发布会撞 10/分钟限流。

### 5.4 删除 / 隐藏 / 改分类 / 阅读上报

```
DELETE /api/live/novel/{id}
PUT    /api/live/novel/{id}/hidden?hidden=true
PUT    /api/live/novel/{id}/category?category=科幻
POST   /api/live/novel/{id}/play    // 补计数用：列表卡片曝光后「仅点开不展开正文」等场景才调；详情已 +1，勿重复
```

---

## 6. 小说板块·书籍 / 书城 `/api/live/novel/book`

> 全部需登录。**书城按「书」展示**（真正的书 ∪ 单篇伪装成的单章书），点进一本书取章节网格，再点某一章读正文仍走 §5.2 的 `GET /api/live/novel/{章节id}`。整本导入 = 「建书一次 + 分批追加章节」，绕开逐章发布的限流。

### 6.1 书城分页 / 书籍详情 / 章节网格

```
GET /api/live/novel/book/page?current=1&size=15&category=&keyword=&sort=&mine=false   // Page<NovelBookItemVO>，不含正文
GET /api/live/novel/book/{bookId}                 // NovelBookItemVO：书壳信息（书名/分类/摘要/封面/作者/章节数/字数），不含正文
GET /api/live/novel/book/{bookId}/chapters         // List<NovelChapterVO>：按章序 sort 升序，不含正文
```

- `/page` 分页参数同前（`sort=hot` 按热度=阅读+点赞合并计分；`keyword` 只搜书名）。书不存在或已下架回 `1004`。
- `/chapters`：**作者视角含草稿章**（`status=0`，带 volume/publishAt，APP 按卷分组）；读者只见正常章。

### 6.2 建书 + 追加章节（整本导入的两步）

```
POST /api/live/novel/book                        // 第一步：建书壳（限流 200 次/分钟）
Header: satoken: <token>
Content-Type: application/json
Body: {
  "title": "我们生活在南京",      // ≤60 字，可空——空则落「未命名小说」
  "category": "科幻",             // ≤32 字，可空——空则落「综合」
  "summary": "书籍简介",          // ≤255 字，可空——空则展示时取首章摘要
  "coverFileId": 987654321098765432 // 可空（bizType=novel_cover）
}
Resp: { "code":200, "data": 123456789012345678 }   // data = 新书 ID（Long，按字符串/Long 承接）
```

```
POST /api/live/novel/book/{bookId}/chapters      // 第二步：往书里追加一批章节（限流 200 次/分钟）
Header: satoken: <token>
Content-Type: application/json
Body: {
  "chapters": [                                 // 必填，一批最多 500 章；每章正文仍受 20 万字符上限
    {
      "title": "第一章 长夜",                    // ≤60 字，可空——空则落「未命名章节」
      "content": "# 正文...",                    // 必填，Markdown
      "volume": "第一卷 长夜将至",               // ≤60 字，可空=无卷
      "draft": false,                            // 可空；true=存进草稿箱（不公开、不计入书壳章节数/字数）
      "publishAt": "2026-12-20T08:00:00",        // 仅 draft=true 生效：到点由后端定时任务转正式发布
      "authorNote": "作者有话说..."               // ≤1000 字，可空
    }
  ],
  "afterChapterId": null                         // 可空：整批插到该章后面；缺省/null=追加到书尾
}
Resp: { "code":200, "data": 12 }                  // data = 本批实际追加的章节数（Integer）
```

- 整本 TXT 导入：APP 按「累计正文长度」把章节切成若干批，逐批调本接口（一批要么全进要么全不进）。一本几百章的书也就十几次请求，远在 200/分钟配额内。
- `afterChapterId` 用于「插到中间」；锚点章须真属于这本书，否则整批拒绝。

### 6.3 EPUB 整本导入（可选，替代 6.2 的追加章节）

```
POST /api/live/novel/book/{bookId}/import/epub    // 限流 10 次/分钟
Header: satoken: <token>
Content-Type: multipart/form-data
Body(multipart): file=<EPUB 二进制>               // 字段名必须是 file
Resp: { "code":200, "data": 42 }                  // data = 实际导入章数（Integer）
```

- **≤64MB、≤2000 章**；服务端解包按 spine 章序转纯文本分批落库（全部正常发布）。解析失败/空书回 `1001`。
- 解析耗时可能较长，APP 侧请求超时应放宽（网页端设了 120s）。

### 6.4 章节的改 / 移 / 删 / 发布草稿

```
PUT    /api/live/novel/book/{bookId}/chapters/{chapterId}          // 改章节（限流 30/分钟）
Body: { "title":"新标题", "content":"# 改完的正文", "volume":"第一卷", "authorNote":"..." }
  // content 必填（整章替换，漏传报错不清空）；title/volume/authorNote 可空，传空串=清除卷/附言归属

PUT    /api/live/novel/book/{bookId}/chapters/{chapterId}/move      // 移动章节（限流 120/分钟）
Body: { "afterChapterId": 987654321098765440 }   // beforeChapterId 与 afterChapterId 二选一必填
  // 章节页 ↑=挪到上上章后面（首章上移=挪到首章前面 beforeChapterId），↓=挪到下一章后面

DELETE /api/live/novel/book/{bookId}/chapters/{chapterId}           // 删章节（限流 30/分钟）：逻辑删，书壳章节数/字数自动回写

PUT    /api/live/novel/book/{bookId}/chapters/{chapterId}/publish   // 发布草稿章（限流 60/分钟）：status 0→1 并补记书壳计数；已发布幂等
Resp: { "code":200, "data": null }
```

- 以上均**仅作者本人**；章节须真属于这本书，否则报错。

### 6.5 书壳的隐藏 / 下架 / 改分类

```
PUT /api/live/novel/book/{bookId}/hidden?hidden=true    // 仅本人；级联同步章节行，隐藏后书城/书详情/章节网格对非作者不可见，本人「我的」仍可进
PUT /api/live/novel/book/{bookId}/offline               // 仅本人；作者自助下架整本书（status=2），下架后连本人也看不到；不提供自助恢复（恢复只能走后台）
PUT /api/live/novel/book/{bookId}/category?category=科幻 // 仅本人；只改书壳分类，category 须是启用项
Resp: { "code":200, "data": null }
```

### 6.6 NovelBookItemVO 字段（书城书卡片）

> **`bookId` 与 `novelId` 二者互斥**，APP 据此决定点击行为：
> - `novelId != null`（此时 `bookId` 空）——**单篇**，`chapterCount=1`，点卡片**直接进阅读器**读这一篇（用 `novelId` 调 §5.2），不弹章节层；
> - `bookId != null`（此时 `novelId` 空）——**真正的书**，点卡片**进章节网格**（§6.1 `/chapters`），再点某一章才用那章的 id 进阅读器。

| 字段 | 类型 | 说明 |
|---|---|---|
| bookId | Long | 书籍 ID；单篇时为空 |
| novelId | Long | 单篇的作品 ID；真书时为空。非空=点卡片直接进阅读器 |
| title | String | 书名（单篇时为作品标题） |
| category | String | 分类，缺省「综合」 |
| summary | String | 摘要（书为空则取首章摘要，单篇为正文截取） |
| coverFileId / coverUrl | Long / String | 封面文件 ID / 受控地址（见 §0.2），可空 |
| uploaderId / uploaderName / uploaderAvatar | Long/String/String | 作者信息（服务端补全） |
| chapterCount | Integer | 章节数（单篇恒为 1） |
| wordCount | Integer | 全书字数（单篇为该篇字数；草稿章不计入） |
| likeCount | Integer | 推荐票数（单篇为自身点赞数） |
| status | Integer | 1 正常 / 2 已下架 |
| hidden | Integer | 0 公开 / 1 仅本人可见 |
| createTime | LocalDateTime | 发布时间 |
| mine | Boolean | 当前用户是否作者 |

### 6.7 NovelChapterVO 字段（章节网格里的一章，不含正文）

| 字段 | 类型 | 说明 |
|---|---|---|
| id | Long | **章节作品 ID**（即 `im_live_novel.id`），点它走 §5.2 `GET /api/live/novel/{id}` 取正文 |
| title | String | 章节标题 |
| volume | String | 所属分卷名，空=无卷（APP 按首次出现序插卷标题行分组） |
| status | Integer | 0 草稿（仅作者可见）/ 1 正常 / 2 已下架 |
| publishAt | LocalDateTime | 草稿定时发布时间：status=0 且非空表示到点自动发布 |
| wordCount | Integer | 本章字数（草稿章不计入书壳汇总，仅本行展示） |
| createTime | LocalDateTime | 发布时间（雪花 ID 升序即导入顺序） |

---

## 7. 全板块互动 `/api/live/interaction`

> 全部需登录。**一套接口吃五个板块**，`board` 走路径段（见 §0.4：`article`/`image`/`music`/`novel`/`novel_book`/`video`），`targetId` 定位作品。信息流卡片渲染完一页后调一次 §7.2 批量补互动态（后端刻意不在各板块分页里 join 互动表）。

### 7.1 收藏 / 点赞（toggle）

```
PUT /api/live/interaction/{board}/{targetId}/favorite    // 限流 120/分钟
PUT /api/live/interaction/{board}/{targetId}/like        // 限流 120/分钟
Header: satoken: <token>
Resp: { "code":200, "data": true }    // data = 操作后是否已收藏/已赞（Boolean）
```

- 收藏行会带服务端反查的标题/封面快照。`novel_book` 的收藏即「加入书架」，点赞即「投推荐票」。
- `novel` 点赞 = 章节/单篇点赞；`novel_book` 点赞 = 书籍推荐票（同一口径）。

### 7.2 批量查互动状态（渲染一页卡片后补态）

```
GET /api/live/interaction/status?board=image&ids=1001,1002,1003     // ids ≤100，逗号分隔
Resp: { "code":200, "data": {
  "1001": { "favorited": false, "liked": true, "likeCount": 12 },
  "1002": { "favorited": true,  "liked": false, "likeCount": 3 }
} }   // data = Map<目标ID, WorkInteractStatusVO>
```

| WorkInteractStatusVO | 类型 | 说明 |
|---|---|---|
| favorited | Boolean | 当前用户是否已收藏 |
| liked | Boolean | 当前用户是否已点赞 |
| likeCount | Integer | 目标反范式点赞数（全员可见展示值） |

### 7.3 评论：发表 / 分页 / 删除

```
POST   /api/live/interaction/{board}/{targetId}/comments    // 发表评论/回复（限流 20/分钟）
Header: satoken: <token>
Content-Type: application/json
Body: { "content":"写得真好", "parentId": 0 }   // content 必填 ≤500 字；parentId 0/空=一级评论，楼中楼传顶层评论 ID
Resp: { "code":200, "data": { ...WorkCommentVO（补全昵称头像的完整行）... } }

GET    /api/live/interaction/{board}/{targetId}/comments?current=1&size=20   // 评论分页，size ≤50，按时间升序
Resp: { "code":200, "data": { "records":[ ...WorkCommentVO... ], "total":..., ... } }

DELETE /api/live/interaction/comments/{id}       // 删自己的评论（限流 60/分钟）：逻辑删，不存在幂等成功，他人评论回 1003
```

- 一级与楼中楼一起返回，APP 按 `parentId` 分组缩进（`parentId=0` 为一级，非 0 恒为顶层评论 ID）。

| WorkCommentVO | 类型 | 说明 |
|---|---|---|
| id | Long | 评论 ID |
| parentId | Long | 0=一级评论；非 0 恒为顶层评论 ID（一层楼中楼） |
| userId / nickname / avatar | Long/String/String | 评论人信息（服务端补全） |
| content | String | 评论内容 |
| replyToUserId / replyToName | Long / String | 被回复人（仅楼中楼有值，前端显示「回复 @某人」） |
| createTime | LocalDateTime | 评论时间 |
| mine | Boolean | 当前用户是否评论作者（可删自己的） |

### 7.4 浏览历史上报 / 我的收藏 / 浏览历史 / 清空

```
POST   /api/live/interaction/history               // 浏览历史上报 upsert（限流 300/分钟），静默失败即可
Content-Type: application/json
Body: { "board":"novel", "targetId":1001, "bookId":2001, "progress":35 }
  // board+targetId 定位对象；同 (board,targetId) 重复上报只把最近浏览时间顶新
  // 小说续读专用：board=novel 时带 bookId（章节所属书）+ progress(0~100 章内百分比)，兼作跨设备续读进度

GET    /api/live/interaction/favorites?board=&current=1&size=15    // 我的收藏分页，size ≤50；board 空=全板块；按收藏时间倒序
GET    /api/live/interaction/history?board=&current=1&size=15      // 浏览历史分页，size ≤50；board 空=全板块；同人同目标只留一行
DELETE /api/live/interaction/history?board=                        // 清空浏览历史（限流 10/分钟）：物理删；board 空=全板块清
Resp(favorites/history): { "code":200, "data": { "records":[ ...WorkInteractItemVO... ], "total":..., ... } }
```

### 7.5 小说续读进度 / 现查目标

```
GET /api/live/interaction/progress?bookId=2001        // 按书查续读进度：返回最近一次浏览的章节行与章内百分比
Resp: { "code":200, "data": { ...WorkInteractItemVO... } }   // 没读过回 data=null

GET /api/live/interaction/target/{board}/{targetId}   // 收藏/历史列表点击时现查目标打开信息
Resp: { "code":200, "data": { "board":"image", "id":"1001", "title":"...", "coverUrl":"...", "imageUrls":[...], "fileUrl":"...", "duration":214, "bookId":null, "status":1 } }
  // data = Map<String,Object>，按 board 回目标行的最小打开集；目标已删回 1004，APP 提示并刷新列表
```

| WorkInteractItemVO（收藏/历史/进度共用行） | 类型 | 说明 |
|---|---|---|
| board | String | 板块：video/image/music/article/novel/novel_book |
| targetId | Long | 目标 ID（novel 为章节/单篇行 ID） |
| bookId | Long | 小说续读：章节所属书 ID（0=非小说章节） |
| progress | Integer | 阅读/观看进度百分比 0~100（未维护为 0） |
| title | String | 快照标题（写入时快照，不回刷） |
| coverUrl | String | 快照封面受控地址，可空 |
| time | LocalDateTime | 收藏列表=收藏时间；历史列表=最近浏览时间；进度行=最近上报时间 |

- **点击收藏/历史行时**：快照不含 `imageUrls`/`fileUrl` 等打开字段，一律按 `board` + `targetId` 调 §7.5 `/target` 现查：`novel_book`→章节页、`novel`→阅读页（`bookId>0` 时头部可回书壳页），其余板块回各自信息流定位。

---

## 8. 端到端流程

### 8.1 浏览信息流（四个板块通用）

```
① GET  /api/live/{board}/categories            // 顶部分类栏（静默失败，拉不到就用「全部」）
② GET  /api/live/{board}/page?current=1&size=15 // 拿一页，data.records 渲染卡片
③ GET  /api/live/interaction/status?board={board}&ids={本页所有id}   // 批量补收藏/点赞态（静默）
④ 用户点开某卡：
     图片 → POST /api/live/image/{id}/play（打开+1）
     音乐 → POST /api/live/music/{id}/play（播放+1）+ 取 fileUrl 字节播放
     小说 → GET /api/live/novel/{id}（已含正文且阅读+1，勿再调 /play）
     文章 → GET /api/article/{id}（已含正文且浏览+1）
⑤ POST /api/live/interaction/history（静默上报浏览历史；小说带 bookId+progress）
⑥ 上拉加载下一页：current+1 重调 ②
```

- `board` 取值：文章用 `article`（注意文章列表是 `/api/article/page` 而不是 `/api/live/...`），图片 `image`、音乐 `music`、小说单篇 `novel`。

### 8.2 发布一个图集（图片）

```
① 逐张上传（串行）：POST /api/file/upload?bizType=image_work（multipart file）× N（1~9）
     → 记下每张的 data.fileId，按用户选定顺序排成 imageIds[]
② POST /api/live/image  body={ imageIds:[...], title, category, size, ext, contentType }
     → data 为 WorkVO，首图自动作封面（coverUrl=imageUrls[0]）
```

### 8.3 发布一首音乐

```
① POST /api/file/upload?bizType=music        → 音频 fileId（必填）
②（可选）POST /api/file/upload?bizType=music_cover → 封面 fileId
③ 客户端读音频元数据（时长/大小/MIME）
④ POST /api/live/music  body={ fileId, coverFileId, title, category, duration, size, ext, contentType }
```

### 8.4 发布一篇文章（草稿 / 送审）

```
①（可选）POST /api/file/upload?bizType=article_cover → 封面 fileId
②（可选）正文内嵌图：POST /api/file/upload?bizType=article_img → 把返回的 /api/file/download/{fileId} 写进 Markdown ![]()
③ POST /api/article  body={ title, category, summary, content, coverFileId, action }
     action=submit → 直接送审（status=1），过审后 status=2 进广场
     action=draft  → 存草稿（status=0），后续可 PUT /api/article/{id} 或 POST /api/article/{id}/submit 送审
```

### 8.5 发布一篇单篇小说

```
①（可选）POST /api/file/upload?bizType=novel_cover → 封面 fileId
② POST /api/live/novel  body={ content（Markdown 原文，≤20万字）, title, category, summary, coverFileId }
     → 落库即 status=1 可见（无草稿/审核）
```

### 8.6 建一本书并导入整本（两种二选一）

```
方式一：分批追加章节（TXT/手打）
①（可选）POST /api/file/upload?bizType=novel_cover → 封面 fileId
② POST /api/live/novel/book  body={ title, category, summary, coverFileId }  → data = bookId
③ 按「累计正文长度」把全书章节切成若干批，逐批：
     POST /api/live/novel/book/{bookId}/chapters  body={ chapters:[{title,content,...}], afterChapterId:null }
     （一批最多 500 章；回 data=本批实际追加章数）

方式二：EPUB 整本导入
①② 同上建书壳拿 bookId
③ POST /api/live/novel/book/{bookId}/import/epub（multipart file，≤ 64MB / ≤ 2000 章，超时放宽）→ data=导入章数
```

### 8.7 小说阅读与跨设备续读（时序）

```
书城                      APP                      后端
 |  GET /book/page          |                          |  ① 书城列表（书∩单篇）
 |------------------------->|  data.records            |
 |  点一张卡：              |                          |
 |   novelId!=null → 单篇   |  GET /api/live/novel/{novelId}      |  ② 直接进阅读器（阅读+1）
 |   bookId!=null  → 真书   |  GET /book/{bookId}/chapters        |  ③ 章节网格
 |                          |  GET /interaction/progress?bookId=  |  ④ 取续读进度（没读过=null）
 |                          |  定位到上次章 → GET /api/live/novel/{章节id} |  ⑤ 取正文阅读
 |                          |  阅读中节流：POST /interaction/history        |  ⑥ board=novel,bookId,targetId=章节id,progress
 |                          |  点赞/收藏：PUT /interaction/novel/{id}/like   |  ⑦ 章节赞；书推荐票用 novel_book
```

- 续读进度以 `bookId` 为键跨设备一致：换设备登录同一账号，④ 拿到上次读到的章节与百分比，直接跳转。
- 上一章/下一章：用当前章的 `WorkVO.bookId` 拉同书章节网格（③），按 `NovelChapterVO` 顺序定位相邻章。

---

## 9. 接口清单速查

> “登录”列全部为“是”（本文所有接口都需 `satoken` 头）。限流列空=无方法级限流（仅受全局按 IP 兜底）。

### 通用文件（im-file，发布前先调）

| # | 方法 | 路径 | 限流 | 用途 |
|---|---|---|---|---|
| F1 | POST | `/api/file/upload?bizType=` | 30/分 | 上传小文件（multipart `file`），回 fileId/url |
| F2 | POST | `/api/file/upload/init` `/chunk` `/merge` | 分片放宽 | 大文件分片/秒传/断点续传 |
| F3 | GET | `/api/file/download/{fileId}` | — | 取文件字节流（带 satoken 头或 ticket；If-None-Match→304） |
| F4 | GET | `/api/file/{fileId}/url` | — | 换带票据临时直链（勿落库） |

### 文章 `/api/article`

| # | 方法 | 路径 | 限流 | 用途 |
|---|---|---|---|---|
| AR1 | GET | `/api/article/categories` | — | 分类列表 |
| AR2 | GET | `/api/article/page` | — | 广场分页（仅 status=2） |
| AR3 | GET | `/api/article/mine` | — | 我的文章（全状态） |
| AR4 | GET | `/api/article/{id}` | — | 详情（含正文，浏览+1） |
| AR5 | POST | `/api/article` | 10/分 | 新建（action=draft/submit） |
| AR6 | PUT | `/api/article/{id}` | — | 编辑（仅本人草稿/驳回态） |
| AR7 | POST | `/api/article/{id}/submit` | 10/分 | 提交审核 |
| AR8 | DELETE | `/api/article/{id}` | — | 删除（逻辑） |
| AR9 | PUT | `/api/article/{id}/hidden?hidden=` | — | 隐藏/取消 |
| AR10 | PUT | `/api/article/{id}/category?category=` | — | 改分类 |

### 图片 `/api/live/image`（音乐将 image 换 music 即同构）

| # | 方法 | 路径 | 限流 | 用途 |
|---|---|---|---|---|
| IM1 | GET | `/api/live/image/categories` | — | 分类列表 |
| IM2 | GET | `/api/live/image/page` | — | 分页（category/keyword/sort/mine） |
| IM3 | POST | `/api/live/image` | 10/分 | 发布图集（imageIds 1~9） |
| IM4 | PUT | `/api/live/image/{id}` | 30/分 | 编辑（整表单替换） |
| IM5 | DELETE | `/api/live/image/{id}` | — | 删除（逻辑） |
| IM6 | PUT | `/api/live/image/{id}/hidden?hidden=` | — | 隐藏/取消 |
| IM7 | PUT | `/api/live/image/{id}/category?category=` | — | 改分类 |
| IM8 | POST | `/api/live/image/{id}/play` | — | 打开计数+1 |
| MU1~8 | — | `/api/live/music/...` | 同 image | 音乐板块（发布 body 不同，见 §4.2；MU8 `/play`=播放+1） |

### 小说·单篇/章节 `/api/live/novel`

| # | 方法 | 路径 | 限流 | 用途 |
|---|---|---|---|---|
| NV1 | GET | `/api/live/novel/categories` | — | 分类列表 |
| NV2 | GET | `/api/live/novel/page` | — | 分页（不含正文） |
| NV3 | GET | `/api/live/novel/{id}` | — | 阅读详情（含正文，阅读+1） |
| NV4 | POST | `/api/live/novel` | 10/分 | 发布单篇（content 随请求） |
| NV5 | PUT | `/api/live/novel/{id}` | 30/分 | 编辑（整表单替换） |
| NV6 | DELETE | `/api/live/novel/{id}` | — | 删除（逻辑） |
| NV7 | PUT | `/api/live/novel/{id}/hidden?hidden=` | — | 隐藏/取消 |
| NV8 | PUT | `/api/live/novel/{id}/category?category=` | — | 改分类 |
| NV9 | POST | `/api/live/novel/{id}/play` | — | 阅读补计数（详情已+1，勿重调） |

### 小说·书籍/书城 `/api/live/novel/book`

| # | 方法 | 路径 | 限流 | 用途 |
|---|---|---|---|---|
| BK1 | GET | `/api/live/novel/book/page` | — | 书城分页（书∩单篇） |
| BK2 | GET | `/api/live/novel/book/{bookId}` | — | 书壳详情（不含正文） |
| BK3 | GET | `/api/live/novel/book/{bookId}/chapters` | — | 章节网格（不含正文） |
| BK4 | POST | `/api/live/novel/book` | 200/分 | 建书壳，回新书 ID |
| BK5 | POST | `/api/live/novel/book/{bookId}/chapters` | 200/分 | 追加一批章节（≤500），回追加数 |
| BK6 | POST | `/api/live/novel/book/{bookId}/import/epub` | 10/分 | EPUB 导入（multipart `file`） |
| BK7 | PUT | `/api/live/novel/book/{bookId}/chapters/{cid}` | 30/分 | 改章节（整章替换） |
| BK8 | PUT | `/api/live/novel/book/{bookId}/chapters/{cid}/move` | 120/分 | 移动章节 |
| BK9 | DELETE | `/api/live/novel/book/{bookId}/chapters/{cid}` | 30/分 | 删章节 |
| BK10 | PUT | `/api/live/novel/book/{bookId}/chapters/{cid}/publish` | 60/分 | 发布草稿章 |
| BK11 | PUT | `/api/live/novel/book/{bookId}/hidden?hidden=` | — | 隐藏整本书 |
| BK12 | PUT | `/api/live/novel/book/{bookId}/offline` | — | 作者自助下架（无自助恢复） |
| BK13 | PUT | `/api/live/novel/book/{bookId}/category?category=` | — | 改书分类 |

### 全板块互动 `/api/live/interaction`

| # | 方法 | 路径 | 限流 | 用途 |
|---|---|---|---|---|
| IT1 | PUT | `/api/live/interaction/{board}/{targetId}/favorite` | 120/分 | 收藏 toggle，回是否已藏 |
| IT2 | PUT | `/api/live/interaction/{board}/{targetId}/like` | 120/分 | 点赞 toggle，回是否已赞 |
| IT3 | GET | `/api/live/interaction/status?board=&ids=` | — | 批量查互动态（ids≤100） |
| IT4 | POST | `/api/live/interaction/{board}/{targetId}/comments` | 20/分 | 发评论/回复 |
| IT5 | GET | `/api/live/interaction/{board}/{targetId}/comments` | — | 评论分页（size≤50） |
| IT6 | DELETE | `/api/live/interaction/comments/{id}` | 60/分 | 删自己评论 |
| IT7 | POST | `/api/live/interaction/history` | 300/分 | 浏览历史上报 upsert（小说带 bookId+progress） |
| IT8 | GET | `/api/live/interaction/favorites?board=` | — | 我的收藏分页（size≤50） |
| IT9 | GET | `/api/live/interaction/history?board=` | — | 浏览历史分页（size≤50） |
| IT10 | DELETE | `/api/live/interaction/history?board=` | 10/分 | 清空历史（物理删） |
| IT11 | GET | `/api/live/interaction/progress?bookId=` | — | 小说按书查续读进度（没读过=null） |
| IT12 | GET | `/api/live/interaction/target/{board}/{targetId}` | — | 现查目标打开信息 |

---

## 10. APP 开发自检清单

**通用**
- [ ] 所有请求带 `satoken` 头；`code==200` 判成功，不用 HTTP 状态码
- [ ] `1002`/`2010` 跳登录；`1010` 弹「操作过于频繁」并短暂置灰按钮
- [ ] 所有 ID（id/bookId/fileId/targetId）用 `Long`/`String` 承接，不用 32 位 int
- [ ] 分页取 `data.records` 与 `data.total`；current 从 1 开始
- [ ] 分类栏走 `/categories` 拉取，不硬编码

**受控媒体**
- [ ] 图片/音频/封面不直接拿 `coverUrl`/`imageUrls`/`fileUrl` 当加载器 URL
- [ ] 要么带 satoken 头 `GET /api/file/download/{fileId}` 取字节，要么先 `GET /api/file/{fileId}/url` 换临时直链
- [ ] 媒体请求支持 `If-None-Match`/304 缓存（可选优化）

**发布**
- [ ] 图片：先 `image_work` 逐张上传拿 fileId，再 `POST /api/live/image`（imageIds 1~9）
- [ ] 音乐：`music`（+可选 `music_cover`）上传后 `POST /api/live/music`（fileId/size 必填）
- [ ] 文章：`POST /api/article` 带 `action`（draft/submit）；正文图用 `article_img`、封面 `article_cover`
- [ ] 小说单篇：`POST /api/live/novel`，content 直接随请求（≤20万字，超限回 1001）
- [ ] 建书导入：`POST /book` 拿 bookId → 分批 `POST /book/{bookId}/chapters`（或 `import/epub`），**不要逐章 `POST /api/live/novel`**

**阅读与互动**
- [ ] 小说详情 `GET /api/live/novel/{id}` 已阅读+1，**不要再调 `/play`**（会翻倍）
- [ ] 信息流渲染完一页调 `GET /interaction/status?board=&ids=` 批量补收藏/点赞态
- [ ] 书城卡片按 `novelId`/`bookId` 互斥决定点击：单篇直接读、真书先进章节网格
- [ ] 阅读页节流 `POST /interaction/history`（board=novel, bookId, targetId=章节id, progress）；换设备用 `GET /interaction/progress?bookId=` 恢复
- [ ] 收藏/历史点击时用 `GET /interaction/target/{board}/{targetId}` 现查打开信息（目标已删回 1004 → 刷新列表）
- [ ] 点赞/收藏是 toggle，以返回的 Boolean 为准回写 UI；`novel_book` 点赞=投推荐票、收藏=加入书架

---

## 11. 最小可跑示例（curl，便于后端联调自测）

```bash
BASE=http://localhost:8080
TOKEN=<APP登录后的satoken>
AUTH="satoken: $TOKEN"
JSON="Content-Type: application/json"

# —— 图片：传两张 → 发图集 ——
FID1=$(curl -s -X POST "$BASE/api/file/upload?bizType=image_work" -H "$AUTH" -F "file=@./a.jpg" | grep -o '"fileId":[0-9]*' | head -1 | cut -d: -f2)
FID2=$(curl -s -X POST "$BASE/api/file/upload?bizType=image_work" -H "$AUTH" -F "file=@./b.jpg" | grep -o '"fileId":[0-9]*' | head -1 | cut -d: -f2)
curl -X POST "$BASE/api/live/image" -H "$AUTH" -H "$JSON" \
  -d "{\"imageIds\":[$FID1,$FID2],\"title\":\"周末的山间\",\"category\":\"风景\"}"

# —— 图片信息流 + 批量互动态 ——
curl "$BASE/api/live/image/page?current=1&size=15&sort=hot" -H "$AUTH"
curl "$BASE/api/live/interaction/status?board=image&ids=$FID1,$FID2" -H "$AUTH"

# —— 文章：直接送审 ——
curl -X POST "$BASE/api/article" -H "$AUTH" -H "$JSON" \
  -d '{"title":"Markdown 排版指南","category":"技术","content":"# 正文\n...","action":"submit"}'

# —— 小说：建书 + 追加两章 ——
BID=$(curl -s -X POST "$BASE/api/live/novel/book" -H "$AUTH" -H "$JSON" \
  -d '{"title":"我们生活在南京","category":"科幻"}' | grep -o '"data":[0-9]*' | cut -d: -f2)
curl -X POST "$BASE/api/live/novel/book/$BID/chapters" -H "$AUTH" -H "$JSON" \
  -d '{"chapters":[{"title":"第一章","content":"# 一\n..."},{"title":"第二章","content":"# 二\n..."}],"afterChapterId":null}'
curl "$BASE/api/live/novel/book/$BID/chapters" -H "$AUTH"      # 章节网格
CID=$(curl -s "$BASE/api/live/novel/book/$BID/chapters" -H "$AUTH" | grep -o '"id":[0-9]*' | head -1 | cut -d: -f2)   # 取首章 id 作 CID（章节作品 ID）

# —— 互动：收藏一本书（加入书架）+ 发评论 + 上报续读 ——
curl -X PUT "$BASE/api/live/interaction/novel_book/$BID/favorite" -H "$AUTH"
curl -X POST "$BASE/api/live/interaction/novel/$CID/comments" -H "$AUTH" -H "$JSON" -d '{"content":"写得真好","parentId":0}'
curl -X POST "$BASE/api/live/interaction/history" -H "$AUTH" -H "$JSON" \
  -d "{\"board\":\"novel\",\"targetId\":$CID,\"bookId\":$BID,\"progress\":35}"

# —— 取受控媒体字节（图片/音频/封面）——
curl -o cover.bin "$BASE/api/file/download/$FID1" -H "$AUTH"
```
