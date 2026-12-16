-- =====================================================================================
--  U1.0.21：回滚 V1.0.21（互动四表 + 六表 like_count + 小说创作扩展三列）
--
--  ★清除：DROP TABLE im_work_favorite / im_work_like / im_work_comment / im_work_history
--         （四表都是 V1.0.21 新建的，表内容即互动数据本身，回滚即全部丢弃——动手前务必
--           mysqldump 这四张表）
--         DROP COLUMN like_count × 6 张表；DROP COLUMN volume / author_note / publish_at
--  ★增加：无
--  ★修改：无
--
--  说明：
--   · DROP TABLE 用 IF EXISTS 天然幂等；DROP COLUMN 走 information_schema 守卫 + PREPARE，
--     重跑/半程失败后补跑都安全。
--   · 会话变量丢失防护与 V 脚本同口径（指向不存在表响亮报错）。
--   · 不需要清任何 Redis 键。
-- =====================================================================================

-- 1/4 删四张互动表（先删依赖关系最深的没有意义，四表互相独立，顺序随意） --------------------------------
DROP TABLE IF EXISTS `im_work_comment`;
DROP TABLE IF EXISTS `im_work_favorite`;
DROP TABLE IF EXISTS `im_work_like`;
DROP TABLE IF EXISTS `im_work_history`;

-- 2/4 六张作品/书表删 like_count ----------------------------------------------------------------
-- 2.1 im_live_video
SET @has_col = (SELECT COUNT(*) FROM information_schema.COLUMNS
                WHERE TABLE_SCHEMA = DATABASE()
                  AND TABLE_NAME = 'im_live_video'
                  AND COLUMN_NAME = 'like_count');
SET @ddl = CASE
    WHEN @has_col IS NULL THEN 'SELECT ''会话变量丢失，不得往下执行'' FROM `im_u121_guard_conn_lost`'
    WHEN @has_col = 0 THEN 'SELECT ''im_live_video.like_count 不存在，跳过'' AS msg'
    ELSE 'ALTER TABLE `im_live_video` DROP COLUMN `like_count`'
    END;
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 2.2 im_live_image
SET @has_col = (SELECT COUNT(*) FROM information_schema.COLUMNS
                WHERE TABLE_SCHEMA = DATABASE()
                  AND TABLE_NAME = 'im_live_image'
                  AND COLUMN_NAME = 'like_count');
SET @ddl = CASE
    WHEN @has_col IS NULL THEN 'SELECT ''会话变量丢失，不得往下执行'' FROM `im_u121_guard_conn_lost`'
    WHEN @has_col = 0 THEN 'SELECT ''im_live_image.like_count 不存在，跳过'' AS msg'
    ELSE 'ALTER TABLE `im_live_image` DROP COLUMN `like_count`'
    END;
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 2.3 im_live_music
SET @has_col = (SELECT COUNT(*) FROM information_schema.COLUMNS
                WHERE TABLE_SCHEMA = DATABASE()
                  AND TABLE_NAME = 'im_live_music'
                  AND COLUMN_NAME = 'like_count');
SET @ddl = CASE
    WHEN @has_col IS NULL THEN 'SELECT ''会话变量丢失，不得往下执行'' FROM `im_u121_guard_conn_lost`'
    WHEN @has_col = 0 THEN 'SELECT ''im_live_music.like_count 不存在，跳过'' AS msg'
    ELSE 'ALTER TABLE `im_live_music` DROP COLUMN `like_count`'
    END;
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 2.4 im_live_novel（like_count / volume / author_note / publish_at 四列一并回卷）
SET @has_col = (SELECT COUNT(*) FROM information_schema.COLUMNS
                WHERE TABLE_SCHEMA = DATABASE()
                  AND TABLE_NAME = 'im_live_novel'
                  AND COLUMN_NAME = 'like_count');
SET @ddl = CASE
    WHEN @has_col IS NULL THEN 'SELECT ''会话变量丢失，不得往下执行'' FROM `im_u121_guard_conn_lost`'
    WHEN @has_col = 0 THEN 'SELECT ''im_live_novel.like_count 不存在，跳过'' AS msg'
    ELSE 'ALTER TABLE `im_live_novel` DROP COLUMN `like_count`'
    END;
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @has_col = (SELECT COUNT(*) FROM information_schema.COLUMNS
                WHERE TABLE_SCHEMA = DATABASE()
                  AND TABLE_NAME = 'im_live_novel'
                  AND COLUMN_NAME = 'volume');
SET @ddl = CASE
    WHEN @has_col IS NULL THEN 'SELECT ''会话变量丢失，不得往下执行'' FROM `im_u121_guard_conn_lost`'
    WHEN @has_col = 0 THEN 'SELECT ''im_live_novel.volume 不存在，跳过'' AS msg'
    ELSE 'ALTER TABLE `im_live_novel` DROP COLUMN `volume`'
    END;
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @has_col = (SELECT COUNT(*) FROM information_schema.COLUMNS
                WHERE TABLE_SCHEMA = DATABASE()
                  AND TABLE_NAME = 'im_live_novel'
                  AND COLUMN_NAME = 'author_note');
SET @ddl = CASE
    WHEN @has_col IS NULL THEN 'SELECT ''会话变量丢失，不得往下执行'' FROM `im_u121_guard_conn_lost`'
    WHEN @has_col = 0 THEN 'SELECT ''im_live_novel.author_note 不存在，跳过'' AS msg'
    ELSE 'ALTER TABLE `im_live_novel` DROP COLUMN `author_note`'
    END;
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @has_col = (SELECT COUNT(*) FROM information_schema.COLUMNS
                WHERE TABLE_SCHEMA = DATABASE()
                  AND TABLE_NAME = 'im_live_novel'
                  AND COLUMN_NAME = 'publish_at');
SET @ddl = CASE
    WHEN @has_col IS NULL THEN 'SELECT ''会话变量丢失，不得往下执行'' FROM `im_u121_guard_conn_lost`'
    WHEN @has_col = 0 THEN 'SELECT ''im_live_novel.publish_at 不存在，跳过'' AS msg'
    ELSE 'ALTER TABLE `im_live_novel` DROP COLUMN `publish_at`'
    END;
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 3/4 im_live_novel_book 删 like_count ----------------------------------------------------------
SET @has_col = (SELECT COUNT(*) FROM information_schema.COLUMNS
                WHERE TABLE_SCHEMA = DATABASE()
                  AND TABLE_NAME = 'im_live_novel_book'
                  AND COLUMN_NAME = 'like_count');
SET @ddl = CASE
    WHEN @has_col IS NULL THEN 'SELECT ''会话变量丢失，不得往下执行'' FROM `im_u121_guard_conn_lost`'
    WHEN @has_col = 0 THEN 'SELECT ''im_live_novel_book.like_count 不存在，跳过'' AS msg'
    ELSE 'ALTER TABLE `im_live_novel_book` DROP COLUMN `like_count`'
    END;
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 4/4 im_article 删 like_count -------------------------------------------------------------------
SET @has_col = (SELECT COUNT(*) FROM information_schema.COLUMNS
                WHERE TABLE_SCHEMA = DATABASE()
                  AND TABLE_NAME = 'im_article'
                  AND COLUMN_NAME = 'like_count');
SET @ddl = CASE
    WHEN @has_col IS NULL THEN 'SELECT ''会话变量丢失，不得往下执行'' FROM `im_u121_guard_conn_lost`'
    WHEN @has_col = 0 THEN 'SELECT ''im_article.like_count 不存在，跳过'' AS msg'
    ELSE 'ALTER TABLE `im_article` DROP COLUMN `like_count`'
    END;
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
