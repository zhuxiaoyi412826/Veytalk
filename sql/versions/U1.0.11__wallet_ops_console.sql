-- =====================================================================================
--  U1.0.11：回滚 V1.0.11（资金管理运营台）
--
--  ★清除：表 `im_wallet_tx_flag`；列 `im_user_wallet.frozen`
--  ★增加：前像备份表 `im_wallet_tx_frozen_bak_20261129`（只在回滚时存在，冻结名单不静默蒸发）
--  ★修改：无
--
--  口径：
--   · frozen 是数据不是结构：DROP COLUMN 会把「谁被冻结」直接抹掉，所以第 1 段先把
--     user_id + frozen 落成前像备份表，第 3 段才删列。备份表故意不并回 im_schema.sql
--     （先例：im_admin_operation_log_bak_20261129）。原表/列都不存在时备份一张同构空表，
--     保证核对语句 4.1 永远有可查对象。
--   · 撤了列必须同步退回不含 frozen 实体字段的后端 jar，否则 MyBatis-Plus 的
--     INSERT / SELECT 会撞 1054 Unknown column 'frozen'（钱包相关接口全灭）。
--   · 不涉及 RBAC 种子，无需清任何 Redis 键。
--   · 幂等：备份表、原表列、两张表都做了 information_schema 守卫，重复执行安全。
-- =====================================================================================

-- -------------------------------------------------------------------------------------
-- 1. 冻结名单前像备份（备份表已存在则跳过；源列不存在则落同构空表）
-- -------------------------------------------------------------------------------------
SET @tbl_bak = (SELECT COUNT(*) FROM information_schema.TABLES
                WHERE TABLE_SCHEMA = DATABASE()
                  AND TABLE_NAME = 'im_wallet_tx_frozen_bak_20261129');
SET @col_src = (SELECT COUNT(*) FROM information_schema.COLUMNS
                WHERE TABLE_SCHEMA = DATABASE()
                  AND TABLE_NAME = 'im_user_wallet'
                  AND COLUMN_NAME = 'frozen');
SET @ddl = CASE
    WHEN @tbl_bak IS NULL OR @col_src IS NULL THEN 'SELECT ''会话变量丢失，拒绝静默跳过'' FROM `im_u1011_guard_conn_lost`'
    WHEN @tbl_bak = 1 THEN 'SELECT ''备份表已存在，跳过（如需重备份请人工确认后删除备份表）'' AS msg'
    WHEN @col_src = 0 THEN 'CREATE TABLE `im_wallet_tx_frozen_bak_20261129` (`user_id` BIGINT, `frozen` TINYINT) COMMENT ''V1.0.11 回滚前像：源列不存在，空表留痕'''
    ELSE 'CREATE TABLE `im_wallet_tx_frozen_bak_20261129` AS SELECT `user_id`, `frozen` FROM `im_user_wallet`'
    END;
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- -------------------------------------------------------------------------------------
-- 2. 删除异常标记表（DROP IF EXISTS 天然幂等）
-- -------------------------------------------------------------------------------------
DROP TABLE IF EXISTS `im_wallet_tx_flag`;

-- -------------------------------------------------------------------------------------
-- 3. 删除 frozen 列（守卫式，列不存在时跳过）
-- -------------------------------------------------------------------------------------
SET @col_keep = (SELECT COUNT(*) FROM information_schema.COLUMNS
                 WHERE TABLE_SCHEMA = DATABASE()
                   AND TABLE_NAME = 'im_user_wallet'
                   AND COLUMN_NAME = 'frozen');
SET @ddl_drop = CASE
    WHEN @col_keep IS NULL THEN 'SELECT ''会话变量丢失，拒绝静默跳过'' FROM `im_u1011_guard_conn_lost`'
    WHEN @col_keep = 0 THEN 'SELECT ''im_user_wallet.frozen 不存在，跳过'' AS msg'
    ELSE 'ALTER TABLE `im_user_wallet` DROP COLUMN `frozen`' END;
PREPARE stmt2 FROM @ddl_drop;
EXECUTE stmt2;
DEALLOCATE PREPARE stmt2;

-- -------------------------------------------------------------------------------------
-- 4. 跑完怎么核对（纯只读）
--
--    4.1 标记表已没、冻结列已没、备份表在：期望 0 / 0 / 1
--      SELECT COUNT(*) FROM information_schema.TABLES
--      WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'im_wallet_tx_flag';
--      SELECT COUNT(*) FROM information_schema.COLUMNS
--      WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'im_user_wallet' AND COLUMN_NAME = 'frozen';
--      SELECT COUNT(*) FROM information_schema.TABLES
--      WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'im_wallet_tx_frozen_bak_20261129';
--
--    4.2 冻结名单里还有活口吗（回滚前人工过一眼，避免带着未处置的冻结名单退版本）
--      SELECT * FROM `im_wallet_tx_frozen_bak_20261129` WHERE `frozen` = 1;
--
--    4.3 ★ 同步动作：退回不含 frozen 字段与 tx_flag 实体的后端 jar；本回滚不动权限种子，
--      无需清 Redis（system:wallet=119 本来就是既有权限点）。
-- =====================================================================================
