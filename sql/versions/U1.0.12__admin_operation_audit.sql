-- =====================================================================================
--  U1.0.12：回滚 V1.0.12（管理员操作审计）
--
--  ★清除：表 `im_admin_operation_log`；权限点 135；角色绑定 6035
--  ★增加：前像备份表 `im_admin_operation_log_bak_20261129`（只在回滚时存在）
--  ★修改：无
--
--  口径：
--   · 审计行是「谁来过、干了什么」的证据，回滚也不直接蒸发：第 1 段先把全表落到
--     备份表，第 2 段才 DROP 原表。备份表故意不并回 im_schema.sql（先例：
--     im_user_violation_bak_20261129、im_user_ban_bak_20261026）。
--   · 撤了表必须同步退回不含 audit 包的后端 jar，否则切面写审计会撞 Table doesn't
--     exist（critical 接口会 fail-closed 直接拒绝服务）。
--   · 幂等：备份表与原表都做了 information_schema 守卫，重复执行安全。
-- =====================================================================================

-- -------------------------------------------------------------------------------------
-- 1. 前像备份（原表存在且备份表未建时才落；备份只选既有列，本表回滚无需挑列，SELECT * 即可）
-- -------------------------------------------------------------------------------------
SET @tbl_bak = (SELECT COUNT(*) FROM information_schema.TABLES
                WHERE TABLE_SCHEMA = DATABASE()
                  AND TABLE_NAME = 'im_admin_operation_log_bak_20261129');
SET @tbl_src = (SELECT COUNT(*) FROM information_schema.TABLES
                WHERE TABLE_SCHEMA = DATABASE()
                  AND TABLE_NAME = 'im_admin_operation_log');
SET @ddl = CASE
    WHEN @tbl_bak IS NULL OR @tbl_src IS NULL THEN 'SELECT ''会话变量丢失，拒绝静默跳过'' FROM `im_u1012_guard_conn_lost`'
    WHEN @tbl_bak = 1 THEN 'SELECT ''备份表已存在，跳过（如需重备份请人工确认后删除备份表）'' AS msg'
    WHEN @tbl_src = 0 THEN 'SELECT ''原表不存在，无需备份'' AS msg'
    ELSE 'CREATE TABLE `im_admin_operation_log_bak_20261129` AS SELECT * FROM `im_admin_operation_log`'
    END;
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- -------------------------------------------------------------------------------------
-- 2. 删除审计表（DROP IF EXISTS 天然幂等）
-- -------------------------------------------------------------------------------------
DROP TABLE IF EXISTS `im_admin_operation_log`;

-- -------------------------------------------------------------------------------------
-- 3. 撤销权限种子（与 V1.0.12 的第 2 段一一对应）
-- -------------------------------------------------------------------------------------
DELETE FROM `im_role_permission` WHERE `id` = 6035;
DELETE FROM `im_permission` WHERE `id` = 135;

-- -------------------------------------------------------------------------------------
-- 4. 跑完怎么核对（纯只读）
--
--    4.1 原表已没、备份表在：期望 0 / 1
--      SELECT COUNT(*) FROM information_schema.TABLES
--      WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'im_admin_operation_log';
--      SELECT COUNT(*) FROM information_schema.TABLES
--      WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'im_admin_operation_log_bak_20261129';
--
--    4.2 种子已撤：期望各 0 行
--      SELECT * FROM im_permission WHERE id = 135;
--      SELECT * FROM im_role_permission WHERE id = 6035;
--
--    4.3 ★ 同步动作：退回不含 audit 包的后端 jar；点名 DEL
--      im:auth:perm:{adminUserId} 与 im:auth:role:{adminUserId}（禁止 FLUSHDB），
--      否则缓存里 135 还在，最长 30 分钟内菜单可见但接口 403。
-- =====================================================================================
