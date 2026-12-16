package com.im.live.dto.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 书城信息流的<b>书卡片</b>视图（{@code GET /api/live/novel/book/page} 的一行）。
 *
 * <p>刻意不复用 {@link WorkVO}：书没有正文、没有图集/音频那些字段，硬套会让前端在一堆
 * 恒为 {@code null} 的列里猜「哪些是书用的」。这里只留书卡片真正要显示的列。
 *
 * <p><b>{@link #bookId} 与 {@link #novelId} 二者互斥</b>，前端据此决定点击行为：
 * <ul>
 *   <li>{@code novelId != null}（此时 {@code bookId} 为空）——<b>单篇</b>（{@code book_id=0} 的存量或手写单章），
 *       {@code chapterCount=1}，点卡片直接进阅读器读这一篇，不弹章节层；</li>
 *   <li>{@code bookId != null}（此时 {@code novelId} 为空）——<b>真正的书</b>，点卡片进章节网格，
 *       再点某一章才用那章的 {@code novelId} 进阅读器。</li>
 * </ul>
 *
 * <p>上传者昵称/头像经 {@code UserQuerySpi} 补全、{@code mine} 由服务端判定，口径同 {@link WorkVO}：
 * 不让前端为每张卡片单独查用户，也不信任前端自己比对归属。
 */
@Data
@Schema(description = "书城的书卡片（真书或单篇伪装成的单章书）")
public class NovelBookItemVO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @Schema(description = "书籍 ID；单篇（novelId 非空）时为空")
    private Long bookId;

    @Schema(description = "单篇的作品 ID；真书时为空。非空表示点卡片直接进阅读器")
    private Long novelId;

    @Schema(description = "书名（单篇时为作品标题）")
    private String title;

    @Schema(description = "分类标签，缺省 综合")
    private String category;

    @Schema(description = "摘要（书为空则取首章摘要，单篇为正文截取）")
    private String summary;

    @Schema(description = "封面文件 ID，可空")
    private Long coverFileId;

    @Schema(description = "封面受控访问地址，可空（前端退化为占位图）")
    private String coverUrl;

    @Schema(description = "作者用户 ID")
    private Long uploaderId;

    @Schema(description = "作者昵称")
    private String uploaderName;

    @Schema(description = "作者头像")
    private String uploaderAvatar;

    @Schema(description = "章节数（单篇恒为 1）")
    private Integer chapterCount;

    @Schema(description = "全书字数（单篇为该篇字数；草稿章不计入）")
    private Integer wordCount;

    @Schema(description = "推荐票数（V1.0.21 反范式列，单篇为自身点赞数）")
    private Integer likeCount;

    @Schema(description = "状态：1 正常 2 已下架")
    private Integer status;

    @Schema(description = "隐藏：0 公开 1 仅本人可见（只有 mine=true 才可能为 1）")
    private Integer hidden;

    @Schema(description = "发布时间")
    private LocalDateTime createTime;

    @Schema(description = "当前用户是否为作者")
    private Boolean mine;
}
