-- =====================================================================================
--  V1.0.10：im_user 增加违规标记三列（后台用户管理：代改资料与违规重置的地基）
--
--  ★增加：列 `im_user.violation_type` / `im_user.violation_reason` / `im_user.violation_time`
--  ★修改：无（不动任何既有列的定义与索引）
--  ★清除：无（不删数据、不动种子）
--
--  口径：
--   · 这三列只服务一件事：后台把昵称/头像判违规后，用户的名字要「以随机用户名代替」
--     一段可见的时期（用户原话），直到他本人重新设置资料才自动解除。没有列，
--     「解除」就没有判据——改回原名的人也可能是别人顶号改的。
--   · violation_type 是位标记而不是枚举：1 昵称违规、2 头像违规、3 两者。
--     用户只重设了昵称时清掉 bit1、头像 bit2 保留，两件事各自解除互不牵连；
--     用枚举表达「只违规其一」会在另一半解除时把整条记录抹掉。
--   · 昵称被重置成「用户+4 位随机数」是<b>真实改写 im_user.nickname</b>，不是展示层遮罩：
--     全站几十处昵称渲染都从用户简报取数，展示层遮罩要么漏一处、要么把缓存体系改一遍。
--     原始违规昵称不保留（它本身就是不该再传播的内容），事由写在 violation_reason 里可查。
--   · 不涉及 RBAC：三处新端点全部挂在既有权限点 system:user:manage 下，
--     积分调整复用 /api/admin/wallet/{userId}/adjust（system:wallet），
--     因此本版<b>不加权限点、不需要清任何 Redis 键</b>。
--   · 内容结构与 sql/im_schema.sql 的 im_user 建表段逐字一致；全新库跑两份全量脚本即可，
--     本脚本给存量库用。
--   · 回滚：U1.0.10__admin_user_manage.sql（先落前像备份表，再 DROP 三列）。
--   · 幂等：ADD COLUMN 用 information_schema 守卫（先例 V1.0.8），重复应用安全。
--   · ★ 应用顺序：先跑本脚本，再重启后端。列没建好而后端已更新时，
--     后台用户列表与登录都会在 MyBatis 映射新字段时报 Unknown column。
-- =====================================================================================

-- -------------------------------------------------------------------------------------
-- 1. im_user 加三列（守卫：violation_type 在则整段跳过——三列同批添加，不存在加了一半）
-- -------------------------------------------------------------------------------------
SET @col_violation = (SELECT COUNT(*) FROM information_schema.COLUMNS
                      WHERE TABLE_SCHEMA = DATABASE()
                        AND TABLE_NAME = 'im_user'
                        AND COLUMN_NAME = 'violation_type');
SET @ddl = CASE
    WHEN @col_violation IS NULL THEN 'SELECT ''会话变量丢失，拒绝静默跳过'' FROM `im_u1010_guard_conn_lost`'
    WHEN @col_violation = 1 THEN 'SELECT ''im_user 违规三列已存在，跳过'' AS msg'
    ELSE 'ALTER TABLE `im_user`
          ADD COLUMN `violation_type`   TINYINT      NOT NULL DEFAULT 0 COMMENT ''违规标记位：bit0(1) 昵称违规已重置为随机用户名 bit1(2) 头像违规已清除；0=无标记，用户重新设置对应资料后自动清位'' AFTER `disable_until`,
          ADD COLUMN `violation_reason` VARCHAR(200)          DEFAULT NULL COMMENT ''违规标记事由（后台管理员填写，随 notify 帧送达用户本人）'' AFTER `violation_type`,
          ADD COLUMN `violation_time`   DATETIME              DEFAULT NULL COMMENT ''最近一次违规标记时间；violation_type=0 时为本版遗留值，展示以 type 为准'' AFTER `violation_reason`'
    END;
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- -------------------------------------------------------------------------------------
-- 2. 跑完怎么核对（纯只读，手工 source 时直接复制执行；走页面应用时语句结果会被丢弃）
--
--    2.1 三列到位：期望 3
--      SELECT COUNT(*) FROM information_schema.COLUMNS
--      WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'im_user'
--        AND COLUMN_NAME IN ('violation_type', 'violation_reason', 'violation_time');
--
--    2.2 存量行默认值正确（全部应为 0，没有历史用户被误标）：期望 0 行
--      SELECT id FROM im_user WHERE violation_type <> 0 LIMIT 5;
-- =====================================================================================
