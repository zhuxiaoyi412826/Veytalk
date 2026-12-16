# SQL 变更文档（版本台账）

> 本文件是 **数据库脚本变更的唯一登记处**。
> 约定原文：**从今往后，任何对 `sql/*.sql` 的新增、修改、删除，都必须在本文档登记一条带版本号的记录，
> 并明确标注这次变更「清除 / 增加 / 修改」了哪些对象。** 没登记 = 没做完。
> 闸门写在 [`CONTRIBUTING.md`](../CONTRIBUTING.md) 的硬性门槛里，所有人（含 AI）适用。

## 目录

- [一、为什么要有这份文档](#一为什么要有这份文档)
- [二、版本号规则](#二版本号规则)
- [三、每条记录必须填的字段](#三每条记录必须填的字段)
- [四、动作分类口径：清除 / 增加 / 修改](#四动作分类口径清除--增加--修改)
- [五、台账（新在上方）](#五台账新在上方)
  - [1.0.0 起始基线（2026-11-08）](#100-起始基线2026-11-08)
    - [基线 A：全量脚本现状（实测数字，非估算）](#基线-a全量脚本现状实测数字非估算)
    - [基线 B：43 张表清单](#基线-b43-张表清单)
    - [基线 C：存量升级补丁归档（21 份）](#基线-c存量升级补丁归档21-份)
  - [1.0.1 新增 im_client_release 与权限点 126（客户端版本管理，2026-11-16）](#101-新增-im_client_release-与权限点-126客户端版本管理2026-11-16)
  - [1.0.2 新增 im_feedback 与权限点 127（意见反馈，2026-11-18）](#102-新增-im_feedback-与权限点-127意见反馈2026-11-18)
  - [1.0.3 im_live_video 新增 category 列（视频板块抖音式分类，2026-11-19）](#103-im_live_video-新增-category-列视频板块抖音式分类2026-11-19)
  - [1.0.4 新增 im_live_video_category 字典表（视频分类栏后台可增删改，2026-11-19）](#104-新增-im_live_video_category-字典表视频分类栏后台可增删改2026-11-19)
  - [1.0.5 新增 SQL 版本管理两张表与权限点 128（自研 C 方案，2026-11-20）](#105-新增-sql-版本管理两张表与权限点-128自研-c-方案2026-11-20)
  - [1.0.6 直播三板块：三张作品表 + 分类字典加 type + 权限点 129~131（2026-11-22，补登记）](#106-直播三板块三张作品表--分类字典加-type--权限点-1291312026-11-22补登记)
  - [1.0.7 交友域一次建齐 16 张表 + 权限点 132~134（2026-11-22）](#107-交友域一次建齐-16-张表--权限点-1321342026-11-22)
  - [1.0.8 im_moment 新增 view_count 列（我的动态按浏览量筛选，2026-11-25）](#108-im_moment-新增-view_count-列我的动态按浏览量筛选2026-11-25)
  - [1.0.9 新增 im_user_device 与 im_login_log（登录设备与账号安全流水，2026-11-27）](#109-新增-im_user_device-与-im_login_log登录设备与账号安全流水2026-11-27)
  - [1.0.10 im_user 新增违规标记三列（后台用户详情弹窗与违规重置，2026-11-29）](#1010-im_user-新增违规标记三列后台用户详情弹窗与违规重置2026-11-29)
  - [1.0.11 im_user_wallet 补 frozen 列 + 新增 im_wallet_tx_flag（资金管理运营台，2026-11-29）](#1011-im_user_wallet-补-frozen-列--新增-im_wallet_tx_flag资金管理运营台2026-11-29)
  - [1.0.12 新增 im_admin_operation_log 与权限点 135（管理员操作审计留痕，2026-11-29）](#1012-新增-im_admin_operation_log-与权限点-135管理员操作审计留痕2026-11-29)
  - [1.0.13 新增 im_system_alert（应用内系统告警引擎，日志管理企业化增强，2026-11-30）](#1013-新增-im_system_alert应用内系统告警引擎日志管理企业化增强2026-11-30)
  - [1.0.15 新增 im_text_moderation_log（文字敏感词命中流水 + 客服警告，审核记录·文字）](#1015-新增-im_text_moderation_log文字敏感词命中流水--客服警告审核记录文字)
  - [1.0.16 im_article 新增 category 列 + 字典灌 article 段种子（文章板块二级分类，2026-12-07）](#1016-im_article-新增-category-列--字典灌-article-段种子文章板块二级分类2026-12-07)
  - [1.0.17 新增 im_live_novel_book 书表 + im_live_novel.book_id 列 + 存量散章归组（小说书籍化，2026-12-14）](#1017-新增-im_live_novel_book-书表--im_live_novelbook_id-列--存量散章归组小说书籍化2026-12-14)
  - [1.0.18 im_live_novel_book 新增 cover_status 列（小说封面合规标记，2026-12-14）](#1018-im_live_novel_book-新增-cover_status-列小说封面合规标记2026-12-14)
  - [1.0.19 六张作品表新增 hidden 列（我的作品自助隐藏，小说书另可自助下架，2026-12-14）](#1019-六张作品表新增-hidden-列我的作品自助隐藏小说书另可自助下架2026-12-14)
  - [1.0.20 im_live_novel 新增 sort 列（书内章节自定义顺序：指定位置插入/上移下移，2026-12-15）](#1020-im_live_novel-新增-sort-列书内章节自定义顺序指定位置插入上移下移2026-12-15)
  - [1.0.21 全板块互动四表 + 六表 like_count + 小说分卷/作者说/定时发布列（2026-12-15）](#1021-全板块互动四表--六表-like_count--小说分卷作者说定时发布列2026-12-15)
  - [1.0.22 后台评论管理权限点 136 system:comment:manage（无 DDL，仅种子，2026-12-15）](#1022-后台评论管理权限点-136-systemcommentmanage无-ddl仅种子2026-12-15)
  - [1.0.23 新增钱包对账两表 im_wallet_recon_run 与 im_wallet_recon_diff（资金定时对账，2026-12-16）](#1023-新增钱包对账两表-im_wallet_recon_run-与-im_wallet_recon_diff资金定时对账2026-12-16)
  - [1.0.1 模板（下一条照抄这个）](#101-模板下一条照抄这个)
- [六、两类环境的执行方式](#六两类环境的执行方式)
- [七、改完 SQL 必须清的 Redis 缓存](#七改完-sql-必须清的-redis-缓存)
- [八、验证 SQL 常用片段](#八验证-sql-常用片段)
- [九、提交前自查清单](#九提交前自查清单)

---

## 一、为什么要有这份文档

这个项目同时存在**两种库**：

1. **全新库**——靠 `sql/im_schema.sql`（建表）+ `sql/im_data.sql`（种子）一次到位；
2. **存量库**——里面已经有业务数据，不能重跑全量脚本（`im_schema.sql` 带 `DROP TABLE IF EXISTS`，
   重跑等于清库），只能跑 `migration_*.sql` / `*_patch.sql` 这类增量脚本。

两套并行就产生了一个长期风险：**增量脚本改了，全量脚本没跟上**。
后果是新环境（新同事、新服务器、CI、演示机）建出来的库**和现网结构不一致**——
少一列就报 `Unknown column`，少一条种子就出现「后台没有这个菜单」，而且这种问题
只在**新库**上暴露，往往等到上线才发现。

所以本台账承担两件事：

- **登记做了什么**（版本 + 清除/增加/修改的具体对象）；
- **盯住并回状态**（每条记录都要回答「两份全量脚本跟上没有」）。

---

## 二、版本号规则

起始版本 **`1.0.0`** = 本文档建立之日（2026-11-08）的库结构现状。此后每登记一次变更就递增。

| 位 | 名称 | 什么情况升这一位 | 例子 |
|---|---|---|---|
| 第 1 位 | **major**（不兼容） | 删表、删列、改主键/唯一键语义、字段类型收窄可能截断数据、枚举取值含义变更 | `ALTER TABLE im_gift DROP COLUMN icon` |
| 第 2 位 | **minor**（向后兼容的新增） | 新建表、加**可为空或有默认值**的列、加索引、新增种子数据（权限/菜单/礼物/法定文本） | `ALTER TABLE im_message ADD COLUMN quote_msg_id BIGINT NULL` |
| 第 3 位 | **patch**（只动内容不动结构） | 只改种子文案/正文（如协议正文改版）、修脚本自身的写法错误、补注释 | 改 `im_data.sql` 里 `im_agreement` 的 Markdown 正文 |

> **与代码版本号的关系**：`pom.xml` 里的 `im.version` 至今是 `1.0.0`，仓库**没有任何 git tag**，
> 本台账的版本号**只描述数据库脚本**，与代码版本、发布版本彼此独立，不要混用。
> 「一次代码发布」可能对应「零到多条 SQL 版本」。

---

## 三、每条记录必须填的字段

一条记录 = 一个三级标题 `### x.y.z 标题（日期）`，正文固定这几栏，**不许省略**（无就写「无」）：

| 栏 | 写什么 |
|---|---|
| **背景** | 为什么动库（对应哪个功能/哪个 bug），一句话 |
| **脚本文件** | 新增/修改了 `sql/` 下哪个文件；新建的增量脚本要写全名 |
| **★ 清除** | 被 `DROP TABLE` / `DROP COLUMN` / `DELETE` / `TRUNCATE` 干掉的**表名.列名 / 行范围**。没有就写「无」 |
| **★ 增加** | 被 `CREATE TABLE` / `ADD COLUMN` / `ADD INDEX` / `INSERT` 新增的**表名.列名 / 索引名 / 种子 id 区间** |
| **★ 修改** | 被 `ALTER TABLE ... MODIFY` / `UPDATE` 改动的**列、类型、取值范围**（要写清影响多少行、怎么算出来的） |
| **是否并回全量脚本** | `im_schema.sql` ☑/☐、`im_data.sql` ☑/☐，并给出**行号**（便于复核） |
| **需清的 Redis 键** | 见[第七节](#七改完-sql-必须清的-redis-缓存)，无则写「无」 |
| **回滚方式** | 结构类：反向前置备份表 + `ALTER` 语句；种子类：`DELETE` 掉新增 id；**必须给出可直接粘贴的 SQL** |
| **验证 SQL** | 一条能证明「变更确实生效」的查询（例如查 `information_schema.COLUMNS`） |

---

## 四、动作分类口径：清除 / 增加 / 修改

「清除 / 增加 / 修改」不是形容词，是**按 SQL 语句类型归类**的硬口径，照下表判：

| 标注 | 涵盖的语句 | 登记时要写到多细 |
|---|---|---|
| **★ 清除** | `DROP TABLE`、`ALTER ... DROP COLUMN`、`DROP INDEX`、`TRUNCATE`、`DELETE FROM` | 表名 / `表.列` / 索引名；`DELETE` 必须写**范围**（如 `id BETWEEN 1300 AND 1399`）和预估行数 |
| **★ 增加** | `CREATE TABLE`、`ALTER ... ADD COLUMN`、`ADD INDEX` / `ADD UNIQUE KEY`、`INSERT INTO` | 表名 / `表.列（类型 NULL 与否 AFTER 谁）` / 索引名；`INSERT` 必须写**种子 id 区间** |
| **★ 修改** | `ALTER ... MODIFY/CHANGE COLUMN`、`UPDATE`、改列长度、改默认值、改注释语义 | `表.列：旧定义 → 新定义`；`UPDATE` 要写 WHERE 条件与受影响行数 |

三条容易踩的空档，提前堵住：

1. **回滚段不算「清除」**。增量脚本末尾普遍有一段被注释掉的退路（`-- DROP TABLE ...` / `-- DELETE FROM ...` /
   `-- ALTER TABLE ... DROP COLUMN xxx;`），它们是**给人手工执行的注释**，不是本脚本的动作，
   登记时**不要**写进 ★清除，写进「回滚方式」。（2026-11-08 逐行核过：除 `im_data.sql` 外，
   `sql/` 下所有 `DELETE` 与绝大多数 `DROP TABLE` 都是注释态，只有 `migration_linkmic_gift.sql` /
   `migration_message_favorite.sql` / `migration_report.sql` 里有**活跃**的 `DROP TABLE IF EXISTS`，
   且只删自己即将重建的那几张表。）
2. **`DELETE FROM ... ; INSERT INTO ...` 这种「先清后插」是幂等写法**（典型就是 `im_data.sql`），实际净效果是「重建种子」。
   登记时两条都要标（★清除写了范围、★增加写了新 id 区间），并在背景里注明「幂等重建，非真删业务数据」。
3. **只存在于增量脚本、刻意不并回全量的对象**必须在「是否并回」一栏写明原因
   （现有唯一一例：`im_user_ban_bak_20261026` 备份表，见 1.0.0 基线）。

---

## 五、台账（新在上方）

### 1.0.0 起始基线（2026-11-08）

- **背景**：本文档建立。此前所有 SQL 变更散落在 21 份增量脚本与 `md/CHANGELOG.md` 里，
  从今天起统一收拢到本台账；这一版**不引入任何新变更**，只是给「当前库结构」拍一张带编号的照片。
- **脚本文件**：`sql/im_schema.sql`、`sql/im_data.sql`（两份全量）+ `sql/` 下 21 份增量脚本。

#### 基线 A：全量脚本现状（实测数字，非估算）

| 项 | 实测值 | 取数方式 |
|---|---|---|
| `im_schema.sql` 建表数 | **43** | `SELECT` 前用正则数 `CREATE TABLE`；与库内 `information_schema` 一致 |
| `im_data.sql` 的 `im_permission` 种子 | **id 101–125，共 25 行** | 目视核对 `sql/im_data.sql` 该区段 |
| `im_data.sql` 的 admin 权限绑定 | **`im_role_permission` id 6001–6025（25 条）**；user 角色从 **6101** 起 | 同上 |
| `im_data.sql` 的法定文本种子 | **`im_agreement` id 1301–1303（用户协议 / 隐私政策 / 服务条款）**，清理区间写作 `DELETE FROM im_agreement WHERE id BETWEEN 1300 AND 1399` | 同上 |
| `im_gift.icon` | **`VARCHAR(512) DEFAULT NULL`**（`im_schema.sql` 第 803 行） | 直接查建表语句 |

#### 基线 B：43 张表清单

```
im_user, im_role, im_permission, im_user_role, im_role_permission,
im_friend, im_friend_request,
im_conversation, im_conversation_member,
im_message, im_message_read, im_message_delete,
im_message_reaction, im_message_vote, im_message_essence, im_message_favorite,
im_group, im_group_member, im_group_join_request, im_group_robot,
im_file, im_moderation_log,
im_remote_device, im_remote_session, im_remote_audit_log,
im_interview_session, im_interview_message, im_interview_event,
im_ai_usage, im_ai_guard,
im_live_room, im_live_video, im_article,
im_user_wallet, im_gift, im_wallet_transaction, im_gift_record,
im_report,
im_config, im_sensitive_word, im_announcement,
im_agreement, im_user_agreement
```

#### 基线 C：存量升级补丁归档（21 份）

> 这 21 份脚本**都只服务于存量库升级**；全新库一律**不需要**跑（内容已并回两份全量脚本）。
> 每份的产生日期见 [`md/CHANGELOG.md`](./CHANGELOG.md) 对应批次，本表不重复登记，避免两处打架。
> 下表最后一列「并回」= 已核对 `im_schema.sql` / `im_data.sql` 里确实存在对应定义（结论见第八节复核语句）。

| 脚本 | ★ 清除 | ★ 增加 | ★ 修改 | 并回 |
|---|---|---|---|---|
| `migration_agreement.sql` | 无（末尾的 `DROP TABLE` / `DELETE` 都是**回滚段注释**） | 表 `im_agreement`、`im_user_agreement`；种子 `im_agreement` 三份法定文本；权限点「协议管理」 | 无 | ☑ schema + data |
| `migration_admin_system_config.sql` | 无（`DROP` / `DELETE` 均为回滚段注释） | 表 `im_config`、`im_sensitive_word`、`im_announcement`；权限点 | 无 | ☑ schema + data |
| `migration_ai_guard.sql` | 无（`DROP` / `DELETE` 均为回滚段注释） | 表 `im_ai_usage`、`im_ai_guard`；权限点 | 无 | ☑ schema + data |
| `migration_linkmic_gift.sql` | **活跃** `DROP TABLE IF EXISTS`：`im_gift_record`、`im_wallet_transaction`、`im_gift`、`im_user_wallet`（只删自己紧接着重建的四张表，不碰存量业务表） | 表 `im_user_wallet`、`im_gift`、`im_wallet_transaction`、`im_gift_record`；种子 `im_gift` 礼物目录、`im_user_wallet` | 无 | ☑ schema + data |
| `migration_gift_icon_width.sql` | 无 | 无 | `im_gift.icon`：长度放宽为 `VARCHAR(512) NULL`（旧 255），避免长图标 URL 截断 | ☑ schema |
| `migration_message_favorite.sql` | 活跃 `DROP TABLE IF EXISTS im_message_favorite`（自建自删的重建前置） | 表 `im_message_favorite` | 无 | ☑ schema |
| `migration_report.sql` | 活跃 `DROP TABLE IF EXISTS im_report`（同上） | 表 `im_report` | 无 | ☑ schema |
| `migration_missing_tables.sql` | 无 | 表 `im_message_reaction`、`im_message_vote`、`im_message_essence`、`im_message_favorite`、`im_group_join_request`、`im_group_robot`、`im_report` | `im_group` 加列 `invite_code VARCHAR(32) NULL`、`join_approval TINYINT NOT NULL DEFAULT 0`，并加唯一键 `uk_invite_code` | ☑ schema |
| `migration_quote_message.sql` | 无 | 索引 `im_message.idx_quote_msg (quote_msg_id)` | `im_message` 加列 `quote_msg_id BIGINT NULL`（引用/回复的原消息） | ☑ schema |
| `migration_moderation_log.sql` | 无 | 表 `im_moderation_log` | 无 | ☑ schema |
| `migration_moderation_evidence.sql` | 无 | 无 | `im_moderation_log` 加列 `evidence_file_id BIGINT NULL`（隔离区图片 → `im_file.id`） | ☑ schema |
| `migration_user_ban_duration.sql` | 无 | 表 `im_user_ban_bak_20261026`（**仅回滚用的备份表，故意不并回全量脚本**） | `im_user` 加列 `disable_until DATETIME NULL`（定时解封点）+ 索引 `idx_disable_until` | ☑ schema（除备份表，理由见左） |
| `migration_admin_phase2.sql` | 无 | 角色分级种子（`im_role` / `im_permission` / `im_role_permission`） | 无 | ☑ data |
| `migration_admin_phase3.sql` | 无 | 权限点：视频管理 / 直播管理 / 监控告警 / 日志管理 | 无 | ☑ data |
| `migration_admin_config.sql` | 无 | 权限点：系统配置 | 无 | ☑ data |
| `migration_admin_remote.sql` | 无 | 权限点：远程控制审计 | 无 | ☑ data |
| `migration_admin_wallet_interview_group_message.sql` | 无 | 权限点：钱包与礼物 / AI 面试记录 / 群组管理 / 消息管理 | 无 | ☑ data |
| `im_article_patch.sql` | 无（脚本自述「不 DROP / 不清任何既有表」） | 表 `im_article` | 无 | ☑ schema |
| `im_system_contact_patch.sql` | 无（两条 `DELETE` 在回滚段注释里） | 种子：保留联系人「客服(1)」「文件传输助手(2)」及 `im_friend` 关系回填 | 无 | ☑ data |
| `sql/im_schema.sql` | 开头 `DROP TABLE IF EXISTS` 全套（**因此禁止在有数据的库上重跑**） | 43 张表 + 全部索引/生成列 | — | 本体 |
| `sql/im_data.sql` | **活跃** `DELETE`：各种子表的自身 id 区间（先删后插的幂等写法） | 管理员/角色/权限 101–125 / 绑定 6001–6025 / 演示用户 / 礼物 / 钱包 / 协议 1301–1303 | — | 本体 |

- **是否并回全量脚本**：☑ 已核对。核对方式见第八节；核对日期 2026-11-08；
  **结论：21 份增量脚本的全部前向变更都已并回两份全量脚本**，唯一刻意不并回的是备份表
  `im_user_ban_bak_20261026`（它是 `migration_user_ban_duration.sql` 的回滚前置，
  新库根本没有「旧封禁数据」要保，并回去只会凭空多一张垃圾表）。
- **需清的 Redis 键**：无（本版不改任何东西）。
- **回滚方式**：无（本版不改任何东西）。
- **验证 SQL**：

```sql
-- 1) 表数量应为 43
SELECT COUNT(*) AS tbl_cnt FROM information_schema.TABLES WHERE TABLE_SCHEMA = 'im_db';
-- 2) 增量脚本新增的列都应在
SELECT TABLE_NAME, COLUMN_NAME, COLUMN_TYPE, IS_NULLABLE
FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = 'im_db'
  AND (TABLE_NAME, COLUMN_NAME) IN
      (('im_message','quote_msg_id'), ('im_group','invite_code'), ('im_group','join_approval'),
       ('im_user','disable_until'), ('im_moderation_log','evidence_file_id'), ('im_gift','icon'));
-- 3) 权限种子 25 条、admin 绑定 25 条
SELECT COUNT(*) FROM im_permission;                -- 期望 25（id 101..125）
SELECT COUNT(*) FROM im_role_permission WHERE id BETWEEN 6001 AND 6025;  -- 期望 25
-- 4) 三份法定文本在位
SELECT id, code, version, status FROM im_agreement WHERE id BETWEEN 1301 AND 1303;
```

### 1.0.1 模板（下一条照抄这个）

```markdown
### 1.0.1 标题写清「给哪张表动了什么」（YYYY-MM-DD）

- **背景**：
- **脚本文件**：`sql/xxx.sql`
- **★ 清除**：无
- **★ 增加**：表 `im_x.y ...`；种子 id `n0–n1`
- **★ 修改**：无
- **是否并回全量脚本**：`im_schema.sql` ☐ 第 __ 行；`im_data.sql` ☐ 第 __ 行
- **需清的 Redis 键**：`im:auth:perm:*` / 无
- **回滚方式**：
- **验证 SQL**：
```

> 复制时**别删栏目**：写「无」也必须留字，因为「空白」和「确实没有」在复核时是两回事。

### 1.0.1 新增 im_client_release 与权限点 126（客户端版本管理，2026-11-16）

- **背景**：后台新增「客户端版本管理」屏：上传安装包（字节走文件模块分片上传落 MinIO/本地）、同平台同时只启用一个、官网下载页只递启用行（含匿名下载端点 /api/release/list 与 /download/{id}）。
- **脚本文件**：`sql/migration_client_release.sql`（存量库增量，幂等可重跑）
- **★ 清除**：无
- **★ 增加**：表 `im_client_release`（14 列，`uk_platform_version` 唯一键 + `idx_status`）；种子 `im_permission` id 126（system:release）、`im_role_permission` id 6026（admin 绑定）
- **★ 修改**：无
- **是否并回全量脚本**：`im_schema.sql` ☑ 第十六节第 1059–1100 行；`im_data.sql` ☑ 第 157 行（权限）与第 187 行（绑定）
- **需清的 Redis 键**：`im:auth:perm:*`（权限缓存 TTL 30 分钟且登录不刷新，不清则新菜单对 admin 也不显示；禁 FLUSHDB，只按清单 DEL）
- **回滚方式**：`DELETE FROM im_role_permission WHERE id=6026; DELETE FROM im_permission WHERE id=126; DROP TABLE IF EXISTS im_client_release;`（DROP 会连带删掉已登记的版本行；只删 RBAC 两行留表是唯一安全的部分回滚）
- **验证 SQL**：`SELECT COUNT(*) FROM im_permission WHERE perm_code='system:release';` 期望 1；`SELECT COUNT(*) FROM im_role_permission WHERE id=6026;` 期望 1；`SHOW CREATE TABLE im_client_release;` 看唯一键在位

### 1.0.2 新增 im_feedback 与权限点 127（意见反馈，2026-11-18）

- **背景**：前台「设置 · 意见反馈」新增用户提交表单（类型/正文/联系方式），后台侧边栏新增「意见反馈」屏对提交的反馈做检索/查看/回复/删除（无新建编辑，反馈由用户产生）。
- **脚本文件**：`sql/migration_feedback.sql`（存量库增量，幂等可重跑）
- **★ 清除**：无
- **★ 增加**：表 `im_feedback`（11 列，`idx_status_create` + `idx_user` 两个普通索引，无唯一键；继承 AuditEntity 口径物理删除、不启 deleted）；种子 `im_permission` id 127（system:feedback）、`im_role_permission` id 6027（admin 绑定）
- **★ 修改**：无
- **是否并回全量脚本**：`im_schema.sql` ☑ 第十七节第 1102–1130 行；`im_data.sql` ☑ 第 158 行（权限）与第 189 行（绑定）
- **需清的 Redis 键**：`im:auth:perm:*`（权限缓存 TTL 30 分钟且登录不刷新，不清则新菜单对 admin 也不显示；禁 FLUSHDB，只按清单 DEL）
- **回滚方式**：`DELETE FROM im_role_permission WHERE id=6027; DELETE FROM im_permission WHERE id=127; DROP TABLE IF EXISTS im_feedback;`（DROP 会连带删掉已提交的反馈台账；只删 RBAC 两行留表是唯一安全的部分回滚）
- **验证 SQL**：`SELECT COUNT(*) FROM im_permission WHERE perm_code='system:feedback';` 期望 1；`SELECT COUNT(*) FROM im_role_permission WHERE id=6027;` 期望 1；`SHOW CREATE TABLE im_feedback;` 看两个索引在位

### 1.0.3 im_live_video 新增 category 列（视频板块抖音式分类，2026-11-19）

- **背景**：直播页「视频」板块重做为抖音式信息流，左侧一级（精选/热门/我的）+ 顶部二级分类 + 标题搜索需真过滤，而 `im_live_video` 原无分类字段。新增 `category` 列供发布时选择、分页按分类精确过滤（搜索走标题 LIKE、排序走 play_count，均不需改表）。
- **脚本文件**：`sql/migration_live_video_category.sql`（存量库增量，information_schema 守卫幂等可重跑）
- **★ 清除**：无
- **★ 增加**：列 `im_live_video.category VARCHAR(32) NOT NULL DEFAULT '综合'`（置于 `title` 之后；有默认值，存量行自动回填为 综合，无需单独 UPDATE）
- **★ 修改**：无
- **是否并回全量脚本**：`im_schema.sql` ☑ 第十五节 `im_live_video` 建表块（`title` 行之后）；`im_data.sql` ☐ 无（不动种子）
- **需清的 Redis 键**：无（不涉及 RBAC/权限，纯业务表加列）
- **回滚方式**：`ALTER TABLE im_live_video DROP COLUMN category;`（★清除列会连带丢失已选分类，回滚前确认无依赖）
- **验证 SQL**：`SHOW COLUMNS FROM im_live_video LIKE 'category';` 期望 1 行；`SELECT category, COUNT(*) FROM im_live_video GROUP BY category;` 存量应全落 综合

---

### 1.0.4 新增 im_live_video_category 字典表（视频分类栏后台可增删改，2026-11-19）

- **背景**：上条只给视频加了 `category` 列，但分类取值仍硬编码在前端 `Live.vue`（`VIDEO_CATEGORIES`），admin 无法自定义增减。新建二级分类字典表驱动前端分类栏与发布下拉，后台可增删改/排序/启停。
- **脚本文件**：`sql/migration_live_video_category_dict.sql`（存量库增量：`CREATE TABLE IF NOT EXISTS` + `INSERT IGNORE` 灌初始 17 项，幂等可重跑）
- **★ 清除**：无
- **★ 增加**：表 `im_live_video_category`（`id/name VARCHAR(32)/sort INT/status TINYINT` + 审计列 + `deleted`，索引 `idx_status_sort`）；种子 17 行（与上线时硬编码一致，主键 1~17）
- **★ 修改**：无（`im_live_video.category` 列不动，本表只是字典，两者靠 name 文本对齐、无外键）
- **是否并回全量脚本**：`im_schema.sql` ☑ 第十五节 `im_live_video` 建表块之后（含种子 INSERT）；`im_data.sql` ☐ 无（种子随建表脚本走）
- **需清的 Redis 键**：无（不涉及 RBAC/权限，复用已有 `system:video:manage`；分类读的是实时查、无缓存）
- **回滚方式**：`DROP TABLE im_live_video_category;`（只删字典，不影响任何已发布视频的 category 文本）
- **验证 SQL**：`SHOW TABLES LIKE 'im_live_video_category';` 期望 1 行；`SELECT name, sort, status FROM im_live_video_category ORDER BY sort;` 期望 17 行均 status=1

---

### 1.0.5 新增 SQL 版本管理两张表与权限点 128（自研 C 方案，2026-11-20）

- **背景**：落地自研 C 方案（`sql/versions/` V/U 配对脚本 + 后台「SQL 版本」页应用/一键回滚 + 操作流水），本条是**最后一份需要手动 source 的建表引导**——它建的台账表自己没法登记进自己（鸡生蛋），1.0.6 起新变更一律走页面点「应用」，不再手写本台账条目（流水自动进 `im_schema_migration_log`）。首对页面接管的脚本 `V1.0.4/U1.0.4__live_video_category_dict.sql` 只是把上一条已执行过的变更复制进 versions 目录作样例，**不重复执行**。
- **脚本文件**：`sql/migration_schema_version.sql`（存量库引导，幂等可重跑）；新增 `sql/versions/` 目录（V1.0.4/U1.0.4 样例对）
- **★ 清除**：无
- **★ 增加**：表 `im_schema_migration`（版本台账，`uk_version` 唯一键）+ `im_schema_migration_log`（操作流水，`idx_version`/`idx_create_time`）；基线种子 `im_schema_migration` id 1（version 1.0.0，operator SYSTEM，把历史 27 个增量脚本收拢为一行、不可回滚）与流水 id 1（action=MARK）；种子 `im_permission` id 128（system:schema:manage，最高危只授 admin）、`im_role_permission` id 6028
- **★ 修改**：无（顺带修脚本自身：`im_schema.sql` DROP 块历史上漏了 `im_client_release`/`im_feedback` 两行，本次补齐，不重跑全量则无影响）
- **是否并回全量脚本**：`im_schema.sql` ☑ 第十八节第 1165–1224 行（建表 + 基线种子）+ DROP 块第 31–32 行；`im_data.sql` ☑ 第 159 行（权限）与第 191 行（绑定）
- **需清的 Redis 键**：`im:auth:perm:*` / `im:auth:role:*`（新增权限点 128，不清则「SQL 版本」菜单对 admin 也不显示；禁 FLUSHDB，只 DEL 这两个键）
- **回滚方式**：`DELETE FROM im_role_permission WHERE id=6028; DELETE FROM im_permission WHERE id=128; DROP TABLE IF EXISTS im_schema_migration_log; DROP TABLE IF EXISTS im_schema_migration;`（删两张台账表只退回页面功能，不动任何业务表结构）
- **验证 SQL**：`SELECT COUNT(*) FROM im_permission WHERE perm_code='system:schema:manage';` 期望 1；`SELECT version,status,operator_name FROM im_schema_migration;` 期望仅 1.0.0/APPLIED/SYSTEM 一行；`SHOW TABLES LIKE 'im_schema_migration%';` 期望 2 行

---

### 1.0.6 直播三板块：三张作品表 + 分类字典加 type + 权限点 129~131（2026-11-22，补登记）

> 本条是**补登记**：1.0.5 说了「1.0.6 起不再手写本台账条目」，但那条只对「已通过页面应用、
> 流水自动进 `im_schema_migration_log`」的版本成立。1.0.6 当时脚本写完却没在页面点过「应用」，
> 台账里没有它的行，光翻流水就查不到这一批变更——所以结构类变更仍必须在此登记一条。

- **背景**：直播页在视频之外新增「图片 / 音乐 / 小说」三个内容板块，四板块共用一套分类字典。
- **脚本文件**：`sql/versions/V1.0.6__live_image_music_novel.sql` + `U1.0.6__live_image_music_novel.sql`（页面应用/回滚）
- **★ 清除**：无（V 脚本不删任何东西；只有 U 脚本才清，见「回滚方式」）
- **★ 增加**：表 `im_live_image` / `im_live_music` / `im_live_novel`（各两条索引）；`im_live_video_category` 加列 `type VARCHAR(16) NOT NULL DEFAULT 'video'`；分类种子 +30 行（图片 101~110、音乐 121~130、小说 141~150）；`im_permission` id 129~131（system:image/music/novel:manage）与 `im_role_permission` id 6029~6031
- **★ 修改**：`im_live_video_category` 索引 `idx_status_sort(status,sort)` → `idx_type_status_sort(type,status,sort)`（分类栏主查询多了 type 这一列，最左前缀要跟着换）
- **是否并回全量脚本**：`im_schema.sql` ☑ 第十节「直播（im-live）」内（im_live_image / im_live_music / im_live_novel 三表建表 + 30 行分类种子，含 `im_live_video_category` 的 type 列与新索引）；`im_data.sql` ☑ 权限 129~131 与绑定 6029~6031
- **需清的 Redis 键**：`im:auth:perm:*` / `im:auth:role:*`（新增三个权限点，不清则三个新菜单页对 admin 也返回 1003；禁 FLUSHDB）
- **回滚方式**：页面点 U1.0.6（第一步落 4 张 `*_bak_20261122` 前像备份表，再 `DROP TABLE im_live_novel/im_live_music/im_live_image`、`DELETE FROM im_live_video_category WHERE type IN ('image','music','novel')`、索引退回 `idx_status_sort`、`DROP COLUMN type`、`DELETE FROM im_role_permission WHERE id IN (6029,6030,6031)` 与 `DELETE FROM im_permission WHERE id IN (129,130,131)`）
- **验证 SQL**：`SELECT TABLE_NAME FROM information_schema.TABLES WHERE TABLE_SCHEMA='im_db' AND TABLE_NAME IN ('im_live_image','im_live_music','im_live_novel');` 期望 3 行；`SELECT type, COUNT(*) FROM im_live_video_category GROUP BY type;` 期望 video 17 / image 10 / music 10 / novel 10

---

### 1.0.7 交友域一次建齐 16 张表 + 权限点 132~134（2026-11-22）

- **背景**：落地 `md/待开发功能.txt` 第 69–81 行的 13 项交友功能（资料卡扩展 / 照片墙 / 兴趣标签 / 滑动匹配 / 附近的人 /
  筛选偏好 / 曝光池 / 访客 / 亲密度火花 / 动态 Feed / 可见范围 / 破冰文案 / 后台三屏）。硬约束是「SQL 只导一次」，
  所以本版**一次性把 13 项要用的表全部建齐**，后续逐项写代码时不再加表、不再 ALTER。
- **脚本文件**：`sql/versions/V1.0.7__dating_core.sql`（566 行）+ `U1.0.7__dating_core.sql`（265 行）
- **★ 清除**：无
- **★ 增加**：16 张表——im-user 侧 `im_user_profile`（主键即 `user_id`，1:1）/ `im_user_photo` / `im_tag`（`uk_name`）/ `im_user_tag`（`uk_user_tag`，**无 deleted**）；
  im-friend 侧 `im_match_like`（`uk_from_to`）/ `im_match_pair`（`uk_pair`，a<b 约定）/ `im_match_preference`（`uk_user`）/ `im_match_exposure`（`uk_user_candidate`）/
  `im_profile_visit`（`uk_visitor_visited_date`）/ `im_intimacy`（`uk_pair`）/ `im_moment` / `im_moment_media` / `im_moment_visible` /
  `im_moment_like`（`uk_moment_user`）/ `im_moment_comment` / `im_icebreaker`；
  种子：`im_tag` 48 行（id 1~48，8 个分类）、`im_icebreaker` 55 行（id 1~55：打招呼 20 / 话题卡 20 / 标签开场白 15）、
  `im_user_profile` 按 `INSERT IGNORE ... SELECT id FROM im_user` **为存量账号回填基础行**（漏回填等于老用户在推荐流集体隐身）、
  演示数据 id 段 8100~8999（资料卡 5 行、标签绑定 8 行、配对 1 行、动态 3 行、评论 2 行、点赞 2 行、访客 3 行、亲密度 1 行）；
  `im_permission` id 132~134（system:dating/moment/tag:manage）与 `im_role_permission` id 6032~6034
- **★ 修改**：无（不动任何既有表的列与索引；因此本版**不需要 V1.0.6 那套 information_schema 会话变量守卫**——全篇 `CREATE TABLE IF NOT EXISTS` + `INSERT IGNORE`，天然幂等）
- **是否并回全量脚本**：`im_schema.sql` ☑ 第十九节（第 1358 行起至文件末：16 张建表 + 两份字典种子）+ DROP 块第 34~49 行补 16 行（**加表必须同步补 DROP，否则重跑撞「表已存在」中断、库变半新半旧**）；`im_data.sql` ☑ 第 79~95 行（种子段清理）、第 190 行（权限 132~134）、第 228 行（绑定 6032~6034）、第 798 行起（第 12 节交友演示数据）
- **需清的 Redis 键**：`im:auth:perm:*` / `im:auth:role:*`（新增三个权限点；伞权限 `system:manage`(107) 不通配细粒度点，必须显式绑给 role 1，且不清缓存则三个新后台页对 admin 也 1003；禁 FLUSHDB）
- **回滚方式**：页面点 U1.0.7（第一步落 16 张 `im_*_bak_20261122` 前像备份表，再 `DELETE FROM im_role_permission WHERE id IN (6032,6033,6034)` 与 `DELETE FROM im_permission WHERE id IN (132,133,134)`，最后倒序 `DROP TABLE` 16 张）。
  两点口径：配对产生的私聊会话**不跟着删**（会话归 `im_conversation`，与「删好友不清会话」同一口径）；`im_file` 里 bizType=dating_photo / moment_image / moment_video 的媒体本体**不级联清理**，成孤儿仍占磁盘
- **验证 SQL**：`SELECT COUNT(*) FROM information_schema.TABLES WHERE TABLE_SCHEMA='im_db' AND TABLE_NAME IN ('im_user_profile','im_user_photo','im_tag','im_user_tag','im_match_like','im_match_pair','im_match_preference','im_match_exposure','im_profile_visit','im_intimacy','im_moment','im_moment_media','im_moment_visible','im_moment_like','im_moment_comment','im_icebreaker');` 期望 16；
  `SELECT (SELECT COUNT(*) FROM im_user WHERE deleted=0) AS users, (SELECT COUNT(*) FROM im_user_profile WHERE deleted=0) AS profiles;` 两个数应相等；
  `SELECT COUNT(*) FROM im_permission WHERE id IN (132,133,134) AND deleted=0;` 与 `SELECT COUNT(*) FROM im_role_permission WHERE id IN (6032,6033,6034) AND role_id=1;` 均为 3

> **★ 生产应用顺序**：台账只应用「最小的待应用版本」，而 1.0.4 / 1.0.6 都没在页面点过「应用」，
> 所以顺序必须是 1.0.4 → 1.0.6 → 1.0.7（前两个脚本幂等，对已手工 source 过的库只登记台账）。
> 跑完 1.0.7 再清一次权限缓存。

---

### 1.0.8 im_moment 新增 view_count 列（我的动态按浏览量筛选，2026-11-25）

- **背景**：`md/待开发功能.txt` 第 4 行要求「动态页面增加我的动态……查询条件时间、评论数量、浏览量等」。
  库里只有 `like_count` / `comment_count` 两个冗余计数，**没有浏览量**（只有 `im_article.view_count` 有），
  所以上不了筛选。本版只补这一列，口径沿用 `im_article.view_count`：**详情页每打开一次 +1、非去重**；
  作者自己点开不计（否则自用账号能把自己的热度刷上去）。
- **脚本文件**：`sql/versions/V1.0.8__moment_view_count.sql`（62 行）+ `U1.0.8__moment_view_count.sql`（67 行）
- **★ 清除**：无（V 脚本只加一列，不删任何东西也不动种子）
- **★ 增加**：`im_moment.view_count INT NOT NULL DEFAULT 0`（排在 `comment_count` 之后）；存量行由
  `NOT NULL DEFAULT 0` 直接读到 0，**不需要回填 UPDATE**（浏览量从本版起才开始数，回填反而造假数据）
- **★ 修改**：无（不动索引、不改任何既有列的类型与注释；浏览量要进 ORDER BY 与 `>` 筛选，但
  这一列上只可能是「先看自己发的那几百条再筛再排」，已有的 `idx_user_status_time(user_id,status,create_time)`
  足以把行数收到一个用户量级，**不为此单开索引**（`view_count` 选择性差，加了也选不中）
- **是否并回全量脚本**：`im_schema.sql` ☑ 第十九节 `im_moment` 建表内第 **1656** 行（`comment_count` 与 `status` 之间）；
  `im_data.sql` ☐ 不动——动态的演示数据 INSERT 用的是显式列清单，新列有默认值，不需要同步补字段
- **需清的 Redis 键**：**无**（不涉及 `im_permission` / `im_role_permission` / `im_config`，动态列表本来就不缓存）
- **回滚方式**：页面点 U1.0.8（第一步落 `im_moment_view_count_bak_20261125` 前像备份表（**只存 `id` 与 `view_count` 两列**），
  再 `ALTER TABLE im_moment DROP COLUMN view_count`）。★ 回滚后「我的动态」按浏览量筛选会直接报错（列不存在），
  必须同时退回旧 jar；备份表不受回滚影响，要恢回数值可 `UPDATE im_moment m JOIN im_moment_view_count_bak_20261125 b ON m.id=b.id SET m.view_count=b.view_count`（先手工重加列）
- **验证 SQL**：`SELECT COLUMN_NAME, COLUMN_TYPE, IS_NULLABLE, COLUMN_DEFAULT FROM information_schema.COLUMNS WHERE TABLE_SCHEMA='im_db' AND TABLE_NAME='im_moment' AND COLUMN_NAME='view_count';` 期望 1 行（`int` / `NO` / `0`）；
  `SELECT COUNT(*) FROM im_moment WHERE view_count IS NULL;` 期望 0；
  打开一条别人的动态两次后 `SELECT id, view_count FROM im_moment WHERE id={那条};` 应看到 +2

> **★ 不重跑旧版本**：本版**不回头改 `V1.0.7`**（那会改变已发布脚本的内容与 checksum，页面会拒绝应用）。
> 全新库靠 `im_schema.sql` 直接带上新列，存量库靠本版增量，两边结构最终一致。

---

### 1.0.9 新增 im_user_device 与 im_login_log（登录设备与账号安全流水，2026-11-27）

- **背景**：`md/待开发功能.txt` 原第 28–31 行要求「四端同时登录 + 同端互斥挤下线（QQ 式）+ 被踢端收到带设备/时间/地点的通知」。
  这三件事全都卡在同一个地基缺失上：请求字段 `deviceId` 历史上装的是**设备类型码**（web/pc/android/ios/mini），
  后端分不清「同一个 android 是几台手机」，所以任何顶号实现都会重现「同一浏览器三个标签页互相踢下线」——
  那正是当年 `kickSameDevice` 被显式删掉的原因（`application.yml` 与 `AuthServiceImpl.doLogin` 的注释里还留着这条记录）。
  本版把 deviceId 升级为**设备位 `类型:实例`**（`com.im.common.util.DeviceIds`），并建两张承接表：
  设备表存「现在哪些机器在用」（Sa-Token 终端列表存不下的设备名/IP/UA/累计次数），
  流水表存「谁何时从哪个 IP 进来过、被谁挤掉」（会话一过期 Sa-Token 那边就什么都没了）。
- **脚本文件**：`sql/versions/V1.0.9__login_device.sql`（122 行）+ `U1.0.9__login_device.sql`（90 行）
- **★ 清除**：无（两张表都是新增，不删任何既有行；也不动 `im_user` 的列，`last_login_ip` 仍归老字段）
- **★ 增加**：表 `im_user_device`（13 列，`uk_user_device(user_id,device_type,device_id)` 唯一键 + `idx_user_last`）；
  表 `im_login_log`（11 列，`idx_user_time(user_id,id)` + `idx_create_time`，无唯一键，继承 `AuditEntity` 口径不启 `deleted`）。
  **本版无种子、无权限点**（设备管理是前台「设置」里用户管自己的设备，不是后台新菜单）
- **★ 修改**：无（不动任何既有表的列与索引；两张表全篇 `CREATE TABLE IF NOT EXISTS`，天然幂等，
  因此**不需要 V1.0.6 那套 `information_schema` 会话变量守卫**）
- **是否并回全量脚本**：`im_schema.sql` ☑ 第二十节（第 **1837** 行起至文件末：两张建表）+ DROP 块第 **35–36** 行补 2 行
  （**加表必须同步补 DROP，否则重跑撞「表已存在」中断、库变半新半旧**）；实测 `^DROP TABLE` 与 `^CREATE TABLE` 各 **69** 条，相等；
  `im_data.sql` ☐ 无（不塞任何行）
- **需清的 Redis 键**：**无**（不涉及 `im_permission` / `im_role_permission` / `im_config`；
  在线键 `im:online:{userId}` 的 field 从本版起由「类型码」变成「设备位」，但它是心跳级短期数据且老数据只会被当作老设备并存，不需要手工清）
- **回滚方式**：页面点 U1.0.9（第 0 段取存在性判定 → 第 1 段落 `im_user_device_bak_20261127` 前像备份 →
  第 2 段 `DROP TABLE im_user_device` → 第 3 段落 `im_login_log_bak_20261127` 并 `DROP TABLE im_login_log`）。
  ★ 回滚后必须同步退回 jar，并把 `im.account.exclusive-login` 关掉，否则代码仍在读这两张表（登录不受影响但会刷 warn，设备屏直接 1146）
- **验证 SQL**：`SELECT COUNT(*) FROM information_schema.TABLES WHERE TABLE_SCHEMA='im_db' AND TABLE_NAME IN ('im_user_device','im_login_log');` 期望 **2**；
  `SELECT INDEX_NAME FROM information_schema.STATISTICS WHERE TABLE_SCHEMA='im_db' AND TABLE_NAME='im_user_device' GROUP BY INDEX_NAME;` 应看到 `PRIMARY` / `uk_user_device` / `idx_user_last`；
  用新版 web 端登一次后 `SELECT user_id,device_type,device_id,ip,login_count FROM im_user_device ORDER BY last_login_time DESC LIMIT 5;` 应有行且 `device_id` 非空

> **★ 上线顺序铁律：先应用 SQL，再重启后端**。表没建而后端先升，登录会在 `doLogin` 回调里抛
> 「设备登记失败」（代码包了 try-catch，**登录本身仍然成功**），但设备列表永远空——
> 顶号不生效、被踢提示没得取，相当于新功能静默失踪。反过来（先建表后发版）两张表只是始终为空，老后端完全不认识它们。

> **★ 生产应用顺序**：台账只应用「最小的待应用版本」，而 1.0.4 / 1.0.6 / 1.0.7 / 1.0.8 都没在页面点过「应用」，
> 所以顺序必须是 1.0.4 → 1.0.6 → 1.0.7 → 1.0.8 → **1.0.9**（前四个幂等，对已手工 source 过的库只登记台账）。
> 1.0.7 跑完要清一次权限缓存（三个新权限点），1.0.9 本身不需清。

### 1.0.10 im_user 新增违规标记三列（后台用户详情弹窗与违规重置，2026-11-29）

- **背景**：用户原话「后台点击用户会弹出表单展示历史登录…可以放大查看头像…对头像、账号、手机号、状态、积分 CRUD…如果判断违规会标记，前端用户就会收到，在修改期间以随机用户名代替」。
  登录记录与积分复用 V1.0.9 的两张表与既有 wallet 端点（零新表），但「标记违规 + 随机名代替一段时期 + 本人重设后自动解除」需要持久化判据，
  否则「解除」无从判定（改回原名的也可能是别人）。`violation_type` 是位标记（1 昵称、2 头像、3 两者）：两件事各自解除互不牵连；
  昵称重置为「用户+4位随机数」是真实改写 `im_user.nickname` 而非展示层遮罩（全站几十处昵称渲染都从用户简报取数，遮罩要么漏一处要么把缓存体系改一遍），原始违规昵称不保留。
- **脚本文件**：`sql/versions/V1.0.10__admin_user_manage.sql`（59 行）+ `U1.0.10__admin_user_manage.sql`
- **★ 清除**：无（不删数据、不动种子）
- **★ 增加**：列 `im_user.violation_type`（TINYINT NOT NULL DEFAULT 0，AFTER `disable_until`）、`violation_reason`（VARCHAR(200)）、`violation_time`（DATETIME）。
  **本版无新表、无种子、无权限点**（三个新端点全挂既有 `system:user:manage`，积分继续走 `system:wallet` 不合并权限门）
- **★ 修改**：无（不动任何既有列与索引；`ADD COLUMN` 用 `information_schema` 守卫，先例 V1.0.8，重复应用安全）
- **是否并回全量脚本**：`im_schema.sql` ☑ `im_user` 建表段第 **123–125** 行（三列逐字同 V 脚本）；加列不动表数，无需补 DROP 行；`im_data.sql` ☐ 无
- **需清的 Redis 键**：**无**（不涉及 `im_permission` / `im_role_permission` / `im_config`；代改资料与违规重置的缓存失效由代码内 `cache.evict(im:user:brief:…)` 自己处理）
- **回滚方式**：页面点 U1.0.10（第 1 段落 `im_user_violation_bak_20261129` 前像备份（id+三列）→ 第 2 段 `DROP COLUMN` 三列）。
  ★ 备份表只在回滚时存在，故意不并回 `im_schema.sql`（先例 `im_user_ban_bak_20261026`）；回滚后必须同步退回 jar，否则 `User` 实体映射报 Unknown column
- **验证 SQL**：`SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA='im_db' AND TABLE_NAME='im_user' AND COLUMN_NAME IN ('violation_type','violation_reason','violation_time');` 期望 **3**；
  `SELECT id FROM im_user WHERE violation_type <> 0 LIMIT 5;` 期望 **0 行**（存量用户无人被误标）

> **★ 上线顺序铁律：先应用 SQL，再重启后端**。列没建好而后端先升，后台用户列表、`/auth/me` 与登录链路都会在 MyBatis 映射新字段时报 **Unknown column**；
> 反序（先建表后发版）则老后端完全不认识这三列，绝对安全。两个前端（im-admin-ui / im-ui）需重新 build。

### 1.0.11 im_user_wallet 补 frozen 列 + 新增 im_wallet_tx_flag（资金管理运营台，2026-11-29）

- **背景**：用户原话「完成之前的任务 资金管理运营台（任务2）+ 管理员操作审计（任务3）方案」。钱包后端已较完整（overview / page / detail / tx / adjust / gifts），
  本次扩成运营台而非新建：冻结总闸（`frozen`）+ 流水异常标记（附表 `im_wallet_tx_flag`，账本「只增不改」神圣性不动）+ 批量调整 / CSV 导出（纯代码层，不加表）。
  冻结拦截口径：`WalletServiceImpl` 的 credit/deduct/debit/recharge 统一抛 **13015**（★ 方案与初稿写的是 13004，但实库 13004 早已是 `GIFT_DISABLED`，故顺延到钱包段未用的 13015），后台 adjust 走同一路径同样受控——风控优先，解冻前谁都不能动账。
- **脚本文件**：`sql/versions/V1.0.11__wallet_ops_console.sql`（76 行）+ `U1.0.11__wallet_ops_console.sql`
- **★ 清除**：无（不删数据、不动种子）
- **★ 增加**：列 `im_user_wallet.frozen`（TINYINT NOT NULL DEFAULT 0，AFTER `sign_last_date`）；表 `im_wallet_tx_flag`（7 列，PK id 雪花 + `uk_tx_id` 唯一键兜「一行一笔」并供 upsert）。
  **本版无新权限点**（三件事全挂既有 `system:wallet`=119，与视频分类栏复用 `system:video:manage` 的先例一致）
- **★ 修改**：无（不改任何既有列定义与索引；`ADD COLUMN` 用 `information_schema` 守卫，先例 V1.0.8，重复应用安全）
- **是否并回全量脚本**：`im_schema.sql` ☑ 前置 DROP 块第 **67** 行 + `im_user_wallet` 建表段第 **972** 行（frozen）+ 新表第 **1016–1030** 行（逐字同 V 脚本，仅少 IF NOT EXISTS）；
  `im_data.sql` ☐ 无种子（清理段只枚举 RBAC/社交种子表，钱包表不在其中，无需补行）
- **需清的 Redis 键**：**无**（不涉及 `im_permission` / `im_role_permission` / `im_config`）
- **回滚方式**：页面点 U1.0.11（第 1 段落 `im_wallet_tx_frozen_bak_20261129` 前像备份——frozen 是数据不是结构，冻结名单不许随 DROP COLUMN 蒸发 →
  第 2 段 `DROP TABLE im_wallet_tx_flag` → 第 3 段守卫式 `DROP COLUMN frozen`）。★ 备份表只在回滚时存在，故意不并回 `im_schema.sql`（先例 `im_user_violation_bak_20261129`）；
  回滚后必须同步退回不含 frozen 字段与 tx_flag 实体的 jar，否则钱包接口全报 Unknown column
- **验证 SQL**：`SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA='im_db' AND TABLE_NAME='im_user_wallet' AND COLUMN_NAME='frozen';` 期望 **1**；
  `SELECT COUNT(*) FROM information_schema.TABLES WHERE TABLE_SCHEMA='im_db' AND TABLE_NAME='im_wallet_tx_flag';` 期望 **1**；`SELECT COUNT(*) FROM im_user_wallet WHERE frozen=1;` 期望 **0**（存量无人被误冻）

> **★ 上线顺序铁律：先应用 SQL，再重启后端**。列没建好而后端先升，钱包所有接口会在 MyBatis 映射 frozen 时报 **Unknown column**；
> 反序则老后端完全不认识这张表与这一列，绝对安全。本版本与 1.0.12 互不依赖，但台账按版本号小→大依次应用（… → 1.0.10 → **1.0.11** → 1.0.12）。

### 1.0.12 新增 im_admin_operation_log 与权限点 135（管理员操作审计留痕，2026-11-29）

- **背景**：全库此前没有任何操作审计表（多处注释「一期没有操作审计表」即指此），管理员的高危写动作（调余额、封号、改角色、强关播、应用/回滚 SQL）事后无法追责。
  本次补上「仅追加 + SHA256 哈希链」的留痕：每行存上一行 `row_hash`，任何人回头篡改某行，从该行起整条链全部对不上，`/api/admin/audit/verify` 按 seq 重算即报首个断点；
  后端只给 INSERT / SELECT / 验真端点，无任何更新与删除入口。`seq` 自增是全库「主键不用自增」约定的唯一例外（链序须等于物理插入序，雪花并发会乱序自断链）。
- **脚本文件**：`sql/versions/V1.0.12__admin_operation_audit.sql`（87 行）+ `U1.0.12__admin_operation_audit.sql`
- **★ 清除**：脚本内仅删自己的种子段（135 / 6035 先删后插保幂等），不碰既有数据
- **★ 增加**：表 `im_admin_operation_log`（19 列，PK id 雪花 + `seq` AUTO_INCREMENT UNIQUE + idx_admin_time + idx_module_action，无 deleted）；
  权限点 135 `system:audit`（后台操作审计）；角色绑定 6035（admin 角色 1）
- **★ 修改**：无（不动任何既有表、列与索引）
- **是否并回全量脚本**：`im_schema.sql` ☑ 前置 DROP 块第 **35** 行 + 新增第二十一节第 **1917–1958** 行（表体逐字同 V 脚本，仅少 IF NOT EXISTS）；
  `im_data.sql` ☑ 权限 INSERT 第 **193** 行（135）+ admin 绑定第 **232** 行（6035）；两行都落在清理段 `id < 10000` 既有区间内，无需补 DELETE 行
- **需清的 Redis 键**：`im:auth:perm:1000`、`im:auth:role:1000`（★ 键名里的数字是 **admin 登录用户的 userId**，本库种子是 1000；`1` 是 admin **角色** id，不是用户 id；点名 DEL，禁止 FLUSHDB；由助手代做）
- **回滚方式**：页面点 U1.0.12（第 1 段落 `im_admin_operation_log_bak_20261129` 前像备份——审计是证据不许直接蒸发 → 第 2 段 `DROP TABLE` → 第 3 段删种子 135/6035）。
  ★ 备份表只在回滚时存在，故意不并回 `im_schema.sql`（先例 `im_user_violation_bak_20261129`）；回滚后必须同步退回不含 audit 包的 jar，否则 critical 接口 fail-closed 拒绝服务
- **验证 SQL**：`SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA='im_db' AND TABLE_NAME='im_admin_operation_log';` 期望 **19**；
  `SELECT * FROM im_permission WHERE id = 135;` 与 `SELECT * FROM im_role_permission WHERE id = 6035;` 期望各 **1 行**

> **★ 上线顺序铁律：先应用 SQL，再重启后端，再点名清权限缓存**。表没建而后端先升，切面写审计会撞 Table doesn't exist；
> 种子清了但没清 Redis，最长 30 分钟后台看不到「操作审计」菜单（库里加了权限、缓存还是旧快照的经典假 bug）。im-admin-ui 需重新 build。

---

### 1.0.13 新增 im_system_alert（应用内系统告警引擎，日志管理企业化增强，2026-11-30）

- **背景**：日志管理企业化增强要落「应用内告警引擎」——定时扫描 `error.log`/`warn.log` 尾窗与日志目录磁盘水位，
  命中阈值（错误率突增 / 登录异常风暴 / 转码连续失败 / 磁盘水位）就落一条系统告警，监控页展示 + 管理员 ack。
  按 SPI 例外口径「系统级运维管理」直接落 im-admin，不经 SPI；不依赖外部 Alertmanager。
- **脚本文件**：`sql/versions/V1.0.13__system_alert.sql` + `U1.0.13__system_alert.sql`
- **★ 清除**：无（V 脚本不删任何数据）
- **★ 增加**：表 `im_system_alert`（13 列，PK id 雪花 + idx_dedup_time(dedup_key,last_time) + idx_type_time(type,last_time) + idx_status(status)，无 deleted）；
  **无权限点、无种子**——监控告警端点（`/api/admin/monitor/alerts`、`/alert/{id}/ack`、`/log-disk`）复用既有 `system:monitor`（PERM_SYSTEM_MONITOR）
- **★ 修改**：无（不动任何既有表、列与索引）
- **是否并回全量脚本**：`im_schema.sql` ☑ 前置 DROP 块第 **36** 行 + 新增第二十二节（`im_system_alert` 建表）第 **1997** 行起（表体逐字同 V 脚本，仅少 IF NOT EXISTS）；
  `im_data.sql` ☑ **无需改动**（本表不涉及种子/权限）
- **需清的 Redis 键**：无（本版不改 RBAC 种子，监控端点权限点早已存在）
- **回滚方式**：页面点 U1.0.13（`DROP TABLE im_system_alert`）。告警是**可再生的运维事实**，删表后下一轮扫描命中会重新落库，
  故**不做前像备份**（与审计表 `im_admin_operation_log` 的「证据不许蒸发」定性不同）；回滚后须退回不含 alert 包的 jar 或置 `im.admin.alert-enabled=false`，
  否则定时扫描写告警会撞 Table doesn't exist（扫描器已 catch 兜底不崩线程，但每轮刷 ERROR 日志）
- **验证 SQL**：`SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA='im_db' AND TABLE_NAME='im_system_alert';` 期望 **13**；
  `SELECT INDEX_NAME FROM information_schema.STATISTICS WHERE TABLE_SCHEMA='im_db' AND TABLE_NAME='im_system_alert' GROUP BY INDEX_NAME;` 期望 PRIMARY / idx_dedup_time / idx_type_time / idx_status 四组

> **★ 上线顺序：先应用 SQL，再重启后端**（`mvn -DskipTests install` 后重启，im-common 本轮有改动）。表没建而 AlertScanner 先跑，落告警会撞 Table doesn't exist。
> 本版无 RBAC 种子，不用清鉴权缓存。im-admin-ui 需重新 build（监控页新增告警列表/磁盘水位，日志页新增全链路面板）。

---

### 1.0.14 AI 充值套餐 + im_ai_usage 增 token 三列（面试纯积分制与大模型消耗统计，2026-11-30）

- **背景**：AI 面试由「免费体验额度（文字 10 条 / 电话视频 3 分钟）」改为**纯积分制**（一律扣钱包积分、admin 同扣、首次使用须先充值），
  并给后台加「大模型 token 消耗统计」与「充值套餐」运营能力；需一张套餐档位表承载充值入口、三列 token 承载消耗观测。
- **脚本文件**：`sql/versions/V1.0.14__ai_points.sql` + `U1.0.14__ai_points.sql`
- **★ 清除**：无（V 脚本不删数据；`im_data.sql` 新增的 `DELETE FROM im_ai_package WHERE id BETWEEN 1000 AND 1099` 属幂等重建种子，非真删业务）
- **★ 增加**：表 `im_ai_package`（11 列，PK id 雪花/种子固定 1001~1004 + `idx_status_sort(status,sort)` + `deleted` 逻辑删除）；4 条种子 id 1001~1004；
  `im_ai_usage` 三列 `prompt_tokens` / `completion_tokens` / `total_tokens`（`BIGINT NULL DEFAULT NULL`，`AFTER duration_ms` 区段）
- **★ 修改**：`im_wallet_transaction.type` 仅新增取值 `ai_text`/`ai_voice`/`ai_video`——列本就 `VARCHAR(16)`，**零 DDL**；两处列 COMMENT 只影响全新建库
- **是否并回全量脚本**：`im_schema.sql` ☑ `im_ai_usage` 建表第 **699** 行（token 三列第 **706~707** 行）+ 新表 `im_ai_package` 第 **1062** 行；
  `im_data.sql` ☑ 清理段 `im_ai_package` DELETE + 钱包种子后 INSERT 四档（id 1001~1004）
- **需清的 Redis 键**：无（复用既有权限点 `system:wallet` 与 `system:ai:guard`，不新增 RBAC 种子）
- **回滚方式**：页面点 U1.0.14（`DROP TABLE IF EXISTS im_ai_package` → 守卫式 `ALTER ... DROP COLUMN` 三列）。
  账本里 `type=recharge`/`refId=packageId` 的历史流水保留（账本只增不改）；token 列是纯新增观测维度，删列后须同步退回不含该统计的后端 jar，否则后台「大模型消耗」聚合报 Unknown column
- **验证 SQL**：`SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA='im_db' AND TABLE_NAME='im_ai_usage' AND COLUMN_NAME IN ('prompt_tokens','completion_tokens','total_tokens');` 期望 **3**；
  `SELECT COUNT(*) FROM im_ai_package;` 期望 **4**

> **★ 上线顺序：先跑 V1.0.14，再重启后端**（实体先认识新列/新表会报 Unknown column / Table doesn't exist）。
> 本轮改了 im-common，需 `mvn -DskipTests install` 后重启；im-ui 与 im-admin-ui 均需重新 build。本版无 RBAC 种子，不用清鉴权缓存。

---

### 1.0.15 新增 im_text_moderation_log（文字敏感词命中流水 + 客服警告，审核记录·文字）

- **背景**：后台「审核记录」此前只有图片审核，本轮补上聊天**文字**的敏感词命中流水——管理员可查看每条被遮罩消息的
  **屏蔽前原文 / 屏蔽后内容 / 命中词**，并可逐条**编辑警告文案后经客服好友（`SERVICE_USER_ID=1`）下发给用户**。
  数据产自发送链路的遮罩点（`TextContentHandler.send` 与 `MessageServiceImpl.edit`），写侧+读侧均归 im-message，经 SPI 暴露给 im-admin。
- **脚本文件**：`sql/versions/V1.0.15__text_moderation.sql` + `U1.0.15__text_moderation.sql`（页面应用/回滚）
- **★ 清除**：无（V 脚本不删任何数据）
- **★ 增加**：表 `im_text_moderation_log`（14 列，PK id 雪花 + `idx_user(user_id,id)` + `idx_scene(scene,id)`，无 deleted，正文只增不改、`warn_*` 四列可一次性补写）。
  **本版无新表以外对象、无种子、无权限点**（三个文字端点全挂既有 `system:message:manage`——屏蔽前原文=读聊天正文，与图片记录的 `system:log` 分属不同权限）
- **★ 修改**：无（不动任何既有表、列与索引）
- **是否并回全量脚本**：`im_schema.sql` ☑ 前置 DROP 块第 **87** 行 + `im_moderation_log` 建表后第 **543–563** 行（表体逐字同 V 脚本，仅少 IF NOT EXISTS）；`im_data.sql` ☐ 无种子
- **需清的 Redis 键**：**无**（不涉及 `im_permission` / `im_role_permission` / `im_config`）
- **回滚方式**：页面点 U1.0.15（`DROP TABLE IF EXISTS im_text_moderation_log`）。命中与警告是可追责留痕、非可再生运维事实，需留档则回滚前人工导出；
  回滚后须同步退回不含 `TextModerationLog` 实体与写侧钩子的后端 jar，否则含敏感词的聊天落库会撞 Table doesn't exist（实现 try/catch 静默降级只记 WARN，不崩发消息）
- **验证 SQL**：`SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA='im_db' AND TABLE_NAME='im_text_moderation_log';` 期望 **14**；
  `SELECT INDEX_NAME FROM information_schema.STATISTICS WHERE TABLE_SCHEMA='im_db' AND TABLE_NAME='im_text_moderation_log' GROUP BY INDEX_NAME;` 期望 PRIMARY / idx_user / idx_scene 三组

> **★ 上线顺序：先应用 SQL（页面跑 V1.0.15），再重启后端**。本轮改了 im-common，需 `mvn -DskipTests install` 后重启。表没建而写侧钩子先跑，命中落库会撞 Table doesn't exist（静默降级、页面永远为空）。
> 本版无 RBAC 种子，不用清鉴权缓存。im-admin-ui 需重新 build（审核记录页加「文字」tab）；im-ui 无需改动（文字遮罩与命中捕获全在服务端发送链路）。

---

### 1.0.16 im_article 新增 category 列 + 字典灌 article 段种子（文章板块二级分类，2026-12-07）

- **背景**：文章板块此前没有分类——广场/我的列表无分类栏、撰写表单无分类选择。本轮把图片/音乐/小说那套「字典表 `im_live_video_category` 按 `type` 分板块」的机制扩展到文章：`type='article'` 一段字典驱动用户端分类栏与撰写下拉，后台在文章管理页增删改/排序/启停（端点 `/api/admin/article/category/**`，复用既有 `system:article:manage`，零新权限种子）。
- **脚本文件**：`sql/versions/V1.0.16__article_category.sql` + `U1.0.16__article_category.sql`（页面应用/回滚）
- **★ 清除**：无（V 脚本不删任何数据）
- **★ 增加**：列 `im_article.category`（`VARCHAR(32) NOT NULL DEFAULT '综合'`，`AFTER title`，与 `im_live_novel.category` 逐字同口径，存量文章自动落「综合」不需回填）；字典种子 10 行（`im_live_video_category`，`type='article'`，id **161~170**：综合/技术/生活/随笔/教程/资讯/书评/历史/心理/职场，首项固定「综合」与列缺省同口径）
- **★ 修改**：无（不改任何既有列定义，也不动索引——分类过滤与图片/音乐/小说同口径，走既有 `idx_status_create` 圈定 status 后内存过滤，不另建 category 索引）
- **是否并回全量脚本**：`im_schema.sql` ☑ `im_article` 建表第 **972** 行、category 列第 **977** 行 + 字典种子 article 段第 **876~879** 行（id 161~170）；`im_data.sql` ☐ 无（文章字典种子随 `im_schema.sql` 的 `im_live_video_category` 种子块，不在 im_data.sql）
- **需清的 Redis 键**：**无**（不涉及 `im_permission` / `im_role_permission` / `im_config`，复用既有 `system:article:manage`）
- **回滚方式**：页面点 U1.0.16（先落前像备份表 `im_article_category_bak_20261207`，再守卫式 `ALTER ... DROP COLUMN category`，再 `DELETE` 字典 161~170）。回滚后须同步退回不含 category 的后端 jar，否则文章落库/查询会撞 Unknown column
- **验证 SQL**：`SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA='im_db' AND TABLE_NAME='im_article' AND COLUMN_NAME='category';` 期望 **1**；`SELECT COUNT(*) FROM im_live_video_category WHERE type='article';` 期望 **≥10**

> **★ 上线顺序：先应用 SQL（页面跑 V1.0.16），再重启后端**。本轮改了 im-common（WorkBoardType 新增 ARTICLE + 两个 Admin DTO 加 category），需 `mvn -DskipTests install` 后重启。im-ui 与 im-admin-ui 均需重新 build（文章分类栏/撰写下拉 + 后台分类列/筛选/分类管理页签）。本版无 RBAC 种子，不用清鉴权缓存。

---

### 1.0.17 新增 im_live_novel_book 书表 + im_live_novel.book_id 列 + 存量散章归组（小说书籍化，2026-12-14）

- **背景**：导入的 TXT 原先被切成 N 篇、前端逐章串行 `POST /api/live/novel`（该端点 `@RateLimit` 10/60s），超过约 8~10 章即触发限流；且每章一条 `im_live_novel` 行，信息流平铺成 N 张卡片没有「书」的概念。本轮引入书表：书城按书展示（一书一卡片）、点书进章节网格、导入改「建书一次 + 分批追加章节」绕开逐章限流；后台同步增书籍维度管理（端点 `/api/admin/novel/book/**`，复用既有 `system:novel:manage`，零新权限种子）。
- **脚本文件**：`sql/versions/V1.0.17__novel_book.sql` + `U1.0.17__novel_book.sql`（页面应用/回滚）
- **★ 清除**：无（V 脚本不删任何表/列/行；存量归组只 `INSERT` 新书 + `UPDATE` 散章的 `book_id`，不删章节）
- **★ 增加**：表 `im_live_novel_book`（13 列，`idx_status_create` + `idx_uploader_create` 两索引，与 `im_live_novel` 同口径）；列 `im_live_novel.book_id`（`BIGINT NOT NULL DEFAULT 0`，`AFTER uploader_id`，0=单篇）；索引 `im_live_novel.idx_book(book_id)`；迁移数据：存量散章按（同 `uploader_id` + 标题首段 `SUBSTRING_INDEX(title,' ',1)` 相同且 ≥2 行）归组成书，新书 id 落 **9000001~9999999** 保留段（ROW_NUMBER 递增，与应用雪花 ID ~1e18 不撞），命中章节的 `book_id` 回写为新书 id
- **★ 修改**：无（不改任何既有列定义；`book_id` 存量行自动落 0=单篇，不需回填）
- **是否并回全量脚本**：`im_schema.sql` ☑ 前置 `DROP TABLE IF EXISTS im_live_novel_book` 第 **73** 行、`im_live_novel.book_id` 列第 **951** 行（注释 946）、`idx_book` 第 **968** 行、`im_live_novel_book` 建表块第 **975~994** 行（列与 V1.0.17 逐字一致）；`im_data.sql` ☐ 无（本版不动种子，存量归组属于迁移不属于种子）
- **需清的 Redis 键**：**无**（不涉及 `im_permission` / `im_role_permission` / `im_config`，复用既有 `system:novel:manage`，纯业务表变更）
- **回滚方式**：页面点 U1.0.17（先落前像备份表 `im_live_novel_book_bak_20261214` + `im_live_novel.book_id` 备份，再守卫式 `ALTER TABLE im_live_novel DROP COLUMN book_id`，再 `DROP TABLE im_live_novel_book`）。回滚后须同步退回不含书籍维度的后端 jar，否则书城/后台书籍页会撞 Unknown column / 表不存在
- **验证 SQL**：`SELECT COUNT(*) FROM information_schema.TABLES WHERE TABLE_SCHEMA='im_db' AND TABLE_NAME='im_live_novel_book';` 期望 **1**；`SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA='im_db' AND TABLE_NAME='im_live_novel' AND COLUMN_NAME='book_id';` 期望 **1**；`SELECT b.id,b.title,b.chapter_count,COUNT(n.id) real FROM im_live_novel_book b LEFT JOIN im_live_novel n ON n.book_id=b.id AND n.deleted=0 GROUP BY b.id,b.title,b.chapter_count;` 两列应相等

> **★ 上线顺序：先应用 SQL（页面跑 V1.0.17），再重启后端**。本轮改了 im-common（新增 AdminNovelBookSpi + 两个 DTO、Knife4j 分组登记 `/api/admin/novel/**`）、im-live（LiveNovelBook 实体/Mapper/Service/Controller + LiveNovel.bookId）、im-admin（AdminNovelBookController + AdminWorkService），需 `mvn -DskipTests install` 后重启。im-ui（书城书卡片/章节网格弹层/批量导入）与 im-admin-ui（书籍页签）均需重新 build。本版无 RBAC 种子，不用清鉴权缓存。生产 nginx 若 `client_max_body_size` 较小，批量追加单请求可达数 MB，需按需上调。

### 1.0.18 im_live_novel_book 新增 cover_status 列（小说封面合规标记，2026-12-14）

- **背景**：后台小说书籍编辑加「封面合规 / 不合规」审核标记（用户要求），书籍列表同步展示合规标签；标记需落库持久化，不新增权限点（复用既有 `system:novel:manage`）。
- **脚本文件**：`sql/versions/V1.0.18__novel_cover_status.sql` + `U1.0.18__novel_cover_status.sql`（页面应用/回滚）
- **★ 清除**：无
- **★ 增加**：列 `im_live_novel_book.cover_status`（`TINYINT NOT NULL DEFAULT 1`，`AFTER cover_url`，1 合规 2 不合规）；存量书靠 DEFAULT 全落 1=合规，不需回填
- **★ 修改**：无
- **是否并回全量脚本**：`im_schema.sql` ☑ `im_live_novel_book` 建表块 `cover_status` 列第 **984** 行；`im_data.sql` ☐ 无（本版不动种子）
- **需清的 Redis 键**：**无**（不涉及 RBAC/配置，纯业务表变更）
- **回滚方式**：页面点 U1.0.18（先落前像备份表 `im_live_novel_book_coverstatus_bak_20261214`，再守卫式 `DROP COLUMN cover_status`）。回滚后须同步退回不含 coverStatus 的后端 jar，否则后台编辑书籍撞 Unknown column
- **验证 SQL**：`SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA='im_db' AND TABLE_NAME='im_live_novel_book' AND COLUMN_NAME='cover_status';` 期望 **1**；`SELECT cover_status, COUNT(*) FROM im_live_novel_book GROUP BY cover_status;` 期望只有 **1** 一行

> **★ 上线顺序：先应用 SQL（页面跑 V1.0.18），再重启后端**。本轮改了 im-common（AdminNovelBookDTO/AdminNovelBookUpdateDTO 加 coverStatus）、im-live（LiveNovelBook 实体/WorkAdminSpiImpl 映射与校验/建书缺省值），im-admin 零新端点（复用 `PUT /api/admin/novel/book/{id}`）；im-admin-ui（书籍页签改造）与 im-ui（章节页发布章节）均需重新 build。

### 1.0.19 六张作品表新增 hidden 列（我的作品自助隐藏，小说书另可自助下架，2026-12-14）

- **背景**：用户要求「我的」频道自有作品可隐藏（视频/图片/音乐/小说单篇与书/文章：他人不可见、本人仍在「我的」可见），小说书籍另支持作者自助下架（status=2，连自己都看不到，恢复走后台）。hidden 是作者自助可见性开关，与后台下架 status=2、逻辑删除 deleted 三者正交。
- **脚本文件**：`sql/versions/V1.0.19__work_hidden.sql` + `U1.0.19__work_hidden.sql`（页面应用/回滚）
- **★ 清除**：无
- **★ 增加**：列 `hidden`（`TINYINT NOT NULL DEFAULT 0`，`AFTER status`，0 公开 1 仅本人可见）×6 表：`im_live_video` / `im_live_image` / `im_live_music` / `im_live_novel` / `im_live_novel_book` / `im_article`；存量作品靠 DEFAULT 全落 0=公开，不需回填；不加索引（基数极低，行级筛即可）
- **★ 修改**：无
- **是否并回全量脚本**：`im_schema.sql` ☑ 六张建表块各加 `hidden` 列（第 **814 / 910 / 937 / 965 / 992 / 1017** 行）；`im_data.sql` ☐ 无（本版不动种子）
- **需清的 Redis 键**：**无**（不涉及 RBAC/配置，纯业务表变更）
- **回滚方式**：页面点 U1.0.19（先建前像备份表 `im_work_hidden_bak_20261214` 存各表 hidden=1 的行，再守卫式 `DROP COLUMN hidden` ×6）。回滚后须同步退回不含 hidden 字段的后端 jar，否则作品板块查询撞 Unknown column
- **验证 SQL**：`SELECT TABLE_NAME FROM information_schema.COLUMNS WHERE TABLE_SCHEMA='im_db' AND COLUMN_NAME='hidden' AND TABLE_NAME IN ('im_live_video','im_live_image','im_live_music','im_live_novel','im_live_novel_book','im_article');` 期望 **6** 行；`SELECT hidden, COUNT(*) FROM im_live_video GROUP BY hidden;` 期望只有 **0** 一行（其余五表同式）

> **★ 上线顺序：先应用 SQL（页面跑 V1.0.19），再重启后端**。本轮只改 im-live（实体/VO/分页闸门/新隐藏与书下架端点），im-common 不动、无需 install；im-ui 需重新 build（我的频道隐藏/下架入口与角标）。

---

### 1.0.20 im_live_novel 新增 sort 列（书内章节自定义顺序：指定位置插入/上移下移，2026-12-15）

- **背景**：章节顺序此前只按雪花 id 升序＝创建先后，「发布章节」永远落书尾，无法在指定位置插入章节。加 `sort` 后应用侧排序改 `ORDER BY sort, id`（sort 相同回退 id 序兼容未回填行）；回填步长 10 留空隙，中间插入取两邻中点不动其余行，空隙耗尽由应用侧在事务内重排该书。
- **脚本文件**：`sql/versions/V1.0.20__novel_chapter_sort.sql` + `U1.0.20__novel_chapter_sort.sql`（页面应用/回滚）
- **★ 清除**：无
- **★ 增加**：列 `sort`（`INT NOT NULL DEFAULT 0`，`AFTER book_id`）与索引 `idx_book_sort (book_id, sort)`，表：`im_live_novel`
- **★ 修改**：存量行回填 sort（`UPDATE … ROW_NUMBER() OVER (PARTITION BY book_id ORDER BY id) * 10`，含 book_id=0 单篇区；只碰 sort=0 的行，重跑命中 0 行幂等）
- **是否并回全量脚本**：`im_schema.sql` ☑ `im_live_novel` 建表块加 `sort` 列（第 **955** 行）与 `idx_book_sort` 索引（第 **974** 行）；`im_data.sql` ☐ 无（本版不动种子）
- **需清的 Redis 键**：**无**（不涉及 RBAC/配置，纯业务表变更）
- **回滚方式**：页面点 U1.0.20（先建前像备份表 `im_novel_sort_bak_20261215` 存 (id, sort)，再守卫式 `DROP INDEX idx_book_sort` + `DROP COLUMN sort`）。回滚后章节回到「按 id 升序＝创建先后」，须同步退回不含 sort 字段的后端 jar，否则小说板块查询撞 Unknown column
- **验证 SQL**：`SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA='im_db' AND TABLE_NAME='im_live_novel' AND COLUMN_NAME='sort';` 期望 **1**；`SELECT COUNT(*) FROM im_live_novel WHERE sort=0;` 期望 **0**；`SELECT book_id, GROUP_CONCAT(sort ORDER BY sort) FROM im_live_novel WHERE book_id>0 GROUP BY book_id LIMIT 5;` 期望每书 10/20/30…等差

> **★ 上线顺序：先应用 SQL（页面跑 V1.0.20），再重启后端**。本轮改 im-live（实体/章节排序/插入位置/移动/删除端点），im-common 不动、无需 install；im-ui 需重新 build（章节页 ↑↓/删除、发布弹窗插入位置）。

---

### 1.0.21 全板块互动四表 + 六表 like_count + 小说分卷/作者说/定时发布列（2026-12-15）

- **背景**：视频/图片/音乐/文章/小说五板块统一加「收藏、点赞、评论、浏览历史」，一套 `/api/live/interaction/**` 端点靠路径段 `board` 吃全部板块（`video`/`image`/`music`/`article`/`novel`（im_live_novel 单篇或章节行）/`novel_book`（书壳，「书架」即 board=novel_book 的收藏））。小说另加创作扩展：分卷（volume）、作者有话说（author_note）、草稿（status=0）+ 定时发布（publish_at）、跨设备续读（复用 history 表 book_id+progress）。热度排序改 play_count+like_count 合并计分。
- **脚本文件**：`sql/versions/V1.0.21__work_interaction.sql` + `U1.0.21__work_interaction.sql`（页面应用/回滚）
- **★ 增加**：新表 4 张 `im_work_favorite` / `im_work_like` / `im_work_comment` / `im_work_history`（收藏/点赞/历史用唯一键 `uk_user_board_target` 做业务约束、无 deleted 列，评论留 `deleted` 逻辑删）；列 `like_count INT NOT NULL DEFAULT 0` 加到 6 张表 `im_live_video`/`im_live_image`/`im_live_music`/`im_live_novel`/`im_live_novel_book`/`im_article`；`im_live_novel` 另加 `volume VARCHAR(60)`/`author_note VARCHAR(2000)`/`publish_at DATETIME`
- **★ 修改**：`im_live_novel.status` 列注释追加 `0=草稿` 语义（仅改 COMMENT，类型/缺省不动，MODIFY 幂等）
- **★ 清除**：无（不涉及 RBAC/权限/配置，纯业务表变更，**无需清任何 Redis 键**）
- **回滚方式**：页面点 U1.0.21（DROP 4 张新表 + 守卫式 DROP 9 列；互动数据即表内容，回滚即全部丢弃，动手前 `mysqldump`）。回滚后须同步退回不含 like_count/volume/author_note/publish_at 的后端 jar，否则六板块列表与小说查询撞 Unknown column
- **验证 SQL**：`SELECT COUNT(*) FROM information_schema.TABLES WHERE TABLE_SCHEMA='im_db' AND TABLE_NAME IN ('im_work_favorite','im_work_like','im_work_comment','im_work_history');` 期望 **4**；`SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA='im_db' AND COLUMN_NAME='like_count' AND TABLE_NAME IN ('im_live_video','im_live_image','im_live_music','im_live_novel','im_live_novel_book','im_article');` 期望 **6**；`SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA='im_db' AND TABLE_NAME='im_live_novel' AND COLUMN_NAME IN ('volume','author_note','publish_at');` 期望 **3**

> **★ 上线顺序（重要）：必须先应用 SQL（页面跑 V1.0.21），再重启新后端**。新实体已映射 like_count/volume/author_note/publish_at 等新列，若先重启会撞 `Unknown column`；旧进程（当前 PID 3588）跑的是不含这些端点的旧 jar，应用 SQL 后须重启才生效。本轮跨模块改动全在 im-live（互动四表实体/Mapper/Service/Controller、小说分卷草稿作者说 EPUB 热度、EpubReader、NovelDraftPublishTask 定时任务），已 `mvn -DskipTests install -pl im-live`（EXIT=0），重启走 `-pl im-bootstrap spring-boot:run`；im-common 未动。im-ui 已 `vite build`（EXIT=0，收藏/历史/我的三入口 + 各板块互动条 + 小说分卷草稿作者说 EPUB 续读评论）。

---

### 1.0.22 后台评论管理权限点 136 system:comment:manage（无 DDL，仅种子，2026-12-15）

- **背景**：后台新增「评论管理」一屏，治理 V1.0.21 建的 `im_work_comment`（跨视频/图片/音乐/文章/小说/书籍六板块同表）：翻页/按 board·作品·评论人·状态筛选、关键词搜内容（纯数字额外认评论 ID）、屏蔽/取消屏蔽、删除。被治理的表已存在，本版**只补一扇后台门**（无 DDL）。走星型 SPI：im-common 定 `AdminWorkCommentSpi`，im-live 实现 `WorkCommentAdminSpiImpl`，im-admin 薄 Controller `/api/admin/comment/**`（独立前缀，不复用 `/api/admin/work/{type}` 以免与 `/{type}/page` 歧义）。屏蔽/删除一级评论连带处置其下全部回复。
- **脚本文件**：`sql/versions/V1.0.22__admin_work_comment.sql` + `U1.0.22__admin_work_comment.sql`（页面应用/回滚）
- **★ 增加**：权限点 **136** `system:comment:manage`（后台评论管理）；admin 角色绑定 **6036**
- **★ 修改**：无（不动任何既有表、列与索引）
- **★ 清除**：无（仅本脚本自己的种子，先删后插幂等）
- **是否并回全量脚本**：`im_schema.sql` ☐ 无（本版不动结构）；`im_data.sql` ☑ 权限种子段加 136 行、admin 绑定段加 `(6036, 1, 136)`
- **需清的 Redis 键**：**必须点名 DEL** `im:auth:perm:*` 与 `im:auth:role:*`（禁止 FLUSHDB）——新增 RBAC 权限点，不清则最长 30 分钟后台看不到「评论管理」菜单，且菜单缺失与「脚本没跑」表现一模一样
- **回滚方式**：页面点 U1.0.22（仅删 6036 + 136 两行种子，无表可撤）。回滚后 `im_work_comment` 与评论数据保留（属 V1.0.21），若后端 jar 仍带 `/api/admin/comment/**` 端点，admin 会拿 403（权限点已撤，预期关门效果）
- **验证 SQL**：`SELECT * FROM im_permission WHERE id=136;` 期望 **1 行**；`SELECT * FROM im_role_permission WHERE id=6036;` 期望 **1 行**

> **★ 上线顺序：先应用 SQL（页面跑 V1.0.22），重启新后端，再点名清 Redis 权限缓存 `im:auth:perm:1000` / `im:auth:role:1000`**。本轮跨模块改动：im-common（新增 3 契约/DTO + ImConstants 权限常量 + Knife4j adminContentApi 加 `/api/admin/comment/**` 前缀）、im-live（`WorkCommentAdminSpiImpl`）、im-admin（`AdminWorkCommentService` + `AdminWorkCommentController`）、im-admin-ui（api + `WorkCommentsView.vue` + router + 菜单）。因动了 im-common，需 `mvn -DskipTests install -pl im-common` 再 install im-live/im-admin；im-admin-ui 需 `npm run build`。

---

### 1.0.23 新增钱包对账两表 im_wallet_recon_run 与 im_wallet_recon_diff（资金定时对账，2026-12-16）

- **背景**：后台「资金管理」新增「对账」能力——先做**内部自洽对账**（①业务流水 `im_wallet_transaction` ↔ ②资金余额 `im_user_wallet.balance`），扫四条不变量：余额自洽（`balance` = 该用户全部流水 `Σamount`）、快照链连续（每笔 `balance_after` = 上一笔 `balance_after` + 本笔 `amount`）、累计充值核对（`total_recharged` = Σ 充值类流水）、无负余额。对账是**纯只读扫描**，差异只写 `im_wallet_recon_diff`，绝不自动改钱；处置走后台人工「确认 / 忽略 / 生成调整流水」。真实支付渠道三方核对等上线再另立版本。走星型 SPI：数据在 im-user 域，对账逻辑全放 im-user（`WalletReconcileService` + `WalletReconcileTask` 每天 03:00），经既有 `AdminWalletSpi` 追加 5 个方法透传给 im-admin，**沿用权限点 `system:wallet`、零新权限点**。
- **脚本文件**：`sql/versions/V1.0.23__wallet_reconcile.sql` + `U1.0.23__wallet_reconcile.sql`（页面应用/回滚）
- **★ 增加**：新表 2 张——`im_wallet_recon_run`（对账批次汇总，一轮一行，`uk_batch_no` 唯一键 + `idx_create_time`）、`im_wallet_recon_diff`（差异明细，`idx_run`/`idx_status`/`idx_user` 三普通索引；`diff_type` 四类 BALANCE_MISMATCH/SNAPSHOT_BREAK/RECHARGE_MISMATCH/NEGATIVE_BALANCE、`status` pending/confirmed/fixed/ignored）。均继承 AuditEntity 口径（有 create_time/update_time，无 deleted 列）。
- **★ 修改**：无（`im_wallet_transaction` / `im_user_wallet` 一个字不改，不动任何既有表、列、索引）
- **★ 清除**：无
- **是否并回全量脚本**：`im_schema.sql` ☑ DROP 块第 68–69 行（`im_wallet_recon_diff` / `im_wallet_recon_run`）+ 建表块第 1204 行（run）与第 1225 行（diff），与 V1.0.23 逐字一致；`im_data.sql` ☐ 无（不动种子、不加权限点）
- **需清的 Redis 键**：无（不涉及 RBAC/权限种子；对账开关 `wallet.reconcile-enabled` 走 `im_config` + `AdminConfigKey` 白名单，后台改配置由 `RuntimeConfigService` 即时写内存 `ImProperties.Wallet.reconcileEnabled`，不走 Redis 缓存）
- **回滚方式**：页面点 U1.0.23（守卫式 `DROP TABLE IF EXISTS` 两张新表；对账批次与差异明细即表内容，回滚即全部丢弃，动手前 `mysqldump`）。★ 仅回滚 SQL 不回退代码会留一个坏页面：后端对账端点会因表不存在报 BadSqlGrammar（→1007），回滚须同步退回不含对账功能的后端 jar
- **验证 SQL**：`SHOW TABLES LIKE 'im_wallet_recon%';` 期望 **2 行**；后台「资金管理 → 对账」点一次「立即对账」后 `SELECT batch_no, status, checked_users, diff_count FROM im_wallet_recon_run ORDER BY id DESC LIMIT 5;` 期望出现一行 `status=done`

> **★ 上线顺序：先应用 SQL（页面跑 V1.0.23），再重启新后端**。新实体 `WalletReconRun`/`WalletReconDiff` 已映射这两张表，若先重启会撞 `Unknown table`；对账开关默认关（`wallet.reconcile-enabled=false`），开着只影响是否每天自动跑一轮，手动「立即对账」按钮不受开关限制。本轮跨模块改动：im-common（`AdminWalletSpi` 追加 5 方法 + 3 个 DTO + `ImProperties.Wallet.reconcileEnabled` + `RedisKeys.WALLET_RECON_LOCK` + `ResultCode` 13030~13032）、im-user（2 实体 + 2 Mapper + `WalletReconcileService(Impl)` + `WalletReconcileTask` + `WalletAdminSpiImpl` 委托）、im-admin（`AdminConfigKey.WALLET_RECONCILE_ENABLED` + `RuntimeConfigService` 读写两分支 + `AdminWalletService` + `AdminWalletController` 4 端点）、im-admin-ui（api + `WalletView.vue` 加「对账」Tab）。因动了 im-common，需 `mvn -DskipTests install`（im-common/im-user/im-admin 均 EXIT=0）后重启；im-admin-ui 已 `npm run build`（EXIT=0）。

---

## 六、两类环境的执行方式

**全新库**（空库，两条命令搞定，顺序不能颠倒）：

```powershell
mysql -u root -p --default-character-set=utf8mb4 -e "source sql/im_schema.sql"
mysql -u root -p --default-character-set=utf8mb4 im_db -e "source sql/im_data.sql"
```

- 禁止用 `<` 重定向导入（Windows 下会走 GBK，中文种子全变乱码），**必须** `-e "source 文件"`。
- 第二个命令带库名 `im_db`，因为 `im_data.sql` 不建库；`im_schema.sql` 自带 `CREATE DATABASE`。

**存量库**（有业务数据）：

- **绝不**跑 `im_schema.sql`（开头有整套 `DROP TABLE IF EXISTS`）。
- 从 `sql/` 里挑**没跑过的增量脚本**按功能顺序执行；每个脚本执行前先 `SELECT` 确认目标列/表不存在，
  避免 `Duplicate column` 报错（多数脚本已写成幂等，但 `ALTER ... ADD COLUMN` 不幂等）。
- 脚本**末尾注释里那段 `-- DROP / -- DELETE / -- ALTER ... DROP COLUMN` 是回滚退路**，不是要执行的内容，
  别顺手把它去掉注释跑了。

---

## 七、改完 SQL 必须清的 Redis 键

| 动的是什么 | 要清的键 | 为什么 |
|---|---|---|
| `im_permission` / `im_role_permission` / `im_user_role` 的种子 | `im:auth:perm:{userId}`、`im:auth:role:{userId}`（`im:auth:perm:*`） | 权限缓存 TTL 30 分钟且**登录不刷新**，不清就会出现「库里加了权限、后台菜单还是不显示」的假 bug |
| `im_config` / `im_sensitive_word` 这类运行期配置 | 对应的配置缓存键（按 `RedisKeys` 里的前缀） | 配置读的是缓存快照 |
| `im_agreement` 正文/版本 | 无需清（清单每次实时查） | 但**版本号一变，老用户的待同意状态会由后端判定为需重签**，这是业务行为不是缓存问题 |

> **共享 Redis 实例上的纪律**：只 `DEL` 明确列出的那几个键，
> **禁止 `FLUSHDB` / `FLUSHALL`**——这台实例上还挂着别的项目的库，一把清掉会把别人打挂。

---

## 八、验证 SQL 常用片段

```sql
-- 看某张表的完整列定义（比看脚本可靠）
SELECT COLUMN_NAME, COLUMN_TYPE, IS_NULLABLE, COLUMN_DEFAULT, COLUMN_COMMENT
FROM information_schema.COLUMNS WHERE TABLE_SCHEMA='im_db' AND TABLE_NAME='im_message'
ORDER BY ORDINAL_POSITION;

-- 看索引
SELECT INDEX_NAME, COLUMN_NAME, NON_UNIQUE FROM information_schema.STATISTICS
WHERE TABLE_SCHEMA='im_db' AND TABLE_NAME='im_group';

-- 库与脚本对不上时，先列出所有表再和[基线 B]逐行比
SHOW TABLES;
```

---

## 九、提交前自查清单

改 SQL 的那一轮，四个勾都打完才算完成：

- [ ] 本台账**新增一条记录**并按[第二节](#二版本号规则)升好版本号，七栏填满（无也写「无」）；
- [ ] 增量脚本的变更**已并回** `im_schema.sql` / `im_data.sql`（并在「是否并回」栏写上行号），
      或者**明确写出为什么不并**；
- [ ] 需要清缓存的话，把要清的键写进记录，并在 [md/CHANGELOG.md](./CHANGELOG.md) 提醒执行的人（MySQL 的写操作由本人执行，见 [`CONTRIBUTING.md`](../CONTRIBUTING.md)）；
- [ ] [md/CHANGELOG.md](./CHANGELOG.md) 里有对应批次的描述（两份文档各司其职：CHANGELOG 讲「这一轮整体做了什么」，本文档讲「库结构怎么变」）。
