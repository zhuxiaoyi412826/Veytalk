-- =====================================================================================
--  U1.0.14：回滚 V1.0.14（AI 积分会员体系 + token 列）
--
--  ★清除：表 `im_ai_package`；列 `im_ai_usage.prompt_tokens / completion_tokens / total_tokens`
--  ★增加：无
--  ★修改：无
--
--  口径：
--   · im_ai_package 是运营配置表，删表即回退到「无套餐」；历史 im_wallet_transaction 里的
--     type=recharge/refId=packageId 行保留（账本只增不改是铁律，不因撤套餐而篡改历史）。
--   · token 三列是纯新增的观测维度，删列不影响任何既有功能（duration_ms 计费口径不变）；
--     但删除后后台「大模型消耗」聚合会因 Unknown column 报错，须同步退回不含该统计的后端 jar。
--   · 幂等：DROP TABLE IF EXISTS；ALTER 用 information_schema 守卫（列不存在则跳过）。
--   · 本变更无 RBAC 权限点，回滚不涉及鉴权缓存清理。
-- =====================================================================================

SET @db = DATABASE();

-- -------------------------------------------------------------------------------------
-- 1. 删除充值套餐表
-- -------------------------------------------------------------------------------------
DROP TABLE IF EXISTS `im_ai_package`;

-- -------------------------------------------------------------------------------------
-- 2. 删除 im_ai_usage 的三列 token（守卫式，列不存在则跳过）
-- -------------------------------------------------------------------------------------
SET @has = (SELECT COUNT(*) FROM information_schema.COLUMNS
            WHERE TABLE_SCHEMA = @db AND TABLE_NAME = 'im_ai_usage' AND COLUMN_NAME = 'prompt_tokens');
SET @ddl = IF(@has = 1,
    'ALTER TABLE `im_ai_usage` DROP COLUMN `prompt_tokens`',
    'SELECT ''im_ai_usage.prompt_tokens 不存在，跳过''');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @has = (SELECT COUNT(*) FROM information_schema.COLUMNS
            WHERE TABLE_SCHEMA = @db AND TABLE_NAME = 'im_ai_usage' AND COLUMN_NAME = 'completion_tokens');
SET @ddl = IF(@has = 1,
    'ALTER TABLE `im_ai_usage` DROP COLUMN `completion_tokens`',
    'SELECT ''im_ai_usage.completion_tokens 不存在，跳过''');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @has = (SELECT COUNT(*) FROM information_schema.COLUMNS
            WHERE TABLE_SCHEMA = @db AND TABLE_NAME = 'im_ai_usage' AND COLUMN_NAME = 'total_tokens');
SET @ddl = IF(@has = 1,
    'ALTER TABLE `im_ai_usage` DROP COLUMN `total_tokens`',
    'SELECT ''im_ai_usage.total_tokens 不存在，跳过''');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- -------------------------------------------------------------------------------------
-- 3. 跑完怎么核对（纯只读）
--
--    3.1 套餐表已没：期望 0
--      SELECT COUNT(*) FROM information_schema.TABLES
--      WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'im_ai_package';
--
--    3.2 token 三列已没：期望 0
--      SELECT COUNT(*) FROM information_schema.COLUMNS
--      WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'im_ai_usage'
--        AND COLUMN_NAME IN ('prompt_tokens','completion_tokens','total_tokens');
--
--    3.3 ★ 同步动作：退回不含套餐统计与 token 统计的后端 jar，或把面试额度门禁整体关掉，
--         否则后端仍会读写已删的列/表。
-- =====================================================================================
