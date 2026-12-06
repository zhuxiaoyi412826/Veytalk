package com.im.common.domain;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * AI 积分使用（V1.0.14 · 后台资金管理「AI 积分使用」页一行）：按人聚合钱包里
 * {@code type∈{ai_text,ai_voice,ai_video}} 的扣费流水。
 *
 * <p>数据源是账本 {@code im_wallet_transaction}（扣分额为正数展示，内部存负额），
 * 与「谁烧了多少积分」直接对应，比从 im_ai_usage 反推单价更贴近真实扣款。
 * {@code voiceMinutes/videoMinutes} 由实现方按当前单价从扣分总额折算（单价中途改过则为近似值），
 * 仅作展示口径；{@code balance/rechargeTotal} 从钱包主表装配，反映「此刻」。
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class AdminAiWalletUsageDTO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 用户 ID */
    private Long userId;

    /** 展示名（昵称优先，兜底账号名；注销显示「已注销用户」） */
    private String userName;

    /** 文字扣费次数（ai_text 流水条数） */
    private Long textCount;

    /** 语音通话结算次数（ai_voice 流水条数） */
    private Long voiceCount;

    /** 视频通话结算次数（ai_video 流水条数） */
    private Long videoCount;

    /** 语音累计分钟（= voiceSpent / 当前语音单价，向上取整口径的还原，近似展示） */
    private Long voiceMinutes;

    /** 视频累计分钟（= videoSpent / 当前视频单价，近似展示） */
    private Long videoMinutes;

    /** 文字累计扣分（正数） */
    private Long textSpent;

    /** 语音累计扣分（正数） */
    private Long voiceSpent;

    /** 视频累计扣分（正数） */
    private Long videoSpent;

    /** AI 累计总扣分（正数 = text+voice+video） */
    private Long totalSpent;

    /** 当前钱包余额（此刻快照） */
    private Long balance;

    /** 历史累计充值到账（含套餐 credits） */
    private Long rechargeTotal;

    /** 最近一次 AI 扣费时间 */
    private LocalDateTime lastUsedTime;
}
