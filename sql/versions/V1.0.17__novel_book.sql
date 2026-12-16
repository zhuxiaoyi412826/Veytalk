-- =====================================================================================
--  V1.0.17：小说书籍化——新增 im_live_novel_book 书表 + im_live_novel.book_id 归属列
--           + 一次性把存量「一章一行」的散章按书名前缀归组成书
--
--  ★增加：表 `im_live_novel_book`（书：封面/分类/摘要/章节数/字数，独立于章节行）；
--         列 `im_live_novel.book_id` BIGINT NOT NULL DEFAULT 0（0=单篇，非 0 归属某书）；
--         索引 `im_live_novel.idx_book(book_id)`
--  ★修改：无（不改任何既有列定义）
--  ★清除：无
--
--  口径与配套：
--   · 背景：导入的 TXT 原先被切成 N 篇、前端逐章串行 POST /api/live/novel（该端点
--     @RateLimit 10/60s），超过约 8~10 章即触发限流；且每章一条 im_live_novel 行，
--     信息流平铺成 N 张卡片没有「书」的概念。本版引入书表 + 批量导入端点（见后端
--     LiveNovelBookService / LiveNovelController 的 /book/**）一并解决。
--   · book_id=0 表示单篇（手写单章或未被归组的存量），在书城作为「单章书」展示。
--   · 存量归组采用保守启发式：仅当同一 uploader_id 下、标题首段（SUBSTRING_INDEX(title,' ',1)）
--     相同的行 >=2 条时才成书；单条或标题不含空格的行保持 book_id=0，避免误分组。
--     迁移生成的书 id 落在 9000001~9999999 保留段（应用插入走雪花 ID，量级 ~1e18，不会撞）。
--   · 章节顺序不新增 sort 列：雪花 ID 单调递增，按 id ASC 即导入顺序。
--   · 内容结构与 sql/im_schema.sql 的 im_live_novel_book 建表块 + im_live_novel 的 book_id 列
--     逐字一致；全新库跑那两份全量脚本即可，不需要本脚本。本脚本给存量库用。
--   · 回滚：U1.0.17__novel_book.sql（先落前像备份表，再 DROP COLUMN book_id，再 DROP 书表）。
--   · 不需要清任何 Redis 键：不涉及 RBAC/权限（复用既有 system:novel:manage），纯业务表变更。
--   · 幂等写法（口径见 md/开发/SQL版本管理.md：information_schema 守卫 + 条件归组）：
--     归组的 INSERT...SELECT 与 UPDATE 都带 book_id=0 前置条件，重跑时存量行已挂书不会再进组，
--     天然幂等；守卫用的 SET @var + PREPARE 依赖「同一连接连续执行」，会话变量丢失时显式炸出。
-- =====================================================================================

-- -------------------------------------------------------------------------------------
-- 1. 书表：一行一本书，章节行靠 im_live_novel.book_id 归属。
--    列口径与 im_live_novel 同源（title/category/summary/cover 同宽同缺省）。
-- -------------------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `im_live_novel_book`
(
    `id`            BIGINT        NOT NULL COMMENT '书籍 ID',
    `uploader_id`   BIGINT        NOT NULL COMMENT '作者用户 ID',
    `title`         VARCHAR(60)   NOT NULL COMMENT '书名（与章节标题同长，保证卡片一行放得下）',
    `category`      VARCHAR(32)   NOT NULL DEFAULT '综合' COMMENT '分类（小说板块二级分类标签），缺省 综合',
    `summary`       VARCHAR(255)           DEFAULT NULL COMMENT '书籍摘要，空则取首章摘要',
    `cover_file_id` BIGINT                 DEFAULT NULL COMMENT '封面图文件 ID（im_file.id，bizType=novel_cover），可空',
    `cover_url`     VARCHAR(1024)          DEFAULT NULL COMMENT '封面图受控访问地址，可空（前端退化为占位图）',
    `chapter_count` INT           NOT NULL DEFAULT 0 COMMENT '章节数（追加/删除章节时回写）',
    `word_count`    INT           NOT NULL DEFAULT 0 COMMENT '全书字数（各章 word_count 之和，回写）',
    `status`        TINYINT       NOT NULL DEFAULT 1 COMMENT '状态：1 正常 2 已下架',
    `create_time`   DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `update_time`   DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    `deleted`       TINYINT       NOT NULL DEFAULT 0 COMMENT '逻辑删除：0 未删除 1 已删除',
    PRIMARY KEY (`id`),
    KEY `idx_status_create` (`status`, `create_time`),
    KEY `idx_uploader_create` (`uploader_id`, `create_time`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='直播页小说板块的书籍（一章一行的 im_live_novel 靠 book_id 归到书）';

-- -------------------------------------------------------------------------------------
-- 2. im_live_novel 补 book_id 归属列（放在 uploader_id 之后）。0=单篇。
-- -------------------------------------------------------------------------------------
SET @col_book = (SELECT COUNT(*) FROM information_schema.COLUMNS
                 WHERE TABLE_SCHEMA = DATABASE()
                   AND TABLE_NAME = 'im_live_novel'
                   AND COLUMN_NAME = 'book_id');
SET @ddl_book = CASE
    WHEN @col_book IS NULL THEN 'SELECT ''会话变量丢失，拒绝静默跳过'' FROM `im_v117_guard_conn_lost`'
    WHEN @col_book = 0 THEN 'ALTER TABLE `im_live_novel` ADD COLUMN `book_id` BIGINT NOT NULL DEFAULT 0 COMMENT ''所属书籍 ID：0 单篇'' AFTER `uploader_id`'
    ELSE 'SELECT ''im_live_novel.book_id 已存在，跳过'' AS msg' END;
PREPARE stmt FROM @ddl_book;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- -------------------------------------------------------------------------------------
-- 3. 归属列索引：按书取章节列表（book_id=?）是书城点进一本书的主查询，没索引会全表扫。
-- -------------------------------------------------------------------------------------
SET @idx_book = (SELECT COUNT(*) FROM information_schema.STATISTICS
                 WHERE TABLE_SCHEMA = DATABASE()
                   AND TABLE_NAME = 'im_live_novel'
                   AND INDEX_NAME = 'idx_book');
SET @ddl_idx = CASE
    WHEN @idx_book IS NULL THEN 'SELECT ''会话变量丢失，拒绝静默跳过'' FROM `im_v117_guard_conn_lost`'
    WHEN @idx_book = 0 THEN 'ALTER TABLE `im_live_novel` ADD INDEX `idx_book` (`book_id`)'
    ELSE 'SELECT ''im_live_novel.idx_book 已存在，跳过'' AS msg' END;
PREPARE stmt FROM @ddl_idx;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- -------------------------------------------------------------------------------------
-- 4. 存量散章归组成书（保守启发式，仅同作者同标题首段 >=2 行才成书）。
--    迁移书 id 取 9000001 起的保留段（ROW_NUMBER 递增），与应用雪花 ID 不撞。
--    重跑幂等：归组后存量行 book_id 已非 0，WHERE book_id=0 不会再选中它们。
-- -------------------------------------------------------------------------------------
INSERT INTO `im_live_novel_book`
    (`id`, `uploader_id`, `title`, `category`, `summary`, `cover_file_id`, `cover_url`,
     `chapter_count`, `word_count`, `status`, `create_time`, `update_time`, `deleted`)
SELECT 9000000 + ROW_NUMBER() OVER (ORDER BY g.uploader_id, g.prefix),
       g.uploader_id, g.prefix, g.category, g.summary, g.cover_file_id, g.cover_url,
       g.cnt, g.words, 1, g.first_time, g.first_time, 0
FROM (
    SELECT `uploader_id`,
           SUBSTRING_INDEX(`title`, ' ', 1)      AS prefix,
           COUNT(*)                              AS cnt,
           COALESCE(SUM(`word_count`), 0)        AS words,
           MIN(`category`)                       AS category,
           MIN(`summary`)                        AS summary,
           MIN(`cover_file_id`)                  AS cover_file_id,
           MIN(`cover_url`)                      AS cover_url,
           MIN(`create_time`)                    AS first_time
    FROM `im_live_novel`
    WHERE `deleted` = 0
      AND `book_id` = 0
      AND `title` LIKE '% %'
      AND TRIM(SUBSTRING_INDEX(`title`, ' ', 1)) <> ''
    GROUP BY `uploader_id`, SUBSTRING_INDEX(`title`, ' ', 1)
    HAVING COUNT(*) >= 2
) g;

-- 把归组命中的存量章节挂到刚建的书上（按 作者 + 标题首段 关联，且只认迁移保留段的书 id）
UPDATE `im_live_novel` n
    JOIN `im_live_novel_book` b
    ON b.`uploader_id` = n.`uploader_id`
       AND b.`title` = SUBSTRING_INDEX(n.`title`, ' ', 1)
       AND b.`id` > 9000000 AND b.`id` < 10000000
SET n.`book_id` = b.`id`
WHERE n.`deleted` = 0
  AND n.`book_id` = 0
  AND n.`title` LIKE '% %';

-- -------------------------------------------------------------------------------------
-- 5. 跑完怎么核对（纯只读；走页面应用时语句结果会被丢弃，故留注释不进语句列表）
--
--    5.1 书表与归属列到位
--      SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE()
--        AND TABLE_NAME = 'im_live_novel' AND COLUMN_NAME = 'book_id';          -- 期望 1
--      SELECT COUNT(*) FROM information_schema.TABLES WHERE TABLE_SCHEMA = DATABASE()
--        AND TABLE_NAME = 'im_live_novel_book';                                -- 期望 1
--
--    5.2 存量归组结果：每本书的章节数
--      SELECT b.id, b.title, b.chapter_count, COUNT(n.id) AS real_chapters
--      FROM im_live_novel_book b LEFT JOIN im_live_novel n ON n.book_id = b.id AND n.deleted = 0
--      GROUP BY b.id, b.title, b.chapter_count;                                -- 两列应相等
--
--    5.3 仍有单篇（book_id=0）的行数：手写单章与未归组存量
--      SELECT COUNT(*) FROM im_live_novel WHERE deleted = 0 AND book_id = 0;
-- =====================================================================================
