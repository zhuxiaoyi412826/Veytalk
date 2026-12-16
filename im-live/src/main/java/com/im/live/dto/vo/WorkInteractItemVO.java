package com.im.live.dto.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 「我的收藏」/「浏览历史」/「小说续读进度」共用的列表行（V1.0.21）。
 *
 * <p>title/coverUrl 来自关系行写入时的快照（不回刷），前端点击一律按 {@link #board} +
 * {@link #targetId} 现查目标：novel_book → 章节页、novel → 阅读页（bookId>0 时头部可回书壳页），
 * 其余板块回各自信息流定位。
 */
@Data
@Schema(description = "收藏/历史列表行（快照标题封面 + 定位信息）")
public class WorkInteractItemVO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @Schema(description = "板块：video/image/music/article/novel/novel_book")
    private String board;

    @Schema(description = "目标 ID（novel 板块为章节/单篇行 ID）")
    private Long targetId;

    @Schema(description = "小说续读：章节所属书 ID（0 非小说章节）")
    private Long bookId;

    @Schema(description = "阅读/观看进度百分比 0~100（未维护时为 0）")
    private Integer progress;

    @Schema(description = "快照标题")
    private String title;

    @Schema(description = "快照封面受控地址，可空")
    private String coverUrl;

    @Schema(description = "收藏列表为收藏时间；历史列表为最近浏览时间；进度行为最近一次上报时间")
    private LocalDateTime time;
}
