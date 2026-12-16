package com.im.common.domain;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 一条钱包对账差异（V1.0.23），后台差错队列的一行。
 *
 * <p>{@code diffType} 取值与其判据（全部由流水推算的应有值 vs 账务表实际值）：
 * <ul>
 *   <li>{@code BALANCE_MISMATCH}：{@code balance} ≠ Σ 流水 {@code amount}——账本自洽被破坏，最严重。</li>
 *   <li>{@code SNAPSHOT_BREAK}：某笔流水的 {@code balance_after} ≠ 上一笔快照 + 本笔 {@code amount}，
 *       说明「余额动了但没按流水走」或流水被补写过；{@code refTxId} 指向断裂处那笔。</li>
 *   <li>{@code RECHARGE_MISMATCH}：{@code total_recharged} ≠ Σ(type=recharge 的 amount)。</li>
 *   <li>{@code NEGATIVE_BALANCE}：{@code balance < 0}，扣款条件 UPDATE 本该兜住，出现即数据异常。</li>
 * </ul>
 *
 * <p>差异只被<b>发现</b>，不被自动修。处置由后台人工在 {@code status} 上走：
 * {@code pending}→{@code confirmed}（已核实）/{@code ignored}（判为噪声）/{@code fixed}
 * （点「生成调整流水」补一笔 {@code type=adjust} 把余额拉平，{@code fixTxId} 回填那笔流水 ID）。
 * 原账本行与钱包余额始终由那套「只增不改 + 条件 UPDATE」的路径维护，对账不抄近路。
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class AdminReconDiffDTO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 差异 ID（雪花） */
    private Long id;

    /** 所属对账批次 ID */
    private Long runId;

    /** 所属批次号（装配，队列不必回查 run） */
    private String batchNo;

    /** 出差异的钱包归属用户 ID */
    private Long userId;

    /** 用户昵称（装配，best-effort，查不到留 null） */
    private String userName;

    /** 差异类型，取值见类注释 */
    private String diffType;

    /** 差异类型的人话标签（装配，前端不必自己维护映射） */
    private String diffTypeLabel;

    /** 按流水推算的应有值 */
    private Long expectedValue;

    /** 账务表里的实际值 */
    private Long actualValue;

    /** 差值（actual − expected） */
    private Long delta;

    /** 快照断裂时指向出问题的那笔流水 ID；其余类型为 null */
    private Long refTxId;

    /** 处置状态：{@code pending} / {@code confirmed} / {@code fixed} / {@code ignored} */
    private String status;

    /** 备注：自动生成的判据说明，人工处置时可覆写 */
    private String remark;

    /** 最近一次处置的管理员用户 ID */
    private Long operatorId;

    /** 最近一次处置时间 */
    private LocalDateTime handledTime;

    /** 生成调整流水后回填的流水 ID（type=adjust）；未修时为 null */
    private Long fixTxId;

    /** 发现时间 */
    private LocalDateTime createTime;
}
