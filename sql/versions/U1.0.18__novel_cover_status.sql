-- =====================================================================================
--  U1.0.18：回滚「im_live_novel_book.cover_status 列」（配套 V1.0.18__novel_cover_status.sql）
--
--  ★增加：前像备份表 `im_live_novel_book_coverstatus_bak_20261214`（只存 id + cover_status）
--         （★ 这张表只在回滚时存在，故意不并回 sql/im_schema.sql）
--  ★清除：列 `im_live_novel_book.cover_status`
--  ★修改：无
--
--  回滚语义与风险：
--   1. **MySQL 的 DDL 隐式提交、不可回卷**。DROP COLUMN 一执行合规标记就没了，所以动手前
--      先把 id + cover_status 落进前像备份表；真要恢复标记，用备份表 JOIN 回写即可。
--   2. 回滚后须同步退回不含 coverStatus 字段的后端 jar（im-common 的 AdminNovelBookDTO /
--      AdminNovelBookUpdateDTO + im-live 实体），否则后台编辑书籍会撞 Unknown column。
--   3. 幂等：所有步骤带 information_schema 守卫，重跑不报错。
-- =====================================================================================

-- -------------------------------------------------------------------------------------
-- 1. 前像备份：只选当前已存在的列。CREATE ... IF NOT EXISTS 保证重跑不覆盖第一次的真前像。
-- -------------------------------------------------------------------------------------
SET @has_col = (SELECT COUNT(*) FROM information_schema.COLUMNS
                WHERE TABLE_SCHEMA = DATABASE()
                  AND TABLE_NAME = 'im_live_novel_book'
                  AND COLUMN_NAME = 'cover_status');
SET @bak = CASE
    WHEN @has_col IS NULL THEN 'SELECT ''会话变量丢失，未备份不得往下 DROP'' FROM `im_u118_guard_conn_lost`'
    WHEN @has_col = 0 THEN 'SELECT ''cover_status 已不在，前像备份跳过'' AS msg'
    ELSE 'CREATE TABLE IF NOT EXISTS `im_live_novel_book_coverstatus_bak_20261214` AS SELECT `id`, `cover_status` FROM `im_live_novel_book`'
    END;
PREPARE stmt FROM @bak;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- -------------------------------------------------------------------------------------
-- 2. 守卫式 DROP COLUMN：列已不在则跳过，不炸脚本。
-- -------------------------------------------------------------------------------------
SET @has_col2 = (SELECT COUNT(*) FROM information_schema.COLUMNS
                 WHERE TABLE_SCHEMA = DATABASE()
                   AND TABLE_NAME = 'im_live_novel_book'
                   AND COLUMN_NAME = 'cover_status');
SET @drop = CASE
    WHEN @has_col2 IS NULL THEN 'SELECT ''会话变量丢失，不得往下 DROP'' FROM `im_u118_guard_conn_lost2`'
    WHEN @has_col2 = 0 THEN 'SELECT ''cover_status 已不在，跳过'' AS msg'
    ELSE 'ALTER TABLE `im_live_novel_book` DROP COLUMN `cover_status`'
    END;
PREPARE stmt FROM @drop;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
