package com.im.admin.dto.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 后台用户列表的一行：im-user 给的档案 + im-admin 自己算出的「被举报次数」。
 *
 * <p>为什么不直接把 {@code AdminUserDTO} 当返回值：被举报次数来自 {@code im_report}，
 * 那是后台的表，用户模块不该知道它存在。两者在这里拼一次，
 * 拼的动作放在 service 里（批量取，不逐行查）。
 */
@Data
@Schema(description = "后台用户行")
public class AdminUserVO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @Schema(description = "用户 ID")
    private Long userId;

    @Schema(description = "登录账号")
    private String account;

    @Schema(description = "昵称")
    private String nickname;

    @Schema(description = "头像")
    private String avatar;

    @Schema(description = "脱敏手机号")
    private String phone;

    @Schema(description = "账号状态：1 正常 0 已禁用")
    private Integer status;

    /**
     * 封禁到期时间。{@code null} 有两种意思，靠 {@link #status} 分辨：
     * 正常账号恒为 null（恢复时已清空），禁用账号上 null 代表<b>永久封禁</b>。
     * 前端渲染成「剩余 X」还是「永久」就是这个判断，不是「时间为空 = 没被禁」。
     */
    @Schema(description = "封禁到期时间；为空时：status=0 表示永久封禁，status=1 表示未被封禁",
            example = "2026-11-02T18:00:00")
    private LocalDateTime disableUntil;

    @Schema(description = "是否在线")
    private Boolean online;

    @Schema(description = "积分余额")
    private Long balance;

    @Schema(description = "注册时间")
    private LocalDateTime createTime;

    @Schema(description = "是否管理员账号")
    private Boolean admin;

    /**
     * 违规标记位（bit0=1 昵称已被重置为随机用户名、bit1=2 头像已被清除，0/空 无标记）。
     * 解除由用户本人重设资料触发，后台没有撤销标记的端点（见 AdminUserSpi#markViolation 注释）。
     */
    @Schema(description = "违规标记位：1 昵称已重置 2 头像已清除 3 两者；0 或空表示无标记")
    private Integer violationType;

    @Schema(description = "违规标记事由（管理员填写，已送达用户本人）")
    private String violationReason;

    @Schema(description = "最近一次违规标记时间")
    private LocalDateTime violationTime;

    @Schema(description = "当前未处置的被举报次数（含待处理与已受理）")
    private Long pendingReportCount;
}
