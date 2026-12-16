-- =====================================================================================
--  V1.0.22：新增后台权限点 136 system:comment:manage（全板块作品评论治理）
--
--  ★增加：权限点 136 `system:comment:manage`；角色绑定 6036（admin 角色 1）
--  ★修改：无（不动任何既有表、列与索引）
--  ★清除：仅本脚本自己的种子（136 / 6036 先删后插，重复应用安全）
--
--  口径：
--   · 本脚本无 DDL：被治理的表 im_work_comment 已随互动功能建在 V1.0.21，这里只补一扇后台门。
--   · 为什么单独一个点而不并入 system:moment:manage：那是 im_moment_comment（动态评论），
--     这是 im_work_comment（挂在视频/图片/音乐/文章/小说/书籍六板块作品上），两张表两套处置逻辑，
--     并一屏会让值班人看不清在处理哪一份，也无法「只给作品评论、不给动态」。
--   · 伞权限 system:manage 通配不到本点（Sa-Token 字符串精确匹配），故必须显式绑给 admin。
--   · 幂等：种子先 DELETE 再 INSERT。两行都落在 im_data.sql 清理段的 `id < 10000` 种子区间内，
--     重跑全量种子脚本时会被规整，无需特殊处理。
--   · 回滚：U1.0.22__admin_work_comment.sql（仅删种子，无表可撤）。
--   · ★应用后：后端已带评论管理端点（重启即生效），但权限种子生效后必须点名 DEL
--     `im:auth:perm:{adminUserId}` 与 `im:auth:role:{adminUserId}`（禁止 FLUSHDB），
--     否则最长 30 分钟后台看不到「评论管理」菜单，且菜单缺失与「脚本没跑」表现一模一样。
-- =====================================================================================

-- -------------------------------------------------------------------------------------
-- 1. 权限点 136 与 admin 绑定（先删后插保幂等）
-- -------------------------------------------------------------------------------------
DELETE FROM `im_role_permission` WHERE `id` = 6036;
DELETE FROM `im_permission` WHERE `id` = 136;
INSERT INTO `im_permission` (`id`, `perm_code`, `perm_name`, `module`, `description`, `status`)
VALUES (136, 'system:comment:manage', '后台评论管理', 'system', '全板块作品评论（视频/图片/音乐/文章/小说/书籍）的检索、屏蔽/取消屏蔽与删除', 1);
INSERT INTO `im_role_permission` (`id`, `role_id`, `permission_id`)
VALUES (6036, 1, 136);

-- -------------------------------------------------------------------------------------
-- 2. 跑完怎么核对（纯只读，手工 source 时直接复制执行；走页面应用时语句结果会被丢弃）
--
--    2.1 种子两行到位：期望各 1
--      SELECT * FROM im_permission WHERE id = 136;
--      SELECT * FROM im_role_permission WHERE id = 6036;
--
--    2.2 ★ 别忘了清 Redis（点名 DEL，禁止 FLUSHDB）：
--      im:auth:perm:{adminUserId} 与 im:auth:role:{adminUserId}
-- =====================================================================================
