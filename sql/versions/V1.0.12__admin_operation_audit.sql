-- =====================================================================================
--  V1.0.12：新增 im_admin_operation_log 审计表 + 权限点 135 system:audit（管理员操作留痕）
--
--  ★增加：表 `im_admin_operation_log`（仅追加 + SHA256 哈希链）；
--          权限点 135 `system:audit`；角色绑定 6035（admin 角色 1）
--  ★修改：无（不动任何既有表、列与索引）
--  ★清除：仅本脚本自己的种子（135 / 6035 先删后插，重复应用安全）
--
--  口径：
--   · 审计定位「系统级管理」，按 SPI 例外口径直接落 im-admin，不落业务模块；
--     全库此前没有任何操作审计表（多处注释「一期没有操作审计表」即指此）。
--   · seq 是全库「主键不用自增」约定的唯一例外（见 im_schema.sql 文件头约定第 1 条）：
--     哈希链要求链序 = 物理插入序，雪花 ID 并发下可能毫秒内乱序，用它排链会自我断链；
--     自增列本身不是业务编号，只服务链序，故不受该约定约束。
--   · 无 deleted 列、后端无任何 UPDATE / DELETE 端点：这张表只增不改，
--     防篡改靠 prev_hash / row_hash 哈希链 + /api/admin/audit/verify 重算验真。
--   · params 存脱敏后的请求 JSON（与 WebLogAspect 同款敏感字段脱敏），TEXT 长文截断。
--   · 内容结构与 sql/im_schema.sql 第二十一节逐字一致（仅多 IF NOT EXISTS）；
--     全新库跑两份全量脚本即可，本脚本给存量库用（后台「SQL 版本」页应用）。
--   · 回滚：U1.0.12__admin_operation_audit.sql（先落前像备份表，再 DROP 表 + 删种子）。
--   · 幂等：CREATE TABLE IF NOT EXISTS + 种子先 DELETE 再 INSERT。
--   · ★应用顺序：先跑本脚本，再重启后端（后端实体先认识这张表会报 Table doesn't exist）；
--     权限种子生效后必须点名 DEL `im:auth:perm:{adminUserId}` 与 `im:auth:role:{adminUserId}`
--     （禁止 FLUSHDB），否则最长 30 分钟后台看不到「操作审计」菜单。
-- =====================================================================================

-- -------------------------------------------------------------------------------------
-- 1. 审计表（表体自带幂等，重复应用不会撞「表已存在」）
-- -------------------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `im_admin_operation_log`
(
    `id`          BIGINT      NOT NULL COMMENT '主键（雪花，仅作唯一标识；链序看 seq）',
    `seq`         BIGINT      NOT NULL AUTO_INCREMENT COMMENT '链序号（全库唯一自增例外：哈希链要求链序=物理插入序，雪花并发会乱序自断链；不对外当业务编号用）',
    `admin_id`    BIGINT      NOT NULL COMMENT '操作人用户 ID（= im_user.id，后台账号）',
    `admin_name`  VARCHAR(64)          DEFAULT NULL COMMENT '冗余：操作时管理员账号名/昵称（账号后续注销或删除后仍可追责）',
    `module`      VARCHAR(32) NOT NULL COMMENT '模块：wallet / user / role / report / live / moment / dating / group / message / config / announcement / agreement / release / schema / feedback',
    `action`      VARCHAR(64) NOT NULL COMMENT '动作（@AdminOperation 注解声明，如 adjust / batch-adjust / frozen / ban / role-reset）',
    `target`      VARCHAR(128)         DEFAULT NULL COMMENT '对象标识（userId / roomId / msgId 等，批量操作逗号拼接）',
    `method`      VARCHAR(8)           DEFAULT NULL COMMENT 'HTTP 方法（仅写端点入审计：POST / PUT / DELETE）',
    `uri`         VARCHAR(255)         DEFAULT NULL COMMENT '请求 URI（不含查询串）',
    `params`      TEXT                 DEFAULT NULL COMMENT '脱敏后的请求参数 JSON（password/token/idCard 等打码，超长截断）',
    `result`      TINYINT     NOT NULL DEFAULT 1 COMMENT '结果：1 成功 0 失败（业务异常或 Result.code 非成功即 0）',
    `error_msg`   VARCHAR(512)         DEFAULT NULL COMMENT '失败原因（异常消息或 Result.msg，截断）',
    `cost_ms`     INT                  DEFAULT NULL COMMENT '接口耗时（毫秒）',
    `client_ip`   VARCHAR(64)          DEFAULT NULL COMMENT '客户端 IP（IPv6 最长 45 字符，留 64）',
    `user_agent`  VARCHAR(255)         DEFAULT NULL COMMENT 'User-Agent（洗成单行并截断）',
    `critical`    TINYINT     NOT NULL DEFAULT 0 COMMENT '高危：1 是（审计写失败则中止本次操作，fail-closed）0 否（fail-open，仅记 ERROR 告警）',
    `prev_hash`   CHAR(64)    NOT NULL DEFAULT '' COMMENT '上一行的 row_hash；链首行为 64 个 0 的创世值（service 单例锁串行取上一行）',
    `row_hash`    CHAR(64)    NOT NULL COMMENT 'SHA256(prev_hash ‖ module ‖ action ‖ admin_id ‖ target ‖ params ‖ result ‖ create_time 秒级 epoch)',
    `create_time` DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '操作时间',
    PRIMARY KEY (`id`),
    -- AUTO_INCREMENT 列必须落在某个键的首列，这条 UNIQUE 同时就是验链的范围扫索引（不再单设 idx_seq）
    UNIQUE KEY `uk_seq` (`seq`),
    KEY `idx_admin_time` (`admin_id`, `create_time`),
    KEY `idx_module_action` (`module`, `action`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='管理员操作审计日志（仅追加：SHA256 哈希链防篡改，后端无更新/删除端点，verify 接口重算链）';

-- -------------------------------------------------------------------------------------
-- 2. 权限点 135 与 admin 绑定（先删后插保幂等；两行都落在 im_data.sql 清理段的
--    `id < 10000` 种子区间内，重跑全量种子脚本时会被规整，无需特殊处理）
-- -------------------------------------------------------------------------------------
DELETE FROM `im_role_permission` WHERE `id` = 6035;
DELETE FROM `im_permission` WHERE `id` = 135;
INSERT INTO `im_permission` (`id`, `perm_code`, `perm_name`, `module`, `description`, `status`)
VALUES (135, 'system:audit', '后台操作审计', 'system', '后台操作审计日志的检索、详情与哈希链验真（只读+验真，无删除端点）', 1);
INSERT INTO `im_role_permission` (`id`, `role_id`, `permission_id`)
VALUES (6035, 1, 135);

-- -------------------------------------------------------------------------------------
-- 3. 跑完怎么核对（纯只读，手工 source 时直接复制执行；走页面应用时语句结果会被丢弃）
--
--    3.1 表已建且列齐全：期望 19
--      SELECT COUNT(*) FROM information_schema.COLUMNS
--      WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'im_admin_operation_log';
--
--    3.2 自增起点正常（空表应为 1）：
--      SELECT AUTO_INCREMENT FROM information_schema.TABLES
--      WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'im_admin_operation_log';
--
--    3.3 种子两行到位：期望各 1
--      SELECT * FROM im_permission WHERE id = 135;
--      SELECT * FROM im_role_permission WHERE id = 6035;
--
--    3.4 ★ 别忘了清 Redis（点名 DEL，禁止 FLUSHDB）：
--      im:auth:perm:{adminUserId} 与 im:auth:role:{adminUserId}
-- =====================================================================================
