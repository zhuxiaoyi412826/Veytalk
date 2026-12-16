package com.im.live.dto.req;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 追加章节请求（{@code POST /api/live/novel/book/{bookId}/chapters}）：一次往一本书里塞<b>一批</b>章节。
 *
 * <p>整本 TXT 导入被前端按「累计正文长度 ≤ 约 1.5M 字符」切成若干批，逐批调本接口；服务端在一个事务里
 * 把这一批章节全部落库、再原子回写书的 {@code chapter_count/word_count}。这样既绕开了逐章 {@code POST
 * /api/live/novel} 的 10/60s 限流，又保证「一批要么全进要么全不进」，不会出现半本书。
 *
 * <p>每章正文仍走 {@code WorkRules.content} 校验（非空 + ≤ {@code LiveNovel.CONTENT_MAX} 20 万字符，
 * 超限拒绝不截断）；{@link #MAX_CHAPTERS} 再夹一道「一批最多多少章」的护栏，防止一个请求塞爆内存。
 */
@Data
@Schema(description = "往一本书追加一批章节")
public class NovelChaptersAppendRequest implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 单批章节数上限：正常导入按正文长度分批远达不到，这里是防滥用的硬护栏 */
    public static final int MAX_CHAPTERS = 500;

    @Schema(description = "本批章节（顺序即导入顺序，按提交先后落库）")
    @NotEmpty(message = "章节列表不能为空")
    @Size(max = MAX_CHAPTERS, message = "一次最多追加 " + MAX_CHAPTERS + " 章")
    @Valid
    private List<ChapterItem> chapters;

    /**
     * 插入锚点（可空）：本批章节整体插到这本书某一章的<b>后面</b>（批内相对顺序不变）；
     * 缺省/空 = 追加到书尾（既有行为，整本 TXT 导入不传）。锚点章须真属于这本书，
     * 否则整批拒绝；新 sort 取锚点与后邻的中点，挤不出时服务层在事务内重排该书。
     */
    @Schema(description = "插入锚点章节 ID：本批整体插到该章后面；缺省追加到书尾", example = "1876543210987654321")
    private Long afterChapterId;

    /** 一章：标题可空（空则落「未命名章节」占位），正文必填且受 {@code WorkRules.content} 上限约束 */
    @Data
    @Schema(description = "单章内容")
    public static class ChapterItem implements Serializable {

        @Serial
        private static final long serialVersionUID = 1L;

        @Schema(description = "章节标题，可空", example = "第一章 长夜")
        @Size(max = 60, message = "章节标题最多 60 字")
        private String title;

        @Schema(description = "章节 Markdown 正文")
        @NotBlank(message = "章节正文不能为空")
        private String content;

        @Schema(description = "所属分卷名（V1.0.21，可空=无卷）", example = "第一卷 长夜将至")
        @Size(max = 60, message = "分卷名最多 60 字")
        private String volume;

        @Schema(description = "存为草稿（V1.0.21）：true 时章进草稿箱（不公开、不计入书壳章节数/字数），发布或到 publishAt 自动转正常", example = "false")
        private Boolean draft;

        @Schema(description = "草稿定时发布时间（仅 draft=true 生效）：到点由后端定时任务转正式发布；空=只手动发布", example = "2026-10-01T08:00:00")
        private LocalDateTime publishAt;

        @Schema(description = "作者有话说（V1.0.21，章末附言，可空）")
        @Size(max = 1000, message = "作者有话说最多 1000 字")
        private String authorNote;
    }
}
