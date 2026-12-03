package com.im.user.dto.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 一条积分流水（{@code im_wallet_transaction}），<b>用户本人视角</b>。
 *
 * <p>与后台的 {@code AdminWalletTxDTO} 刻意不是同一个类：后台那份要带归属人昵称与异常标记，
 * 而这一份只服务「我自己花的积分去哪了」，所以既不带昵称（永远是本人）、也不带
 * {@code im_wallet_tx_flag} 的标记状态——那是风控结论，把「这笔被平台标为疑似异常」甩给用户
 * 只会换来一通客服工单，要通知得走通知，不该藏在设置页的一行列表里。
 *
 * <p>{@code refId} <b>不下发</b>：它的语义随 type 变（转账存对方用户 ID、送礼与付费入场存房间 ID），
 * 对本人毫无操作价值，却把另一个用户的 ID 或内部房间 ID 泄露到前端。要看事由读 {@code remark}
 * ——写侧已经把「充值到账 / 每日签到赠送 / 发出红包 / 领取红包 / 红包过期退回」这类人话写进去了。
 *
 * <p>{@code amount} 是<b>有符号</b>的（出账为负），前端据此渲染红绿，与后台口径一致：
 * 一个数字表达一件事，不再另给「方向」字段。
 */
@Data
@Builder
@Schema(description = "积分流水（本人视角）")
public class WalletTxVO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @Schema(description = "流水 ID（雪花，前端当不透明字符串用）")
    private Long txId;

    @Schema(description = "类型：recharge / gift / checkin / adjust / transfer / packet / refund / live_pay")
    private String type;

    @Schema(description = "变动额（有符号，出账为负）")
    private Long amount;

    @Schema(description = "这笔落库后的余额快照（写侧同事务回读，不是前端累加）")
    private Long balanceAfter;

    @Schema(description = "备注事由，人话，如「充值到账」「每日签到赠送」「红包过期退回」")
    private String remark;

    @Schema(description = "流水时间")
    private LocalDateTime createTime;
}
