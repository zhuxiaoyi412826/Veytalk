package com.im.admin.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 管理后台配置，挂在 {@code im.admin} 前缀下。
 *
 * <p>为什么放在本模块而不是 im-common 的 {@code ImProperties}：这些旋钮<b>只有 im-admin 自己读</b>。
 * {@code ImProperties.linkmic} 之所以不得不放公共层，是因为连麦信令服务在 im-websocket、
 * 配置却要 im-live 写，两层都要看得见；举报配额与看板缓存没有这种跨模块读者。
 * 放本模块的代价是：配置项散在两个前缀下，看 {@code application.yml} 时要认得出 {@code im.admin} 归谁。
 */
@Data
@Component
@ConfigurationProperties(prefix = "im.admin")
public class AdminProperties {

    /**
     * 举报入口总开关。
     *
     * <p>关掉的是<b>用户提交举报</b>（{@code POST /api/report} 直接拒绝），后台已有工单仍可查看与处置——
     * 已经报上来的事不能因为运维关个开关就当没发生，那是把用户的求助当噪声处理。
     * 前端举报入口按 {@code GET /api/report/config} 返回的开关隐藏，不让用户点了才报错。
     */
    private boolean enabled = true;

    /**
     * 单个用户每日可提交的举报条数上限。
     *
     * <p>防的是「对着一个人连点二十次举报」把队列刷满，不是防正常用户。
     * 20 条足够一个真实用户一天里遇到的所有坏人，再多就是脚本。
     */
    private int dailyQuota = 20;

    /** 同一用户对同一对象的去重窗口（小时），窗口内重复提交报 {@code REPORT_DUPLICATED} */
    private int dedupHours = 24;

    /** 补充描述最大长度，与表列 {@code reason_text varchar(500)} 对齐；改大要一起改表 */
    private int reasonTextMax = 500;

    /**
     * 证据摘要最大长度。
     *
     * <p>由各模块的 SPI 实现自己截断（它才知道正文在哪里），im-admin 在落库前再夹一道兜底：
     * 契约管不住实现，<b>两道比一道便宜</b>，多一次 substring 换的是「工单表不会被一段聊天记录撑爆」。
     */
    private int excerptMax = 200;

    /**
     * 看板聚合缓存秒数。
     *
     * <p>0 表示不缓存（每次刷新都真跑一遍 COUNT，本地库调试用）。
     * 线上别设太大：看板上的数字与队列实际情况差得越久，管理员越容易按旧数做处置决定；
     * 无论取值多少，页面都会显示「数据截至 HH:mm:ss」，滞后是明写出来的而不是猜的。
     */
    private int dashboardCacheSeconds = 60;

    /**
     * 后台处置动作是否需要填写说明。
     *
     * <p>默认 true：封号、撤回消息、中断直播都是伤用户的动作，不留一句理由的话，
     * 事后没人能回答「当时为什么动了他」。关掉这个开关只该出现在自动化脚本接入的场景。
     */
    private boolean handleRemarkRequired = true;

    /**
     * 处置人是否对举报人可见（后台二期的可选透明化旋钮）。
     *
     * <p>默认 <b>false</b>：沿用一期口径——{@code ReportVO} 不带处置人信息，管理员是谁对普通用户没意义，
     * 一旦进响应就可能被截图当成「平台内部人员名录」。打开后，举报人自己的工单列表（{@code /api/report/mine}）
     * 每行会带 {@code handlerName}，处理结论通知的文案也会署名处置人昵称，便于「有事知道找谁」。
     *
     * <p>这是一个静态 yml 开关而非配置页旋钮：二期没有做系统配置表，改这个值需要改 {@code application.yml}
     * 重启生效；之所以宁可麻烦一点，是因为它改的是「对外的隐私口径」，不该让谁都能在后台随手拨。
     */
    private boolean reportHandlerVisible = false;

    /* ==================== 监控告警与日志管理（三期） ==================== */

    /**
     * 慢接口阈值（毫秒）：{@code /api/**} 里耗时超过这个值的请求会被记进环形缓冲并写
     * {@code com.im.slowapi} 告警日志（落 {@code SLOW-API/slow-api.log}）。
     * <=0 表示关掉慢接口拦截（监控页仍看 actuator 指标，只是没有最近慢接口列表）。
     *
     * <p>与 {@code im.log.slow-sql-millis} 是两层不同的旋钮：那个量单条 SQL，这个量整个请求；
     * 一个接口慢可能是 N 条各自不超 SQL 阈值的查询叠出来的，两边都有才能定位。
     */
    private long slowRequestMillis = 1000;

    /** 慢接口环形缓冲条数：只留最近这些条给监控页，更早的靠日志文件回溯 */
    private int slowRequestHistory = 200;

    /**
     * 日志管理页单次 tail 的行数上限。文件最大 50MB，整读会先把后台自己拖死，
     * 所以只给尾读；需要全文时走服务器本地文件，后台不做下载端点（多一条把日志外带的路径）。
     */
    private int logTailMaxLines = 2000;

