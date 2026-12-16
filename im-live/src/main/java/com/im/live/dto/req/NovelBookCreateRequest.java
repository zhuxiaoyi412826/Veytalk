package com.im.live.dto.req;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;

/**
 * 建书请求（{@code POST /api/live/novel/book}）：只建<b>书的壳</b>（书名/分类/摘要/封面），
 * 章节随后由 {@link NovelChaptersAppendRequest} 分批追加。
 *
 * <p>把「建书」与「传章节」拆成两步而不是一次性大请求，是为了绕开逐章发布的限流：整本 TXT 导入
 * 改成「建书一次 → 按累计正文长度分批追加章节」，一次可导任意章数。所有字段皆可空——书名留空落
 * 「未命名小说」、分类留空落「综合」，兜底口径与 {@link LiveNovelCreateRequest} 同源（见 {@code WorkRules}）。
 */
@Data
@Schema(description = "建书请求（不含正文，章节另行追加）")
public class NovelBookCreateRequest implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @Schema(description = "书名，可空——空则落「未命名小说」", example = "我们生活在南京")
    @Size(max = 60, message = "书名最多 60 字")
    private String title;

    @Schema(description = "分类标签，可空——空则落 综合", example = "科幻")
    @Size(max = 32, message = "分类最多 32 字")
    private String category;

    @Schema(description = "书籍摘要，可空——空则展示时取首章摘要")
    @Size(max = 255, message = "摘要最多 255 字")
    private String summary;

    @Schema(description = "封面图文件 ID（已通过 bizType=novel_cover 上传），可空——为空时前端退化为占位图")
    private Long coverFileId;
}
