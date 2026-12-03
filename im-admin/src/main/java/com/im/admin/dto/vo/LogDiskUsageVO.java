package com.im.admin.dto.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 日志目录磁盘水位（三期补强）：{@code im.log.home} 实际占用对照 {@code im.log.total-size-cap} 的占比快照。
 *
 * <p>回答的是运维那句「日志是不是快把盘写满了」。{@code percent} 是相对 {@code totalSizeCap} 的百分比，
 * 注意 logback 的 totalSizeCap 是<b>单个 appender</b> 的归档上限、不是整机磁盘配额——本口径是「相对配置的保守参照」，
 * 多 appender 合计真实占用可能更高，所以 {@code percent} 可能 &gt; 100，此时更该警惕。
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
@Schema(description = "日志磁盘水位")
public class LogDiskUsageVO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @Schema(description = "日志根目录")
    private String home;

    @Schema(description = "目录实际总字节")
    private Long totalBytes;

    @Schema(description = "参照上限字节（im.log.total-size-cap 折算）")
    private Long capBytes;

    @Schema(description = "上限原文（如 5GB）")
    private String capText;

    @Schema(description = "占比百分数（totalBytes/capBytes，可 > 100）")
    private Integer percent;

    @Schema(description = "本次统计时刻（缓存内可能略旧）")
    private LocalDateTime at;

    @Schema(description = "是否命中缓存（未真正重扫全盘）")
    private Boolean cached;

    @Schema(description = "分档占用明细")
    private List<Channel> perChannel;

    /** 单个日志档 / 子目录的占用 */
    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    @Schema(description = "分档占用")
    public static class Channel implements Serializable {
        @Serial
        private static final long serialVersionUID = 1L;

        @Schema(description = "档位标识：info/warn/error/debug/slowSql/slowApi/moderation/json/other")
        private String key;

        @Schema(description = "中文名")
        private String label;

        @Schema(description = "该档字节合计")
        private Long bytes;
    }
}
