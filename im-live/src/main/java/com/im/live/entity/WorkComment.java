package com.im.live.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.im.common.entity.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.io.Serial;

/**
 * 全板块评论，对应 {@code im_work_comment}（V1.0.21），挂在 board + target 上。
 *
 * <p>只支持一层楼中楼：回复带 parentId 的评论时，{@link #parentId} 归一到顶层评论、
 * {@link #replyToUserId} 记被回复人，前端显示「回复 @某人」。两级以上的盖楼留后台治理
 * 与消息通知以后再谈。
 *
 * <p>继承 {@link BaseEntity}：作者自删与后台屏蔽都走逻辑删（deleted / status=2），
 * 评论区口径与作品表的下架治理同一形态。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("im_work_comment")
public class WorkComment extends BaseEntity {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 状态：正常 */
    public static final int STATUS_NORMAL = 1;
    /** 状态：已屏蔽（后台治理预留，列表对所有人不可见） */
    public static final int STATUS_BLOCKED = 2;

    /** 评论内容长度上限（列宽 500，服务端截断前先拒超长） */
    public static final int CONTENT_MAX = 500;

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    /** 板块：video/image/music/article/novel/novel_book */
    private String board;

    /** 被评论对象 ID */
    private Long targetId;

    /** 评论人用户 ID */
    private Long userId;

    /** 评论内容 */
    private String content;

    /** 父评论 ID：0 一级评论；楼中楼恒为顶层评论 ID */
    private Long parentId;

    /** 被回复人用户 ID（仅楼中楼有值） */
    private Long replyToUserId;

    /** 状态：1 正常 2 已屏蔽 */
    private Integer status;
}
