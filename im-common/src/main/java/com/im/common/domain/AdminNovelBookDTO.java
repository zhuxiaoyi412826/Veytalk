package com.im.common.domain;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 管理后台用的小说<b>书籍</b>档案，由 im-live 经 {@code AdminNovelBookSpi} 提供。
 *
 * <p>与用户端书卡片 VO 分开的理由同 {@link AdminWorkDTO}：后台要看得到已下架的书与内部 ID，
 * 用户端书城只看 {@code status=1}。作者昵称由实现方经 {@code UserQuerySpi} 补全（查不到给占位不留 null）。
 *
 * <p>{@code chapterCount/wordCount} 是书表上回写的聚合值（各章之和），后台列表直接展示，不再逐本重算。
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class AdminNovelBookDTO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 书籍 ID */
    private Long id;

    /** 作者用户 ID */
    private Long uploaderId;

    /** 作者昵称（查不到时给「已注销用户」占位） */
    private String uploaderName;

    /** 书名 */
    private String title;

    /** 分类文本 */
    private String category;

    /** 书籍摘要 */
    private String summary;

    /** 封面文件 ID，可空 */
    private Long coverFileId;

    /** 封面受控访问地址，可空 */
    private String coverUrl;

    /** 封面合规：1 合规 2 不合规 */
    private Integer coverStatus;

    /** 章节数 */
    private Integer chapterCount;

    /** 全书字数 */
    private Integer wordCount;

    /** 状态：1 正常 2 已下架 */
    private Integer status;

    /** 创建时间 */
    private LocalDateTime createTime;

    /** 最后改动时间 */
    private LocalDateTime updateTime;
}
