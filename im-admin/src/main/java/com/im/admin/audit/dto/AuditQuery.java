package com.im.admin.audit.dto;

import com.im.common.domain.PageQuery;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.io.Serial;
import java.time.LocalDateTime;

/**
 * 审计日志翻页入参：全部条件可选，叠加为 AND。
 *
 * <p>keyword 命中的是 adminName / target / uri 三列的模糊匹配（在 service 里拼），
 * 基类的分页收敛与 100 上限照用——审计表行数只会单调增长，没有上限就等于让人拖着玩全表扫。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@Schema(description = "后台操作审计查询参数")
public class AuditQuery extends PageQuery {

    @Serial
    private static final long serialVersionUID = 1L;

    @Schema(description = "按操作人用户 ID 精确过滤")
    private Long adminId;

    @Schema(description = "按模块精确过滤：wallet / user / role / report / live / schema…")
    private String module;

    @Schema(description = "按动作精确过滤：adjust / frozen / ban…")
    private String action;

    @Schema(description = "按结果过滤：1 成功 0 失败，留空为全部")
    private Integer result;

    @Schema(description = "时间窗起点（含），如 2026-11-29T00:00:00")
    private LocalDateTime startTime;

    @Schema(description = "时间窗终点（含），如 2026-11-29T23:59:59")
    private LocalDateTime endTime;
}
