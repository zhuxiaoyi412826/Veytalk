-- =====================================================================================
--  V1.0.14：AI 积分会员体系 + 大模型 token 消耗统计
--
--  ★增加：表 `im_ai_package`（充值套餐档位，归 im-user）+ 4 条种子
--  ★增加：列 `im_ai_usage.prompt_tokens / completion_tokens / total_tokens`（大模型 token 消耗）
--  ★修改：无（既有列与索引一字未动，只补列与建表）
--  ★清除：无（本脚本不删任何数据；回滚段见 U1.0.14）
--
--  口径：
--   · 面试 AI 由「免费体验额度」改为「纯积分制」：文字 10/条、电话 100/分钟、视频 500/分钟，
--     一律扣 im_user_wallet.balance，充值走套餐 + 模拟支付桩（MockPaymentSpi）。计费分钟向上取整。
--   · token 三列只在 im_ai_usage 记账侧新增（厂商未回 usage 时后端写 0），供后台「大模型消耗」聚合，
--     与既有 duration_ms 并存：耗时仍是 message_to_text 旧预算口径，token 是新增的统计维度。
--   · im_wallet_transaction 新增三个 type 取值（ai_text/ai_voice/ai_video），列定义 VARCHAR(16) 足够，
--     不改表；下方两处 COMMENT 只影响全新建库（存量库列宽本就容得下）。
--   · im_ai_package 的 price 单位为「分」（模拟支付仅展示，非真实收款），points 为到账积分、
--     bonus 为额外赠送，实际入账 = points + bonus。固定 id 1001~1004 + INSERT IGNORE 保证幂等。
--   · 幂等：ALTER 用 information_schema 守卫（MySQL 不支持 ADD COLUMN IF NOT EXISTS）；
--     CREATE TABLE IF NOT EXISTS；种子 INSERT IGNORE。
--   · ★应用顺序：先跑本脚本，再重启后端（后端实体先认识新列/新表会报 Unknown column / Table doesn't exist）。
--   · 权限点：复用既有 system:wallet 与 system:ai:guard，不新增 RBAC 种子，无需清鉴权缓存。
-- =====================================================================================

-- -------------------------------------------------------------------------------------
-- 1. im_ai_usage 增三列 token（守卫式，列已存在则跳过）
-- -------------------------------------------------------------------------------------
SET @db = DATABASE();

SET @has = (SELECT COUNT(*) FROM information_schema.COLUMNS
            WHERE TABLE_SCHEMA = @db AND TABLE_NAME = 'im_ai_usage' AND COLUMN_NAME = 'prompt_tokens');
SET @ddl = IF(@has = 0,
    'ALTER TABLE `im_ai_usage` ADD COLUMN `prompt_tokens` BIGINT NULL DEFAULT NULL COMMENT ''本次调用输入 token（厂商 usage.prompt_tokens，缺省 0）'' AFTER `duration_ms`',
    'SELECT ''im_ai_usage.prompt_tokens 已存在，跳过''');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @has = (SELECT COUNT(*) FROM information_schema.COLUMNS
            WHERE TABLE_SCHEMA = @db AND TABLE_NAME = 'im_ai_usage' AND COLUMN_NAME = 'completion_tokens');
SET @ddl = IF(@has = 0,
    'ALTER TABLE `im_ai_usage` ADD COLUMN `completion_tokens` BIGINT NULL DEFAULT NULL COMMENT ''本次调用输出 token（厂商 usage.completion_tokens，缺省 0）'' AFTER `prompt_tokens`',
    'SELECT ''im_ai_usage.completion_tokens 已存在，跳过''');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @has = (SELECT COUNT(*) FROM information_schema.COLUMNS
            WHERE TABLE_SCHEMA = @db AND TABLE_NAME = 'im_ai_usage' AND COLUMN_NAME = 'total_tokens');
SET @ddl = IF(@has = 0,
    'ALTER TABLE `im_ai_usage` ADD COLUMN `total_tokens` BIGINT NULL DEFAULT NULL COMMENT ''本次调用总 token（prompt+completion，厂商给了就直接取，缺省 0）'' AFTER `completion_tokens`',
    'SELECT ''im_ai_usage.total_tokens 已存在，跳过''');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- -------------------------------------------------------------------------------------
-- 2. 充值套餐档位表（表体自带幂等）
-- -------------------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `im_ai_package`
(
    `id`          BIGINT      NOT NULL COMMENT '主键（种子固定 1001~1004，后台新增走雪花）',
    `name`        VARCHAR(64) NOT NULL COMMENT '套餐名（体验包/标准包/尊享包/豪华包）',
    `price`       BIGINT      NOT NULL DEFAULT 0 COMMENT '展示价格，单位分（模拟支付仅展示，非真实收款）',
    `points`      BIGINT      NOT NULL COMMENT '基础到账积分',
    `bonus`       BIGINT      NOT NULL DEFAULT 0 COMMENT '额外赠送积分，实际入账 = points + bonus',
    `tag`         VARCHAR(32)          DEFAULT NULL COMMENT '角标文案（如「最划算」），空则不显示',
    `sort`        INT         NOT NULL DEFAULT 0 COMMENT '升序展示',
    `status`      TINYINT     NOT NULL DEFAULT 1 COMMENT '状态：1 上架 0 下架（下架仅前台隐藏，历史流水不受影响）',
    `create_time` DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `update_time` DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    `deleted`     TINYINT     NOT NULL DEFAULT 0 COMMENT '逻辑删除：0 未删除 1 已删除',
    PRIMARY KEY (`id`),
    KEY `idx_status_sort` (`status`, `sort`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='AI 充值套餐档位（会员体系：选套餐→模拟支付→按 points+bonus 到账，只增不删、下架即隐藏）';

-- 种子四档（固定 id + INSERT IGNORE 幂等；重复应用不会插重）
INSERT IGNORE INTO `im_ai_package` (`id`, `name`, `price`, `points`, `bonus`, `tag`, `sort`, `status`)
VALUES (1001, '体验包', 100, 100, 0, NULL, 10, 1),
       (1002, '标准包', 1000, 1000, 200, '较划算', 20, 1),
       (1003, '尊享包', 3000, 3000, 1000, '推荐', 30, 1),
       (1004, '豪华包', 10000, 10000, 5000, '最划算', 40, 1);

-- -------------------------------------------------------------------------------------
-- 3. 跑完怎么核对（纯只读）
--
--    3.1 im_ai_usage 新增三列齐全：期望 3
--      SELECT COUNT(*) FROM information_schema.COLUMNS
--      WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'im_ai_usage'
--        AND COLUMN_NAME IN ('prompt_tokens','completion_tokens','total_tokens');
--
--    3.2 套餐表已建且有 4 条种子：期望 4
--      SELECT COUNT(*) FROM `im_ai_package`;
-- =====================================================================================
