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
 * 错误聚合簇（三期补强）：把 {@code error.log} 尾部一批同类异常按「归一签名」归并成一条。
 *
 * <p>目的不是精确统计，而是让监控页回答「现在最在刷的是哪几类错误、各刷了多少、最近一次什么时候」——
 * 同一异常刷屏几百条时，人要看的是「一条代表一类」而不是几百行雷同文本。
 *
 * <p>签名归一口径（见 {@code ErrorAggregator}）：{@code 异常类FQN + 首个 com.im. 栈帧（去掉行号）}，
 * message 里的易变部分（纯数字 / 雪花 ID / 十六进制串 / URL）抹成占位符，使同因异常即使参数不同也归到一簇。
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
@Schema(description = "错误聚合簇")
public class LogErrorClusterVO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @Schema(description = "归一签名：异常类FQN + 首个 com.im. 栈帧(去行号)")
    private String signature;

    @Schema(description = "尾部窗口内该簇命中条数")
    private Integer count;

    @Schema(description = "窗口内该簇最早出现的时间戳（原文）")
    private String firstSeen;

    @Schema(description = "窗口内该簇最晚出现的时间戳（原文）")
    private String lastSeen;

    @Schema(description = "样本：该簇第一条命中的归一消息（易变值已抹）")
    private String sample;

    @Schema(description = "样本 traceId（最多 5 个，供一键跳全链路）")
    private List<String> traceIds;
}
