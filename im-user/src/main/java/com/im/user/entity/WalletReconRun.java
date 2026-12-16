package com.im.user.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.im.common.entity.AuditEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.io.Serial;

/**
 * 钱包对账批次汇总，对应表 {@code im_wallet_recon_run}（V1.0.23），一轮对账一行。
 *
 * <p>继承 {@link AuditEntity}（无 {@code deleted} 列）：对账历史是运维台账，要留痕不要逻辑删，
 * 真要清理是 DROP 整表或按时间物理删，不该出现「删过的对账批次」这种中间态。
 *
 * <p>这张表只记录「查了多少人、发现多少差异、耗时多久」，具体差异逐条落 {@link WalletReconDiff}。
 * 对账全程只读钱包与流水、只往对账两张表写，绝不改 {@code im_user_wallet.balance}。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("im_wallet_recon_run")
public class WalletReconRun extends AuditEntity {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 触发方式：定时任务 */
    public static final String TRIGGER_AUTO = "auto";
    /** 触发方式：后台手点「立即对账」 */
    public static final String TRIGGER_MANUAL = "manual";

    /** 状态：进行中 */
    public static final String STATUS_RUNNING = "running";
    /** 状态：正常结束 */
    public static final String STATUS_DONE = "done";
    /** 状态：中途异常 */
    public static final String STATUS_FAILED = "failed";

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    /** 批次号，如 {@code RECON20261216030000}，唯一 */
    private String batchNo;

    /** 触发方式，见 {@code TRIGGER_*} */
    private String triggerType;

    /** 状态，见 {@code STATUS_*} */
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

    /** 失败原因（status=failed 时填） */
    private String errorMsg;
}
