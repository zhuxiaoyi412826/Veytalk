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
 * MySQL 运行体检响应（中间件运行体检·MySQL 侧）。
 *
 * <p>数据全部来自应用<b>已有的 JDBC 连接</b>实时查询（{@code SHOW GLOBAL VARIABLES} /
 * {@code SHOW GLOBAL STATUS} / {@code SHOW FULL PROCESSLIST} / 可选 {@code mysql.slow_log}），
 * 不读 MySQL 的服务器日志文件——MySQL 跑在独立容器里，应用容器看不到它的文件；
 * 这条路零 DDL、零文件依赖，且只跑只读语句（不改任何数据/表结构）。
 *
 * <p>{@code available} 为假时 {@code note} 说明原因（连接不可用 / 语句被拒），此时其余字段可能为空。
 * {@code slowLogReadable} 单独标：{@code mysql.slow_log} 只有当服务端 {@code log_output} 含 TABLE
 * 且账号有该表 SELECT 权限时才读得到，否则为假并给出 {@code note} 引导去看应用的 {@code SQL/slow-sql.log} 档。
 * {@code processList} 的 Info 列与 {@code slowQueries} 的 SQL 文本都已过 PII 兜底（见服务注释）。
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
@Schema(description = "MySQL 运行体检结果（运行时查询，非日志文件）")
public class MySqlRuntimeVO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @Schema(description = "本次 MySQL 基础运行时信息（variables/status/processlist）是否取到；false 时看 note")
    private Boolean available;

    @Schema(description = "不可用或降级原因说明（如连接不可用 / 慢日志表不可读），正常时为空")
    private String note;

    @Schema(description = "关注的全局变量（max_connections / slow_query_log / log_output / long_query_time 等）")
    private Map<String, String> variables;

    @Schema(description = "关注的全局状态计数器（Threads_connected / Threads_running / Uptime / Slow_queries 等）")
    private Map<String, String> status;

    @Schema(description = "mysql.slow_log 是否可读（log_output 含 TABLE 且有 SELECT 权限）；false 时 slowQueries 为空、看 note")
    private Boolean slowLogReadable;

    @Schema(description = "最近慢查询（读 mysql.slow_log，仅 slowLogReadable=true 时有值），SQL 文本已过 PII 兜底")
    private List<SlowQueryRow> slowQueries;

    @Schema(description = "当前连接/查询快照（SHOW FULL PROCESSLIST，截断至 mysql-processlist-limit），Info 已过 PII 兜底")
    private List<ProcessRow> processList;

    @Schema(description = "processList 是否因超出 mysql-processlist-limit 被截断（还有活动连接没给）")
    private Boolean processTruncated;

    /**
     * mysql.slow_log 单行慢查询。列名固定（start_time / query_time / lock_time / rows_sent / rows_examed / sql_text）。
     */
    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    @Schema(description = "MySQL 慢查询表一行")
    public static class SlowQueryRow implements Serializable {

        @Serial
        private static final long serialVersionUID = 1L;

        @Schema(description = "开始时间原文")
        private String startTime;

        @Schema(description = "查询耗时（原文，形如 00:00:01.234567）")
        private String queryTime;

        @Schema(description = "锁等待耗时（原文）")
        private String lockTime;

        @Schema(description = "返回行数")
        private Long rowsSent;

        @Schema(description = "扫描行数")
        private Long rowsExamined;

        @Schema(description = "慢查询 SQL 文本（已过 PII 兜底）")
        private String sqlText;
    }

    /**
     * SHOW FULL PROCESSLIST 单行。字段与 MySQL 原生列一一对应，取不到留空。
     */
    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    @Schema(description = "MySQL 当前连接/查询快照一行")
    public static class ProcessRow implements Serializable {

        @Serial
        private static final long serialVersionUID = 1L;

        @Schema(description = "连接 ID")
        private Long id;

        @Schema(description = "连接用户")
        private String user;

        @Schema(description = "来源 host:port")
        private String host;

        @Schema(description = "当前库名")
        private String db;

        @Schema(description = "状态：Sleep / Query / Connect 等")
        private String command;

        @Schema(description = "已持续秒数")
        private Long time;

        @Schema(description = "执行阶段状态，如 Sending data")
        private String state;

        @Schema(description = "正在执行的语句（已过 PII 兜底，可能为 null）")
        private String info;
    }
}
