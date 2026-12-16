package com.im.common.domain;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serial;
import java.io.Serializable;

/**
 * 后台「全板块作品评论」（{@code im_work_comment}）审核队列的查询条件，由 im-admin 组装、im-live 执行。
 *
 * <p>与用户端「一条作品一次取全评论」不同：那一侧只取 status=1、按时间升序、组一层楼中楼；
 * 这一侧是跨作品的治理队列，分页、按时间倒序、含已屏蔽行（status=2）——处理申诉时正是要看被藏起来的那条。
 *
 * <p>{@link #board} 留空即全站待处理队列；给了就是只看某一板块。排序写死创建时间倒序，
 * 不接受任何 orderBy 入参——把排序交给 HTTP 参数等于把注入面递给外面（同 {@link AdminWorkQueryDTO} 口径）。
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class AdminWorkCommentQueryDTO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 板块过滤：video/image/music/article/novel/novel_book；留空不限（实现方仍要按白名单校验非空值） */
    private String board;

    /** 只看某个作品下的评论：从作品那一屏点「看评论」跳过来时用 */
    private Long targetId;

    /** 只看某个评论者发的 */
    private Long userId;

    /** 关键词：按评论内容模糊匹配，纯数字时额外认评论 ID */
    private String keyword;

    /** 状态过滤：null 全部，1 正常，2 已屏蔽 */
    private Integer status;

    /** 页码，从 1 开始 */
    private long current;

    /** 每页条数，实现方仍要自己夹上限（调用方的参数不可信） */
    private long size;
}