    /* ==================== 全链路检索 / 错误聚合 / 告警引擎 / 磁盘水位（三期补强） ==================== */

    /**
     * traceId 全链路检索时，<b>单个日志档</b>一次扫描的行数上限（跨 info/warn/error/slowSql/slowApi 逐档扫尾窗）。
     *
     * <p>太小会漏掉较早的 span，太大一次请求要把几个 50MB 文件的尾部都读进内存。5000 是
     * 「一次请求的全部日志足以落进这个尾窗」的经验值；真要翻远古链路走归档 date 参数，不靠抬这个。
     */
    private int traceScanLines = 5000;

    /**
     * 全链路检索合并后的<b>返回总条数</b>上限。跨档归并排序后超过它直接截断并在 VO 里置 {@code truncated=true}，
     * 而不是静默丢掉——「看不全」必须是明说的，否则运维会误以为一次请求就这些日志。
     */
    private int traceMaxLines = 2000;

    /** 错误聚合读 {@code error.log} 尾部做聚类时的扫描行数上限（同样是尾窗，不做全量重扫） */
    private int errorClusterScanLines = 5000;

    /**
     * 应用内告警引擎总开关。关掉后 {@code AlertScanner} 不再扫描判定，但已落库的历史告警仍可查——
     * 关掉的是「继续产生新告警」，不是「假装没告过」（与 {@link #enabled} 关举报入口同一个道理）。
     */
    private boolean alertEnabled = true;

    /**
     * 告警扫描周期（秒）。太短空转耗 I/O（每轮都要读几个日志文件尾部），太长故障发生后要等很久才出告警。
     * 60 秒是「分钟内一定看得见」的折中；与 {@code @Scheduled} 固定频率配合，改这个值需重启生效。
     */
    private int alertScanSeconds = 60;

    /** 错误率突增阈值：单个扫描窗口内 {@code error.log} 新增行数超过它就发 {@code ERROR_SPIKE} */
    private int errorRateThreshold = 20;

    /** 登录异常风暴阈值：窗口内 {@code warn.log} 命中登录失效 / code=1002 的次数超过它就发 {@code LOGIN_ANOMALY} */
    private int loginAnomalyThreshold = 30;

    /** 转码连续失败阈值：{@code warn.log} 内转码失败关键字连续达到 N 条发 {@code TRANSCODE_FAIL} */
    private int transcodeFailThreshold = 5;

    /**
     * 同一 {@code dedupKey} 的冷却秒数。窗口内重复命中只更新 {@code last_time / occur_count} 不新插一行，
     * 防的是「一次持续故障每 60 秒刷一条同样的告警把列表淹掉」——冷却窗内合并，让一条告警代表一段持续期。
     */
    private int alertCooldownSeconds = 600;

    /** 日志目录磁盘水位 WARN 阈值（占 {@code im.log.total-size-cap} 的百分比） */
    private int diskWarnPercent = 80;

    /** 日志目录磁盘水位 CRITICAL 阈值（占 {@code im.log.total-size-cap} 的百分比），写满前最后的告警机会 */
    private int diskCriticalPercent = 95;

    /* ==================== 中间件运行体检（Redis / MySQL 实时查询，非日志文件） ==================== */

    /**
     * Redis {@code SLOWLOG GET} 一次取的条目数上限。
     *
     * <p>Redis 的慢命令日志只在内存里滚动 {@code slowlog-max-len} 条，取多了既没意义又拖慢这次后台请求。
     * 20 条够看清「现在谁在把 Redis 拖住」；要更多靠调这个值重启，不在页面上给输入口（防拿它扫全量）。
     */
    private int redisSlowlogCount = 20;

    /**
     * MySQL 慢查询表 {@code mysql.slow_log} 一次回读的行数上限（仅当服务端 {@code log_output} 含 TABLE 时可读）。
     *
     * <p>该表可能是全库最大的一张（每条慢查询一行），必须 LIMIT 夹死；FILE 输出的慢日志本就走不到这条 SQL，
     * 由应用自身的 {@code SQL/slow-sql.log} 档覆盖。
     */
    private int mysqlSlowLogLimit = 50;

    /**
     * MySQL {@code SHOW FULL PROCESSLIST} 展示行数上限。
     *
     * <p>processlist 是瞬时快照，连接风暴时能刷出上千行；截断只留前 N 行并在前端说明「已截断」，
     * 不把整张活动连接表塞进一个后台响应。
     */
    private int mysqlProcesslistLimit = 200;

    /* ==================== SQL 版本管理（台账 1.0.5） ==================== */

    /**
     * 版本脚本目录（装着 V*.sql / U*.sql 配对脚本）。
     *
     * <p>留空时从工作目录逐级向上找 {@code sql/versions}：从仓库根启动直接命中，
     * 从 im-bootstrap 启动经 {@code ../sql/versions} 命中。生产部署在 jar 外部跑时
     * 建议显式写绝对路径，别赌启动目录。找不到目录时页面只提示不报错，
     * 但应用/回滚两个动作端点会拒绝执行。
     */
    private String schemaDir = "";
}
