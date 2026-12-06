package com.im.admin.audit.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;

/**
 * 哈希链验真结果：{@code /api/admin/audit/verify} 的返回体。
 *
 * <p>只报「首个」断点而不报全部：验真的用途是回答「这条链完不完整、从哪儿开始不可信」，
 * 一处被改后续必然全断，列几十个断点没有增量信息，还会把篡改范围免费指给攻击者。
 */
@Data
@Builder
@Schema(description = "审计哈希链验真结果")
public class AuditVerifyVO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @Schema(description = "链是否完整可信（checked < total 时为 false：只验了前缀）")
    private boolean ok;

    @Schema(description = "表内审计行总数")
    private long total;

    @Schema(description = "本次实际重算的行数（超上限时只验最近的，见 message）")
    private long checked;

    @Schema(description = "首个异常行的链序号；ok 为 true 时是 null")
    private Long brokenSeq;

    @Schema(description = "异常类型：CHAIN_BREAK 前序哈希衔接不上 / HASH_MISMATCH 行内容被改 / TRUNCATED 行数超上限未全验")
    private String brokenType;

    @Schema(description = "人类可读结论，前端直接展示")
    private String message;
}
