package com.im.live.dto.req;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;

/**
 * 发表评论 / 回复的入参（V1.0.21 全板块评论）。
 *
 * <p>board 与 targetId 走 URL 路径段，不在 body 里重复——否则「body.board 与 path.board 不一致」
 * 会多出一条必须防的歧义。
 */
@Data
@Schema(description = "发表评论：content 必填 ≤500 字；回复时带 parentId（顶层或楼中楼都归一到顶层评论 ID）")
public class CommentAddRequest implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @NotBlank(message = "评论内容不能为空")
    @Size(max = 500, message = "评论内容最多 500 字")
    @Schema(description = "评论内容", requiredMode = Schema.RequiredMode.REQUIRED)
    private String content;

    @Schema(description = "被回复的评论 ID：0/空=一级评论；楼中楼传顶层评论 ID")
    private Long parentId;
}
