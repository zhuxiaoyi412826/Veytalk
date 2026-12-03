package com.im.admin.dto.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serial;
import java.io.Serializable;
import java.util.List;

/**
 * traceId 全链路检索响应（三期补强）。
 *
 * <p>把散落在 info / warn / error / 慢 SQL / 慢接口 各档里、带同一 traceId（或同一 userId）的日志行，
 * 按行首时间戳归并成一条升序时间线，让「一次请求/一个用户跨了哪几档、顺序如何」一眼看全——
 * 不用登服务器对五个文件分别 grep。
 *
 * <p>{@code matched} 语义：命中的原始行数（截断前）。{@code truncated} 为真时说明命中很多、
 * 只回了最近的 {@code traceMaxLines} 条，更早的被丢弃，别把「没显示」当成「没发生」。
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
@Schema(description = "traceId 全链路检索结果")
public class LogTraceVO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @Schema(description = "查询的 traceId（可为空，按 userId 查时）")
    private String traceId;

    @Schema(description = "查询的 userId（可为空，按 traceId 查时）")
    private String userId;

    @Schema(description = "检索的日期（yyyy-MM-dd），空表示当天活动文件")
    private String date;

    @Schema(description = "跨档命中的原始总行数（截断前）")
    private Integer matched;

    @Schema(description = "是否因超出 trace-max-lines 被截断（还有更早的没给）")
    private Boolean truncated;

    @Schema(description = "命中条目，按时间戳升序")
    private List<Entry> entries;

    @Schema(description = "扫描了哪些日志档（逗号分隔的档位 key），便于理解覆盖范围")
    private String scannedChannels;

    /**
     * 单条命中日志。字段是从一行文本里按 logback 的 FILE_PATTERN 解析出来的，解析不出的行会被跳过。
     */
    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    @Schema(description = "全链路命中的单条日志")
    public static class Entry implements Serializable {

        @Serial
        private static final long serialVersionUID = 1L;

        @Schema(description = "行首时间戳原文（yyyy-MM-dd HH:mm:ss.SSS）")
        private String ts;

        @Schema(description = "来源日志档 key：info / warn / error / slowSql / slowApi")
        private String channel;

        @Schema(description = "日志级别")
        private String level;

        @Schema(description = "logger 名")
        private String logger;

        @Schema(description = "日志正文（已过值级 PII 兜底）")
        private String message;
    }
}
