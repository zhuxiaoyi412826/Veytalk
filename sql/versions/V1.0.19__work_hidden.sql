-- =====================================================================================
--  V1.0.19：六张作品表新增 hidden 列（0 公开 / 1 仅本人可见）
--
--  ★增加：列 `hidden` TINYINT NOT NULL DEFAULT 0（AFTER status），共 6 张表：
--         im_live_video / im_live_image / im_live_music / im_live_novel /
--         im_live_novel_book / im_article
--  ★修改：无
--  ★清除：无
--
--  口径与配套：
--   · 背景：用户要求「我的」频道自有作品可隐藏（他人不可见、本人仍可见），小说书籍
--     另可自助下架。hidden 是作者自助可见性开关，与后台下架 status=2（所有人不可见，
--     恢复走后台）正交；与逻辑删除 deleted（任何人不可见）也正交。
--   · NOT NULL DEFAULT 0：存量作品一律视为公开，不需要回填语句。
--   · 查询口径（应用侧实现）：公开分页追加 hidden=0 过滤；「我的」分页不过滤 hidden；
--     详情接口 hidden=1 且非作者返回不存在。书籍隐藏时应用侧级联把该书章节 hidden
--     同步为同值，避免章节详情再联查书表。
--   · 不加索引：hidden 过滤总是跟在 status/uploader_id 既有索引之后做行级筛，
--     基数极低（绝大多数行为 0），单独建索引无收益。
--   · 内容结构与 sql/im_schema.sql 各建表块逐字一致；全新库跑全量脚本即可，不需要
--     本脚本。本脚本给存量库用。
--   · 回滚：U1.0.19__work_hidden.sql（先落 hidden=1 行前像备份表，再守卫式 DROP COLUMN）。
--   · 不需要清任何 Redis 键：不涉及 RBAC/权限/配置，纯业务表变更。
--   · 幂等写法（口径见 md/SQL变更文档.md）：information_schema 守卫 + PREPARE，重跑自动跳过。
-- =====================================================================================

-- 1/6 im_live_video -------------------------------------------------------------------
SET @has_col = (SELECT COUNT(*) FROM information_schema.COLUMNS
                WHERE TABLE_SCHEMA = DATABASE()
                  AND TABLE_NAME = 'im_live_video'
                  AND COLUMN_NAME = 'hidden');
SET @ddl = CASE
    WHEN @has_col IS NULL THEN 'SELECT ''会话变量丢失，不得往下执行'' FROM `im_v119_guard_conn_lost`'
    WHEN @has_col = 1 THEN 'SELECT ''im_live_video.hidden 已存在，跳过'' AS msg'
    ELSE 'ALTER TABLE `im_live_video` ADD COLUMN `hidden` TINYINT NOT NULL DEFAULT 0 COMMENT ''隐藏：0 公开 1 仅本人可见（作者自助开关，与后台下架 status=2 正交）'' AFTER `status`'
    END;
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 2/6 im_live_image -------------------------------------------------------------------
SET @has_col = (SELECT COUNT(*) FROM information_schema.COLUMNS
                WHERE TABLE_SCHEMA = DATABASE()
                  AND TABLE_NAME = 'im_live_image'
                  AND COLUMN_NAME = 'hidden');
SET @ddl = CASE
    WHEN @has_col IS NULL THEN 'SELECT ''会话变量丢失，不得往下执行'' FROM `im_v119_guard_conn_lost`'
    WHEN @has_col = 1 THEN 'SELECT ''im_live_image.hidden 已存在，跳过'' AS msg'
    ELSE 'ALTER TABLE `im_live_image` ADD COLUMN `hidden` TINYINT NOT NULL DEFAULT 0 COMMENT ''隐藏：0 公开 1 仅本人可见（作者自助开关，与后台下架 status=2 正交）'' AFTER `status`'
    END;
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 3/6 im_live_music -------------------------------------------------------------------
SET @has_col = (SELECT COUNT(*) FROM information_schema.COLUMNS
                WHERE TABLE_SCHEMA = DATABASE()
                  AND TABLE_NAME = 'im_live_music'
                  AND COLUMN_NAME = 'hidden');
SET @ddl = CASE
    WHEN @has_col IS NULL THEN 'SELECT ''会话变量丢失，不得往下执行'' FROM `im_v119_guard_conn_lost`'
    WHEN @has_col = 1 THEN 'SELECT ''im_live_music.hidden 已存在，跳过'' AS msg'
    ELSE 'ALTER TABLE `im_live_music` ADD COLUMN `hidden` TINYINT NOT NULL DEFAULT 0 COMMENT ''隐藏：0 公开 1 仅本人可见（作者自助开关，与后台下架 status=2 正交）'' AFTER `status`'
    END;
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 4/6 im_live_novel -------------------------------------------------------------------
SET @has_col = (SELECT COUNT(*) FROM information_schema.COLUMNS
                WHERE TABLE_SCHEMA = DATABASE()
                  AND TABLE_NAME = 'im_live_novel'
                  AND COLUMN_NAME = 'hidden');
SET @ddl = CASE
    WHEN @has_col IS NULL THEN 'SELECT ''会话变量丢失，不得往下执行'' FROM `im_v119_guard_conn_lost`'
    WHEN @has_col = 1 THEN 'SELECT ''im_live_novel.hidden 已存在，跳过'' AS msg'
    ELSE 'ALTER TABLE `im_live_novel` ADD COLUMN `hidden` TINYINT NOT NULL DEFAULT 0 COMMENT ''隐藏：0 公开 1 仅本人可见（作者自助开关；书隐藏时应用侧级联同步章节行）'' AFTER `status`'
    END;
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 5/6 im_live_novel_book --------------------------------------------------------------
SET @has_col = (SELECT COUNT(*) FROM information_schema.COLUMNS
                WHERE TABLE_SCHEMA = DATABASE()
                  AND TABLE_NAME = 'im_live_novel_book'
                  AND COLUMN_NAME = 'hidden');
SET @ddl = CASE
    WHEN @has_col IS NULL THEN 'SELECT ''会话变量丢失，不得往下执行'' FROM `im_v119_guard_conn_lost`'
    WHEN @has_col = 1 THEN 'SELECT ''im_live_novel_book.hidden 已存在，跳过'' AS msg'
    ELSE 'ALTER TABLE `im_live_novel_book` ADD COLUMN `hidden` TINYINT NOT NULL DEFAULT 0 COMMENT ''隐藏：0 公开 1 仅本人可见（作者自助开关；书隐藏时应用侧级联同步章节行）'' AFTER `status`'
    END;
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 6/6 im_article ----------------------------------------------------------------------
SET @has_col = (SELECT COUNT(*) FROM information_schema.COLUMNS
                WHERE TABLE_SCHEMA = DATABASE()
                  AND TABLE_NAME = 'im_article'
                  AND COLUMN_NAME = 'hidden');
SET @ddl = CASE
    WHEN @has_col IS NULL THEN 'SELECT ''会话变量丢失，不得往下执行'' FROM `im_v119_guard_conn_lost`'
    WHEN @has_col = 1 THEN 'SELECT ''im_article.hidden 已存在，跳过'' AS msg'
    ELSE 'ALTER TABLE `im_article` ADD COLUMN `hidden` TINYINT NOT NULL DEFAULT 0 COMMENT ''隐藏：0 公开 1 仅本人可见（作者自助开关；广场分页过滤，''''我的''''不过滤）'' AFTER `status`'
    END;
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
