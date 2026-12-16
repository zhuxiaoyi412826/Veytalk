package com.im.user.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.im.common.entity.AuditEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.io.Serial;
import java.time.LocalDateTime;

/**
 * 钱包对账差异明细，对应表 {@code im_wallet_recon_diff}（V1.0.23），一条差异一行。
 *
 * <p>差异只被<b>发现</b>，不被自动修：定时任务与「立即对账」只往本表写 {@code pending} 行，
 * 处置（确认/忽略/生成调整流水）由后台人工在 {@code status} 上推进。
 *
 * <p>四类 {@code diffType} 的判据与可处置动作见各常量注释；其中只有
 * {@link #TYPE_BALANCE_MISMATCH}（补一条只记账本、不动余额的调整流水）与
 * {@link #TYPE_RECHARGE_MISMATCH}（把 {@code total_recharged} 计数拉平到流水口径）支持 {@code fix}，
 * 快照断裂与负余额只能确认/忽略——前者不该改写历史账本行，后者要真调余额得走后台钱包页的 adjust。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("im_wallet_recon_diff")
public class WalletReconDiff extends AuditEntity {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 余额自洽破坏：{@code balance} ≠ Σ 流水 {@code amount}。可 fix（补一条不改余额的调整流水） */
    public static final String TYPE_BALANCE_MISMATCH = "BALANCE_MISMATCH";
    /** 快照链断裂：某笔 {@code balance_after} ≠ 上一笔快照 + 本笔 {@code amount}。只能确认/忽略（不改写历史账本） */
    public static final String TYPE_SNAPSHOT_BREAK = "SNAPSHOT_BREAK";
    /** 累计充值对不上：{@code total_recharged} ≠ Σ(type=recharge 的 amount)。可 fix（把计数拉平到流水口径） */
    public static final String TYPE_RECHARGE_MISMATCH = "RECHARGE_MISMATCH";
    /** 负余额：{@code balance < 0}，扣款条件 UPDATE 本该兜住，出现即数据异常。只能确认/忽略 */
    public static final String TYPE_NEGATIVE_BALANCE = "NEGATIVE_BALANCE";

    /** 处置状态：待处理 */
    public static final String STATUS_PENDING = "pending";
    /** 处置状态：已核实（人工确认确有问题，暂不修或另行处理） */
    public static final String STATUS_CONFIRMED = "confirmed";
    /** 处置状态：已修（生成了调整流水 / 拉平了计数，{@code fix_tx_id} 或备注留痕） */
    public static final String STATUS_FIXED = "fixed";
    /** 处置状态：已忽略（判为噪声/预期内，如口径差异） */
    public static final String STATUS_IGNORED = "ignored";

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    /** 所属对账批次 ID（{@code im_wallet_recon_run.id}） */
    private Long runId;

    /** 出差异的钱包归属用户 ID */
    private Long userId;

    /** 差异类型，见 {@code TYPE_*} */
    private String diffType;

    /** 按流水推算的应有值 */
    private Long expectedValue;

    /** 账务表里的实际值 */
    private Long actualValue;

    /** 差值（actual − expected） */
    private Long delta;

    /** 快照断裂时指向出问题的那笔流水 ID；其余类型为 null */
    private Long refTxId;

    /** 处置状态，见 {@code STATUS_*} */
    private String status;

    /** 备注：自动生成的判据说明，人工处置时可覆写 */
    private String remark;

    /** 最近一次处置的管理员用户 ID */
    private Long operatorId;

    /** 最近一次处置时间 */
    private LocalDateTime handledTime;

    /** 生成调整流水后回填的流水 ID（type=adjust）；计数修复或未修时为 null */
    private Long fixTxId;
}
