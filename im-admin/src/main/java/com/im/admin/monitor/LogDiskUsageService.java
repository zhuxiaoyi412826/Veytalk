package com.im.admin.monitor;

import com.im.admin.dto.vo.LogDiskUsageVO;
import com.im.common.config.ImProperties;
import com.im.common.util.TextUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;

/**
 * 日志目录磁盘水位统计（三期补强）：遍历 {@code im.log.home} 求总字节 + 分档字节，对照
 * {@code im.log.total-size-cap} 算占比，供监控页展示与 {@code AlertScanner} 的 DISK_WATERMARK 判定复用。
 *
 * <p><b>为什么要短 TTL 缓存</b>：全盘 stat 是目录 I/O，监控页一刷新、告警一分钟一扫，
 * 每次都真去 walk 整个日志树不划算，也会在盘本来就紧张时雪上加霜。结果缓存 {@value #CACHE_TTL_SECONDS} 秒，
 * {@code cached=true} 明标「这是缓存值」，不假装是实时。
 *
 * <p><b>口径的诚实边界</b>：{@code percent} 分母是 {@code total-size-cap}——logback 里它是<b>单 appender</b>
 * 归档上限，不是整机磁盘配额，多 appender 合计占用可能远超它，故 {@code percent} 允许 &gt; 100。
 * 这是「相对配置的保守参照」而非「相对物理磁盘剩余」；后者要 OS 层查询，超出本期口径。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class LogDiskUsageService {

    /** 结果缓存秒数：够挡住连点刷新，又不至于让页面数字太陈旧 */
    private static final long CACHE_TTL_SECONDS = 30L;

    private final ImProperties imProperties;

    private volatile LogDiskUsageVO cache;
    private volatile long cacheAtEpochMs;
    private final Object lock = new Object();

    /** 取当前水位（命中缓存直接回，否则重扫）。永不抛异常：目录不可读时回一份 totalBytes=null 的骨架 */
    public LogDiskUsageVO usage() {
        LogDiskUsageVO cached = this.cache;
        long now = System.currentTimeMillis();
        if (cached != null && now - cacheAtEpochMs < CACHE_TTL_SECONDS * 1000L) {
            return cached.toBuilder().cached(true).build();
        }
        LogDiskUsageVO fresh = scan();
        synchronized (lock) {
            this.cache = fresh;
            this.cacheAtEpochMs = System.currentTimeMillis();
        }
        return fresh;
    }

    /** 强制重扫（告警引擎可显式调用拿最新值，不受缓存 TTL 影响读到旧占比） */
    public LogDiskUsageVO usageFresh() {
        LogDiskUsageVO fresh = scan();
        synchronized (lock) {
            this.cache = fresh;
            this.cacheAtEpochMs = System.currentTimeMillis();
        }
        return fresh;
    }

    private LogDiskUsageVO scan() {
        String home = imProperties.getLog().getHome();
        String capText = imProperties.getLog().getTotalSizeCap();
        Long capBytes = parseSize(capText);
        if (TextUtil.isBlank(home)) {
            return LogDiskUsageVO.builder().home(home).capText(capText).capBytes(capBytes)
                    .at(LocalDateTime.now()).cached(false).perChannel(List.of()).build();
        }
        Path root = Paths.get(home).toAbsolutePath().normalize();
        Map<String, long[]> byChannel = new LinkedHashMap<>();   // key -> [bytes]
        long total = 0L;
        boolean readable = Files.isDirectory(root);
        if (readable) {
            try (Stream<Path> walk = Files.walk(root)) {
                List<Path> files = walk.filter(Files::isRegularFile).toList();
                for (Path f : files) {
                    long size;
                    try {
                        size = Files.size(f);
                    } catch (IOException e) {
                        continue;
                    }
                    total += size;
                    String key = classify(root, f);
                    byChannel.computeIfAbsent(key, k -> new long[1])[0] += size;
                }
            } catch (IOException e) {
                log.warn("[磁盘水位] 遍历日志目录失败 home={}: {}", home, e.getMessage());
                readable = false;
            }
        }
        int percent = (capBytes == null || capBytes <= 0) ? 0 : (int) Math.round(total * 100.0 / capBytes);
        List<LogDiskUsageVO.Channel> channels = new ArrayList<>();
        byChannel.forEach((k, v) -> channels.add(LogDiskUsageVO.Channel.builder()
                .key(k).label(labelOf(k)).bytes(v[0]).build()));
        channels.sort((a, b) -> Long.compare(b.getBytes(), a.getBytes()));
        return LogDiskUsageVO.builder()
                .home(root.toString())
                .totalBytes(readable ? total : null)
                .capBytes(capBytes)
                .capText(capText)
                .percent(readable ? percent : null)
                .at(LocalDateTime.now())
                .cached(false)
                .perChannel(channels)
                .build();
    }

    /**
     * 按相对根目录的第一段归类：子目录名（SQL/SLOW-API/MODERATION/json）直接映射，
     * 根目录下的散文件按文件名前缀（info/warn/error/DEBUG）映射，其余进 other。
     */
    private String classify(Path root, Path file) {
        Path rel = root.relativize(file);
        if (rel.getNameCount() <= 1) {
            String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
            if (name.startsWith("info")) {
                return "info";
            }
            if (name.startsWith("warn")) {
                return "warn";
            }
            if (name.startsWith("error")) {
                return "error";
            }
            if (name.startsWith("debug")) {
                return "debug";
            }
            return "other";
        }
        String top = rel.getName(0).toString().toLowerCase(Locale.ROOT);
        return switch (top) {
            case "sql" -> "slowSql";
            case "slow-api" -> "slowApi";
            case "moderation" -> "moderation";
            case "json" -> "json";
            default -> "other";
        };
    }

    private String labelOf(String key) {
        return switch (key) {
            case "info" -> "INFO";
            case "warn" -> "WARN";
            case "error" -> "ERROR";
            case "debug" -> "控制台镜像";
            case "slowSql" -> "慢 SQL";
            case "slowApi" -> "慢接口";
            case "moderation" -> "图片审核";
            case "json" -> "JSON 通道";
            default -> "其他";
        };
    }

    /**
     * 把 logback 的体积写法（{@code 5GB}/{@code 50MB}/{@code 1024KB}/{@code 500000}）折算成字节。
     * 解析不出回 null（前端显示「—」而不是硬算一个假占比）。
     */
    private Long parseSize(String text) {
        if (TextUtil.isBlank(text)) {
            return null;
        }
        String s = text.trim().toUpperCase(Locale.ROOT).replace(" ", "");
        long unit;
        if (s.endsWith("TB")) {
            unit = 1024L * 1024 * 1024 * 1024;
            s = s.substring(0, s.length() - 2);
        } else if (s.endsWith("GB")) {
            unit = 1024L * 1024 * 1024;
            s = s.substring(0, s.length() - 2);
        } else if (s.endsWith("MB")) {
            unit = 1024L * 1024;
            s = s.substring(0, s.length() - 2);
        } else if (s.endsWith("KB")) {
            unit = 1024L;
            s = s.substring(0, s.length() - 2);
        } else if (s.endsWith("B")) {
            unit = 1L;
            s = s.substring(0, s.length() - 1);
        } else {
            unit = 1L;
        }
        try {
            return (long) (Double.parseDouble(s) * unit);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
