package com.im.live.dto.req;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;

/**
 * 移动章节请求（{@code PUT /api/live/novel/book/{bookId}/chapters/{chapterId}/move}）：
 * 把一章挪到同书另一章的前面或后面（章节页格子的 ↑/↓ 就发「挪到相邻章的前/后」）。
 *
 * <p>{@link #beforeChapterId} 与 {@link #afterChapterId} <b>二选一必填</b>（两个都填或都不填
 * 由服务层拒绝）：新 sort 取目标位置前后两邻的中点，不动其余行；中点挤不出（步长空隙
 * 耗尽）时服务层在事务内重排整本书的 sort 后再落位。传相邻章 id 即上移/下移一格，
 * 传更远的 id 即整段挪动，前端不必区分两种语义。
 */
@Data
@Schema(description = "把一章挪到同书另一章的前面或后面")
public class NovelChapterMoveRequest implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @Schema(description = "挪到这章的前面（与 afterChapterId 二选一）", example = "1876543210987654321")
    private Long beforeChapterId;

    @Schema(description = "挪到这章的后面（与 beforeChapterId 二选一；上移=挪到上上章后面，下移=挪到下一章后面）",
            example = "1876543210987654322")
    private Long afterChapterId;
}
