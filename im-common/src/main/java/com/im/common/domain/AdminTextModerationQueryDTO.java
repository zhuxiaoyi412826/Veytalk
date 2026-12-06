package com.im.common.domain;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 后台文字审核记录检索的查询条件，由 im-admin 组装、im-message 执行。
 *
 * <p>与图片审核检索（{@link AdminModerationQueryDTO}）分开成两个类：图片侧按命中类别
 * （Porn/Hentai…）过滤，文字侧根本没有类别与概率这两列，硬并成一个 DTO 会带一堆用不上的字段。
 *
 * <p>排序固定按主键倒序（雪花 ID 即时间序），不接受外部排序参数——与图片侧同一口径，
 * 这一屏永远是「最近的在上面」，而 {@code create_time} 上无索引，拿它排在带时间区间时会 filesort。
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class AdminTextModerationQueryDTO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 限定某个发送用户 */
    private Long userId;

    /**
     * 按用户名（昵称 / 账号，模糊）筛：实现方先经 {@code UserQuerySpi#searchUserIds} 把名字
     * 反查成用户 ID 集再拼 {@code IN}。与 {@code userId} 可单独用也可共存（共存取交集）。
     */
    private String userName;

    /** 文本场景精确过滤：chat_send / chat_edit；null 全部 */
    private String scene;

    /** 命中时间范围起点（含） */
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
    private LocalDateTime startTime;

    /** 命中时间范围终点（含） */
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
    private LocalDateTime endTime;

    /** 页码，从 1 开始 */
    private long current;

    /** 每页条数，实现方夹到 50 */
    private long size;
}
