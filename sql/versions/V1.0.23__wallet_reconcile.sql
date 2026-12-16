-- =====================================================================================
--  V1.0.23：钱包内部自洽对账（①流水 im_wallet_transaction ↔ ②余额 im_user_wallet）
--
--  ★增加：新表 2 张：im_wallet_recon_run（对账批次汇总）/ im_wallet_recon_diff（差异明细）
--  ★修改：无（不动任何既有表、列与索引；im_wallet_transaction / im_user_wallet 一个字不改）
--  ★清除：无
--
--  口径与配套：
--   · 背景：资金对账先做「内部自洽」——余额自洽、快照链连续、累计充值核对、负余额四条不变量，
--     只发现差异写 im_wallet_recon_diff，绝不改钱；真实支付渠道对账（三方核对）等上线再另立。
--   · 对账是纯只读扫描 + 往这两张表写，不触碰 im_user_wallet.balance 与 im_wallet_transaction，
--     因此「跑对账」本身不会把账弄坏（保证不出问题的落点）。
--   · 差异处置走后台人工：标记已确认 / 忽略 / 生成调整流水（补一笔 type=adjust 把余额拉平，
--     回填 fix_tx_id）。原账本行只增不改，处置动作本身也是一笔流水、可追溯。
--   · im_wallet_recon_run.batch_no 唯一键兜住「同批次只落一行」；diff 按 run_id / status / user_id
--     建索引，后台差错队列按状态筛、按用户查都走前缀。
--   · 内容结构与 sql/im_schema.sql 各建表块逐字一致；全新库跑全量脚本即可。本脚本给存量库用。
--   · 回滚：U1.0.23__wallet_reconcile.sql（DROP 2 张新表；对账历史与差异即表内容，
--     回滚即全部丢弃，动手前 mysqldump）。
--   · 不需要清任何 Redis 键：不涉及 RBAC/权限种子；对账开关走 im_config + AdminConfigKey 白名单，
--     后台改配置即时生效（RuntimeConfigSyncTask 同步到 ImProperties 内存字段）。
--   · 幂等写法（口径见 md/SQL变更文档.md）：建表用 IF NOT EXISTS，重跑自动跳过。
-- =====================================================================================

-- 1/2 对账批次汇总表 --------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `im_wallet_recon_run`
(
    `id`            BIGINT       NOT NULL COMMENT '批次 ID（雪花）',
    `batch_no`      VARCHAR(40)  NOT NULL COMMENT '批次号（如 RECON20261216030000），唯一',
    `trigger_type`  VARCHAR(16)  NOT NULL DEFAULT 'auto' COMMENT '触发方式：auto 定时 / manual 后台手点',
    `status`        VARCHAR(16)  NOT NULL DEFAULT 'running' COMMENT '状态：running/done/failed',
    `checked_users` BIGINT       NOT NULL DEFAULT 0 COMMENT '本次扫描的钱包行数',
    `diff_users`    INT          NOT NULL DEFAULT 0 COMMENT '发现差异的去重用户数',
    `diff_count`    INT          NOT NULL DEFAULT 0 COMMENT '发现差异的总条数',
    `cost_ms`       BIGINT       NOT NULL DEFAULT 0 COMMENT '本轮耗时（毫秒）',
    `operator_id`   BIGINT                DEFAULT NULL COMMENT '手动触发时的管理员用户 ID；auto 为 NULL',
    `error_msg`     VARCHAR(512)          DEFAULT NULL COMMENT '失败原因（status=failed 时填）',
    `create_time`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '开始时间',
    `update_time`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_batch_no` (`batch_no`),
    KEY `idx_create_time` (`create_time`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='钱包对账批次汇总，一轮一行';

-- 2/2 对账差异明细表 --------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `im_wallet_recon_diff`
(
    `id`             BIGINT       NOT NULL COMMENT '差异 ID（雪花）',
    `run_id`         BIGINT       NOT NULL COMMENT '所属对账批次 ID（im_wallet_recon_run.id）',
    `user_id`        BIGINT       NOT NULL COMMENT '出差异的钱包归属用户 ID',
    `diff_type`      VARCHAR(24)  NOT NULL COMMENT '差异类型：BALANCE_MISMATCH/SNAPSHOT_BREAK/RECHARGE_MISMATCH/NEGATIVE_BALANCE',
    `expected_value` BIGINT       NOT NULL DEFAULT 0 COMMENT '按流水推算的应有值',
    `actual_value`   BIGINT       NOT NULL DEFAULT 0 COMMENT '账务表里的实际值',
    `delta`          BIGINT       NOT NULL DEFAULT 0 COMMENT '差值（actual - expected）',
    `ref_tx_id`      BIGINT                DEFAULT NULL COMMENT '快照断裂时指向出问题的那笔流水 ID；其余为 NULL',
    `status`         VARCHAR(16)  NOT NULL DEFAULT 'pending' COMMENT '处置状态：pending/confirmed/fixed/ignored',
    `remark`         VARCHAR(255) NOT NULL DEFAULT '' COMMENT '备注（自动生成的判据说明 / 人工结论）',
    `operator_id`    BIGINT                DEFAULT NULL COMMENT '最近一次处置的管理员用户 ID',
    `handled_time`   DATETIME              DEFAULT NULL COMMENT '最近一次处置时间',
    `fix_tx_id`      BIGINT                DEFAULT NULL COMMENT '生成调整流水后回填的流水 ID（type=adjust）',
    `create_time`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '发现时间',
    `update_time`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    KEY `idx_run` (`run_id`),
    KEY `idx_status` (`status`),
    KEY `idx_user` (`user_id`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='钱包对账差异明细，只发现不改钱，处置靠后台人工';

-- -------------------------------------------------------------------------------------
-- 跑完怎么核对（纯只读，手工 source 时直接复制执行；走页面应用时语句结果会被丢弃）
--
--   1. 两张表到位：期望各 1
--     SHOW TABLES LIKE 'im_wallet_recon%';
--
--   2. 后台「资金管理 → 对账」点一次「立即对账」，再查：
--     SELECT batch_no, status, checked_users, diff_count FROM im_wallet_recon_run ORDER BY id DESC LIMIT 5;
-- =====================================================================================
