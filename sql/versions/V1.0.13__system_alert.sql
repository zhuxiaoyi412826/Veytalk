-- =====================================================================================
--  V1.0.13：新增 im_system_alert 系统告警表（应用内告警引擎落库，日志管理企业化增强）
--
--  ★增加：表 `im_system_alert`（一条 = 一类持续告警的当前态，去重冷却由后端维护）
--  ★修改：无（不动任何既有表、列与索引）
--  ★清除：无（本脚本不删任何数据；回滚段见 U1.0.13）
--
--  口径：
--   · 告警定位「系统级运维管理」，按 SPI 例外口径直接落 im-admin（entity/mapper/service/controller），
--     不经 SPI；无跨业务模块复用需求。
--   · 不新增权限点：监控告警端点（/api/admin/monitor/alerts、/alert/{id}/ack、/log-disk）
--     复用既有 system:monitor（PERM_SYSTEM_MONITOR），故本脚本无 RBAC 种子、无需清鉴权缓存。
--   · 去重冷却：同 dedup_key 距 last_time 未过 im.admin.alert-cooldown-seconds 时后端只 UPDATE
--     last_time/occur_count/severity 不新插，让一行代表一段持续故障期（见 SystemAlertService.raise）。
--     idx_dedup_time 就是这条热查询（dedup_key + last_time 范围）的支撑索引。
--   · status 三态 FIRING/ACK/RESOLVED：本期只自动落 FIRING、只手动 ACK，RESOLVED 为预留态不自动写。
--   · detail 存结构化明细 JSON（阈值/实际值/占比等），TEXT 长文，页面按类型自渲染。
--   · 内容结构与 sql/im_schema.sql 第二十二节逐字一致（仅多 IF NOT EXISTS）；
--     全新库跑全量脚本即可，本脚本给存量库用（后台「SQL 版本」页应用）。
--   · 回滚：U1.0.13__system_alert.sql（DROP 表；告警是可再生的运维事实，无数据前像备份需求）。
--   · 幂等：CREATE TABLE IF NOT EXISTS。
--   · ★应用顺序：先跑本脚本，再重启后端（后端实体先认识这张表会报 Table doesn't exist）。
-- =====================================================================================

-- -------------------------------------------------------------------------------------
-- 1. 系统告警表（表体自带幂等，重复应用不会撞「表已存在」）
-- -------------------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `im_system_alert`
(
    `id`          BIGINT      NOT NULL COMMENT '主键（雪花）',
    `type`        VARCHAR(32) NOT NULL COMMENT '告警类型：ERROR_SPIKE / LOGIN_ANOMALY / TRANSCODE_FAIL / DISK_WATERMARK',
    `severity`    VARCHAR(16) NOT NULL DEFAULT 'WARN' COMMENT '严重级别：INFO / WARN / CRITICAL（持续期内只升不降）',
    `title`       VARCHAR(255)         DEFAULT NULL COMMENT '人看标题（如「错误率突增：最近 60s 新增 34 条 ERROR」）',
    `detail`      TEXT                 DEFAULT NULL COMMENT '结构化明细 JSON（阈值/实际值/样本签名/目录占比等），供页面展开',
    `dedup_key`   VARCHAR(128)         DEFAULT NULL COMMENT '去重键：同类型 + 稳定子维度（如磁盘档位），冷却窗内命中只更新本行',
    `status`      VARCHAR(16) NOT NULL DEFAULT 'FIRING' COMMENT '状态：FIRING 触发中 / ACK 已确认 / RESOLVED 已恢复（本期仅 FIRING↔ACK）',
    `occur_count` INT         NOT NULL DEFAULT 1 COMMENT '本行代表的持续期内累计命中次数（冷却窗内累加）',
    `first_time`  DATETIME    NOT NULL COMMENT '首次触发时刻',
    `last_time`   DATETIME    NOT NULL COMMENT '最近一次命中时刻，去重冷却窗据此判定',
    `ack_by`      BIGINT               DEFAULT NULL COMMENT '确认人 adminId（未确认为 NULL）',
    `ack_time`    DATETIME             DEFAULT NULL COMMENT '确认时刻',
    `create_time` DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '落库时刻',
    PRIMARY KEY (`id`),
    -- 去重冷却的热查询：WHERE dedup_key=? AND last_time>=? ORDER BY last_time DESC LIMIT 1
    KEY `idx_dedup_time` (`dedup_key`, `last_time`),
    KEY `idx_type_time` (`type`, `last_time`),
    KEY `idx_status` (`status`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='应用内系统告警（日志管理企业化增强：定时扫描判定落库，监控页展示 + 管理员 ack，去重冷却一行代表一段持续期）';

-- -------------------------------------------------------------------------------------
-- 2. 跑完怎么核对（纯只读，手工 source 时直接复制执行；走页面应用时语句结果会被丢弃）
--
--    2.1 表已建且列齐全：期望 13
--      SELECT COUNT(*) FROM information_schema.COLUMNS
--      WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'im_system_alert';
--
--    2.2 三个索引到位（主键 + idx_dedup_time + idx_type_time + idx_status，含 PRIMARY 共 4）：
--      SELECT INDEX_NAME FROM information_schema.STATISTICS
--      WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'im_system_alert' GROUP BY INDEX_NAME;
--
--    2.3 无种子、无权限点变更，无需清 Redis 鉴权缓存。
-- =====================================================================================
