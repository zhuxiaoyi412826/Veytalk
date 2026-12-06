package com.im.admin.monitor;

import com.im.admin.config.AdminProperties;
import com.im.admin.dto.vo.MySqlRuntimeVO;
import com.im.admin.dto.vo.RedisRuntimeVO;
import com.im.common.util.PiiScrubber;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

/**
 * 中间件运行体检（Redis / MySQL 实时查询，非日志文件）。
 *
 * <p>为什么是「运行时查询」而不是「读 MySQL/Redis 的日志文件」：这套部署里 MySQL、Redis 各在独立容器，
 * 应用容器看不到它们的服务器日志文件；就算看到，读文件要引路径参数（越权面）、要区分 dev/prod 落盘位置，
 * 成本高收益低。走应用<b>已有的连接</b>跑 {@code INFO}/{@code SHOW GLOBAL ...}/{@code SHOW FULL PROCESSLIST}
 * 这类只读命令，零 DDL、零文件依赖，用户不用执行任何 SQL。MinIO 没有等价的干净查询接口，本期不做。
 *
 * <h2>fail-safe 是第一原则</h2>
 * <p>这是一个「看一眼」的运维面板，绝不能因为某个命令被服务端禁用、某张表没权限、连接抖动就把后台请求打成 500。
 * 因此每一段取数都各自 try/catch：取到多少算多少，取不到的段留空并在 {@code note} 里说明，
 * {@code available} 只反映「这次到底连上没有」。Redis 慢命令解析、MySQL 慢日志表读取尤其如此。
 *
 * <h2>PII 口径</h2>
 * <p>{@code SLOWLOG} 里的命令参数、{@code PROCESSLIST} 的 Info 列、{@code mysql.slow_log} 的 SQL 文本，
 * 都可能原样带着手机号/身份证（一条 {@code SET uid:138... } 或一句 {@code WHERE phone='...'}）。
 * 回吐前统一过 {@link PiiScrubber#scrub(String)} 值级兜底——这是「宁滥勿漏」的取舍，
 * 运维少看一截被遮的数字，远好过把某个真实手机号显示在后台页上。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MiddlewareRuntimeService {

    /** 仿 AdminAuditService：Redis 未必配置，用 ObjectProvider 惰性取，取不到就是没 Redis 体检 */
    private final ObjectProvider<StringRedisTemplate> redisProvider;
    private final DataSource dataSource;
    private final AdminProperties adminProperties;

    /** 惰性包装现有 DataSource，不额外建 JdbcTemplate Bean（项目既有约定） */
    private volatile JdbcTemplate jdbc;

    private JdbcTemplate jdbc() {
        JdbcTemplate it = jdbc;
        if (it == null) {
            synchronized (this) {
                if (jdbc == null) {
                    jdbc = new JdbcTemplate(dataSource);
                }
                it = jdbc;
            }
        }
        return it;
    }

    /** INFO 一把取全（默认含 server/clients/memory/stats/keyspace 等），键即 info 字段名，直接摊平成 Map */
    private static final String[] REDIS_CONFIG_KEYS = {
            "maxmemory", "maxmemory-policy", "appendonly", "timeout",
            "slowlog-log-slower-than", "slowlog-max-len", "databases"
    };

    /* ==================== Redis ==================== */

    public RedisRuntimeVO redisRuntime() {
        StringRedisTemplate template = redisProvider.getIfAvailable();
        if (template == null) {
            return RedisRuntimeVO.builder()
                    .available(false)
                    .note("Redis 未配置或连接模板不可用，跳过运行时查询")
                    .slowCommands(new ArrayList<>())
                    .build();
        }
        try {
            return template.execute((RedisCallback<RedisRuntimeVO>) connection -> {
                Map<String, String> info = new LinkedHashMap<>();
                String note = null;
                try {
                    Properties props = connection.serverCommands().info();
                    for (String name : props.stringPropertyNames()) {
                        info.put(name, props.getProperty(name));
                    }
                } catch (Exception e) {
                    log.warn("Redis INFO 取数失败: {}", e.getMessage());
                    note = "INFO 取数失败：" + e.getMessage();
                }

                Map<String, String> config = new LinkedHashMap<>();
                for (String key : REDIS_CONFIG_KEYS) {
                    try {
                        Properties cfg = connection.serverCommands().getConfig(key);
                        for (String name : cfg.stringPropertyNames()) {
                            config.put(name, cfg.getProperty(name));
                        }
                    } catch (Exception e) {
                        // CONFIG GET 在很多云 Redis / 加固部署里被禁用，取不到不报错，只是面板少几项
                        log.debug("Redis CONFIG GET {} 不可用: {}", key, e.getMessage());
                    }
                }

                List<RedisRuntimeVO.SlowCommand> slow = readSlowlog(connection);
                boolean hasData = !info.isEmpty() || !config.isEmpty() || !slow.isEmpty();
                return RedisRuntimeVO.builder()
                        .available(hasData)
                        .note(hasData ? note : "Redis 连接可用但未取到任何运行时数据（命令可能被禁用）")
                        .info(info)
                        .config(config)
                        .slowCommands(slow)
                        .build();
            });
        } catch (Exception e) {
            log.warn("Redis 运行体检整体失败: {}", e.getMessage());
            return RedisRuntimeVO.builder()
                    .available(false)
                    .note("Redis 运行时查询失败：" + e.getMessage())
                    .slowCommands(new ArrayList<>())
                    .build();
        }
    }

    /**
     * 原始 {@code SLOWLOG GET <count>}：spring-data-redis 4.x 的类型化 slowLogGet 已移除，退回 execute +
     * 防御式解析。返回结构因驱动/版本而异（整型可能是 Long/String，命令参数可能是 byte[] 数组的数组），
     * 任何形状不符或异常一律跳过该条、绝不让整块崩——解析不出就是慢命令列表为空，面板仍能看 INFO/CONFIG。
     */
    @SuppressWarnings("unchecked")
    private List<RedisRuntimeVO.SlowCommand> readSlowlog(RedisConnection connection) {
        List<RedisRuntimeVO.SlowCommand> out = new ArrayList<>();
        int count = Math.max(1, adminProperties.getRedisSlowlogCount());
        try {
            Object raw = connection.execute("SLOWLOG",
                    "GET".getBytes(StandardCharsets.UTF_8),
                    String.valueOf(count).getBytes(StandardCharsets.UTF_8));
            if (!(raw instanceof List)) {
                return out;
            }
            for (Object entry : (List<Object>) raw) {
                if (!(entry instanceof List)) {
                    continue;
                }
                List<Object> fields = (List<Object>) entry;
                if (fields.size() < 4) {
                    continue;
                }
                Long id = toLong(fields.get(0));
                Long ts = toLong(fields.get(1));
                Long micros = toLong(fields.get(2));
                String command = joinCommand(fields.get(3));
                if (command == null) {
                    continue;
                }
                out.add(RedisRuntimeVO.SlowCommand.builder()
                        .id(id)
                        .timestampSeconds(ts)
                        .durationMicros(micros)
                        .command(PiiScrubber.scrub(command))
                        .build());
            }
        } catch (Exception e) {
            // SLOWLOG 被禁 / 返回形状不认识：降级为空列表，不算失败
            log.debug("Redis SLOWLOG 解析失败或不可用: {}", e.getMessage());
        }
        return out;
    }

    /** 把 SLOWLOG 条目里的命令部分（参数列表）拼成一条可读命令串 */
    @SuppressWarnings("unchecked")
    private String joinCommand(Object cmdField) {
        if (cmdField instanceof List) {
            List<Object> parts = (List<Object>) cmdField;
            StringBuilder sb = new StringBuilder();
            for (Object p : parts) {
                if (sb.length() > 0) {
                    sb.append(' ');
                }
                sb.append(toText(p));
            }
            return sb.length() == 0 ? null : sb.toString();
        }
        return cmdField == null ? null : toText(cmdField);
    }

    /* ==================== MySQL ==================== */

    /** 关注的全局变量（其余不上面板，避免把 500 多行一股脑回吐） */
    private static final List<String> MYSQL_VARIABLES = Arrays.asList(
            "version", "max_connections", "open_files_limit", "character_set_server", "collation_server",
            "slow_query_log", "slow_query_log_file", "log_output", "long_query_time",
            "wait_timeout", "interactive_timeout", "innodb_buffer_pool_size",
            "innodb_flush_log_at_trx_commit", "transaction_isolation");

    /** 关注的全局状态计数器 */
    private static final List<String> MYSQL_STATUS = Arrays.asList(
            "Uptime", "Threads_connected", "Threads_running", "Threads_cached", "Threads_created",
            "Max_used_connections", "Aborted_clients", "Aborted_connects",
            "Slow_queries", "Questions", "Com_select", "Com_insert", "Com_update", "Com_delete",
            "Innodb_row_lock_waits", "Innodb_row_lock_time_avg");

    public MySqlRuntimeVO mysqlRuntime() {
        Map<String, String> variables = new LinkedHashMap<>();
        Map<String, String> status = new LinkedHashMap<>();
        List<MySqlRuntimeVO.ProcessRow> processList = new ArrayList<>();
        boolean truncated = false;
        String note = null;
        boolean available = false;

        try {
            // SHOW GLOBAL VARIABLES / STATUS 都返回 (name, value) 两列，但列名随版本有 Value / Variable_value 差异，
            // 统一按「第一列=名、第二列=值」的位置读，再去白名单里过滤，规避列名拼写分歧
            Map<String, String> allVars = readNameValue("SHOW GLOBAL VARIABLES");
            for (String key : MYSQL_VARIABLES) {
                String v = allVars.get(key.toLowerCase());
                if (v != null) {
                    variables.put(key, v);
                }
            }
            Map<String, String> allStatus = readNameValue("SHOW GLOBAL STATUS");
            for (String key : MYSQL_STATUS) {
                String v = allStatus.get(key.toLowerCase());
                if (v != null) {
                    status.put(key, v);
                }
            }

            int limit = Math.max(1, adminProperties.getMysqlProcesslistLimit());
            List<Map<String, Object>> rows = jdbc().queryForList("SHOW FULL PROCESSLIST");
            truncated = rows.size() > limit;
            int show = Math.min(rows.size(), limit);
            for (int i = 0; i < show; i++) {
                Map<String, Object> r = rows.get(i);
                processList.add(MySqlRuntimeVO.ProcessRow.builder()
                        .id(toLong(get(r, "Id")))
                        .user(str(get(r, "User")))
                        .host(str(get(r, "Host")))
                        .db(str(get(r, "db")))
                        .command(str(get(r, "Command")))
                        .time(toLong(get(r, "Time")))
                        .state(str(get(r, "State")))
                        .info(PiiScrubber.scrub(str(get(r, "Info"))))
                        .build());
            }
            available = true;
        } catch (Exception e) {
            log.warn("MySQL 运行体检基础查询失败: {}", e.getMessage());
            note = "MySQL 运行时查询失败：" + e.getMessage();
        }

        // 慢日志表：只有 log_output 含 TABLE 才可能读；FILE 输出时 mysql.slow_log 是空的，走应用的 SQL/slow-sql.log 档
        boolean slowLogReadable = false;
        List<MySqlRuntimeVO.SlowQueryRow> slowQueries = new ArrayList<>();
        String logOutput = variables.get("log_output");
        boolean tableOutput = logOutput != null && logOutput.toUpperCase().contains("TABLE");
        if (available && tableOutput) {
            try {
                int limit = Math.max(1, adminProperties.getMysqlSlowLogLimit());
                List<Map<String, Object>> srows = jdbc().queryForList(
                        "SELECT start_time, query_time, lock_time, rows_sent, rows_examined, sql_text "
                                + "FROM mysql.slow_log ORDER BY start_time DESC LIMIT " + limit);
                for (Map<String, Object> r : srows) {
                    slowQueries.add(MySqlRuntimeVO.SlowQueryRow.builder()
                            .startTime(str(get(r, "start_time")))
                            .queryTime(str(get(r, "query_time")))
                            .lockTime(str(get(r, "lock_time")))
                            .rowsSent(toLong(get(r, "rows_sent")))
                            .rowsExamined(toLong(get(r, "rows_examined")))
                            .sqlText(PiiScrubber.scrub(str(get(r, "sql_text"))))
                            .build());
                }
                slowLogReadable = true;
            } catch (Exception e) {
                // 无 mysql.slow_log 的 SELECT 权限（很常见）或表不存在：不算整体失败，只标不可读并给指引
                log.debug("mysql.slow_log 不可读: {}", e.getMessage());
                slowLogReadable = false;
                note = (note == null ? "" : note + "；") + "mysql.slow_log 不可读（权限或表缺失），慢查询请看应用的 SQL/slow-sql.log 档";
            }
        } else if (available && !tableOutput) {
            note = "服务端 log_output 未含 TABLE，mysql.slow_log 不落表；慢查询请看应用的 SQL/slow-sql.log 档";
        }

        return MySqlRuntimeVO.builder()
                .available(available)
                .note(note)
                .variables(variables)
                .status(status)
                .slowLogReadable(slowLogReadable)
                .slowQueries(slowQueries)
                .processList(processList)
                .processTruncated(truncated)
                .build();
    }

    /**
     * 读 SHOW GLOBAL VARIABLES / STATUS 这类「(名, 值)」两列结果。
     * 列名随 MySQL 版本可能是 Value 或 Variable_value，故按<b>位置</b>取前两列，键统一转小写便于白名单匹配。
     */
    private Map<String, String> readNameValue(String sql) {
        Map<String, String> map = new LinkedHashMap<>();
        List<Map<String, Object>> rows = jdbc().queryForList(sql);
        for (Map<String, Object> r : rows) {
            Object[] vals = r.values().toArray();
            if (vals.length >= 2 && vals[0] != null) {
                map.put(String.valueOf(vals[0]).toLowerCase(), vals[1] == null ? "" : String.valueOf(vals[1]));
            }
        }
        return map;
    }

    /* ==================== 通用取值/转换（全 null / 类型安全） ==================== */

    /** 按列名（忽略大小写）从结果行取值，兼容 SHOW 语句列名大小写差异 */
    private Object get(Map<String, Object> row, String col) {
        Object v = row.get(col);
        if (v != null) {
            return v;
        }
        for (Map.Entry<String, Object> e : row.entrySet()) {
            if (e.getKey() != null && e.getKey().equalsIgnoreCase(col)) {
                return e.getValue();
            }
        }
        return null;
    }

    private String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    private Long toLong(Object o) {
        if (o == null) {
            return null;
        }
        if (o instanceof Number) {
            return ((Number) o).longValue();
        }
        if (o instanceof byte[]) {
            return toLong(new String((byte[]) o, StandardCharsets.UTF_8));
        }
        try {
            return Long.parseLong(String.valueOf(o).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private String toText(Object o) {
        if (o == null) {
            return "";
        }
        if (o instanceof byte[]) {
            return new String((byte[]) o, StandardCharsets.UTF_8);
        }
        return String.valueOf(o);
    }
}
