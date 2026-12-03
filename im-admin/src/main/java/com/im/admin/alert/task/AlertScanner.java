package com.im.admin.alert.task;

import com.im.admin.alert.entity.SystemAlert;
import com.im.admin.alert.service.SystemAlertService;
import com.im.admin.config.AdminProperties;
import com.im.admin.dto.vo.LogDiskUsageVO;
import com.im.admin.monitor.LogDiskUsageService;
import com.im.admin.service.AdminLogService;
import com.im.common.util.JsonUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 应用内告警扫描器（三期补强）：每 {@code im.admin.alert-scan-seconds} 秒读日志尾窗做一次判定，
 * 命中就经 {@link SystemAlertService#raise} 落 {@code im_system_alert}（去重冷却在 service 里）。
 *
 * <p><b>为什么用日志尾窗而不是内存计数器</b>：错误/登录风暴/转码失败都已经如实落在 {@code error.log}/{@code warn.log}，
 * 尾窗扫描复用同一份事实源，不另建一套会与日志对不上的旁路计数；重启也不丢判定基线。
 *
 * <p><b>时间窗口判定</b>：logback FILE_PATTERN 行首时间戳格式定长（{@code yyyy-MM-dd HH:mm:ss.SSS}），
 * 同格式下字典序 = 时间序，故直接拿「窗口起点字符串」与行首 ts 比较，免去解析。
 * 每轮尾读上限 {@value #SCAN_TAIL_LINES} 行——窗口内错误若多到装不下，那本身就已远超阈值。
 *
 * <p><b>四类判定</b>：ERROR_SPIKE（error 尾窗新增数 &gt; 阈值）、LOGIN_ANOMALY（warn 内登录失效/code=1002 计数）、
 * TRANSCODE_FAIL（warn 内转码失败关键字计数）、DISK_WATERMARK（磁盘占比达 warn/critical 百分比）。
 * 转码这里按「窗口内累计条数」而非严格「连续」判定：跨扫描周期维护连续态脆弱且收益低，累计达阈值同样该报。
 *
 * <p>总开关 {@code im.admin.alert-enabled=false} 时整个扫描直接跳过（已落库历史仍可查）。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AlertScanner {

    /** 单轮尾读的行数上限（够覆盖一分钟窗口内的正常量与一次明显突增，又不至于啃整个大文件） */
    private static final int SCAN_TAIL_LINES = 2000;
    /** 行首时间戳，与 FILE_PATTERN 逐字对应；定长格式下可用字典序比较时间先后 */
    private static final Pattern TS = Pattern.compile("^(\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}\\.\\d{3})");
    private static final DateTimeFormatter TS_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS");

    /** 登录异常风暴命中的关键词（ResultCode.UNAUTHORIZED 的文案与 code） */
    private static final String[] LOGIN_MARKERS = {"登录状态已失效", "code=1002"};
    /** 转码失败命中的关键词（见 VideoTranscodeService 的 WARN 文案） */
    private static final String[] TRANSCODE_MARKERS = {"[转码] 转码失败", "[转码] 队列已满"};

    private final AdminProperties adminProperties;
    private final AdminLogService adminLogService;
    private final SystemAlertService systemAlertService;
    private final LogDiskUsageService logDiskUsageService;
    private final JsonUtil jsonUtil;

    @Scheduled(initialDelayString = "30", fixedDelayString = "${im.admin.alert-scan-seconds:60}",
            timeUnit = TimeUnit.SECONDS)
    public void scan() {
        if (!adminProperties.isAlertEnabled()) {
            return;
        }
        try {
            int window = Math.max(15, adminProperties.getAlertScanSeconds());
            String windowStart = LocalDateTime.now().minusSeconds(window).format(TS_FMT);
            scanErrorSpike(windowStart, window);
            scanWarnBased(windowStart, window);
            scanDiskWatermark();
        } catch (Exception e) {
            // 扫描器绝不能因一次判定异常把后续周期带崩：@Scheduled 抛异常会终止该任务线程
            log.error("[告警引擎] 本轮扫描异常（不影响下一轮）: {}", e.getMessage(), e);
        }
    }

    /** error.log 尾窗内落在本窗口的记录数超阈值 → ERROR_SPIKE */
    private void scanErrorSpike(String windowStart, int window) {
        int threshold = adminProperties.getErrorRateThreshold();
        if (threshold <= 0) {
            return;
        }
        int count = countInWindow(adminLogService.tailRawLines("error", SCAN_TAIL_LINES), windowStart);
        if (count <= threshold) {
            return;
        }
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("windowSeconds", window);
        detail.put("errorCount", count);
        detail.put("threshold", threshold);
        systemAlertService.raise(SystemAlert.TYPE_ERROR_SPIKE, SystemAlert.TYPE_ERROR_SPIKE,
                SystemAlert.SEVERITY_WARN,
                "错误率突增：最近 " + window + "s 新增 " + count + " 条 ERROR（阈值 " + threshold + "）",
                jsonUtil.toJson(detail));
    }

    /** warn.log 尾窗内分别数登录异常与转码失败两类命中 */
    private void scanWarnBased(String windowStart, int window) {
        List<String> lines = adminLogService.tailRawLines("warn", SCAN_TAIL_LINES);
        int login = 0;
        int transcode = 0;
        for (String line : lines) {
            if (!inWindow(line, windowStart)) {
                continue;
            }
            if (containsAny(line, LOGIN_MARKERS)) {
                login++;
            }
            if (containsAny(line, TRANSCODE_MARKERS)) {
                transcode++;
            }
        }
        int loginThreshold = adminProperties.getLoginAnomalyThreshold();
        if (loginThreshold > 0 && login > loginThreshold) {
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("windowSeconds", window);
            detail.put("loginAnomalyCount", login);
            detail.put("threshold", loginThreshold);
            systemAlertService.raise(SystemAlert.TYPE_LOGIN_ANOMALY, SystemAlert.TYPE_LOGIN_ANOMALY,
                    SystemAlert.SEVERITY_WARN,
                    "登录异常风暴：最近 " + window + "s 命中 " + login + " 次登录失效/code=1002（阈值 " + loginThreshold + "）",
                    jsonUtil.toJson(detail));
        }
        int transcodeThreshold = adminProperties.getTranscodeFailThreshold();
        if (transcodeThreshold > 0 && transcode >= transcodeThreshold) {
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("windowSeconds", window);
            detail.put("transcodeFailCount", transcode);
            detail.put("threshold", transcodeThreshold);
            systemAlertService.raise(SystemAlert.TYPE_TRANSCODE_FAIL, SystemAlert.TYPE_TRANSCODE_FAIL,
                    SystemAlert.SEVERITY_WARN,
                    "转码连续失败：最近 " + window + "s 失败 " + transcode + " 次（阈值 " + transcodeThreshold + "）",
                    jsonUtil.toJson(detail));
        }
    }

    /** 磁盘水位：占比 ≥ critical 发 CRITICAL，≥ warn 发 WARN（否则不报，让冷却窗自然收敛） */
    private void scanDiskWatermark() {
        LogDiskUsageVO usage = logDiskUsageService.usageFresh();
        Integer percent = usage.getPercent();
        if (percent == null) {
            return;
        }
        int warn = adminProperties.getDiskWarnPercent();
        int critical = adminProperties.getDiskCriticalPercent();
        if (critical > 0 && percent >= critical) {
            raiseDisk(SystemAlert.SEVERITY_CRITICAL, percent, usage, warn, critical);
        } else if (warn > 0 && percent >= warn) {
            raiseDisk(SystemAlert.SEVERITY_WARN, percent, usage, warn, critical);
        }
    }

    private void raiseDisk(String severity, int percent, LogDiskUsageVO usage, int warn, int critical) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("percent", percent);
        detail.put("totalBytes", usage.getTotalBytes());
        detail.put("capBytes", usage.getCapBytes());
        detail.put("capText", usage.getCapText());
        detail.put("warnPercent", warn);
        detail.put("criticalPercent", critical);
        systemAlertService.raise(SystemAlert.TYPE_DISK_WATERMARK, SystemAlert.TYPE_DISK_WATERMARK,
                severity, "日志磁盘水位 " + percent + "%（占用 " + nullToDash(usage.getTotalBytes())
                        + " 字节 / 上限参照 " + nullToDash(usage.getCapText()) + "）",
                jsonUtil.toJson(detail));
    }

    /** 统计尾窗行里落在 [windowStart, ∞) 的记录数（按行首时间戳，无 ts 的行不计） */
    private int countInWindow(List<String> lines, String windowStart) {
        int n = 0;
        for (String line : lines) {
            if (inWindow(line, windowStart)) {
                n++;
            }
        }
        return n;
    }

    private boolean inWindow(String line, String windowStart) {
        Matcher m = TS.matcher(line);
        if (!m.find()) {
            return false;
        }
        return m.group(1).compareTo(windowStart) >= 0;
    }

    private boolean containsAny(String line, String[] markers) {
        for (String mk : markers) {
            if (line.contains(mk)) {
                return true;
            }
        }
        return false;
    }

    private String nullToDash(Object value) {
        return value == null ? "—" : String.valueOf(value);
    }
}
