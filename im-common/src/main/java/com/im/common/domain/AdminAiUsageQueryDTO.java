package com.im.common.domain;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * AI 调用明细的查询条件（im-admin 组装、im-ai 执行）。
 *
 * <p>排序走白名单参数 {@code sort}：time_desc（缺省，最新一笔在最前）/ time_asc /
 * tokens_desc / tokens_asc，非法值由实现方退回缺省。时间区间可选过滤（V1.0.14），
 * 后台「用户历史消耗」弹窗靠 userId+scene+sort 吃一人逐笔流水。
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class AdminAiUsageQueryDTO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 限定某个用户（从聚合页点进来时带） */
    private Long userId;

    /** 场景精确过滤，空白不过滤 */
    private String scene;

    /** 只看成功（true）或只看失败（false），null 不过滤 */
    private Boolean success;

    /** 时间区间下界（含，按 create_time），null 不限（V1.0.14） */
    private LocalDateTime startTime;

    /** 时间区间上界（含，按 create_time），null 不限（V1.0.14） */
    private LocalDateTime endTime;

    /** 排序口径：time_desc（缺省）/ time_asc / tokens_desc / tokens_asc，非法值退回缺省 */
    private String sort;

    /** 页码，从 1 开始 */
    private long current;

    /** 每页条数，实现方自己夹上限 */
    private long size;
}
