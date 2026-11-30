package com.im.common.domain;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 一条钱包流水的异常标记（附表 {@code im_wallet_tx_flag}），V1.0.11 资金运营台。
 *
 * <p>它是「标记动作」的返回值与流水列表补状态的载体：账本 {@code im_wallet_transaction}
 * 只增不改，人对流水的主观结论（疑似/已核实）全落这张附表，一行一笔由 {@code uk_tx_id}
 * 兜底。撤销标记就是把 {@code status} 改回 0，而不是删行——谁撤的标记同样要能追问，
 * {@code update_time} 与后台审计日志（{@code im_admin_operation_log}）两相印证。
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class AdminWalletTxFlagDTO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 标记行 ID（雪花） */
    private Long id;

    /** 被标记的流水 ID（= im_wallet_transaction.id） */
    private Long txId;

    /** 标记状态：0 未标（已撤销） 1 疑似异常 2 已核实 */
    private Integer status;

    /** 事由（人工判定结论，随 status 一起改写） */
    private String reason;

    /** 最近一次标记的管理员 ID */
    private Long operatorId;

    /** 首次标记时间 */
    private LocalDateTime createTime;

    /** 最近一次改写时间 */
    private LocalDateTime updateTime;
}
