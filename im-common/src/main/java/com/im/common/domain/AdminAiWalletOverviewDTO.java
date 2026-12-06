package com.im.common.domain;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serial;
import java.io.Serializable;

/**
 * AI 积分使用顶部概览（V1.0.14 · 后台资金管理「AI 积分使用」页顶部卡片）：
 * 全站充值到账与 AI 扣费的整体盘子，数据源账本 {@code im_wallet_transaction}。
 *
 * <p>「今日」以数据库 {@code CURDATE()} 为口径（与其余概览同一权威时钟）。扣分额均为正数展示，
 * 内部账本存负额由实现方取绝对值聚合。
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class AdminAiWalletOverviewDTO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 累计 AI 总扣分（全历史，text+voice+video，正数） */
    private Long totalSpent;

    /** 今日 AI 扣分 */
    private Long todaySpent;

    /** 文字累计扣分 */
    private Long textSpent;

    /** 语音累计扣分 */
    private Long voiceSpent;

    /** 视频累计扣分 */
    private Long videoSpent;

    /** AI 扣费流水总条数 */
    private Long totalTxCount;

    /** 发生过 AI 扣费的去重人数 */
    private Long spendUsers;

    /** 全站累计充值到账（含套餐 credits，全历史） */
    private Long rechargeTotal;

    /** 全站当前积分余额合计 */
    private Long balanceTotal;
}
