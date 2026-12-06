package com.im.message.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.im.common.entity.AuditEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.io.Serial;
import java.time.LocalDateTime;

/**
 * 文字敏感词命中流水，对应 {@code im_text_moderation_log}。
 *
 * <p>聊天文本在发送链路里被 {@code SensitiveWordFilter} 遮罩时就近留痕：落库的
 * {@code im_message.content} 已是遮罩后的，「屏蔽前原文 + 命中词」只在遮罩那一刻可得，
 * 错过就再也拿不到，所以必须在遮罩点把它写进这张表，供后台「审核记录 · 文字」查阅并下发警告。
 *
 * <p>与图片审核表 {@code im_moderation_log} 分列：图片记的是模型判定（类别/概率/阈值/评分 +
 * 隔离区图），文字记的是遮罩对照（原文/遮罩后/命中词），字段几乎不重合，硬并一张会让图片侧一半列恒空。
 *
 * <p>继承 {@link AuditEntity}：正文列只增不改。唯一的补写是 {@code warn_*} 四列——管理员经客服
 * 好友下发警告后回写，与图片表 {@code evidence_file_id} 同理，是对判定的一次性补写而非涂改。
 *
 * <p>{@link #hitWords} 存服务端清洗后的命中词逗号串（去重限长，见 {@code SensitiveWordFilter.MaskResult}），
 * 读取时由 SPI 侧再拆回列表。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("im_text_moderation_log")
public class TextModerationLog extends AuditEntity {

    @Serial
    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    /** 发送用户 ID */
    private Long userId;

    /** 文本场景：chat_send（发送）/ chat_edit（编辑） */
    private String scene;

    /** 遮罩前原文（已 XSS 清洗但未遮词） */
    private String contentBefore;

    /** 遮罩后正文（实际落库与投递的内容） */
    private String contentAfter;

    /** 命中的敏感词片段，逗号分隔（服务端去重限长） */
    private String hitWords;

    /** 会话 ID */
    private Long conversationId;

    /** 关联 im_message.id，便于后台跳转定位 */
    private Long messageId;

    /** 已发送警告次数（0 为从未警告） */
    private Integer warnCount;

    /** 最近一次警告时刻 */
    private LocalDateTime warnTime;

    /** 最近一次警告正文（冗余留痕） */
    private String warnContent;

    /** 最近一次警告的后台操作人 ID */
    private Long warnBy;
}
