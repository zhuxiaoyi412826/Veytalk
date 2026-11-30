package com.im.admin.audit;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 标记「需要留痕的后台写操作」，由 {@link AdminOperationAspect} 环绕落
 * {@code im_admin_operation_log}（V1.0.12，仅追加 + SHA256 哈希链）。
 *
 * <p>只标注 POST / PUT / DELETE 的写端点：GET 不入库是刻意的——读接口量大且会把
 * 「谁查了谁的聊天正文」这类敏感查询本身写进审计表，噪音与风险都高于收益
 * （高敏感读的追踪另由 {@code system:log} / 各页自身承担）。
 *
 * <p>{@link #critical()} 决定审计写失败时的姿态：{@code true} 抛出中止本次操作
 * （fail-closed，资金/权限/封禁这类「干了必须留下证据」的动作），{@code false}
 * 只记 ERROR 告警放行（fail-open，不能让审计故障反过来瘫痪后台）。
 */
@Documented
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface AdminOperation {

    /** 模块名，进 {@code module} 列：wallet / user / role / report / live / schema… */
    String module();

    /** 动作名，进 {@code action} 列：adjust / batch-adjust / frozen / ban / role-reset… */
    String action();

    /** 高危操作：审计写失败则中止本次请求（fail-closed） */
    boolean critical() default false;

    /**
     * 操作对象的 SpEL 表达式（可选），对方法入参求值后拼进 {@code target} 列。
     *
     * <p>例：{@code #userId}、{@code #req.userId}、{@code #giftId + ':' + #onShelf}。
     * 留空时切面退回用请求 URI 路径作对象标识（路径里通常已含对象 ID）。
     */
    String targetExpr() default "";
}
