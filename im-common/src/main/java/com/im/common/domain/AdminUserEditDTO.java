package com.im.common.domain;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serial;
import java.io.Serializable;

/**
 * 后台代改用户资料的入参，由 {@code AdminUserSpi#updateProfileByAdmin} 消费。
 *
 * <p>三列都按「{@code null} = 不改这一项」处理，空串对 {@link #phone} 与 {@link #avatar}
 * 是「解绑 / 清除」的真值而不是漏传——前台自助接口没有这个语义（改绑手机要验证码、
 * 头像必须传一张新图），后台这一份是刻意多开的能力，所以每列的取舍都写在字段注释里，
 * 调用方不许靠「我猜它是可选」来拼参数。
 *
 * <p>★ 不含昵称与签名：昵称走「违规标记」那条链路（{@code markViolation} 重置为随机名、
 * 用户自己重设后解除），后台直接代填昵称等于把敏感词校验绕成摆设；签名是纯个人表达，
 * 后台没有改它的场景。真要加，先想清楚绕过校验的那条注释（AdminUserController 类头）怎么圆。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AdminUserEditDTO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 登录账号：{@code null} 不改；改则需满足注册同款规则（字母开头 4-32 位）且全局唯一 */
    private String account;

    /** 手机号：{@code null} 不改；空串解绑；其余需 11 位合法号段且全局唯一（用户侧唯一索引） */
    private String phone;

    /** 头像访问地址：{@code null} 不改；空串清除；非空为后台上传接口回来的受控地址 */
    private String avatar;
}
