package com.im.admin.dto.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serial;
import java.io.Serializable;
import java.util.List;
import java.util.Map;

/**
 * Redis 运行体检响应（中间件运行体检·Redis 侧）。
 *
 * <p>数据全部来自应用<b>已有的 Lettuce 连接</b>实时查询（{@code INFO}、{@code CONFIG GET}、
 * {@code SLOWLOG GET}），不是读 Redis 的服务器日志文件——Redis 跑在独立容器里，应用容器看不到它的文件，
 * 而且读文件要引路径、涉及越权与 dev/prod 位置差异，运行时查询这条路零 DDL、零文件依赖。
 *
 * <p>{@code available} 为假时 {@code note} 说明原因（Redis 未配置 / 连接不可用 / 命令被禁用），
 * 此时其余字段可能为空但不代表 Redis 有问题——是这次取不到，别让面板 500。
 * {@code slowCommands} 里的命令文本已过 PII 兜底（见服务注释）。
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
@Schema(description = "Redis 运行体检结果（运行时查询，非日志文件）")
public class RedisRuntimeVO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @Schema(description = "本次 Redis 运行时信息是否取到；false 时看 note，其余字段可能为空")
    private Boolean available;

    @Schema(description = "不可用或降级原因说明（如 Redis 未配置 / 命令被禁用），可用时为空")
    private String note;

    @Schema(description = "INFO server+clients+memory+stats+keyspace 合并后的键值（键为 info 字段名）")
    private Map<String, String> info;

    @Schema(description = "关注的部分 CONFIG 项（maxmemory / maxmemory-policy / slowlog-log-slower-than 等），取不到的项不出现")
    private Map<String, String> config;

    @Schema(description = "最近慢命令（SLOWLOG GET），已过 PII 兜底；服务端禁用 SLOWLOG 时为空列表")
    private List<SlowCommand> slowCommands;

    /**
     * 单条 Redis 慢命令。字段来自 {@code SLOWLOG GET} 的原始返回，解析不出的条目会被跳过（见服务注释）。
     */
    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    @Schema(description = "Redis 慢命令条目")
    public static class SlowCommand implements Serializable {

        @Serial
        private static final long serialVersionUID = 1L;

        @Schema(description = "慢日志序号（SLOWLOG 单调递增 ID）")
        private Long id;

        @Schema(description = "发生时间（Unix 秒）")
        private Long timestampSeconds;

        @Schema(description = "执行耗时（微秒）")
        private Long durationMicros;

        @Schema(description = "命令与参数拼接（已过 PII 兜底，可能含 key 名）")
        private String command;

        @Schema(description = "来源客户端地址:port（若返回里带）")
        private String clientAddr;
    }
}
