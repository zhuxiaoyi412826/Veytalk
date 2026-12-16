-- =====================================================================================
--  U1.0.17：回滚「im_live_novel_book 书表 + im_live_novel.book_id + 存量归组」
--           （配套 V1.0.17__novel_book.sql）
--
--  ★增加：前像备份表 `im_live_novel_book_bak_20261214`（书表全量）
--         + `im_live_novel_bookid_bak_20261214`（只存 id + book_id 两列）
--         （★ 这两张表只在回滚时存在，故意不并回 sql/im_schema.sql，先例见 im_user_ban_bak_20261026）
--  ★清除：列 `im_live_novel.book_id`、索引 `im_live_novel.idx_book`、表 `im_live_novel_book`
--  ★修改：无
--
--  回滚语义与风险：
--   1. **MySQL 的 DDL 隐式提交、不可回卷**。DROP COLUMN 一执行，章节与书的归属关系就没了，
--      所以动手前先把 book_id 落进前像备份表；真要恢复归属，用备份表 JOIN 回写即可（见文末注释）。
--   2. 回滚后书籍化功能（书城按书展示 / 章节网格 / 批量导入）整体失效，须同步退回不含
--      LiveNovelBook 实体与 /book/** 端点的后端 jar，否则查书表会撞 Table doesn't exist。
--   3. 存量归组产生的书（id 9000001~9999999）随书表一起 DROP；被归组的章节行退回 book_id=0
--      （因为列都没了），信息流重新平铺成「一章一卡片」——这正是回滚想要的效果。
--   4. 幂等：所有 DROP 均带 IF EXISTS / 守卫，重跑不报错。
-- =====================================================================================

-- -------------------------------------------------------------------------------------
-- 1. 前像备份：书表全量 + 章节归属两列。备份表用 CREATE ... AS SELECT，重跑时 IF NOT EXISTS
--    保证不覆盖第一次的真前像。
-- -------------------------------------------------------------------------------------
SET @has_src = (SELECT COUNT(*) FROM information_schema.TABLES
                WHERE TABLE_SCHEMA = DATABASE()
                  AND TABLE_NAME = 'im_live_novel_book');
SET @bak = CASE
    WHEN @has_src IS NULL THEN 'SELECT ''会话变量丢失，未备份不得往下 DROP'' FROM `im_u117_guard_conn_lost`'
    WHEN @has_src = 0 THEN 'SELECT ''im_live_novel_book 已不在，前像备份跳过'' AS msg'
    ELSE 'CREATE TABLE IF NOT EXISTS `im_live_novel_book_bak_20261214` AS SELECT * FROM `im_live_novel_book`' END;
PREPARE stmt FROM @bak;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @has_col = (SELECT COUNT(*) FROM information_schema.COLUMNS
                WHERE TABLE_SCHEMA = DATABASE()
                  AND TABLE_NAME = 'im_live_novel'
                  AND COLUMN_NAME = 'book_id');
SET @bak2 = CASE
    WHEN @has_col IS NULL THEN 'SELECT ''会话变量丢失，未备份不得往下 DROP'' FROM `im_u117_guard_conn_lost`'
    WHEN @has_col = 0 THEN 'SELECT ''im_live_novel.book_id 已不在，归属备份跳过'' AS msg'
    ELSE 'CREATE TABLE IF NOT EXISTS `im_live_novel_bookid_bak_20261214` AS SELECT `id`, `book_id` FROM `im_live_novel`' END;
PREPARE stmt FROM @bak2;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- -------------------------------------------------------------------------------------
-- 2. 去掉归属列（索引 idx_book 随列一起被 MySQL 自动删除，无需单独 DROP INDEX）。
-- -------------------------------------------------------------------------------------
SET @ddl_drop = CASE
    WHEN @has_col IS NULL THEN 'SELECT ''会话变量丢失，拒绝静默跳过'' FROM `im_u117_guard_conn_lost`'
    WHEN @has_col = 0 THEN 'SELECT ''im_live_novel.book_id 已不在，跳过'' AS msg'
    ELSE 'ALTER TABLE `im_live_novel` DROP COLUMN `book_id`' END;
PREPARE stmt FROM @ddl_drop;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- -------------------------------------------------------------------------------------
-- 3. 删除书表。
-- -------------------------------------------------------------------------------------
DROP TABLE IF EXISTS `im_live_novel_book`;

-- -------------------------------------------------------------------------------------
-- 4. 回滚后核对（纯只读）
--      SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE()
--        AND TABLE_NAME = 'im_live_novel' AND COLUMN_NAME = 'book_id';          -- 期望 0
--      SELECT COUNT(*) FROM information_schema.TABLES WHERE TABLE_SCHEMA = DATABASE()
--        AND TABLE_NAME = 'im_live_novel_book';                                -- 期望 0
--      SELECT COUNT(*) AS bak_books FROM `im_live_novel_book_bak_20261214`;     -- 回滚前的书数
--      SELECT COUNT(*) AS bak_rows FROM `im_live_novel_bookid_bak_20261214`;    -- 回滚前的章节归属行数
--
--    若要恢复归属（重新应用 V1.0.17 之后）：
--      -- UPDATE `im_live_novel` a JOIN `im_live_novel_bookid_bak_20261214` b ON b.id = a.id
--      --    SET a.book_id = b.book_id;
--      -- 书表本体从 im_live_novel_book_bak_20261214 回灌：
--      -- INSERT INTO im_live_novel_book SELECT * FROM im_live_novel_book_bak_20261214;
-- =====================================================================================
