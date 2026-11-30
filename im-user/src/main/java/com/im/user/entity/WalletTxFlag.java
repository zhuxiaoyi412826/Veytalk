package com.im.user.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.im.common.entity.AuditEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.io.Serial;

/**
 * 钱包流水异常标记，对应表 {@code im_wallet_tx_flag}（V1.0.11）。
 *
 * <p>存在的全部理由是账本神圣性：{@code im_wallet_transaction} 只增不改，而「疑似异常」
 * 是人的主观结论，落在这张附表上，改写的是本表的 {@code status}，流水行一个字不动。
 * {@code txId} 上的唯一键兜住「一行一笔」，重复标记走 UPDATE；status=0 是撤销标记而非删行——
 * 谁撤的标记同样要能追问，本表行为与后台审计日志（im_admin_operation_log）两相印证。
 *
 * <p>继承 {@link AuditEntity}（create/update 时间，无 deleted）：与流水表同族，都是留痕性质的行。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("im_wallet_tx_flag")
public class WalletTxFlag extends AuditEntity {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 未标记（撤销标记后的落值，行保留） */
    public static final int STATUS_NONE = 0;
    /** 疑似异常：待进一步核实 */
    public static final int STATUS_SUSPECT = 1;
    /** 已核实：确认异常并已处置 */
    public static final int STATUS_CONFIRMED = 2;

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    /** 被标记的流水 ID（= im_wallet_transaction.id，只引用不改账本） */
    private Long txId;

    /** 标记状态：0 未标 1 疑似异常 2 已核实 */
    private Integer status;

    /** 事由（人工判定结论，随 status 一起改写） */
    private String reason;

    /** 最近一次标记的管理员 ID（= im_user.id） */
    private Long operatorId;
}
