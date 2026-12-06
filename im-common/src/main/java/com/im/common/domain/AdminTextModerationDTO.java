package com.im.common.domain;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 后台文字审核记录的一行，由 im-message 从 {@code im_text_moderation_log} 组装。
 *
 * <p>{@code contentBefore} 是<b>遮罩前的原文</b>（已 XSS 清洗但未遮词），{@code contentAfter} 是
 * 实际落库并投递出去的遮罩后正文——两者并列正是本功能的核心：管理员据此判断遮得对不对。
 * 存原文是刻意放开的一次越权（默认遮罩后原文哪都不留），所以这一屏的读权限被抬到
 * {@code system:message:manage}（读聊天正文那一档），而不是图片记录用的 {@code system:log}。
 *
 * <p>分页返回时 {@code contentBefore/contentAfter} 会被截断并置 {@code contentTruncated=true}
 * （一行几十条没必要吐全文）；全文走 {@code detail} 单独取，那个动作会留一行只读审计。
 *
 * <p>{@code nickname} 查询时经 {@code UserQuerySpi} 回填，注销用户显示占位。
 * {@code warn*} 四项是警告态：一条记录可被多次警告，只留最近一次的文案/操作人/时刻与累计次数。
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class AdminTextModerationDTO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 流水 ID（雪花） */
    private Long id;

    /** 发送用户 ID */
    private Long userId;

    /** 用户昵称（查询时回填，注销用户显示占位） */
    private String nickname;

    /** 文本场景：chat_send / chat_edit */
    private String scene;

    /** 遮罩前原文（分页可能截断，看 contentTruncated） */
    private String contentBefore;

    /** 遮罩后正文（实际投递内容） */
    private String contentAfter;

    /** 命中的敏感词片段（已去重限长），可空 */
    private List<String> hitWords;

    /** 会话 ID，可空 */
    private Long conversationId;

    /** 关联的消息 ID，可空（供后台跳转定位） */
    private Long messageId;

    /** 分页返回时正文是否被截断；detail 恒为 false */
    private boolean contentTruncated;

    /** 已发送警告次数（0 表示从未警告） */
    private Integer warnCount;

    /** 最近一次警告时刻，可空 */
    private LocalDateTime warnTime;

    /** 最近一次警告正文，可空 */
    private String warnContent;

    /** 最近一次警告的后台操作人 ID，可空 */
    private Long warnBy;

    /** 命中时间 */
    private LocalDateTime createTime;
}
