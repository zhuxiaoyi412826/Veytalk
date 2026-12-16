package com.im.live.dto.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 评论区的一行（V1.0.21）：一级评论与楼中楼共用，前端按 parentId!=0 分组缩进。
 *
 * <p>昵称/头像经 {@code UserQuerySpi} 批量补全（与被回复人同一批），{@code mine} 由服务端判定
 * ——前端据此决定是否给删除按钮，口径同各作品 VO。
 */
@Data
@Schema(description = "评论一行（含评论人信息与回复目标）")
public class WorkCommentVO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @Schema(description = "评论 ID")
    private Long id;

    @Schema(description = "父评论 ID：0 一级评论；非 0 恒为顶层评论 ID（一层楼中楼）")
    private Long parentId;

    @Schema(description = "评论人用户 ID")
    private Long userId;

    @Schema(description = "评论人昵称")
    private String nickname;

    @Schema(description = "评论人头像")
    private String avatar;

    @Schema(description = "评论内容")
    private String content;

    @Schema(description = "被回复人用户 ID（仅楼中楼有值）")
    private Long replyToUserId;

    @Schema(description = "被回复人昵称（仅楼中楼有值，前端显示「回复 @某人」）")
    private String replyToName;

    @Schema(description = "评论时间")
    private LocalDateTime createTime;

    @Schema(description = "当前用户是否评论作者（可删自己的）")
    private Boolean mine;
}
