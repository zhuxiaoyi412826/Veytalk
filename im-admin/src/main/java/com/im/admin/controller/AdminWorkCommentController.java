package com.im.admin.controller;

import cn.dev33.satoken.annotation.SaCheckLogin;
import cn.dev33.satoken.annotation.SaCheckPermission;
import com.im.admin.audit.AdminOperation;
import com.im.admin.service.AdminWorkCommentService;
import com.im.common.api.PageResult;
import com.im.common.api.Result;
import com.im.common.constant.ImConstants;
import com.im.common.domain.AdminWorkCommentDTO;
import com.im.common.domain.AdminWorkCommentQueryDTO;
import com.im.common.util.SecurityUtil;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 后台「全板块作品评论」治理：跨 video/image/music/article/novel/novel_book 的评论翻页、屏蔽/取消屏蔽、删除。
 *
 * <p>独立权限点 136 {@code system:comment:manage}（类级固定注解即可，不像 {@code AdminWorkController}
 * 那样需要 {@code WorkAuthGuard}：评论是单点，board 只是列表过滤维度不是权限维度）。
 *
 * <p>路径前缀是 {@code /api/admin/comment}，刻意<b>不复用</b> {@code /api/admin/work/**}：那一套有
 * {@code @GetMapping("/{type}/page")}，若评论也挂进去，{@code /api/admin/work/comment/page} 会与
 * {@code /{type}/page}（type=comment）产生歧义映射，Spring 启动即报错。分开前缀最干净。
 *
 * <p>「屏蔽」与「删除」是两个端点：屏蔽可逆、用户端即刻不可见但行保留；删除是逻辑删且<b>连带其下全部回复</b>，
 * 误删成本高于屏蔽。两个动作、两个按钮、两次确认，而不是一个开关拨错就没了。
 */
@Tag(name = "16-管理后台", description = "评论管理：全板块作品评论的检索、屏蔽/取消屏蔽与删除")
@RestController
@RequestMapping("/api/admin/comment")
@RequiredArgsConstructor
@SaCheckLogin
@SaCheckPermission(ImConstants.PERM_SYSTEM_COMMENT_MANAGE)
public class AdminWorkCommentController {

    private final AdminWorkCommentService adminWorkCommentService;

    @Operation(summary = "评论列表",
            description = "跨作品的评论队列，不传 board 就是全站待处理。含已屏蔽行（status=2，处理申诉时正要看被藏起来的那条）；"
                    + "固定按创建时间倒序。每行补齐评论者/被回复人昵称与目标作品标题")
    @GetMapping("/page")
    public Result<PageResult<AdminWorkCommentDTO>> page(AdminWorkCommentQueryDTO query) {
        return Result.ok(adminWorkCommentService.page(query));
    }

    @Operation(summary = "屏蔽评论",
            description = "置 status=2：用户端评论区即刻不可见。<b>对一级评论连带屏蔽其下全部回复</b>——只藏父行会留下"
                    + "一批找不到父的回复，评论区永久残缺。reason 只进服务端审计日志；幂等")
    @AdminOperation(module = "comment", action = "屏蔽评论", targetExpr = "#id")
    @PostMapping("/{id}/block")
    public Result<AdminWorkCommentDTO> block(@Parameter(description = "评论 ID") @PathVariable("id") Long id,
                                             @Parameter(description = "事由，只进服务端审计日志") @RequestParam(value = "reason", required = false) String reason) {
        return Result.ok(adminWorkCommentService.setStatus(id, true, SecurityUtil.getUserId(), reason), "评论已屏蔽");
    }

    @Operation(summary = "取消屏蔽",
            description = "置回 status=1。<b>连带恢复被它一并屏蔽的回复</b>（父放出来，子才有意义）；幂等")
    @AdminOperation(module = "comment", action = "取消屏蔽", targetExpr = "#id")
    @PostMapping("/{id}/unblock")
    public Result<AdminWorkCommentDTO> unblock(@Parameter(description = "评论 ID") @PathVariable("id") Long id) {
        return Result.ok(adminWorkCommentService.setStatus(id, false, SecurityUtil.getUserId(), null), "评论已取消屏蔽");
    }

    @Operation(summary = "删除评论",
            description = "逻辑删（deleted=1），与作者自删同一落点。<b>删一级评论连带逻辑删其下全部回复</b>。不可恢复；幂等")
    @AdminOperation(module = "comment", action = "删除评论", critical = true, targetExpr = "#id")
    @DeleteMapping("/{id}")
    public Result<Void> delete(@Parameter(description = "评论 ID") @PathVariable("id") Long id) {
        adminWorkCommentService.delete(id, SecurityUtil.getUserId());
        return Result.ok(null, "评论已删除");
    }
}
