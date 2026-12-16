package com.im.live.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.im.common.entity.AuditEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.io.Serial;

/**
 * 全板块收藏关系，对应 {@code im_work_favorite}（V1.0.21），一行一条「谁收藏了哪个目标」。
 *
 * <p>board 取值：video / image / music / article / novel（{@link LiveNovel} 行：单篇或章节）/
 * novel_book（{@link LiveNovelBook} 书壳）。小说书城的「书架」就是 board=novel_book 的收藏。
 *
 * <p>继承 {@link AuditEntity} 而非 BaseEntity：取消收藏是物理删行，唯一键
 * {@code uk_user_board_target} 随即释放，不需要逻辑删位。
 * {@link #title}/{@link #coverUrl} 是收藏那一刻从目标行反查落库的快照，列表渲染不必再逐板块
 * join 五张表；目标改名/删除不回刷快照，点击仍以 {@link #targetId} 现查。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("im_work_favorite")
public class WorkFavorite extends AuditEntity {

    @Serial
    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    /** 收藏人用户 ID */
    private Long userId;

    /** 板块：video/image/music/article/novel/novel_book */
    private String board;

    /** 被收藏对象 ID（板块对应表的主键） */
    private Long targetId;

    /** 收藏时快照的标题 */
    private String title;

    /** 收藏时快照的封面受控地址，可空 */
    private String coverUrl;
}
