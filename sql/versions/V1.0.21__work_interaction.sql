-- =====================================================================================
--  V1.0.21：全板块互动（收藏 / 点赞 / 评论 / 历史记录）+ 小说创作扩展（分卷 / 作者说 / 草稿定时）
--
--  ★增加：新表 4 张：im_work_favorite / im_work_like / im_work_comment / im_work_history
--         列 `like_count` INT NOT NULL DEFAULT 0，共 6 张表：
--           im_live_video / im_live_image / im_live_music / im_live_novel /
--           im_live_novel_book / im_article
--         im_live_novel 另加 3 列：volume VARCHAR(60)、author_note VARCHAR(2000)、
--           publish_at DATETIME
--  ★修改：im_live_novel.status 列注释追加 0=草稿语义（仅改 COMMENT，类型/缺省不动，MODIFY 幂等）
--  ★清除：无
--
--  口径与配套：
--   · 背景：视频/图片/音乐/文章/小说五板块统一加收藏、点赞、评论、历史记录；小说另加
--     分卷、作者有话说、草稿（status=0）与定时发布（publish_at）。board 列取值：
--     video / image / music / article / novel（im_live_novel 行：单篇或章节）/
--     novel_book（im_live_novel_book 书壳）。
--   · 三张关系表（收藏/点赞/历史）取消与覆盖都是物理删除或行内更新，唯一键即业务约束，
--     故不建 deleted 列；评论允许作者删行，但留 deleted 逻辑删位备后台追溯。
--   · like_count 是列表页显示用的反范式计数：点赞/取消在事务内 INSERT/DELETE
--     im_work_like 行并对目标表 like_count 原子 ±1，不做 COUNT(*) 回查。
--   · 历史唯一键 (user_id, board, target_id)：重复阅读只把 update_time 顶到最新（同一目标
--     只留一条）；小说的跨设备续读靠 novel 行的 book_id + progress（章内百分比）。
--   · title/cover_url 是收藏与历史行的展示快照（写入时服务端按 board 反查目标行落库），
--     目标改名/删除不回刷快照——列表要的是「当时收藏的那个名字」，点击仍以 target_id 现查。
--   · 不加 board 上的索引冗余：查询总带 user_id 或 (board, target_id) 前缀，见各表 KEY。
--   · 内容结构与 sql/im_schema.sql 各建表块逐字一致；全新库跑全量脚本即可。本脚本给存量库用。
--   · 回滚：U1.0.21__work_interaction.sql（DROP 4 张新表 + 守卫式 DROP 9 列；互动数据即表内容，
--     回滚即全部丢弃，动手前 mysqldump）。
--   · 不需要清任何 Redis 键：不涉及 RBAC/权限/配置，纯业务表变更。
--   · 幂等写法（口径见 md/SQL变更文档.md）：建表用 IF NOT EXISTS；加列用 information_schema
--     守卫 + PREPARE，重跑自动跳过。
-- =====================================================================================

