-- =====================================================================================
--  U1.0.16：回滚「im_article.category + 字典 article 段种子」（配套 V1.0.16__article_category.sql）
--
--  ★清除：列 `im_article.category`；字典种子 id 161~170（type='article'，仅删本版本自己灌的段）
--  ★增加：前像备份表 `im_article_category_bak_20261207`（只存 id + category 两列）
--         （★ 这张表只在回滚时存在，故意不并回 sql/im_schema.sql，先例见 im_user_ban_bak_20261026）
--  ★修改：无
--
--  回滚之前要看清楚的三件事：
--   1. **MySQL 的 DDL 隐式提交、不可回卷**。DROP COLUMN 一执行，每篇文章挂的分类就没了，
--      唯一的找回途径是第 1 段的备份表。备份表是回滚当场才建的——第 1 段没跑成就不许往下走，
--      所以守卫在 @col_cat IS NULL（会话变量丢失）时直接炸，绝不静默跳到 DROP。
--   2. **只回滚分类这一列与自己的种子，文章行本身一篇不删**。运营在字典里后加的行
--      （id > 170 或 id 不在 161~170 的 article 行）不删——那是运营的劳动，不是本版本的种子；
--      删整段 type='article' 会把运营后加的分类一起蒸发。
--   3. **回滚后代码必须同步退回**：Article.category / ArticleVO.category / 广场分类过滤 /
--      后台分类管理端点都会引用这一列，列拆了而代码没退，接口直接 1054 Unknown column。
--      列与代码同批回退，没有「只回库不回码」的安全做法。
--
--  幂等：各段都可重复执行，半途失败后可直接重试回滚（台账在 U 失败时保持 APPLIED）。
--        特别是第 1 段——若上一次已经把列拆了、卡在别处，重试时源列不存在，
--        CTAS 会报 1054，所以备份与拆列都用 information_schema 守卫。
-- =====================================================================================

-- -------------------------------------------------------------------------------------
-- 1. 前像备份（必须第一步，且必须在第 2 段拆列之前）：只存 id 与 category 两列，
--    整表拷一遍是浪费——文章正文与封面都还在 im_article / im_file 里，
--    这次回滚唯一会丢的就是分类这一个文本列。
-- -------------------------------------------------------------------------------------
SET @col_cat = (SELECT COUNT(*) FROM information_schema.COLUMNS
                WHERE TABLE_SCHEMA = DATABASE()
                  AND TABLE_NAME = 'im_article'
                  AND COLUMN_NAME = 'category');
SET @bak = CASE
    WHEN @col_cat IS NULL THEN 'SELECT ''会话变量丢失，未备份不得往下 DROP'' FROM `im_u116_guard_conn_lost`'
    WHEN @col_cat = 0 THEN 'SELECT ''im_article.category 已不在，前像备份跳过'' AS msg'
    ELSE 'CREATE TABLE IF NOT EXISTS `im_article_category_bak_20261207` AS SELECT `id`, `category` FROM `im_article`' END;
PREPARE stmt FROM @bak;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- -------------------------------------------------------------------------------------
-- 2. 拆列
-- -------------------------------------------------------------------------------------
SET @ddl = CASE
    WHEN @col_cat IS NULL THEN 'SELECT ''会话变量丢失，拒绝静默跳过'' FROM `im_u116_guard_conn_lost`'
    WHEN @col_cat = 0 THEN 'SELECT ''im_article.category 已不在，跳过'' AS msg'
    ELSE 'ALTER TABLE `im_article` DROP COLUMN `category`' END;
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- -------------------------------------------------------------------------------------
-- 3. 删本版本自己灌的字典种子（id 161~170 且 type='article' 双条件，误伤不到别的板块；
--    运营后加的行 id 递增出段，保留）。DELETE 天然幂等，重跑删 0 行不报错。
-- -------------------------------------------------------------------------------------
DELETE FROM `im_live_video_category` WHERE `id` BETWEEN 161 AND 170 AND `type` = 'article';

-- -------------------------------------------------------------------------------------
-- 4. 跑完怎么核对（纯只读，手工 source 时直接复制执行；走页面回滚时语句结果会被丢弃）
--
--    4.1 列已不在：期望 0
--      SELECT COUNT(*) AS still_there FROM information_schema.COLUMNS
--      WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'im_article' AND COLUMN_NAME = 'category';
--
--    4.2 备份表在位且行数等于文章行数（万一要恢复分类，从这里 UPDATE 回去）
--      SELECT COUNT(*) AS bak_rows FROM `im_article_category_bak_20261207`;
--
--    4.3 字典 article 段只剩运营后加的行（本版本种子 10 行已不在）
--      SELECT id, name FROM `im_live_video_category` WHERE type = 'article';
--
--    4.4 真要恢复分类时的手工 SQL（不在本脚本内执行）
--      -- ALTER TABLE `im_article` ADD COLUMN `category` VARCHAR(32) NOT NULL DEFAULT '综合'
--      --   COMMENT '分类（文章板块二级分类标签），缺省 综合' AFTER `title`;
--      -- UPDATE `im_article` a JOIN `im_article_category_bak_20261207` b ON b.id = a.id
--      --   SET a.category = b.category;
-- =====================================================================================
