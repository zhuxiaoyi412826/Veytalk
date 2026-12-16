package com.im.live.dto.req;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;

/**
 * 修改章节请求（{@code PUT /api/live/novel/book/{bookId}/chapters/{chapterId}}）：只改单章的标题与正文。
 *
 * <p>与 {@link NovelChaptersAppendRequest.ChapterItem} 同形但语义不同：这里是<b>整章替换</b>
 * （content 是改完的最终正文，漏传即校验失败而不是清空），服务端重算该章字数/字节数，
 * 并把字数差回写进书壳的 {@code word_count} 汇总——不复用单篇的 {@code LiveNovelCreateRequest}，
 * 因为那份带 category/封面字段，而章节的分类与封面归书壳管，章上不开放改。
 */
@Data
@Schema(description = "修改一本书的单章（标题/正文，V1.0.21 另带分卷/作者有话说）")
public class NovelChapterUpdateRequest implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @Schema(description = "章节标题，可空（空则落「未命名章节」占位）", example = "第一章 长夜")
    @Size(max = 60, message = "章节标题最多 60 字")
    private String title;

    @Schema(description = "章节 Markdown 正文（改完的最终正文）")
    @NotBlank(message = "章节正文不能为空")
    private String content;

    @Schema(description = "所属分卷名（V1.0.21，传空串=清除卷归属）", example = "第一卷 长夜将至")
    @Size(max = 60, message = "分卷名最多 60 字")
    private String volume;

    @Schema(description = "作者有话说（V1.0.21，章末附言，传空串=清除）")
    @Size(max = 1000, message = "作者有话说最多 1000 字")
    private String authorNote;
}
