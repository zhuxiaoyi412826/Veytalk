package com.im.common.domain;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 后台「全板块作品评论」审核队列的一行，对应 {@code im_work_comment}（V1.0.21）。
 *
 * <p>{@link #targetTitle} 是给审核人判断语境用的作品标题（现查目标行，非快照）：一条辱骂脱离它挂在
 * 哪部作品上就没法定性。目标已删时给占位「作品已删除」，不留 null（表格里空白一格会被当成渲染 bug）。
 *
 * <p>回复行（{@code parentId != 0}）与一级评论平铺在列表里，不组树：跨作品的审核队列里一棵子树
 * 可能被切到两页，组树反而做出「父不见了只剩子」的残缺展示（同 {@link AdminMomentCommentDTO} 口径）。
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class AdminWorkCommentDTO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    private Long id;

    /** 板块码：video/image/music/article/novel/novel_book */
    private String board;

    /** 板块中文名，前端直接展示，不再自造映射表 */
    private String boardName;

    /** 被评论作品 ID */
    private Long targetId;

    /** 被评论作品标题（现查目标行；目标已删给占位） */
    private String targetTitle;

    private Long userId;

    /** 评论者昵称，查不到时给「已注销用户」占位 */
    private String userNickname;

    private String content;

    /** 父评论 ID，0 表示一级评论 */
    private Long parentId;

    /** 被回复的用户 ID，只有楼中楼有值 */
    private Long replyToUserId;

    /** 被回复者的昵称，楼中楼行才给 */
    private String replyUserNickname;

    /** 状态：1 正常 2 已屏蔽 */
    private Integer status;

    private LocalDateTime createTime;
}
