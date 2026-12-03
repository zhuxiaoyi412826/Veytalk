package com.im.admin.monitor;

import com.im.admin.config.AdminProperties;
import com.im.admin.dto.vo.LogErrorClusterVO;
import com.im.admin.service.AdminLogService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 错误聚合（三期补强）：把 {@code error.log} 尾部一批异常按「归一签名」聚类，供监控页被动查看。
 *
 * <p>与「告警引擎」（{@code AlertScanner}）是两层不同的东西：本类<b>不判定、不通知</b>，只回答
 * 「当前尾部窗口里最在刷哪几类错误、各多少条」。告警引擎读的是判定阈值，看的是这里。
 *
 * <p>读取走 {@link AdminLogService#tailRawLines}——路径越界防护收在日志服务一处，本类不碰文件系统调用。
 *
 * <h2>签名归一口径</h2>
 * <p>一条 error 记录 = 一行 {@code ts LEVEL ... : msg}（logback 的 FILE_PATTERN）+ 其后若干行堆栈
 * （PatternLayout 在无 {@code %ex} 时自动追加异常栈）。签名优先取 {@code 异常类FQN @ 首个 com.im. 栈帧(去行号)}：
 * 只认框架自己那一帧定位「从哪儿抛的」，JDK/三方栈帧不进签名（否则同一处异常因栈深浅被拆成多簇），
 * {@code Caused by:} 链也只取最外层那个异常类。纯 JDK/三方异常（无 com.im 帧）退化为「仅异常类FQN」。
 * 若是无栈的 {@code log.error("...")}（只有 message），退化为「logger + 归一后的 message」——
 * 此时 message 是唯一可分组的信号。message 里的易变值（数字/雪花/URL/十六进制）先抹成占位符再参与兜底签名。
 *
 * <p>{@code HEADER} 正则必须与 logback FILE_PATTERN 逐字段对应；改落盘格式时这里要一起改，否则解析不出记录。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ErrorAggregator {

    private final AdminLogService adminLogService;
    private final AdminProperties adminProperties;

    /** 与 FILE_PATTERN 对应的一行头：ts LEVEL [thread] [traceId] [uid:x] logger : message */
    private static final Pattern HEADER = Pattern.compile(
            "^(\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}\\.\\d{3})\\s+(\\S+)\\s+"
                    + "\\[([^\\]]*)]\\s+\\[([^\\]]*)]\\s+\\[uid:([^\\]]*)]\\s+(\\S+)\\s*:\\s*(.*)$");
    /** 异常头行：全限定类名（以 Exception/Error/Throwable 结尾），行首锚定故不会误吃 Caused by 链 */
    private static final Pattern EX_CLASS = Pattern.compile(
            "^((?:[a-zA-Z_$][\\w$]*\\.)+[A-Z]\\w*(?:Exception|Error|Throwable))(?::|$)");
    /** 栈帧：{@code at com.im.xxx.Class.method(File.java:120)}，取 com.im. 开头的类 + 方法（不含行号） */
    private static final Pattern IM_FRAME = Pattern.compile(
            "^\\s*at\\s+(com\\.im\\.[\\w.$]+)\\.([\\w$<>]+)\\(");

    /**
     * 聚合一版尾部错误。返回按命中条数倒序的簇列表（最刷的在最前）。
     *
     * <p>扫描上限 {@code im.admin.error-cluster-scan-lines}；窗口内没有可解析的 error 记录时回空列表。
     */
    public List<LogErrorClusterVO> cluster() {
        int scan = (int) Math.max(1, adminProperties.getErrorClusterScanLines());
        List<String> lines = adminLogService.tailRawLines("error", scan);
        Map<String, Cluster> buckets = new LinkedHashMap<>();
        ErrRecord record = null;
        for (String line : lines) {
            Matcher header = HEADER.matcher(line);
            if (header.matches()) {
                if (record != null) {
                    flush(buckets, record);
                }
                record = new ErrRecord();
                record.ts = header.group(1);
                record.logger = header.group(6);
                record.message = header.group(7);
                record.trace = normalizeToken(header.group(4));
                continue;
            }
            if (record == null) {
                // 文件开头是上一条记录遗留的半截栈（尾读从中间开始），无主行不认领
                continue;
            }
            if (record.exClass == null) {
                Matcher ec = EX_CLASS.matcher(line.trim());
                if (ec.find()) {
                    record.exClass = ec.group(1);
                    continue;
                }
            }
            if (record.frame == null) {
                Matcher fr = IM_FRAME.matcher(line);
                if (fr.find()) {
                    record.frame = fr.group(1) + "." + fr.group(2);
                }
            }
        }
        if (record != null) {
            flush(buckets, record);
        }
        List<LogErrorClusterVO> result = new ArrayList<>();
        for (Map.Entry<String, Cluster> e : buckets.entrySet()) {
            Cluster c = e.getValue();
            result.add(LogErrorClusterVO.builder()
                    .signature(e.getKey())
                    .count(c.count)
                    .firstSeen(c.firstTs)
                    .lastSeen(c.lastTs)
                    .sample(c.sample)
                    .traceIds(new ArrayList<>(c.traceIds))
                    .build());
        }
        result.sort((a, b) -> Integer.compare(b.getCount(), a.getCount()));
        return result;
    }

    /** 按归一口径算出这条记录的签名并计入对应簇 */
    private void flush(Map<String, Cluster> buckets, ErrRecord r) {
        String signature;
        if (r.exClass != null) {
            signature = r.frame != null ? r.exClass + " @" + r.frame : r.exClass;
        } else {
            // 无异常类：有栈帧也聊胜于无，否则用 logger + 归一 message 兜底分组
            String norm = normalizeMessage(r.message);
            signature = "logger:" + r.logger + (norm.isEmpty() ? "" : " :: " + norm);
        }
        Cluster c = buckets.computeIfAbsent(signature, k -> new Cluster());
        c.count++;
        if (c.firstTs == null || (r.ts != null && r.ts.compareTo(c.firstTs) < 0)) {
            c.firstTs = r.ts;
        }
        if (c.lastTs == null || (r.ts != null && r.ts.compareTo(c.lastTs) > 0)) {
            c.lastTs = r.ts;
        }
        if (c.sample == null && r.message != null) {
            c.sample = normalizeMessage(r.message);
        }
        if (r.trace != null && c.traceIds.size() < 5) {
            c.traceIds.add(r.trace);
        }
    }

    /** traceId 缺省是 '-'（logback %X{traceId:--} 的默认值），不当作有效样本 */
    private String normalizeToken(String value) {
        return value == null || value.isBlank() || "-".equals(value) ? null : value;
    }

    /**
     * message 归一：URL / 0x十六进制 / ≥6 位连续数字（雪花/订单）/ 其余独立数字，分别抹成占位符。
     * 用于 sample 展示，也用于无异常类时的兜底签名——抹掉易变值后同因消息才聚得到一起。
     */
    private String normalizeMessage(String message) {
        if (message == null) {
            return "";
        }
        String s = message;
        s = s.replaceAll("https?://\\S+", "{url}");
        s = s.replaceAll("0x[0-9a-fA-F]+", "{hex}");
        s = s.replaceAll("\\d{6,}", "{id}");
        s = s.replaceAll("\\b\\d+\\b", "{n}");
        if (s.length() > 200) {
            s = s.substring(0, 200) + "...";
        }
        return s;
    }

    /** 正在拼装的一条 error 记录（头行 + 后续栈） */
    private static final class ErrRecord {
        private String ts;
        private String trace;
        private String logger;
        private String message;
        private String exClass;
        private String frame;
    }

    /** 单簇累加器 */
    private static final class Cluster {
        private int count;
        private String firstTs;
        private String lastTs;
        private String sample;
        private final Set<String> traceIds = new LinkedHashSet<>();
    }
}
