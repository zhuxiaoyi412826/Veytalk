package com.im.admin.audit;

import com.im.admin.entity.AdminOperationLog;
import com.im.common.api.Result;
import com.im.common.exception.BusinessException;
import com.im.common.api.ResultCode;
import com.im.common.util.SecurityUtil;
import com.im.common.util.SensitiveMasker;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.springframework.expression.Expression;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.expression.spel.support.StandardEvaluationContext;
import org.springframework.core.DefaultParameterNameDiscoverer;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 拦截 {@link AdminOperation} 标注的后台写端点，落 {@code im_admin_operation_log}。
 *
 * <p>切点在 Controller 方法上（与 {@code WebLogAspect} 同层），时序刚好落在业务事务之外：
 * proceed() 返回时内层 service 事务已提交/回滚，成功失败都能如实记 result。
 *
 * <p><b>fail-closed 的诚实边界</b>（critical=true 且审计写失败时抛异常中止请求）：
 * 切面在业务<b>之后</b>写审计，所以「中止」中止不了已提交的资金动作——它的实际语义是
 * 「宁可前端报错、逼运维立刻来对账，也不让一次没有证据的高危操作安静地成功」。
 * 真正的前置占位写（pending 行 + 回填）要两阶段设计，超出本期口径，改动账本前先读这段。
 *
 * <p>GET 与未登录一律跳过：前者是注解使用纪律的双保险，后者拿不到 admin_id（NOT NULL），
 * 且登录失败自有 {@code im_login_log} 留痕。
 */
@Slf4j
@Aspect
@Component
@RequiredArgsConstructor
public class AdminOperationAspect {

    /** params 列截断上限：TEXT 放得下，但一次后台操作的入参没道理超过两千字符 */
    private static final int PARAMS_MAX = 2000;
    private static final int ERROR_MSG_MAX = 500;

    private final AdminAuditService auditService;
    private final SensitiveMasker sensitiveMasker;

    /** SpEL 编译缓存：表达式来自注解常量，数量有限，进程内缓存即可 */
    private final Map<String, Expression> expressionCache = new ConcurrentHashMap<>();
    private final DefaultParameterNameDiscoverer nameDiscoverer = new DefaultParameterNameDiscoverer();
    private final SpelExpressionParser parser = new SpelExpressionParser();

    @Around("@annotation(adminOperation)")
    public Object around(ProceedingJoinPoint joinPoint, AdminOperation adminOperation) throws Throwable {
        long start = System.currentTimeMillis();
        try {
            Object ret = joinPoint.proceed();
            writeQuietly(joinPoint, adminOperation, ret, null, System.currentTimeMillis() - start);
            return ret;
        } catch (Throwable e) {
            writeQuietly(joinPoint, adminOperation, null, e, System.currentTimeMillis() - start);
            throw e;
        }
    }

    /**
     * 组装并落一行。组装环节的意外（SpEL、序列化）只告警不波及业务；
     * 落库失败在 {@link #record}：按 critical 决定 fail-closed / fail-open，
     * 所以 record 必须站在 try 之外——否则 fail-closed 的异常会被自己吞掉。
     */
    private void writeQuietly(ProceedingJoinPoint jp, AdminOperation op, Object ret, Throwable error, long costMs) {
        AdminOperationLog row;
        try {
            HttpServletRequest request = SecurityUtil.getRequest();
            if (request == null || isReadOnly(request)) {
                return;
            }
            Long adminId = SecurityUtil.getUserIdOrNull();
            if (adminId == null) {
                return;
            }
            row = buildRow(jp, op, request, adminId);
            row.setCostMs((int) Math.min(costMs, Integer.MAX_VALUE));
            if (error != null) {
                row.setResult(AdminOperationLog.RESULT_FAIL);
                row.setErrorMsg(truncate(error.getMessage() == null
                        ? error.getClass().getSimpleName() : error.getMessage(), ERROR_MSG_MAX));
            } else if (ret instanceof Result<?> result && !result.isSuccess()) {
                row.setResult(AdminOperationLog.RESULT_FAIL);
                row.setErrorMsg(truncate(result.getMessage(), ERROR_MSG_MAX));
            } else {
                row.setResult(AdminOperationLog.RESULT_OK);
            }
        } catch (Exception e) {
            // 走到这里是组装炸了（不是落库炸）：业务本身已按原样返回/抛出，审计缺席只告警
            log.error("[操作审计] 组装审计行失败 module={} action={}: {}", op.module(), op.action(), e.getMessage(), e);
            return;
        }
        record(row, op);
    }
    
