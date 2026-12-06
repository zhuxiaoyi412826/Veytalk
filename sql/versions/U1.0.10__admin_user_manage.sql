-- =====================================================================================
--  U1.0.10：回滚「im_user 违规标记三列」（配套 V1.0.10__admin_user_manage.sql）
--
--  ★清除：列 `im_user.violation_type` / `im_user.violation_reason` / `im_user.violation_time`
--         （连同所有在途违规标记：被重置为随机昵称的用户回滚后仍是随机昵称，
--          原始昵称 V1.0.10 本来就没存，回滚也找不回来）
--  ★增加：前像备份表 `im_user_violation_bak_20261129`（只存 id + 三列）
--         （★ 这张表只在回滚时存在，故意不并回 sql/im_schema.sql，先例见 im_user_ban_bak_20261026）
--  ★修改：无
--
--  回滚之前要看清楚的三件事：
--   1. **MySQL 的 DDL 隐式提交、不可回卷**。DROP COLUMN 一执行，在途违规标记就没了，
--      唯一找回途径是第 1 段备份表。备份与拆列都有 information_schema 守卫，
--      第 1 段没跑成不许往下走。
--   2. **只拆这三列，im_user 行一张不删**。被重置成「用户XXXX」的昵称是真实改写，
--      回滚列不会把昵称还原——要还原只能事先手工备份 nickname，本回滚不提供该能力。
--   3. **回滚后代码必须同步退回**：User.violationType / AdminUserSpi.markViolation /
--      后台用户详情弹窗与 im-ui 的违规横幅都引用这三列，列拆了代码没退，
--      后台用户列表直接 1054 Unknown column。列与代码同批回退。
--
--  幂等：两段都可重复执行，半途失败后可直接重试回滚（台账在 U 失败时保持 APPLIED）。
-- =====================================================================================

-- -------------------------------------------------------------------------------------
-- 1. 前像备份（必须第一步，且必须在第 2 段拆列之前）
-- -------------------------------------------------------------------------------------
SET @col_violation = (SELECT COUNT(*) FROM information_schema.COLUMNS
                      WHERE TABLE_SCHEMA = DATABASE()
                        AND TABLE_NAME = 'im_user'
                        AND COLUMN_NAME = 'violation_type');
SET @bak = CASE
    WHEN @col_violation IS NULL THEN 'SELECT ''会话变量丢失，未备份不得往下 DROP'' FROM `im_u1010_guard_conn_lost`'
    WHEN @col_violation = 0 THEN 'SELECT ''im_user.violation_type 已不在，前像备份跳过'' AS msg'
    ELSE 'CREATE TABLE IF NOT EXISTS `im_user_violation_bak_20261129` AS SELECT `id`, `violation_type`, `violation_reason`, `violation_time` FROM `im_user`' END;
PREPARE stmt FROM @bak;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- -------------------------------------------------------------------------------------
-- 2. 拆列（三列同批拆，守卫只看第一列）
-- -------------------------------------------------------------------------------------
SET @ddl = CASE
    WHEN @col_violation IS NULL THEN 'SELECT ''会话变量丢失，拒绝静默跳过'' FROM `im_u1010_guard_conn_lost`'
    WHEN @col_violation = 0 THEN 'SELECT ''im_user 违规三列已不在，跳过'' AS msg'
    ELSE 'ALTER TABLE `im_user`
          DROP COLUMN `violation_type`,
          DROP COLUMN `violation_reason`,
          DROP COLUMN `violation_time`' END;
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- -------------------------------------------------------------------------------------
-- 3. 跑完怎么核对（纯只读）
--
--    3.1 三列已不在：期望 0
--      SELECT COUNT(*) AS still_there FROM information_schema.COLUMNS
--      WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'im_user'
--        AND COLUMN_NAME IN ('violation_type', 'violation_reason', 'violation_time');
--
--    3.2 备份表在位且行数等于用户数
--      SELECT COUNT(*) AS bak_rows FROM `im_user_violation_bak_20261129`;
-- =====================================================================================
