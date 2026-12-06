package com.im.admin.controller;

import cn.dev33.satoken.annotation.SaCheckLogin;
import cn.dev33.satoken.annotation.SaCheckPermission;
import com.im.admin.dto.req.AdminUserEditReq;
import com.im.admin.dto.req.AdminUserQuery;
import com.im.admin.dto.req.AdminViolationReq;
import com.im.admin.dto.vo.AdminLoginRecordVO;
import com.im.admin.dto.vo.AdminUserVO;
import com.im.admin.audit.AdminOperation;
import com.im.admin.service.AdminUserService;
import com.im.common.api.PageResult;
import com.im.common.api.Result;
import com.im.common.constant.ImConstants;
import com.im.common.util.SecurityUtil;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 后台的用户管理。
 *
 * <p>一期只有四个端点：找人、看档案、禁用、恢复。<b>没有改密码的端点</b>——
 * 代改密码等于把「知道账号即可接管账号」这件事做成了常规操作；真要加，
 * 得先补审计表。1.0.10 升开了<b>受限的代改资料</b>（账号/手机号/头像，每一次都落服务端
 * 日志）与<b>违规标记</b>（昵称重置为随机用户名、头像清除，用户本人重设后自动解除）；
 * ★ 仍然没有代改昵称的口子：那会绕过敏感词校验，昵称只走 markViolation 那条链路。
 *
 * <p>禁用与恢复拆成两个 GET 之外的 POST 而不是一个带 boolean 的 PUT：
 * 两者的前置校验不同（禁用必须写事由、恢复不必），拆开后 URL 本身就说明了在做什么，
 * 排查时日志里不会出现「PUT /user/123/disabled?disabled=false」这种要靠参数值才读得懂的记录。
 *
 * <p>二期把权限点从伞权限 {@code system:manage} 细化到 {@code system:user:manage}：
 * 管人与处置举报是两种不同的职责，拆开后端只给「看板 + 管人」的运营（operator）就能禁/启账号，
 * 而不顺手拿到举报处置权。admin 同时持有伞权限与本点，不受影响。
 * 1.0.10 的三个新端点<b>不另开权限点</b>：它们都在「管人」这一职责圈内；
 * 积分调整不在本类——它继续走 {@code /api/admin/wallet/{userId}/adjust}（{@code system:wallet}），
 * 管钱与管人拆开是刻意的风险隔离，不因为详情弹窗里顺手能调积分就把两道门合成一道。
 */
@Tag(name = "16-管理后台", description = "用户管理：检索、档案、禁用恢复、登录历史、代改资料与违规标记")
@RestController
@RequestMapping("/api/admin/user")
@RequiredArgsConstructor
@SaCheckLogin
@SaCheckPermission(ImConstants.PERM_SYSTEM_USER_MANAGE)
public class AdminUserController {

    private final AdminUserService adminUserService;

    @Operation(summary = "用户列表",
            description = "关键词按账号/昵称/手机号匹配（由 im-user 执行，手机号需全号前缀），固定按注册时间倒序；"
                    + "每行带未处置工单数与在线状态，手机号为脱敏值")
    @GetMapping("/page")
    public Result<PageResult<AdminUserVO>> page(AdminUserQuery query) {
        return Result.ok(adminUserService.page(query));
    }

    @Operation(summary = "用户档案", description = "单个用户的后台视角档案，含积分余额与未处置工单数")
    @GetMapping("/{userId}")
    public Result<AdminUserVO> detail(@Parameter(description = "用户 ID") @PathVariable("userId") Long userId) {
        return Result.ok(adminUserService.detail(userId));
    }

