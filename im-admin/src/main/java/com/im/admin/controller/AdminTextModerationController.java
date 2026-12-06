package com.im.admin.controller;

import cn.dev33.satoken.annotation.SaCheckLogin;
import cn.dev33.satoken.annotation.SaCheckPermission;
import com.im.admin.audit.AdminOperation;
import com.im.admin.dto.req.TextWarnRequest;
import com.im.admin.service.AdminTextModerationService;
import com.im.common.api.PageResult;
import com.im.common.api.Result;
import com.im.common.constant.ImConstants;
import com.im.common.domain.AdminTextModerationDTO;
import com.im.common.domain.AdminTextModerationQueryDTO;
import com.im.common.util.SecurityUtil;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 后台文字审核记录（审核记录·文字）。
 *
 * <p>这一屏与图片审核（{@code AdminLogController} 挂 {@code system:log}）<b>分属不同权限</b>：
 * 文字记录里存的是<b>敏感词遮罩前的聊天原文</b>，读它等于读任意聊天正文，所以整个控制器统一到
 * {@code system:message:manage}——与「消息管理」那一屏同级，是全后台最敏感的一档。
 * 这不是把两个入口混为一谈：能看图片命中记录的人，未必能看到被遮掉的聊天原文。
 *
 * <p>三端点：翻页检索（正文截断）、单条全文（后端留一行只读审计）、经客服下发内容警告（写操作，留痕）。
 * 警告是<b>人工逐条点击</b>触发，非命中即自动发；文案可在弹框里改，留空则走服务端默认模板。
 */
@Tag(name = "16-管理后台", description = "文字审核记录：屏蔽前后对照与内容警告")
@RestController
@RequestMapping("/api/admin/text-moderation")
@RequiredArgsConstructor
@SaCheckLogin
@SaCheckPermission(ImConstants.PERM_SYSTEM_MESSAGE_MANAGE)
public class AdminTextModerationController {

    private final AdminTextModerationService adminTextModerationService;

    @Operation(summary = "文字审核记录翻页",
            description = "排序固定按主键倒序（雪花 ID 即时间序）。可按发送用户 ID、用户名（昵称 / 账号，模糊反查 ID 集）、场景（chat_send / chat_edit）、"
                    + "命中时间区间过滤。列表里的前后正文按 200 字截断并置 {@code contentTruncated}，"
                    + "全文走单条端点。昵称批量回填，注销用户显示「已注销用户」")
    @GetMapping("/page")
    public Result<PageResult<AdminTextModerationDTO>> page(AdminTextModerationQueryDTO query) {
        return Result.ok(adminTextModerationService.page(query));
    }

    @Operation(summary = "单条全文",
            description = "唯一交出遮罩前后完整正文的端点（列表里被截断的部分在这里给全），供并排比对。"
                    + "<b>读一次在后端留一行只读审计</b>（这条屏吐的是聊天原文）。记录不存在回 1004")
    @GetMapping("/{id}")
    public Result<AdminTextModerationDTO> detail(@Parameter(description = "文字审核记录 ID") @PathVariable("id") Long id) {
        return Result.ok(adminTextModerationService.detail(id));
    }

    @Operation(summary = "发送内容警告",
            description = "以官方客服（用户 ID=1）身份向该记录的用户单聊发一条警告，内容可自定义（留空走默认模板）。"
                    + "<b>经 internal 发送跳过好友/禁言校验</b>，即使用户已删除客服仍能送达。"
                    + "发送成功后累加该行 {@code warn_count} 并回写警告态；发送失败即报错、不置警告态。"
                    + "不能向官方账号自身发送；文案超 500 字回 1001")
    @AdminOperation(module = "message", action = "发送内容警告", critical = true, targetExpr = "#id")
    @PostMapping("/{id}/warn")
    public Result<AdminTextModerationDTO> warn(@Parameter(description = "文字审核记录 ID") @PathVariable("id") Long id,
                                               @RequestBody(required = false) @Valid TextWarnRequest request) {
        String content = request == null ? null : request.getContent();
        AdminTextModerationDTO updated = adminTextModerationService.sendWarning(id, content, SecurityUtil.getUserId());
        return Result.ok(updated, "警告已通过客服发送");
    }
}