    private AdminOperationLog buildRow(ProceedingJoinPoint jp, AdminOperation op,
                                       HttpServletRequest request, Long adminId) {
        AdminOperationLog row = new AdminOperationLog();
        row.setAdminId(adminId);
        row.setAdminName(auditService.lookupAdminName(adminId));
        row.setModule(op.module());
        row.setAction(op.action());
        row.setTarget(resolveTarget(jp, op, request));
        row.setMethod(request.getMethod());
        row.setUri(request.getRequestURI());
        row.setParams(sensitiveMasker.maskedJson(describableArgs(jp.getArgs()), PARAMS_MAX));
        row.setClientIp(SecurityUtil.getClientIp());
        row.setUserAgent(SecurityUtil.getUserAgent());
        row.setCritical(op.critical() ? 1 : 0);
        return row;
    }

    /** 落库与失败姿态的分岔点：critical 的写失败抛出去中止请求，其余记 ERROR 放行 */
    private void record(AdminOperationLog row, AdminOperation op) {
        try {
            auditService.record(row);
        } catch (Exception e) {
            if (op.critical()) {
                log.error("[操作审计] 高危操作审计写入失败（fail-closed 中止请求）module={} action={} target={}",
                        op.module(), op.action(), row.getTarget(), e);
                throw new BusinessException(ResultCode.BUSINESS_ERROR,
                        "操作审计写入失败，本次高危操作已中止，请核对结果后重试");
            }
            log.error("[操作审计] 审计写入失败（fail-open 放行）module={} action={} target={}",
                    op.module(), op.action(), row.getTarget(), e);
        }
    }

    private boolean isReadOnly(HttpServletRequest request) {
        String method = request.getMethod();
        return "GET".equalsIgnoreCase(method) || "HEAD".equalsIgnoreCase(method) || "OPTIONS".equalsIgnoreCase(method);
    }

    /** targetExpr 用 SpEL 对入参求值；留空退回 URI 路径（路径里通常已含对象 ID） */
    private String resolveTarget(ProceedingJoinPoint jp, AdminOperation op, HttpServletRequest request) {
        if (op.targetExpr().isBlank()) {
            return truncate(request.getRequestURI(), 128);
        }
        try {
            MethodSignature signature = (MethodSignature) jp.getSignature();
            String[] names = nameDiscoverer.getParameterNames(signature.getMethod());
            StandardEvaluationContext context = new StandardEvaluationContext();
            Object[] args = jp.getArgs();
            if (names != null) {
                for (int i = 0; i < names.length && i < args.length; i++) {
                    context.setVariable(names[i], args[i]);
                }
            }
            Object value = expressionCache
                    .computeIfAbsent(op.targetExpr(), parser::parseExpression)
                    .getValue(context);
            return value == null ? null : truncate(String.valueOf(value), 128);
        } catch (Exception e) {
            log.warn("[操作审计] targetExpr 求值失败 expr={}: {}", op.targetExpr(), e.getMessage());
            return truncate(request.getRequestURI(), 128);
        }
    }

    /** 与 WebLogAspect 同款降级：文件与 Servlet 对象不进 JSON，只留一句描述 */
    private List<Object> describableArgs(Object[] args) {
        List<Object> out = new ArrayList<>();
        if (args == null) {
            return out;
        }
        for (Object arg : args) {
            if (arg == null || arg instanceof MultipartFile || arg instanceof MultipartFile[]
                    || arg instanceof HttpServletRequest || arg instanceof jakarta.servlet.http.HttpServletResponse) {
                continue;
            }
            out.add(arg);
        }
        return out;
    }

    private String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() > max ? value.substring(0, max) : value;
    }
}
