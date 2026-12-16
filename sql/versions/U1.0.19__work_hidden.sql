-- =====================================================================================
--  U1.0.19：回滚「六张作品表的 hidden 列」（配套 V1.0.19__work_hidden.sql）
--
--  ★增加：前像备份表 `im_work_hidden_bak_20261214`（只存 hidden=1 的行：
--         table_name + row_id + hidden；★ 这张表只在回滚时存在，故意不并回 sql/im_schema.sql）
--  ★清除：列 `hidden`，共 6 张表：im_live_video / im_live_image / im_live_music /
--         im_live_novel / im_live_novel_book / im_article
--  ★修改：无
--
--  回滚语义与风险：
--   1. **MySQL 的 DDL 隐式提交、不可回卷**。DROP COLUMN 一执行隐藏标记就没了，所以动手前
--      先把各表 hidden=1 的行 ID 落进前像备份表；真要恢复隐藏，用备份表按 table_name
--      过滤后回写即可（hidden=0 的行占绝大多数，不备份）。
--   2. 回滚后须同步退回不含 hidden 字段的后端 jar（im-live 各实体/VO 与分页闸门），
--      否则作品板块查询会撞 Unknown column。
--   3. 幂等：所有步骤带 information_schema 守卫，重跑不报错；备份表 CREATE IF NOT EXISTS
--      + INSERT IGNORE 语义靠「表刚建时为空 + 每表只 INSERT 一次」保证重跑不翻倍
--      （重跑时列已不存在，守卫直接跳过备份步骤）。
-- =====================================================================================

