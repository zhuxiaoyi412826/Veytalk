package com.im.live.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.im.common.entity.AuditEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.io.Serial;

/**
 * 全板块点赞关系，对应 {@code im_work_like}（V1.0.21）。一人对一目标只赞一次，
 * 取消是物理删行；目标表的 {@code like_count} 由服务层在同一事务内原子 ±1（反范式计数）。
 *
 * <p>板块口径与 {@link WorkFavorite} 一致。小说章节点赞记 board=novel、target=章节行 ID，
 * 计数落在 {@code im_live_novel.like_count}；书壳（推荐票口径）记 board=novel_book。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("im_work_like")
public class WorkLike extends AuditEntity {

    @Serial
    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    /** 点赞人用户 ID */
    private Long userId;

    /** 板块：video/image/music/article/novel/novel_book */
    private String board;

    /** 被点赞对象 ID */
    private Long targetId;
}
