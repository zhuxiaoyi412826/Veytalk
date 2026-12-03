package com.im.user.dto.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;

/**
 * AI 充值套餐档位（前台视角，V1.0.14）。
 *
 * <p>只下发用户选套餐要看的字段：展示价（分）、到账积分、赠送、角标。不给后台的
 * {@code createTime/updateTime}，也不给 {@code status}——前台列表本就只回上架的。
 */
@Data
@Builder
@Schema(description = "AI 充值套餐档位")
public class AiPackageVO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @Schema(description = "套餐 ID")
    private Long id;

    @Schema(description = "套餐名")
    private String name;

    @Schema(description = "展示价格，单位分（模拟支付仅展示，非真实收款）")
    private Long price;

    @Schema(description = "基础到账积分")
    private Long points;

    @Schema(description = "额外赠送积分，实际到账 = points + bonus")
    private Long bonus;

    @Schema(description = "到账总额 = points + bonus（前端直接显示这个数）")
    private Long total;

    @Schema(description = "角标文案，可空")
    private String tag;
}
