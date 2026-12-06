package com.im.common.domain;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * AI 充值套餐档位（V1.0.14 · 跨模块契约）：数据在 im-user 的 {@code im_ai_package}，
 * 既供前台列表（走 {@code /api/wallet/packages}），也供后台 CRUD（走 {@code AdminWalletSpi}）。
 *
 * <p>{@code price} 单位「分」仅用于展示与模拟支付，非真实收款；{@code points} 为到账基础分、
 * {@code bonus} 为赠送分，实际入账 = {@code points + bonus}。{@code status} 1 上架 0 下架，
 * 下架仅前台隐藏，历史流水不受影响。
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class AdminRechargePackageDTO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 套餐 ID（种子固定 1001~1004，后台新增走雪花） */
    private Long id;

    /** 套餐名 */
    private String name;

    /** 展示价格，单位分 */
    private Long price;

    /** 基础到账积分 */
    private Long points;

    /** 额外赠送积分 */
    private Long bonus;

    /** 角标文案（如「最划算」），空则不显示 */
    private String tag;

    /** 升序展示 */
    private Integer sort;

    /** 状态：1 上架 0 下架 */
    private Integer status;

    /** 创建时间 */
    private LocalDateTime createTime;

    /** 更新时间 */
    private LocalDateTime updateTime;
}
