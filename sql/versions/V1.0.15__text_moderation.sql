-- =====================================================================================
--  V1.0.15：新增 im_text_moderation_log 文字敏感词命中流水（审核记录·文字 + 客服警告）
--
--  ★增加：表 `im_text_moderation_log`（一条 = 一次聊天文本被遮罩的对照留痕）
--  ★修改：无（不动任何既有表、列与索引）
--  ★清除：无（本脚本不删任何数据；回滚段见 U1.0.15）
--
--  口径：
--   · 与图片表 im_moderation_log 分列：图片记的是模型判定（类别/概率/阈值/评分 + 隔离区图），
--     文字记的是遮罩对照（原文 / 遮罩后 / 命中词），字段几乎不重合，硬并一张会让图片侧一半列恒空。
--     继承 AuditEntity（只有 create_time/update_time，无 deleted，正文只增不改）。
--   · ★ 存 content_before（遮罩前原文）是一次刻意的越权放开：默认遮罩后原文哪都不留，
--     读它归 system:message:manage（与读聊天正文同级），而非图片记录用的 system:log。
--   · warn_* 四列是对判定的一次性补写（管理员经客服好友下发警告后回写），与图片表
--     evidence_file_id 同理：只有 NULL → 有值 / 0 → N 这一个方向，正文列永不回改。
--   · 写侧+读侧均落 im-message（数据产自发送链路）；不新增权限点——文字端点全挂既有
--     system:message:manage，故本脚本无 RBAC 种子、无需清鉴权缓存。
--   · 内容结构与 sql/im_schema.sql 第六节 im_text_moderation_log 逐字一致（仅多 IF NOT EXISTS）；
--     全新库跑全量脚本即可，本脚本给存量库用（后台「SQL 版本」页应用）。
--   · 回滚：U1.0.15__text_moderation.sql（DROP 表）。命中与警告是可追责留痕，非可再生运维事实，
--     若确需留档，回滚前人工 SELECT * 导出。
--   · 幂等：CREATE TABLE IF NOT EXISTS。
--   · ★应用顺序：先跑本脚本，再重启后端（后端实体先认识这张表会报 Table doesn't exist）。
-- =====================================================================================

-- -------------------------------------------------------------------------------------
-- 1. 文字敏感词命中流水表（表体自带幂等，重复应用不会撞「表已存在」）
-- -------------------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `im_text_moderation_log`
(
    `id`              BIGINT      NOT NULL COMMENT '主键（雪花，兼时间排序键）',
    `user_id`         BIGINT      NOT NULL COMMENT '发送用户 ID',
    `scene`           VARCHAR(32) NOT NULL COMMENT '文本场景：chat_send（发送）/ chat_edit（编辑）',
    `content_before`  TEXT        NOT NULL COMMENT '遮罩前原文（已 XSS 清洗但未遮词）',
    `content_after`   TEXT        NOT NULL COMMENT '遮罩后正文（实际落库与投递的内容）',
    `hit_words`       VARCHAR(500)         DEFAULT NULL COMMENT '命中的敏感词片段，逗号分隔（服务端去重限长）',
    `conversation_id` BIGINT               DEFAULT NULL COMMENT '会话 ID',
    `message_id`      BIGINT               DEFAULT NULL COMMENT '关联 im_message.id，便于后台跳转定位',
    `warn_count`      INT         NOT NULL DEFAULT 0 COMMENT '已发送警告次数（0 为从未警告）',
    `warn_time`       DATETIME             DEFAULT NULL COMMENT '最近一次警告时刻',
    `warn_content`    VARCHAR(500)         DEFAULT NULL COMMENT '最近一次警告正文（冗余留痕）',
    `warn_by`         BIGINT               DEFAULT NULL COMMENT '最近一次警告的后台操作人 ID',
    `create_time`     DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '命中时间',
    `update_time`     DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间（仅回写警告态时被动一次，正文列不回改）',
    PRIMARY KEY (`id`),
    -- 「这个人试过几次」：按用户过滤后天然按主键倒序取一页
    KEY `idx_user` (`user_id`, `id`),
    -- 按场景看分布（发送位 vs 编辑位）
    KEY `idx_scene` (`scene`, `id`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='文字敏感词命中流水（可查屏蔽前后与命中词；警告态可补写，正文只增不改）';

-- -------------------------------------------------------------------------------------
-- 2. 跑完怎么核对（纯只读，手工 source 时直接复制执行；走页面应用时语句结果会被丢弃）
--
--    2.1 表已建且列齐全：期望 14
--      SELECT COUNT(*) FROM information_schema.COLUMNS
--      WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'im_text_moderation_log';
--
--    2.2 索引到位（主键 + idx_user + idx_scene，含 PRIMARY 共 3）：
--      SELECT INDEX_NAME FROM information_schema.STATISTICS
--      WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'im_text_moderation_log' GROUP BY INDEX_NAME;
--
--    2.3 无种子、无权限点变更，无需清 Redis 鉴权缓存。
-- =====================================================================================
