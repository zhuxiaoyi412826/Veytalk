package com.im.admin.audit;

import com.im.admin.entity.AdminOperationLog;
import com.im.common.util.SecurityUtil;
import com.im.common.util.SensitiveMasker;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 「查看即留痕」的写审计器（三期补强）。
 *
 * <p>为什么单独一个类而不是复用 {@link AdminOperationAspect}：切面 {@code isReadOnly} 主动跳过 GET，
 * 而看日志、看审核证据图恰恰都是 GET——注解路子在这里走不通。凡「真正触碰隐私正文」的只读端点，
 * 就在其 service 里显式调本方法补一行审计。
 *
 * <p>为什么放这里而不是塞进 {@link AdminAuditService}：本类的 {@code record} 走的是被 Spring 代理过的
 * {@link AdminAuditService#record}（{@code REQUIRES_NEW}），自调用会绕过代理丢事务性；
 * 独立成一个只读留痕的小组件，职责比往审计核心里加「读」的方法更干净。
 *
 * <p><b>fail-open</b>：留痕本身绝不能反过来挡住管理员排障——组装/落库任何异常都只 {@code log.error}，
 * 绝不抛给调用方（与高危资金动作的 fail-closed 相反，这里没有「宁可报错」的理由）。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AdminReadAuditRecorder {

    /** 与 {@code AdminOperationAspect} 同口径的 params 截断上限 */
    private static final int PARAMS_MAX = 2000;
    private static final int TARGET_MAX = 128;

    private final AdminAuditService auditService;
    private final SensitiveMasker sensitiveMasker;

    /**
     * 补一行「只读查看」审计（普通级、成功态）。未登录 / 无请求上下文时静默跳过（拿不到 admin_id 也记不了）。
     *
     * @param module 模块标识（如 {@code log}）
     * @param action 动作名（如 {@code 查看日志} / {@code 全链路检索} / {@code 查看审核图片}）
     * @param target 对象标识（日志档 key、审核记录 ID 等）
     * @param params 入参摘要对象（会被 {@link SensitiveMasker} 脱敏 + 值级 PII 兜底后落 params 列）
     */
    public void record(String module, String action, String target, Object params) {
        try {
            HttpServletRequest request = SecurityUtil.getRequest();
            Long adminId = SecurityUtil.getUserIdOrNull();
            if (request == null || adminId == null) {
                return;
            }
            AdminOperationLog row = new AdminOperationLog();
            row.setAdminId(adminId);
            row.setAdminName(auditService.lookupAdminName(adminId));
            row.setModule(module);
            row.setAction(action);
            row.setTarget(truncate(target, TARGET_MAX));
            row.setMethod(request.getMethod());
            row.setUri(request.getRequestURI());
            row.setParams(sensitiveMasker.maskedJson(params, PARAMS_MAX));
            row.setClientIp(SecurityUtil.getClientIp());
            row.setUserAgent(SecurityUtil.getUserAgent());
            row.setResult(AdminOperationLog.RESULT_OK);
            row.setCritical(0);
            auditService.record(row);
        } catch (Exception e) {
            log.error("[查看留痕] 审计写入失败（fail-open 放行）module={} action={} target={}: {}",
                    module, action, target, e.getMessage(), e);
        }
    }

    private String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() > max ? value.substring(0, max) : value;
    }
}
