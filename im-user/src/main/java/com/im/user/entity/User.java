package com.im.user.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.im.common.entity.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.io.Serial;
import java.time.LocalDateTime;

/**
 * 用户实体，对应表 {@code im_user}。
 *
 * <p>创建/更新时间与逻辑删除字段由 {@link BaseEntity} 统一承载。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("im_user")
public class User extends BaseEntity {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 用户状态：正常 */
    public static final int STATUS_NORMAL = 1;
    /** 用户状态：禁用 */
    public static final int STATUS_DISABLED = 0;

    /** 性别：未知 */
    public static final int GENDER_UNKNOWN = 0;
    /** 性别：男 */
    public static final int GENDER_MALE = 1;
    /** 性别：女 */
    public static final int GENDER_FEMALE = 2;

    /**
     * 「密码未设置」哨兵值。
     *
     * <p>短信/邮箱验证码登录时若账号不存在会自动建号，这类账号只分配 ID 与账号，
     * 密码字段写入本哨兵而不是任何有效密文：它不是合法的 Argon2/BCrypt 格式，
     * {@code PasswordEncryptor.matches} 对它一律返回 false，因此无法用密码登录，
     * 直到用户在「我的」页面首次设置密码。判定「是否已设置密码」只需比较本常量。
     */
    public static final String NO_PASSWORD = "!NO_PASSWORD!";

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    /** 登录账号，全局唯一 */
    private String username;

    /** 密码密文，任何响应都不允许带出 */
    @JsonIgnore
    private String password;

    private String nickname;

    /** 头像访问地址 */
    private String avatar;

    /** 性别：0 未知 1 男 2 女 */
    private Integer gender;

    /** 个性签名 */
    private String signature;

    /** 手机号，可空但非空时唯一 */
    private String phone;

    private String email;

    /** 状态：1 正常 0 禁用 */
    private Integer status;

    /** 违规标记位：昵称违规（已重置为随机用户名） */
    public static final int VIOLATION_NICKNAME = 1;
    /** 违规标记位：头像违规（已清除） */
    public static final int VIOLATION_AVATAR = 2;

    /**
     * 封禁到期时间。语义由两个条件共同定义，缺一不可：
     *
     * <ul>
     *   <li>{@code null} 且 {@code status=0} —— <b>永久封禁</b>，自动解封任务不会碰它；
     *       账号注销也把 {@code status} 置 0，而注销行恰好是 {@code disable_until IS NULL}，
     *       这是定时任务不会把注销账号「救活」的第一道保险（第二道是 {@code @TableLogic}）；</li>
     *   <li>非空且 {@code <= NOW()} 且 {@code status=0} —— 到期待解封；</li>
     *   <li>{@code status=1} 时本列<b>必须为 null</b>：由 {@code setDisabled} 在恢复时显式清空，
     *       留着旧值会让后台在一个已正常的账号上继续显示一个作废的到期日期。</li>
     * </ul>
     */
    private LocalDateTime disableUntil;

    /**
     * 违规标记位（bit0=1 昵称已被重置为随机名、bit1=2 头像已被清除，0 无标记）。
     *
     * <p>解除只由用户本人完成：重新设置昵称清 bit0、重传头像清 bit1（见
     * {@code UserServiceImpl.updateProfile/updateAvatar}），后台没有「撤销标记」的口子——
     * 后台能一键恢复违规原文的话，「不保留违规内容」就白说了。重复标记是覆盖语义。
     */
    private Integer violationType;

    /** 违规标记事由（后台填写，随 notify 帧送达用户本人） */
    private String violationReason;

    /** 最近一次违规标记时间；展示口径以 {@link #violationType} 为准 */
    private LocalDateTime violationTime;

    private LocalDateTime lastLoginTime;

    private String lastLoginIp;
}
