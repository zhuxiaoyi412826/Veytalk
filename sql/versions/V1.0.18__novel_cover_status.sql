-- =====================================================================================
--  V1.0.18：im_live_novel_book 新增 cover_status 列（封面合规：1 合规 2 不合规）
--
--  ★增加：列 `im_live_novel_book.cover_status` TINYINT NOT NULL DEFAULT 1（AFTER cover_url）
--  ★修改：无
--  ★清除：无
--
--  口径与配套：
--   · 背景：后台小说书籍编辑加「封面合规 / 不合规」审核标记（用户要求），书籍列表同步
--     展示合规标签；标记要落库持久化，不新增权限点（复用既有 system:novel:manage）。
--   · NOT NULL DEFAULT 1：存量书一律视为合规，不需要回填语句。
--   · 用户端行为不变：本列只是后台审核标记，书城/章节页展示口径不动。
--   · 内容结构与 sql/im_schema.sql 的 im_live_novel_book 建表块逐字一致；全新库跑全量
--     脚本即可，不需要本脚本。本脚本给存量库用。
--   · 回滚：U1.0.18__novel_cover_status.sql（先落前像备份表，再守卫式 DROP COLUMN）。
--   · 不需要清任何 Redis 键：不涉及 RBAC/权限/配置，纯业务表变更。
--   · 幂等写法（口径见 md/SQL变更文档.md）：information_schema 守卫 + PREPARE，重跑自动跳过。
-- =====================================================================================

SET @has_col = (SELECT COUNT(*) FROM information_schema.COLUMNS
                WHERE TABLE_SCHEMA = DATABASE()
                  AND TABLE_NAME = 'im_live_novel_book'
                  AND COLUMN_NAME = 'cover_status');
SET @ddl = CASE
    WHEN @has_col IS NULL THEN 'SELECT ''会话变量丢失，不得往下执行'' FROM `im_v118_guard_conn_lost`'
    WHEN @has_col = 1 THEN 'SELECT ''cover_status 已存在，跳过'' AS msg'
    ELSE 'ALTER TABLE `im_live_novel_book` ADD COLUMN `cover_status` TINYINT NOT NULL DEFAULT 1 COMMENT ''封面合规：1 合规 2 不合规（后台审核标记）'' AFTER `cover_url`'
    END;
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
