package com.im.admin.dto.req;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;

/**
 * 违规标记入参（1.0.10）：管理员判断昵称/头像违规后提交。
 *
 * <p>{@code scope} 用位而不是枚举数组：昵称与头像是两件独立处置、独立解除的事
 * （bit0=1 昵称重置为随机用户名，bit1=2 头像清除），一次请求可以只标一项也可以两项都标，
 * 越界的位由 SPI 实现直接拒绝，不在这里做兼容式纠正。
 */
@Data
@Schema(description = "违规标记入参")
public class AdminViolationReq implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @Schema(description = "违规范围位：1 昵称 2 头像 3 两者", example = "1", requiredMode = Schema.RequiredMode.REQUIRED)
    @NotNull(message = "违规范围不能为空")
    private Integer scope;

    @Schema(description = "事由，随通知送达用户本人，也会写进服务端日志", requiredMode = Schema.RequiredMode.REQUIRED)
    @NotBlank(message = "违规事由不能为空")
    private String reason;
}