-- -------------------------------------------------------------------------------------
-- 0. 建前像备份表（先于一切 DROP；重跑不覆盖第一次的真前像）。
-- -------------------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `im_work_hidden_bak_20261214`
(
    `table_name` VARCHAR(64) NOT NULL COMMENT '来源表名',
    `row_id`     BIGINT      NOT NULL COMMENT '来源行 ID',
    `hidden`     TINYINT     NOT NULL COMMENT '回滚时刻的 hidden 值（恒为 1）',
    PRIMARY KEY (`table_name`, `row_id`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='U1.0.19 回滚前像：各作品表 hidden=1 的行';

-- -------------------------------------------------------------------------------------
-- 1/6 im_live_video：备份 + 守卫式 DROP。列已不在则两步都跳过，不炸脚本。
-- -------------------------------------------------------------------------------------
SET @has_col = (SELECT COUNT(*) FROM information_schema.COLUMNS
                WHERE TABLE_SCHEMA = DATABASE()
                  AND TABLE_NAME = 'im_live_video'
                  AND COLUMN_NAME = 'hidden');
SET @stmt = CASE
    WHEN @has_col IS NULL THEN 'SELECT ''会话变量丢失，未备份不得往下 DROP'' FROM `im_u119_guard_conn_lost`'
    WHEN @has_col = 0 THEN 'SELECT ''im_live_video.hidden 已不在，备份跳过'' AS msg'
    ELSE 'INSERT IGNORE INTO `im_work_hidden_bak_20261214` SELECT ''im_live_video``, `id`, `hidden` FROM `im_live_video` WHERE `hidden` = 1'
    END;
PREPARE stmt FROM @stmt;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
SET @drop = CASE
    WHEN @has_col IS NULL THEN 'SELECT ''会话变量丢失，不得往下 DROP'' FROM `im_u119_guard_conn_lost`'
    WHEN @has_col = 0 THEN 'SELECT ''im_live_video.hidden 已不在，DROP 跳过'' AS msg'
    ELSE 'ALTER TABLE `im_live_video` DROP COLUMN `hidden`'
    END;
PREPARE stmt FROM @drop;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- -------------------------------------------------------------------------------------
-- 2/6 im_live_image
-- -------------------------------------------------------------------------------------
SET @has_col = (SELECT COUNT(*) FROM information_schema.COLUMNS
                WHERE TABLE_SCHEMA = DATABASE()
                  AND TABLE_NAME = 'im_live_image'
                  AND COLUMN_NAME = 'hidden');
SET @stmt = CASE
    WHEN @has_col IS NULL THEN 'SELECT ''会话变量丢失，未备份不得往下 DROP'' FROM `im_u119_guard_conn_lost`'
    WHEN @has_col = 0 THEN 'SELECT ''im_live_image.hidden 已不在，备份跳过'' AS msg'
    ELSE 'INSERT IGNORE INTO `im_work_hidden_bak_20261214` SELECT ''im_live_image``, `id`, `hidden` FROM `im_live_image` WHERE `hidden` = 1'
    END;
PREPARE stmt FROM @stmt;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
SET @drop = CASE
    WHEN @has_col IS NULL THEN 'SELECT ''会话变量丢失，不得往下 DROP'' FROM `im_u119_guard_conn_lost`'
    WHEN @has_col = 0 THEN 'SELECT ''im_live_image.hidden 已不在，DROP 跳过'' AS msg'
    ELSE 'ALTER TABLE `im_live_image` DROP COLUMN `hidden`'
    END;
PREPARE stmt FROM @drop;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- -------------------------------------------------------------------------------------
-- 3/6 im_live_music
-- -------------------------------------------------------------------------------------
SET @has_col = (SELECT COUNT(*) FROM information_schema.COLUMNS
                WHERE TABLE_SCHEMA = DATABASE()
                  AND TABLE_NAME = 'im_live_music'
                  AND COLUMN_NAME = 'hidden');
SET @stmt = CASE
    WHEN @has_col IS NULL THEN 'SELECT ''会话变量丢失，未备份不得往下 DROP'' FROM `im_u119_guard_conn_lost`'
    WHEN @has_col = 0 THEN 'SELECT ''im_live_music.hidden 已不在，备份跳过'' AS msg'
    ELSE 'INSERT IGNORE INTO `im_work_hidden_bak_20261214` SELECT ''im_live_music``, `id`, `hidden` FROM `im_live_music` WHERE `hidden` = 1'
    END;
PREPARE stmt FROM @stmt;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
SET @drop = CASE
    WHEN @has_col IS NULL THEN 'SELECT ''会话变量丢失，不得往下 DROP'' FROM `im_u119_guard_conn_lost`'
    WHEN @has_col = 0 THEN 'SELECT ''im_live_music.hidden 已不在，DROP 跳过'' AS msg'
    ELSE 'ALTER TABLE `im_live_music` DROP COLUMN `hidden`'
    END;
PREPARE stmt FROM @drop;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- -------------------------------------------------------------------------------------
-- 4/6 im_live_novel
-- -------------------------------------------------------------------------------------
SET @has_col = (SELECT COUNT(*) FROM information_schema.COLUMNS
                WHERE TABLE_SCHEMA = DATABASE()
                  AND TABLE_NAME = 'im_live_novel'
                  AND COLUMN_NAME = 'hidden');
SET @stmt = CASE
    WHEN @has_col IS NULL THEN 'SELECT ''会话变量丢失，未备份不得往下 DROP'' FROM `im_u119_guard_conn_lost`'
    WHEN @has_col = 0 THEN 'SELECT ''im_live_novel.hidden 已不在，备份跳过'' AS msg'
    ELSE 'INSERT IGNORE INTO `im_work_hidden_bak_20261214` SELECT ''im_live_novel``, `id`, `hidden` FROM `im_live_novel` WHERE `hidden` = 1'
    END;
PREPARE stmt FROM @stmt;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
SET @drop = CASE
    WHEN @has_col IS NULL THEN 'SELECT ''会话变量丢失，不得往下 DROP'' FROM `im_u119_guard_conn_lost`'
    WHEN @has_col = 0 THEN 'SELECT ''im_live_novel.hidden 已不在，DROP 跳过'' AS msg'
    ELSE 'ALTER TABLE `im_live_novel` DROP COLUMN `hidden`'
    END;
PREPARE stmt FROM @drop;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- -------------------------------------------------------------------------------------
-- 5/6 im_live_novel_book
-- -------------------------------------------------------------------------------------
SET @has_col = (SELECT COUNT(*) FROM information_schema.COLUMNS
                WHERE TABLE_SCHEMA = DATABASE()
                  AND TABLE_NAME = 'im_live_novel_book'
                  AND COLUMN_NAME = 'hidden');
SET @stmt = CASE
    WHEN @has_col IS NULL THEN 'SELECT ''会话变量丢失，未备份不得往下 DROP'' FROM `im_u119_guard_conn_lost`'
    WHEN @has_col = 0 THEN 'SELECT ''im_live_novel_book.hidden 已不在，备份跳过'' AS msg'
    ELSE 'INSERT IGNORE INTO `im_work_hidden_bak_20261214` SELECT ''im_live_novel_book``, `id`, `hidden` FROM `im_live_novel_book` WHERE `hidden` = 1'
    END;
PREPARE stmt FROM @stmt;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
SET @drop = CASE
    WHEN @has_col IS NULL THEN 'SELECT ''会话变量丢失，不得往下 DROP'' FROM `im_u119_guard_conn_lost`'
    WHEN @has_col = 0 THEN 'SELECT ''im_live_novel_book.hidden 已不在，DROP 跳过'' AS msg'
    ELSE 'ALTER TABLE `im_live_novel_book` DROP COLUMN `hidden`'
    END;
PREPARE stmt FROM @drop;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- -------------------------------------------------------------------------------------
-- 6/6 im_article
-- -------------------------------------------------------------------------------------
SET @has_col = (SELECT COUNT(*) FROM information_schema.COLUMNS
                WHERE TABLE_SCHEMA = DATABASE()
                  AND TABLE_NAME = 'im_article'
                  AND COLUMN_NAME = 'hidden');
SET @stmt = CASE
    WHEN @has_col IS NULL THEN 'SELECT ''会话变量丢失，未备份不得往下 DROP'' FROM `im_u119_guard_conn_lost`'
    WHEN @has_col = 0 THEN 'SELECT ''im_article.hidden 已不在，备份跳过'' AS msg'
    ELSE 'INSERT IGNORE INTO `im_work_hidden_bak_20261214` SELECT ''im_article``, `id`, `hidden` FROM `im_article` WHERE `hidden` = 1'
    END;
PREPARE stmt FROM @stmt;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
SET @drop = CASE
    WHEN @has_col IS NULL THEN 'SELECT ''会话变量丢失，不得往下 DROP'' FROM `im_u119_guard_conn_lost`'
    WHEN @has_col = 0 THEN 'SELECT ''im_article.hidden 已不在，DROP 跳过'' AS msg'
    ELSE 'ALTER TABLE `im_article` DROP COLUMN `hidden`'
    END;
PREPARE stmt FROM @drop;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
