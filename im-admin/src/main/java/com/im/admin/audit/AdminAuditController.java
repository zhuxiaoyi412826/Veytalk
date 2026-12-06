package com.im.admin.audit;

import cn.dev33.satoken.annotation.SaCheckLogin;
import cn.dev33.satoken.annotation.SaCheckPermission;
import com.im.admin.audit.dto.AuditQuery;
import com.im.admin.audit.dto.AuditVO;
import com.im.admin.audit.dto.AuditVerifyVO;
import com.im.common.api.PageResult;
import com.im.common.api.Result;
import com.im.common.constant.ImConstants;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 后台操作审计（V1.0.12）：留痕的检索、详情与哈希链验真。
 *
 * <p>整个模块<b>只有读与验真，没有任何删除/修改端点</b>——审计表的防篡改叙事
 * 从 API 面就开始：即便拿到一个有全部后台权限的账号，也没有任何界面路径能抹掉一行。
 *
 * <p>权限单设 {@code system:audit}（135）而不并进 {@code system:log}：后者读的是
 * 服务器日志文件（面向排障，内容随 logback 滚动可消失），前者读的是数据库里的
 * 责任链（面向追责，设计上不可变）。两者的保留期、备份策略与受众都不同。
 *
 * <p>verify 用 POST 而不是 GET：重算整条链是 O(n) 的哈希计算，GET 会被浏览器预取、
 * 爬虫与监控探活无意触发；POST 让「验链」至少是一次明确的主动动作。它同样不改数据。
 */
@Tag(name = "16-管理后台", description = "操作审计：管理员写操作的留痕检索与哈希链验真（只读，无删除端点）")
@RestController
@RequestMapping("/api/admin/audit")
@RequiredArgsConstructor
@SaCheckLogin
@SaCheckPermission(ImConstants.PERM_SYSTEM_AUDIT)
public class AdminAuditController {

    private final AdminAuditService adminAuditService;

    @Operation(summary = "审计翻页",
            description = "条件全部可选叠加 AND，按链序号倒序（最新在前）；keyword 命中管理员名/对象/URI。"
                    + "params 已脱敏截断，超长内容看详情")
    @GetMapping("/page")
    public Result<PageResult<AuditVO>> page(AuditQuery query) {
        return Result.ok(adminAuditService.page(query));
    }

    @Operation(summary = "审计详情",
            description = "单行全字段（含 prev_hash/rowHash 原文），行展开时调用；不存在回 1004")
    @GetMapping("/detail/{id}")
    public Result<AuditVO> detail(@Parameter(description = "审计行 ID（雪花，按字符串回传）")
                                  @PathVariable("id") Long id) {
        return Result.ok(adminAuditService.detail(id));
    }

    @Operation(summary = "哈希链验真",
            description = "按 seq 升序重算整条链，报告首个异常：CHAIN_BREAK 链被删插重排 / "
                    + "HASH_MISMATCH 行内容被改 / TRUNCATED 行数超 2 万仅验前缀。"
                    + "计算在内存里做，不改任何数据；行数大时是一次全表扫，手动点不要挂轮询")
    @PostMapping("/verify")
    public Result<AuditVerifyVO> verify() {
        return Result.ok(adminAuditService.verify());
    }
}