    @Operation(summary = "禁用账号",
            description = "置 im_user.status=0 并即时踢掉该用户的全部长连接（不踢的话他手上的连接还能继续收发，"
                    + "禁用要等下次登录才生效）；必须写事由，进服务端日志。不能禁自己。"
                    + "minutes 不传为永久封禁，传了则到期由 im-user 的定时任务自动解封（上限 365 天）；"
                    + "对已禁用的账号再调一次等于改期")
    @AdminOperation(module = "user", action = "禁用账号", critical = true, targetExpr = "#userId")
    @PostMapping("/{userId}/disable")
    public Result<AdminUserVO> disable(@Parameter(description = "用户 ID") @PathVariable("userId") Long userId,
                                      @Parameter(description = "禁用事由，会写进服务端日志")
                                      @RequestParam(value = "reason", required = false) String reason,
                                      @Parameter(description = "封禁时长（分钟）；留空表示永久封禁")
                                      @RequestParam(value = "minutes", required = false) Long minutes) {
        return Result.ok(adminUserService.setDisabled(userId, true, SecurityUtil.getUserId(), reason, minutes), "账号已禁用");
    }

    @Operation(summary = "恢复账号",
            description = "解除禁用并一并清空到期时间（提前解封后留着旧日期会在列表里显示成一个作废的时间）；"
                    + "恢复后不会自动重连，需要用户重新登录")
    @AdminOperation(module = "user", action = "恢复账号", critical = true, targetExpr = "#userId")
    @PostMapping("/{userId}/enable")
    public Result<AdminUserVO> enable(@Parameter(description = "用户 ID") @PathVariable("userId") Long userId) {
        return Result.ok(adminUserService.setDisabled(userId, false, SecurityUtil.getUserId(), null, null), "账号已恢复");
    }

    @Operation(summary = "历史登录记录",
            description = "详情弹窗用：按发生时间倒序返回该账号的登录/踢线/撤销设备流水（时间、设备类型 web/pc/android/ios/mini、"
                    + "设备名、IP）；★ 服务端没有归属地库，「地点」只能到 IP 不到城市；上限 50 条，保留期外的行已被定时清理")
    @GetMapping("/{userId}/login-records")
    public Result<List<AdminLoginRecordVO>> loginRecords(
            @Parameter(description = "用户 ID") @PathVariable("userId") Long userId,
            @Parameter(description = "条数上限，默认 20，服务端夹到 50")
            @RequestParam(value = "limit", required = false) Integer limit) {
        return Result.ok(adminUserService.listLoginRecords(userId, limit));
    }

    @Operation(summary = "代改用户资料",
            description = "后台代改账号/手机号/头像，<b>null 字段不改动</b>；空串对手机号=解绑、头像=清除。"
                    + "账号同注册规则且全局唯一，手机号同注册规则且全局唯一；★ 不含昵称（昵称只走违规标记链路，"
                    + "代填等于绕过敏感词校验）。每次变更落服务端日志；改完即时失效用户简报缓存")
    @AdminOperation(module = "user", action = "代改资料", targetExpr = "#userId")
    @PutMapping("/{userId}/profile")
    public Result<AdminUserVO> updateProfile(@Parameter(description = "用户 ID") @PathVariable("userId") Long userId,
                                             @Valid @RequestBody AdminUserEditReq req) {
        return Result.ok(adminUserService.updateProfile(userId, req, SecurityUtil.getUserId()), "资料已更新");
    }

    @Operation(summary = "违规标记",
            description = "判定昵称(bit0=1)/头像(bit1=2)违规后处置：昵称<b>真实重置为随机用户名</b>（「用户+4位数字」，"
                    + "全站即刻生效而不是只遮罩）、头像清除，同时推 notify 帧在线告知本人，离线则下次登录在资料页看到横幅。"
                    + "事由必填且会送达用户；解除由<b>用户本人</b>完成：重设昵称清 bit0、重传头像清 bit1，"
                    + "后台没有撤销标记的端点（能一键恢复违规原文的话「不保留」就白说了）。系统保留账号拒绝")
    @AdminOperation(module = "user", action = "违规标记", targetExpr = "#userId")
    @PostMapping("/{userId}/violation")
    public Result<AdminUserVO> markViolation(@Parameter(description = "用户 ID") @PathVariable("userId") Long userId,
                                             @Valid @RequestBody AdminViolationReq req) {
        return Result.ok(adminUserService.markViolation(userId, req.getScope(), req.getReason(),
                SecurityUtil.getUserId()), "已标记违规并通知用户");
    }
}
