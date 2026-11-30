package com.im.admin.dto.req;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;

/**
 * 后台代改用户资料的入参（1.0.10）。
 *
 * <p>三列都按「{@code null} = 不改这一项」处理，空串对手机号/头像是「解绑 / 清除」的真值——
 * 语义与校验全部由 im-user 的 SPI 实现兑现（账号格式与唯一性、手机号格式与唯一性、头像长度），
 * 这里只做形状声明，不重复挂 {@code @Pattern}：两处正则迟早会漂移成一个通过了另一个拦不住。
 *
 * <p>★ 没有昵称与签名字段：昵称只走「违规标记 → 重置随机名 → 本人重设解除」那条链路
 * （见 {@code AdminUserSpi#markViolation} 的注释），后台代填昵称等于把敏感词校验绕成摆设。
 */
@Data
@Schema(description = "后台代改用户资料入参：null 字段不改动")
public class AdminUserEditReq implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @Schema(description = "登录账号：字母开头 4-32 位字母数字下划线，全局唯一；不传表示不改", example = "alice01")
    private String account;

    @Schema(description = "手机号：11 位合法号段且全局唯一；空串解绑；不传表示不改", example = "13800000001")
    private String phone;

    @Schema(description = "头像地址（经 /api/file/upload bizType=avatar 上传后回填）；空串清除；不传表示不改")
    private String avatar;
}
