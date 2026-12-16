package com.im.common.domain;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 一轮钱包对账的批次汇总（V1.0.23），由 im-user 装配、im-admin 透传给后台「资金管理→对账」。
 *
 * <p>对账是<b>内部自洽</b>核对：流水 {@code im_wallet_transaction} 推算的应有值 ↔ 账务表
 * {@code im_user_wallet} 的实际值。一轮一行，只统计「查了多少人、发现多少差异」，
 * 具体差异逐条落在 {@link AdminReconDiffDTO}。对账全程只读钱包与流水、只往对账两张表写，
 * 绝不改 {@code balance}——「跑对账」这件事本身不可能把账弄坏。
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class AdminReconRunDTO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 批次 ID（雪花） */
    private Long id;

    /** 批次号，如 {@code RECON20261216030000} */
    private String batchNo;

    /** 触发方式：{@code auto} 定时 / {@code manual} 后台手点 */
    private String triggerType;

    /** 状态：{@code running} / {@code done} / {@code failed} */
    private String status;

    /** 本次扫描的钱包行数 */
    private Long checkedUsers;

    /** 发现差异的去重用户数 */
    private Integer diffUsers;

    /** 发现差异的总条数 */
    private Integer diffCount;

    /** 本轮耗时（毫秒） */
    private Long costMs;

    /** 手动触发时的管理员用户 ID；auto 为 null */
    private Long operatorId;

    /** 失败原因（status=failed 时填），正常为 null */
    private String errorMsg;

    /** 开始时间 */
    private LocalDateTime createTime;
}
