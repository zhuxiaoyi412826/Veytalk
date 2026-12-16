-- =====================================================================================
--  U1.0.20：回滚「im_live_novel 的 sort 列」（配套 V1.0.20__novel_chapter_sort.sql）
--
--  ★增加：前像备份表 `im_novel_sort_bak_20261215`（只存 sort<>0 的行：id + sort；
--         ★ 这张表只在回滚时存在，故意不并回 sql/im_schema.sql）
--  ★清除：索引 `idx_book_sort`、列 `sort`，表：im_live_novel
--  ★修改：无
--
--  回滚语义与风险：
--   1. **MySQL 的 DDL 隐式提交、不可回卷**。DROP COLUMN 一执行章节自定义顺序就没了
--      （章节回到「按雪花 id 升序＝创建先后」），所以动手前先把 (id, sort) 落进前像
--      备份表；真要恢复顺序，按备份表回写即可。
--   2. 回滚后须同步退回不含 sort 字段的后端 jar（im-live 的 LiveNovel 实体与
--      listChapters/appendChapters/moveChapter 排序逻辑），否则小说板块查询会撞
--      Unknown column。
--   3. 幂等：所有步骤带 information_schema 守卫，重跑不报错；备份表 CREATE IF NOT
--      EXISTS + INSERT IGNORE，重跑时列已不存在、守卫直接跳过备份步骤，不覆盖真前像。
-- =====================================================================================

-- -------------------------------------------------------------------------------------
-- 0. 建前像备份表（先于一切 DROP；重跑不覆盖第一次的真前像）。
-- -------------------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `im_novel_sort_bak_20261215`
(
    `id`   BIGINT NOT NULL COMMENT 'im_live_novel.id',
    `sort` INT    NOT NULL COMMENT '回滚时刻的 sort 值',
    PRIMARY KEY (`id`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='U1.0.20 回滚前像：im_live_novel 的章节顺序';

-- -------------------------------------------------------------------------------------
-- 1. 备份（列已不在则跳过，不炸脚本）。
-- -------------------------------------------------------------------------------------
SET @has_col = (SELECT COUNT(*) FROM information_schema.COLUMNS
                WHERE TABLE_SCHEMA = DATABASE()
                  AND TABLE_NAME = 'im_live_novel'
                  AND COLUMN_NAME = 'sort');
SET @stmt = CASE
    WHEN @has_col IS NULL THEN 'SELECT ''会话变量丢失，未备份不得往下 DROP'' FROM `im_u120_guard_conn_lost`'
    WHEN @has_col = 0 THEN 'SELECT ''im_live_novel.sort 已不在，备份跳过'' AS msg'
    ELSE 'INSERT IGNORE INTO `im_novel_sort_bak_20261215` SELECT `id`, `sort` FROM `im_live_novel` WHERE `sort` <> 0'
    END;
PREPARE stmt FROM @stmt;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- -------------------------------------------------------------------------------------
-- 2. 守卫式 DROP INDEX（先于 DROP COLUMN；MySQL 删列时也会连带删只含该列的索引，
--    但显式先删保持步骤可读、重跑不炸）。
-- -------------------------------------------------------------------------------------
SET @has_idx = (SELECT COUNT(*) FROM information_schema.STATISTICS
                WHERE TABLE_SCHEMA = DATABASE()
                  AND TABLE_NAME = 'im_live_novel'
                  AND INDEX_NAME = 'idx_book_sort');
SET @drop = CASE
    WHEN @has_idx IS NULL THEN 'SELECT ''会话变量丢失，不得往下 DROP'' FROM `im_u120_guard_conn_lost`'
    WHEN @has_idx = 0 THEN 'SELECT ''im_live_novel.idx_book_sort 已不在，DROP 跳过'' AS msg'
    ELSE 'ALTER TABLE `im_live_novel` DROP INDEX `idx_book_sort`'
    END;
PREPARE stmt FROM @drop;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- -------------------------------------------------------------------------------------
-- 3. 守卫式 DROP COLUMN（复用步骤 1 的 @has_col；会话变量丢失则指向不存在表响亮报错）。
-- -------------------------------------------------------------------------------------
SET @drop = CASE
    WHEN @has_col IS NULL THEN 'SELECT ''会话变量丢失，不得往下 DROP'' FROM `im_u120_guard_conn_lost`'
    WHEN @has_col = 0 THEN 'SELECT ''im_live_novel.sort 已不在，DROP 跳过'' AS msg'
    ELSE 'ALTER TABLE `im_live_novel` DROP COLUMN `sort`'
    END;
PREPARE stmt FROM @drop;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 4. 验证（应回：列 0 / 索引 0 / 备份表有行） ------------------------------------------
-- SELECT COUNT(*) FROM information_schema.COLUMNS
--  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'im_live_novel' AND COLUMN_NAME = 'sort';
-- SELECT COUNT(*) FROM `im_novel_sort_bak_20261215`;
