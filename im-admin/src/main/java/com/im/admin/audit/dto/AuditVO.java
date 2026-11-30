package com.im.admin.audit.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 审计日志行（翻页与详情共用）。
 *
 * <p>prevHash / rowHash 一并给出：列表页默认收起，但「这一行有没有被改过」恰恰是
 * 这一屏存在的意义，展开可见才有威慑力。ID 类字段按全局 Long 序列化策略走
 * （超安全范围自动转字符串），前端原样回传，不得 Number()。
 */
@Data
@Builder
@Schema(description = "后台操作审计日志行")
public class AuditVO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @Schema(description = "审计行 ID（雪花）")
    private Long id;

    @Schema(description = "链序号（自增，验链断点按它报告）")
    private Long seq;

    @Schema(description = "操作人用户 ID")
    private Long adminId;

    @Schema(description = "操作时管理员账号名/昵称")
    private String adminName;

    @Schema(description = "模块")
    private String module;

    @Schema(description = "动作")
    private String action;

    @Schema(description = "对象标识")
    private String target;

    @Schema(description = "HTTP 方法")
    private String method;

    @Schema(description = "请求 URI")
    private String uri;

    @Schema(description = "脱敏后的入参 JSON（超长带 truncated 标记）")
    private String params;

    @Schema(description = "结果：1 成功 0 失败")
    private Integer result;

    @Schema(description = "失败原因")
    private String errorMsg;

    @Schema(description = "接口耗时（毫秒）")
    private Integer costMs;

    @Schema(description = "客户端 IP")
    private String clientIp;

    @Schema(description = "User-Agent")
    private String userAgent;

    @Schema(description = "高危操作：1 是 0 否")
    private Integer critical;

    @Schema(description = "上一行哈希（链首为 64 个 0）")
    private String prevHash;

    @Schema(description = "本行哈希 SHA256(prev_hash ‖ 规范化行内容)")
    private String rowHash;

    @Schema(description = "操作时间")
    private LocalDateTime createTime;
}
