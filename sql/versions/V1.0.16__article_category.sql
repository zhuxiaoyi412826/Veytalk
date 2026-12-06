-- =====================================================================================
--  V1.0.16：im_article 新增 category 列 + 分类字典灌 article 段种子（文章板块二级分类）
--
--  ★增加：列 `im_article.category` VARCHAR(32) NOT NULL DEFAULT '综合'（置于 title 之后）；
--         字典种子 10 行（im_live_video_category，type='article'，id 161~170）
--  ★修改：无（不改任何既有列的定义，也不动索引——分类过滤与图片/音乐/小说同口径，
--         走既有 idx_status_create 圈定 status 后内存过滤，不另建 category 索引）
--  ★清除：无
--
--  口径与配套：
--   · 文章板块此前没有分类：广场/我的列表无分类栏、撰写表单无分类选择。本版本把
--     图片/音乐/小说那套「字典表 im_live_video_category 按 type 分板块」的机制扩展到
--     文章：type='article' 一段字典驱动用户端分类栏与撰写下拉，后台在文章管理页
--     增删改/排序/启停（端点 /api/admin/article/category/**，复用既有 system:article:manage）。
--   · 列定义与 im_live_novel.category 逐字同口径：VARCHAR(32) NOT NULL DEFAULT '综合'，
--     存量文章自动落「综合」，不需要回填 UPDATE；服务端写入时留空兜底「综合」、超 32 截断。
--   · id 分段沿用 V1.0.6 的预留习惯（图片 101~110、音乐 121~130、小说 141~150），
--     文章占 161~170；每段首项固定「综合」，与列缺省值同一口径。
--   · 内容结构与 sql/im_schema.sql 的 im_article 建表块 + 字典种子块逐字一致；
--     全新库跑那两份全量脚本即可，不需要本脚本。本脚本给存量库用。
--   · 回滚：U1.0.16__article_category.sql（先落前像备份表，再 DROP COLUMN，再删种子）。
--   · 不需要清任何 Redis 键：不涉及 RBAC/权限（复用既有 system:article:manage），纯业务表加列 + 字典种子。
--   · 幂等写法（口径见 md/开发/SQL版本管理.md：information_schema 守卫的 ADD COLUMN + INSERT IGNORE）。
--     守卫用的 SET @var + PREPARE 依赖「同一连接连续执行」：页面 apply 逐条借还连接，
--     会话变量变 NULL 时 IF(NULL = 0, ...) 会走 else 分支静默跳过——所以守卫显式判 IS NULL
--     并指向一张不存在的表，宁可让 apply 炸在流水里，也不静默空转。
-- =====================================================================================

-- -------------------------------------------------------------------------------------
-- 1. im_article 补 category 列（放在 title 之后，与 im_schema.sql 的列序一致）。
--    NOT NULL DEFAULT '综合'：存量文章自动落「综合」，不需要额外的回填 UPDATE。
-- -------------------------------------------------------------------------------------
SET @col_cat = (SELECT COUNT(*) FROM information_schema.COLUMNS
                WHERE TABLE_SCHEMA = DATABASE()
                  AND TABLE_NAME = 'im_article'
                  AND COLUMN_NAME = 'category');
SET @ddl_cat = CASE
    -- 会话变量丢失 = 这两条 SET 不在同一个连接上，必须炸（见文件头「幂等写法」一段）
    WHEN @col_cat IS NULL THEN 'SELECT ''会话变量丢失，拒绝静默跳过'' FROM `im_v116_guard_conn_lost`'
    WHEN @col_cat = 0 THEN 'ALTER TABLE `im_article` ADD COLUMN `category` VARCHAR(32) NOT NULL DEFAULT ''综合'' COMMENT ''分类（文章板块二级分类标签），缺省 综合'' AFTER `title`'
    ELSE 'SELECT ''im_article.category 已存在，跳过'' AS msg' END;
PREPARE stmt FROM @ddl_cat;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- -------------------------------------------------------------------------------------
-- 2. 文章板块初始分类：id 161~170 一段，首项固定「综合」。INSERT IGNORE 保证重跑不报主键冲突；
--    运营后加的行 id 递增，多于 10 行是正常的。
-- -------------------------------------------------------------------------------------
INSERT IGNORE INTO `im_live_video_category` (`id`, `type`, `name`, `sort`, `status`) VALUES
(161, 'article', '综合', 1, 1), (162, 'article', '技术', 2, 1), (163, 'article', '生活', 3, 1),
(164, 'article', '随笔', 4, 1), (165, 'article', '教程', 5, 1), (166, 'article', '资讯', 6, 1),
(167, 'article', '书评', 7, 1), (168, 'article', '历史', 8, 1), (169, 'article', '心理', 9, 1),
(170, 'article', '职场', 10, 1);

-- -------------------------------------------------------------------------------------
-- 3. 跑完怎么核对（纯只读，手工 source 时直接复制执行；走页面应用时语句结果会被丢弃，
--    所以这几条刻意留成注释，不进 splitStatements 的语句列表）
--
--    3.1 列到位：应为 varchar(32) NOT NULL DEFAULT '综合'，且紧跟在 title 之后
--      SELECT COLUMN_NAME, COLUMN_TYPE, IS_NULLABLE, COLUMN_DEFAULT, ORDINAL_POSITION
--      FROM information_schema.COLUMNS
--      WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'im_article'
--      ORDER BY ORDINAL_POSITION;
--
--    3.2 存量文章都有分类（列刚加上时应全为 综合）
--      SELECT category, COUNT(*) FROM `im_article` GROUP BY category;
--
--    3.3 字典 article 段 10 行均启用
--      SELECT name, sort, status FROM `im_live_video_category`
--      WHERE type = 'article' ORDER BY sort;  -- 期望 10 行均 status=1
-- =====================================================================================
