-- =====================================================================================
--  V1.0.20：im_live_novel 新增 sort 列（书内章节自定义顺序）
--
--  ★增加：列 `sort` INT NOT NULL DEFAULT 0（AFTER book_id）＋ 索引 `idx_book_sort`
--         (`book_id`, `sort`)，表：im_live_novel
--  ★修改：存量行回填 sort（UPDATE，全表按 book_id 分区、id 升序编 10/20/30…，
--         只碰 sort=0 的行，重跑幂等）
--  ★清除：无
--
--  口径与配套：
--   · 背景：章节顺序此前只按雪花 id 升序＝创建先后，「发布章节」永远落书尾，无法在
--     指定位置插入章节。加 sort 后应用侧排序改为 ORDER BY sort, id（sort 相同回退
--     id 序，兼容任何未回填的行）。
--   · 回填步长 10 留空隙：中间插入取两邻中点即可，不动其余行；空隙耗尽由应用侧在
--     事务内重排该书 sort（renumber），不需要再跑 SQL。
--   · book_id=0 的单篇也一并回填（同区单篇之间按 id 序），保持「sort=0 即未回填」
--     这一守卫语义纯净，重跑时 WHERE sort=0 命中 0 行自动跳过。
--   · 内容结构与 sql/im_schema.sql 建表块逐字一致；全新库跑全量脚本即可，不需要
--     本脚本。本脚本给存量库用。
--   · 回滚：U1.0.20__novel_chapter_sort.sql（先落 (id, sort) 前像备份表，再守卫式
--     DROP INDEX / DROP COLUMN）。
--   · 不需要清任何 Redis 键：不涉及 RBAC/权限/配置，纯业务表变更。
--   · 幂等写法（口径见 md/SQL变更文档.md）：information_schema 守卫 + PREPARE，重跑自动跳过。
-- =====================================================================================

-- 1. 守卫式 ADD COLUMN ----------------------------------------------------------------
SET @has_col = (SELECT COUNT(*) FROM information_schema.COLUMNS
                WHERE TABLE_SCHEMA = DATABASE()
                  AND TABLE_NAME = 'im_live_novel'
                  AND COLUMN_NAME = 'sort');
SET @ddl = CASE
    WHEN @has_col IS NULL THEN 'SELECT ''会话变量丢失，不得往下执行'' FROM `im_v120_guard_conn_lost`'
    WHEN @has_col = 1 THEN 'SELECT ''im_live_novel.sort 已存在，跳过'' AS msg'
    ELSE 'ALTER TABLE `im_live_novel` ADD COLUMN `sort` INT NOT NULL DEFAULT 0 COMMENT ''书内显示顺序（步长 10 留空隙，中间插入取中点；0 仅作未回填兜底，排序回退 id 序）'' AFTER `book_id`'
    END;
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 2. 存量回填：每本书内按 id 序编 10/20/30…（单条 UPDATE，重跑命中 0 行） --------------
UPDATE `im_live_novel` n
JOIN (SELECT `id`, ROW_NUMBER() OVER (PARTITION BY `book_id` ORDER BY `id`) * 10 AS sn
      FROM `im_live_novel`) t ON t.`id` = n.`id`
SET n.`sort` = t.sn
WHERE n.`sort` = 0;

-- 3. 守卫式 ADD INDEX（章节列表按 book_id 过滤后 ORDER BY sort，替代原 idx_book 的排序面） --
SET @has_idx = (SELECT COUNT(*) FROM information_schema.STATISTICS
                WHERE TABLE_SCHEMA = DATABASE()
                  AND TABLE_NAME = 'im_live_novel'
                  AND INDEX_NAME = 'idx_book_sort');
SET @ddl = CASE
    WHEN @has_idx IS NULL THEN 'SELECT ''会话变量丢失，不得往下执行'' FROM `im_v120_guard_conn_lost`'
    WHEN @has_idx >= 1 THEN 'SELECT ''im_live_novel.idx_book_sort 已存在，跳过'' AS msg'
    ELSE 'ALTER TABLE `im_live_novel` ADD INDEX `idx_book_sort` (`book_id`, `sort`)'
    END;
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 4. 验证（应回：列存在 / 索引存在 / sort=0 残留 0 行） --------------------------------
-- SELECT COUNT(*) FROM information_schema.COLUMNS
--  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'im_live_novel' AND COLUMN_NAME = 'sort';
-- SELECT COUNT(*) FROM information_schema.STATISTICS
--  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'im_live_novel' AND INDEX_NAME = 'idx_book_sort';
-- SELECT COUNT(*) FROM `im_live_novel` WHERE `sort` = 0;
