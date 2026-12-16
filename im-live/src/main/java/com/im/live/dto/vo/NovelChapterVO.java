package com.im.live.dto.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 章节网格里的一格（{@code GET /api/live/novel/book/{bookId}/chapters} 的一行）。
 *
 * <p><b>刻意不含正文</b>：一本书动辄几十上百章，一次把所有章节正文拉回来就是内存黑洞；
 * 网格只展示标题/字数，点某一章时才用 {@link #id} 走既有的 {@code GET /api/live/novel/{id}} 取正文。
 * 这与 {@code WorkVO} 列表不带 {@code content} 是同一条性能纪律。
 */
@Data
@Schema(description = "章节网格里的一章（不含正文）")
public class NovelChapterVO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @Schema(description = "章节作品 ID（即 im_live_novel.id），点它进阅读器")
    private Long id;

    @Schema(description = "章节标题")
    private String title;

    @Schema(description = "所属分卷名（V1.0.21）：空=无卷，前端按首次出现序插卷标题行")
    private String volume;

    @Schema(description = "状态：0 草稿（仅作者可见）1 正常 2 已下架")
    private Integer status;

    @Schema(description = "草稿定时发布时间（V1.0.21）：status=0 且非空表示到点自动发布")
    private LocalDateTime publishAt;

    @Schema(description = "本章字数（草稿章不计入书壳汇总，仅本行展示）")
    private Integer wordCount;

    @Schema(description = "发布时间（雪花 ID 升序即导入顺序，本列仅作展示）")
    private LocalDateTime createTime;
}