-- 1/7 收藏表 ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `im_work_favorite`
(
    `id`          BIGINT       NOT NULL COMMENT '收藏记录 ID（雪花）',
    `user_id`     BIGINT       NOT NULL COMMENT '收藏人用户 ID',
    `board`       VARCHAR(16)  NOT NULL COMMENT '板块：video/image/music/article/novel/novel_book',
    `target_id`   BIGINT       NOT NULL COMMENT '被收藏对象 ID（板块对应表的主键；novel 含单篇与章节，novel_book 为书壳）',
    `title`       VARCHAR(200) NOT NULL DEFAULT '' COMMENT '收藏时快照的标题（目标改名不回刷，点击按 target_id 现查）',
    `cover_url`   VARCHAR(1024)         DEFAULT NULL COMMENT '收藏时快照的封面受控地址，可空',
    `create_time` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '收藏时间',
    `update_time` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    -- 一人对一目标只有一条：取消收藏物理删行，唯一键随即释放
    UNIQUE KEY `uk_user_board_target` (`user_id`, `board`, `target_id`),
    KEY `idx_board_target` (`board`, `target_id`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='全板块收藏（书架/喜欢），一行一条收藏关系';

-- 2/7 点赞表 ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `im_work_like`
(
    `id`          BIGINT   NOT NULL COMMENT '点赞记录 ID（雪花）',
    `user_id`     BIGINT   NOT NULL COMMENT '点赞人用户 ID',
    `board`       VARCHAR(16) NOT NULL COMMENT '板块：video/image/music/article/novel/novel_book',
    `target_id`   BIGINT   NOT NULL COMMENT '被点赞对象 ID（口径同 im_work_favorite）',
    `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '点赞时间',
    `update_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    -- 一人对一目标只赞一次；目标表 like_count 由服务层在同一事务内原子 ±1
    UNIQUE KEY `uk_user_board_target` (`user_id`, `board`, `target_id`),
    KEY `idx_board_target` (`board`, `target_id`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='全板块点赞（一人一目标一次），计数反范式写目标表 like_count';

-- 3/7 评论表 ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `im_work_comment`
(
    `id`                BIGINT       NOT NULL COMMENT '评论 ID（雪花）',
    `board`             VARCHAR(16)  NOT NULL COMMENT '板块：video/image/music/article/novel/novel_book',
    `target_id`         BIGINT       NOT NULL COMMENT '被评论对象 ID（口径同 im_work_favorite）',
    `user_id`           BIGINT       NOT NULL COMMENT '评论人用户 ID',
    `content`           VARCHAR(500) NOT NULL COMMENT '评论内容（服务端截 500 列宽，限流防刷）',
    `parent_id`         BIGINT       NOT NULL DEFAULT 0 COMMENT '父评论 ID：0 一级评论；仅一层楼中楼（回复的回复也挂顶层）',
    `reply_to_user_id`  BIGINT                DEFAULT NULL COMMENT '被回复人用户 ID（仅楼中楼有值，前端显示「回复 @某人」）',
    `status`            TINYINT      NOT NULL DEFAULT 1 COMMENT '状态：1 正常 2 已屏蔽（后台治理预留）',
    `create_time`       DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '评论时间',
    `update_time`       DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    `deleted`           TINYINT     NOT NULL DEFAULT 0 COMMENT '逻辑删除：0 未删除 1 已删除（作者自删/后台删）',
    PRIMARY KEY (`id`),
    -- 评论区主查询：某目标下按时间序分页
    KEY `idx_board_target_id` (`board`, `target_id`, `id`),
    KEY `idx_user_create` (`user_id`, `create_time`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='全板块评论（一层楼中楼），挂在 board+target_id 上';

-- 4/7 历史记录表（兼作小说跨设备续读进度） -------------------------------------------------
CREATE TABLE IF NOT EXISTS `im_work_history`
(
    `id`          BIGINT       NOT NULL COMMENT '历史行 ID（雪花）',
    `user_id`     BIGINT       NOT NULL COMMENT '浏览人用户 ID',
    `board`       VARCHAR(16)  NOT NULL COMMENT '板块：video/image/music/article/novel/novel_book',
    `target_id`   BIGINT       NOT NULL COMMENT '被浏览对象 ID（novel 板块为章节/单篇行 ID）',
    `book_id`     BIGINT       NOT NULL DEFAULT 0 COMMENT '小说续读专用：章节所属书 ID（0 非小说章节）；按书查「读到第几章」走本列',
    `progress`    INT          NOT NULL DEFAULT 0 COMMENT '阅读/观看进度百分比 0~100（小说为章内滚动位置，其余板块暂不维护，留 0）',
    `title`       VARCHAR(200) NOT NULL DEFAULT '' COMMENT '快照标题（同收藏表口径）',
    `cover_url`   VARCHAR(1024)         DEFAULT NULL COMMENT '快照封面受控地址，可空',
    `create_time` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '首次浏览时间',
    `update_time` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '最近浏览时间（列表按它倒序）',
    PRIMARY KEY (`id`),
    -- 一人对一目标只留一条：重复浏览只把 update_time 顶最新
    UNIQUE KEY `uk_user_board_target` (`user_id`, `board`, `target_id`),
    -- 「我的历史」分页与小说按书取续读进度（user_id + book_id 顶到最新一条）
    KEY `idx_user_update` (`user_id`, `update_time`),
    KEY `idx_user_book` (`user_id`, `book_id`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='全板块浏览历史（novel 板块带 book_id/progress 兼作跨设备续读）';

-- 5/7 六张作品/书表加 like_count ---------------------------------------------------------
-- 5.1 im_live_video
SET @has_col = (SELECT COUNT(*) FROM information_schema.COLUMNS
                WHERE TABLE_SCHEMA = DATABASE()
                  AND TABLE_NAME = 'im_live_video'
                  AND COLUMN_NAME = 'like_count');
SET @ddl = CASE
    WHEN @has_col IS NULL THEN 'SELECT ''会话变量丢失，不得往下执行'' FROM `im_v121_guard_conn_lost`'
    WHEN @has_col = 1 THEN 'SELECT ''im_live_video.like_count 已存在，跳过'' AS msg'
    ELSE 'ALTER TABLE `im_live_video` ADD COLUMN `like_count` INT NOT NULL DEFAULT 0 COMMENT ''点赞数（im_work_like 同事务原子 ±1 反范式计数）'' AFTER `play_count`'
    END;
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 5.2 im_live_image
SET @has_col = (SELECT COUNT(*) FROM information_schema.COLUMNS
                WHERE TABLE_SCHEMA = DATABASE()
                  AND TABLE_NAME = 'im_live_image'
                  AND COLUMN_NAME = 'like_count');
SET @ddl = CASE
    WHEN @has_col IS NULL THEN 'SELECT ''会话变量丢失，不得往下执行'' FROM `im_v121_guard_conn_lost`'
    WHEN @has_col = 1 THEN 'SELECT ''im_live_image.like_count 已存在，跳过'' AS msg'
    ELSE 'ALTER TABLE `im_live_image` ADD COLUMN `like_count` INT NOT NULL DEFAULT 0 COMMENT ''点赞数（im_work_like 同事务原子 ±1 反范式计数）'' AFTER `play_count`'
    END;
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 5.3 im_live_music
SET @has_col = (SELECT COUNT(*) FROM information_schema.COLUMNS
                WHERE TABLE_SCHEMA = DATABASE()
                  AND TABLE_NAME = 'im_live_music'
                  AND COLUMN_NAME = 'like_count');
SET @ddl = CASE
    WHEN @has_col IS NULL THEN 'SELECT ''会话变量丢失，不得往下执行'' FROM `im_v121_guard_conn_lost`'
    WHEN @has_col = 1 THEN 'SELECT ''im_live_music.like_count 已存在，跳过'' AS msg'
    ELSE 'ALTER TABLE `im_live_music` ADD COLUMN `like_count` INT NOT NULL DEFAULT 0 COMMENT ''点赞数（im_work_like 同事务原子 ±1 反范式计数）'' AFTER `play_count`'
    END;
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 5.4 im_live_novel
SET @has_col = (SELECT COUNT(*) FROM information_schema.COLUMNS
                WHERE TABLE_SCHEMA = DATABASE()
                  AND TABLE_NAME = 'im_live_novel'
                  AND COLUMN_NAME = 'like_count');
SET @ddl = CASE
    WHEN @has_col IS NULL THEN 'SELECT ''会话变量丢失，不得往下执行'' FROM `im_v121_guard_conn_lost`'
    WHEN @has_col = 1 THEN 'SELECT ''im_live_novel.like_count 已存在，跳过'' AS msg'
    ELSE 'ALTER TABLE `im_live_novel` ADD COLUMN `like_count` INT NOT NULL DEFAULT 0 COMMENT ''点赞数（单篇与章节共用，im_work_like 同事务原子 ±1）'' AFTER `play_count`'
    END;
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 5.5 im_live_novel_book
SET @has_col = (SELECT COUNT(*) FROM information_schema.COLUMNS
                WHERE TABLE_SCHEMA = DATABASE()
                  AND TABLE_NAME = 'im_live_novel_book'
                  AND COLUMN_NAME = 'like_count');
SET @ddl = CASE
    WHEN @has_col IS NULL THEN 'SELECT ''会话变量丢失，不得往下执行'' FROM `im_v121_guard_conn_lost`'
    WHEN @has_col = 1 THEN 'SELECT ''im_live_novel_book.like_count 已存在，跳过'' AS msg'
    ELSE 'ALTER TABLE `im_live_novel_book` ADD COLUMN `like_count` INT NOT NULL DEFAULT 0 COMMENT ''点赞数（推荐票口径，im_work_like 同事务原子 ±1）'' AFTER `word_count`'
    END;
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 5.6 im_article
SET @has_col = (SELECT COUNT(*) FROM information_schema.COLUMNS
                WHERE TABLE_SCHEMA = DATABASE()
                  AND TABLE_NAME = 'im_article'
                  AND COLUMN_NAME = 'like_count');
SET @ddl = CASE
    WHEN @has_col IS NULL THEN 'SELECT ''会话变量丢失，不得往下执行'' FROM `im_v121_guard_conn_lost`'
    WHEN @has_col = 1 THEN 'SELECT ''im_article.like_count 已存在，跳过'' AS msg'
    ELSE 'ALTER TABLE `im_article` ADD COLUMN `like_count` INT NOT NULL DEFAULT 0 COMMENT ''点赞数（im_work_like 同事务原子 ±1 反范式计数）'' AFTER `view_count`'
    END;
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 6/7 im_live_novel 创作扩展三列 -----------------------------------------------------------
-- 6.1 volume（分卷名）
SET @has_col = (SELECT COUNT(*) FROM information_schema.COLUMNS
                WHERE TABLE_SCHEMA = DATABASE()
                  AND TABLE_NAME = 'im_live_novel'
                  AND COLUMN_NAME = 'volume');
SET @ddl = CASE
    WHEN @has_col IS NULL THEN 'SELECT ''会话变量丢失，不得往下执行'' FROM `im_v121_guard_conn_lost`'
    WHEN @has_col = 1 THEN 'SELECT ''im_live_novel.volume 已存在，跳过'' AS msg'
    ELSE 'ALTER TABLE `im_live_novel` ADD COLUMN `volume` VARCHAR(60) DEFAULT NULL COMMENT ''所属分卷名（章内两级分组，NULL/空=无卷）'' AFTER `title`'
    END;
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 6.2 author_note（作者有话说）
SET @has_col = (SELECT COUNT(*) FROM information_schema.COLUMNS
                WHERE TABLE_SCHEMA = DATABASE()
                  AND TABLE_NAME = 'im_live_novel'
                  AND COLUMN_NAME = 'author_note');
SET @ddl = CASE
    WHEN @has_col IS NULL THEN 'SELECT ''会话变量丢失，不得往下执行'' FROM `im_v121_guard_conn_lost`'
    WHEN @has_col = 1 THEN 'SELECT ''im_live_novel.author_note 已存在，跳过'' AS msg'
    ELSE 'ALTER TABLE `im_live_novel` ADD COLUMN `author_note` VARCHAR(2000) DEFAULT NULL COMMENT ''作者有话说（章末附言，与正文分开存储、分开编辑）'' AFTER `content`'
    END;
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 6.3 publish_at（草稿定时发布）
SET @has_col = (SELECT COUNT(*) FROM information_schema.COLUMNS
                WHERE TABLE_SCHEMA = DATABASE()
                  AND TABLE_NAME = 'im_live_novel'
                  AND COLUMN_NAME = 'publish_at');
SET @ddl = CASE
    WHEN @has_col IS NULL THEN 'SELECT ''会话变量丢失，不得往下执行'' FROM `im_v121_guard_conn_lost`'
    WHEN @has_col = 1 THEN 'SELECT ''im_live_novel.publish_at 已存在，跳过'' AS msg'
    ELSE 'ALTER TABLE `im_live_novel` ADD COLUMN `publish_at` DATETIME DEFAULT NULL COMMENT ''草稿定时发布时间（status=0 且到点由定时任务转正式发布；NULL=不设定时）'' AFTER `hidden`'
    END;
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 7/7 status 列注释同步 0=草稿语义（只改注释，MODIFY 重跑无副作用） --------------------------------
ALTER TABLE `im_live_novel` MODIFY COLUMN `status` TINYINT NOT NULL DEFAULT 1
    COMMENT '状态：0 草稿（仅章节，作者可见，到 publish_at 或手动发布转 1）1 正常 2 已下架';
-- SELECT TABLE_NAME, COLUMN_NAME FROM information_schema.COLUMNS
--  WHERE TABLE_SCHEMA = DATABASE()
--    AND ((TABLE_NAME = 'im_live_novel' AND COLUMN_NAME IN ('like_count','volume','author_note','publish_at'))
--      OR (TABLE_NAME IN ('im_work_favorite','im_work_like','im_work_comment','im_work_history')))
--  ORDER BY TABLE_NAME;
