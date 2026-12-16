package com.im.live.dto.req;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;

/**
 * 浏览历史上报入参（V1.0.21）。同一 (board, targetId) 重复上报只把最近浏览时间顶新；
 * 小说章节另带 bookId 与章内 progress，兼作跨设备续读进度。
 */
@Data
@Schema(description = "浏览历史上报：board + targetId 定位对象；小说续读另带 bookId 与 progress")
public class HistoryRecordRequest implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @NotNull(message = "board 不能为空")
    @Schema(description = "板块：video/image/music/article/novel/novel_book", requiredMode = Schema.RequiredMode.REQUIRED)
    private String board;

    @NotNull(message = "targetId 不能为空")
    @Schema(description = "被浏览对象 ID（novel 板块为章节/单篇行 ID）", requiredMode = Schema.RequiredMode.REQUIRED)
    private Long targetId;

    @Schema(description = "小说续读专用：章节所属书 ID（0/空 表示非小说章节）")
    private Long bookId;

    @Schema(description = "阅读/观看进度百分比 0~100（服务端夹取；非小说可空留 0）")
    private Integer progress;
}
