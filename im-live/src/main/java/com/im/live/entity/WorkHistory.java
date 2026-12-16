package com.im.live.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.im.common.entity.AuditEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.io.Serial;

/**
 * 全板块浏览历史，对应 {@code im_work_history}（V1.0.21）。一人对一目标只留一行，
 * 重复浏览只把 {@code update_time} 顶到最新（列表按它倒序），「我的历史」据此去重。
 *
 * <p>小说板块复用本表当<b>跨设备续读进度</b>：读某一章时前端带 board=novel、target=章节行 ID、
 * {@link #bookId}＝章节所属书、{@link #progress}＝章内滚动百分比写一次 upsert；书城卡片与章节页
 * 「读到第 X 章」的续读提示就按 (user_id, book_id) 取最近一行，多端一致（取代旧的 localStorage 书签）。
 *
 * <p>继承 {@link AuditEntity}：清空历史是物理删（用户自己的隐私数据，删干净才对得起「清空」二字）。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("im_work_history")
public class WorkHistory extends AuditEntity {

    @Serial
    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    /** 浏览人用户 ID */
    private Long userId;

    /** 板块：video/image/music/article/novel/novel_book */
    private String board;

    /** 被浏览对象 ID（novel 板块为章节/单篇行 ID） */
    private Long targetId;

    /** 小说续读专用：章节所属书 ID（0 非小说章节）；按书查「读到第几章」走本列 */
    private Long bookId;

    /** 阅读/观看进度百分比 0~100（小说为章内滚动位置，其余板块留 0） */
    private Integer progress;

    /** 快照标题（同收藏表口径） */
    private String title;

    /** 快照封面受控地址，可空 */
    private String coverUrl;
}
