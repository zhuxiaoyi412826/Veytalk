package com.im.user.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.im.common.entity.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.io.Serial;

/**
 * AI 充值套餐档位实体，对应表 {@code im_ai_package}（V1.0.14 · 会员体系）。
 *
 * <p>选套餐→模拟支付（{@code MockPaymentSpi}）→按 {@code points + bonus} 到账，走钱包 recharge 入账留痕。
 * 主键用雪花：种子数据（{@code sql/im_schema.sql} / {@code V1.0.14}）占用 1001~1004 固定 ID 段便于演示与清理，
 * 后台新增的套餐由雪花发号，两段不冲突。
 *
 * <p>{@code price} 单位「分」仅用于展示与模拟支付，非真实收款；{@code status} 下架仅前台隐藏，
 * 历史流水不受影响（账本只增不改）。继承 {@code BaseEntity} 带逻辑删除，但业务上「下架」优先于「删除」。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("im_ai_package")
public class AiPackage extends BaseEntity {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 状态：上架 */
    public static final int STATUS_ON = 1;
    /** 状态：下架 */
    public static final int STATUS_OFF = 0;

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    /** 套餐名（体验包/标准包/尊享包/豪华包） */
    private String name;

    /** 展示价格，单位分（模拟支付仅展示，非真实收款） */
    private Long price;

    /** 基础到账积分 */
    private Long points;

    /** 额外赠送积分，实际入账 = points + bonus */
    private Long bonus;

    /** 角标文案（如「最划算」），空则不显示 */
    private String tag;

    /** 升序展示 */
    private Integer sort;

    /** 状态：1 上架 0 下架 */
    private Integer status;
}
