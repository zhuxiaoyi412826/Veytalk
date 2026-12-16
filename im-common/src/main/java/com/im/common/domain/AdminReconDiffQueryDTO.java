package com.im.common.domain;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serial;
import java.io.Serializable;

/**
 * 后台对账差错队列的查询条件（V1.0.23），由 im-admin 组装、im-user 执行。
 *
 * <p>排序固定在实现方：{@code id DESC}（雪花递增，等价于「最新发现的在前」）。
 * 全部过滤项都是可选，空即不过滤；{@code status} 走 {@code idx_status}、{@code runId} 走 {@code idx_run}、
 * {@code userId} 走 {@code idx_user}，组合查询以主键倒扫兜底。
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class AdminReconDiffQueryDTO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 处置状态过滤：pending / confirmed / fixed / ignored；空为全部 */
    private String status;

    /** 差异类型过滤：BALANCE_MISMATCH / SNAPSHOT_BREAK / RECHARGE_MISMATCH / NEGATIVE_BALANCE；空为全部 */
    private String diffType;

    /** 限定某个批次；空为跨批次 */
    private Long runId;

    /** 限定某个用户；空为全部 */
    private Long userId;

    /** 页码，从 1 开始 */
    private long current;

    /** 每页条数，实现方夹上限 */
    private long size;
}
