package com.im.live.dto.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;

/**
 * 当前用户对某批目标的互动状态（V1.0.21 批量查询，信息流卡片一次拉一页）。
 *
 * <p>列表接口刻意不为每卡片回查互动态（五个板块的分页查询各自join两张互动表不值得），
 * 前端渲染完一页后按 board + ids 调一次 {@code GET /api/live/interaction/status} 补齐。
 */
@Data
@Schema(description = "对目标的收藏/点赞状态（当前登录用户视角）")
public class WorkInteractStatusVO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @Schema(description = "是否已收藏")
    private Boolean favorited;

    @Schema(description = "当前用户是否已点赞")
    private Boolean liked;

    @Schema(description = "目标表反范式点赞数（全员可见的展示值）")
    private Integer likeCount;
}
