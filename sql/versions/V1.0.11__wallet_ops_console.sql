-- =====================================================================================
--  V1.0.11：im_user_wallet 补 frozen 列 + 新增 im_wallet_tx_flag 异常标记表（资金管理运营台）
--
--  ★增加：列 `im_user_wallet.frozen` TINYINT NOT NULL DEFAULT 0（置于 sign_last_date 之后）；
--          表 `im_wallet_tx_flag`（一行一笔可标记流水，uk_tx_id 幂等 upsert 的依赖）
--  ★修改：无（不改任何既有列的定义，也不动索引）
--  ★清除：无
--
--  口径：
--   · 资金运营台三件事都挂权限点 119 system:wallet，不新增权限点（与视频分类栏复用
--     system:video:manage 的先例一致）——所以本脚本不需要动 RBAC 种子，也无需清 Redis。
--   · frozen 是用户侧金流的总闸：WalletServiceImpl 的 credit/debit/recharge 入口统一拦截
--     （抛 13004），后台 adjust 走同一路径同样受控——风控优先，解冻前后台也调不了账。
--   · im_wallet_tx_flag 存在理由是账本神圣性：im_wallet_transaction「只增不改」，
--     「疑似异常」的判定是人的主观结论，不该写进账本本体，所以另建附表承载，
--     同一笔流水重复标记走 UPDATE（uk_tx_id 兜一行一笔）。
--   · 内容结构与 sql/im_schema.sql 第十一节的 im_user_wallet / im_wallet_tx_flag 逐字一致
--     （表仅多 IF NOT EXISTS）；全新库跑两份全量脚本即可，本脚本给存量库用。
--   · 回滚：U1.0.11__wallet_ops_console.sql（先落冻结名单前像，再删表 + DROP COLUMN）。
--   · 幂等：CREATE TABLE IF NOT EXISTS + information_schema 守卫的 ADD COLUMN。
--     守卫用的 SET @var + PREPARE 依赖「同一连接连续执行」，会话变量丢失时必须炸在流水里
--     而不是静默跳过（口径同 V1.0.8 文件头，先例不再复述）。
--   · ★应用顺序：台账按最小待应用版本依次点「应用」；本版本与 1.0.12 互不依赖，
--     但版本号小的先跑。应用后重启后端再验证新端点。
-- =====================================================================================

-- -------------------------------------------------------------------------------------
-- 1. im_user_wallet 补 frozen 列（置于 sign_last_date 之后，与 im_schema.sql 的列序一致）。
--    NOT NULL DEFAULT 0：存量行自动落「正常」，不需要回填 UPDATE。
-- -------------------------------------------------------------------------------------
SET @col_frozen = (SELECT COUNT(*) FROM information_schema.COLUMNS
                   WHERE TABLE_SCHEMA = DATABASE()
                     AND TABLE_NAME = 'im_user_wallet'
                     AND COLUMN_NAME = 'frozen');
SET @ddl_frozen = CASE
    -- 会话变量丢失 = 这两条 SET 不在同一个连接上，必须炸（见文件头「幂等」一段）
    WHEN @col_frozen IS NULL THEN 'SELECT ''会话变量丢失，拒绝静默跳过'' FROM `im_v1011_guard_conn_lost`'
    WHEN @col_frozen = 0 THEN 'ALTER TABLE `im_user_wallet` ADD COLUMN `frozen` TINYINT NOT NULL DEFAULT 0 COMMENT ''冻结：0 正常 1 冻结（用户侧金流 credit/debit/recharge 全拦，后台 adjust 同受控）'' AFTER `sign_last_date`'
    ELSE 'SELECT ''im_user_wallet.frozen 已存在，跳过'' AS msg' END;
PREPARE stmt FROM @ddl_frozen;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- -------------------------------------------------------------------------------------
-- 2. 流水异常标记表（表体自带幂等，重复应用不会撞「表已存在」）
-- -------------------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `im_wallet_tx_flag`
(
    `id`          BIGINT      NOT NULL COMMENT '主键（雪花）',
    `tx_id`       BIGINT      NOT NULL COMMENT '被标记的流水 ID（= im_wallet_transaction.id，只引用不改账本）',
    `status`      TINYINT     NOT NULL DEFAULT 1 COMMENT '标记状态：0 未标 1 疑似异常 2 已核实',
    `reason`      VARCHAR(255)         DEFAULT NULL COMMENT '事由（人工判定结论，随 status 一起改写）',
    `operator_id` BIGINT               DEFAULT NULL COMMENT '最近一次标记的管理员 ID（= im_user.id）',
    `create_time` DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '首次标记时间',
    `update_time` DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '最近一次改写时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_tx_id` (`tx_id`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='钱包流水异常标记（账本只增不改的旁支附表：一行一笔可标记流水，改的是本表 status）';

-- -------------------------------------------------------------------------------------
-- 3. 跑完怎么核对（纯只读，手工 source 时直接复制执行；走页面应用时语句结果会被丢弃）
--
--    3.1 frozen 列到位：应为 tinyint NOT NULL DEFAULT 0，且紧跟 sign_last_date 之后
--      SELECT COLUMN_NAME, COLUMN_TYPE, IS_NULLABLE, COLUMN_DEFAULT, ORDINAL_POSITION
--      FROM information_schema.COLUMNS
--      WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'im_user_wallet'
--      ORDER BY ORDINAL_POSITION;
--
--    3.2 新表已建（期望 1）：
--      SELECT COUNT(*) FROM information_schema.TABLES
--      WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'im_wallet_tx_flag';
--
--    3.3 存量钱包全为正常（期望 0）：
--      SELECT COUNT(*) FROM `im_user_wallet` WHERE `frozen` = 1;
-- =====================================================================================
