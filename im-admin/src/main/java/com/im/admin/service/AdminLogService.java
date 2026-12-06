package com.im.admin.service;

import com.im.admin.audit.AdminReadAuditRecorder;
import com.im.admin.config.AdminProperties;
import com.im.admin.dto.vo.LogArchiveVO;
import com.im.admin.dto.vo.LogContentVO;
import com.im.admin.dto.vo.LogFileVO;
import com.im.admin.dto.vo.LogTraceVO;
import com.im.common.api.ResultCode;
import com.im.common.config.ImProperties;
import com.im.common.exception.BusinessException;
import com.im.common.util.PiiScrubber;
import com.im.common.util.TextUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * 日志管理：把 logback 落在磁盘上的分档日志安全地读回后台页面（三期）。
 *
 * <h2>路径穿越是这里唯一的重安全问题</h2>
 *
 * <p>防线有两层，第一层就够了，第二层是保险：
 * <ol>
 *   <li><b>前端根本不传路径</b>：只传白名单 key（{@code error} / {@code slowSql}…），
 *       key→相对路径的映射是本类里的不可变常量表。传任何不在表里的值直接 400，
 *       {@code ../} 编码得再花哨也进不了文件系统调用；</li>
 *   <li>解析后仍做 {@code normalized.startsWith(root)} 断言：防的是「以后有人往映射表里
 *       加了条脏相对路径」——表本身也可能被改坏，最后一道校验不该省。</li>
 * </ol>
 *
 * <h2>只尾读，不下载，不全文件搜</h2>
 *
 * <p>单档最大 50MB（滚动上限），整读会把后台自己拖死；下载端点等于开一条把
 * （可能含手机号、审核命中记录的）日志外带出境的路。尾读窗口默认 200 行、
 * 上限走 {@code im.admin.log-tail-max-lines}；关键词过滤发生在尾读窗口内，
 * 语义是「在最近 N 行里找」，这一点在响应的 filterNote 里明说，不让管理员以为搜了全文件。
 *
 * <p>归档文件（带日期的那些）自五期·路线 1 起可以浏览：{@link #archives} 列出某档
 * 已滚存的 {@code name-yyyy-MM-dd.N.log}，{@link #read} 接受 {@code date + index} 定位到
 * 具体归档——回传的永远是受格式校验的结构化值而不是文件名本身，路径仍由服务端
 * 按白名单映射表拼装，{@code ../} 依旧进不了文件系统调用。历史深挖（跨多文件全文检索）
 * 仍该在服务器上用 grep/Select-String 做，本页只是把「翻某一天的日志」这个高频动作
 * 从登录服务器降级成点一下。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AdminLogService {

    /** 单次尾读的字节窗口起点（不够再 4 倍扩，最大到整档 8MB——超过就让磁盘上的文件自己说话） */
    private static final int INITIAL_WINDOW_BYTES = 64 * 1024;
    private static final int MAX_WINDOW_BYTES = 8 * 1024 * 1024;
    private static final int DEFAULT_TAIL = 200;

    /** 归档日期参数：只认 yyyy-MM-dd 且按严格日历校验，不接受任何形式的「像日期就行」 */
    private static final DateTimeFormatter ARCHIVE_DATE =
            DateTimeFormatter.ofPattern("uuuu-MM-dd").withResolverStyle(ResolverStyle.STRICT);
    /** 归档文件名：{@code base-yyyy-MM-dd.N.log}，与 logback 的 fileNamePattern 逐字对应 */
    private static final Pattern ARCHIVE_FILE = Pattern.compile("^(.+)-(\\d{4}-\\d{2}-\\d{2})\\.(\\d+)\\.log$");

    /**
     * 全链路扫描覆盖的日志档。刻意不含 debug（本次运行镜像、重启即清，跨档拼链路时它是噪声）
     * 与 moderation（审核上报通道，日志体里没有 traceId/uid 语义，扫了也命不中）。
     */
    private static final List<String> TRACE_CHANNELS = List.of("info", "warn", "error", "slowSql", "slowApi");

    /**
     * 按 logback 的 FILE_PATTERN 解析一行日志：{@code ts LEVEL [thread] [traceId] [uid:x] logger : message}。
     * 解析不出的行（多行堆栈的续行、非本 pattern 落地的内容）直接跳过，不影响其余行归并。
     */
    private static final Pattern TRACE_LINE = Pattern.compile(
            "^(\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}\\.\\d{3})\\s+(\\S+)\\s+"
                    + "\\[([^\\]]*)]\\s+\\[([^\\]]*)]\\s+\\[uid:([^\\]]*)]\\s+(\\S+)\\s*:\\s*(.*)$");

    /** 日志档位定义：key → (中文名, 相对路径, 是否敏感)。与 logback-spring.xml 的落地布局一一对应 */
    private record Definition(String label, String relPath, boolean sensitive) {
    }

    private static final Map<String, Definition> CATALOG = buildCatalog();

    private static Map<String, Definition> buildCatalog() {
        Map<String, Definition> m = new LinkedHashMap<>();
        m.put("debug", new Definition("控制台镜像（本次运行）", "DEBUG.log", false));
        m.put("info", new Definition("INFO", "info.log", false));
        m.put("warn", new Definition("WARN", "warn.log", false));
        m.put("error", new Definition("ERROR", "error.log", true));
        m.put("slowSql", new Definition("慢 SQL", "SQL/slow-sql.log", true));
        m.put("slowApi", new Definition("慢接口", "SLOW-API/slow-api.log", true));
        m.put("moderation", new Definition("图片审核命中", "MODERATION/moderation.log", true));
        return Map.copyOf(m);
    }

    private final ImProperties imProperties;
    private final AdminProperties adminProperties;
    /** 「查看即留痕」：读日志正文/全链路这类触碰隐私的只读动作补一行审计（fail-open，见该类注释） */
    private final AdminReadAuditRecorder readAuditor;

    /** 列出全部日志档（含不存在的：还没写过 error 的实例上 error.log 缺席是常态不是故障） */
    public List<LogFileVO> files() {
        Path root = logRoot();
        List<LogFileVO> vos = new ArrayList<>(CATALOG.size());
        for (Map.Entry<String, Definition> entry : CATALOG.entrySet()) {
            Definition def = entry.getValue();
            Path file = safeResolve(root, def.relPath());
            boolean exists = Files.isRegularFile(file);
            vos.add(LogFileVO.builder()
                    .key(entry.getKey())
                    .label(def.label())
                    .relPath(def.relPath())
                    .exists(exists)
                    .sizeBytes(exists ? sizeOf(file) : null)
                    .lastModified(exists ? lastModified(file) : null)
                    .sensitive(def.sensitive())
                    .build());
        }
        return vos;
    }

    /**
     * 列出某个档已滚存的归档文件（五期·路线 1）。
     *
     * <p>只扫该档自己的子目录、只认 {@code base-yyyy-MM-dd.N.log} 形状的文件名，
     * 其余一概不列。目录不存在（这一档从没跨过天）回空列表，不是错误。
     * 排序按日期倒序、同日期按序号正序：前端下拉框里最近的一天在最上面。
     */
    public List<LogArchiveVO> archives(String key) {
        Definition def = CATALOG.get(key == null ? "" : key);
        if (def == null) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "未知的日志档：" + key);
        }
        Path root = logRoot();
        String relDir = dirOf(def.relPath());
        Path dir = safeResolve(root, relDir.isEmpty() ? "." : relDir);
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        String base = baseOf(def.relPath());
        List<LogArchiveVO> result = new ArrayList<>();
        try (Stream<Path> files = Files.list(dir)) {
            files.forEach(file -> {
                String name = file.getFileName().toString();
                Matcher matcher = ARCHIVE_FILE.matcher(name);
                // 前缀必须是本档的 base：同一目录里可能滚着别的档（目前只有根目录有这种情况，
                // 但规则不按现状写死），不匹配的直接跳过
                if (!matcher.matches() || !base.equals(matcher.group(1))) {
                    return;
                }
                result.add(LogArchiveVO.builder()
                        .key(key)
                        .date(matcher.group(2))
                        .index(Integer.parseInt(matcher.group(3)))
                        .fileName(name)
                        .sizeBytes(sizeOf(file))
                        .lastModified(lastModified(file))
                        .build());
            });
        } catch (IOException e) {
            log.warn("[日志管理] 归档清单扫描失败 key={}: {}", key, e.getMessage());
            throw new BusinessException(ResultCode.BUSINESS_ERROR, "归档清单读取失败：" + e.getMessage());
        }
        result.sort(Comparator.comparing(LogArchiveVO::getDate).reversed()
                .thenComparing(LogArchiveVO::getIndex));
        return result;
    }

    /**
     * 尾读一个日志档。
     *
     * @param key     白名单逻辑标识
     * @param tail    期望行数，null 取 200；服务端夹到 {@code [1, im.admin.log-tail-max-lines]}
     * @param keyword 可选关键词，在最近 N 行里做不区分大小写的包含匹配
     * @param date    归档日期（yyyy-MM-dd），null/空 读当天活动文件（五期·路线 1）
     * @param index   同一天内的分段序号，仅随 date 生效；null 取 0
     */
    public LogContentVO read(String key, Integer tail, String keyword, String date, Integer index) {
        Definition def = CATALOG.get(key == null ? "" : key);
        if (def == null) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "未知的日志档：" + key);
        }
        int maxLines = (int) Math.max(1, adminProperties.getLogTailMaxLines());
        int want = tail == null ? DEFAULT_TAIL : Math.min(Math.max(1, tail), maxLines);

        String relPath = TextUtil.isBlank(date) ? def.relPath() : archiveRelPath(def, date, index);
        Path root = logRoot();
        Path file = safeResolve(root, relPath);
        if (!Files.isRegularFile(file)) {
            return LogContentVO.builder().key(key).relPath(relPath).exists(false)
                    .lines(List.of()).returnedLines(0).truncated(false)
                    .filterNote(TextUtil.isBlank(date)
                            ? "该文件尚未生成（这一档还没有过输出）"
                            : "这个归档不存在（可能已被保留期清理，或当天没产生过这一档）").build();
        }
        try {
            TailResult tailResult = readTail(file, want);
            List<String> lines = tailResult.lines();
            String note;
            if (TextUtil.isNotBlank(keyword)) {
                String kw = keyword.toLowerCase(java.util.Locale.ROOT);
                lines = lines.stream().filter(l -> l.toLowerCase(java.util.Locale.ROOT).contains(kw)).toList();
                note = "关键词过滤发生在最近 " + tailResult.lines().size() + " 行内，不是全文件搜索";
            } else {
                note = null;
            }
            LogContentVO vo = LogContentVO.builder()
                    .key(key)
                    .relPath(relPath)
                    .exists(true)
                    .lines(lines)
                    .returnedLines(lines.size())
                    .truncated(tailResult.windowTruncated() || lines.size() >= want)
                    .filterNote(note)
                    .build();
            // 真正读到了正文才留痕：看不到内容（文件不存在）的分支在上面已返回，不记
            Map<String, Object> auditParams = new LinkedHashMap<>();
            auditParams.put("key", key);
            auditParams.put("tail", want);
            auditParams.put("keyword", keyword);
            auditParams.put("date", date);
            auditParams.put("index", index);
            auditParams.put("returnedLines", lines.size());
            readAuditor.record("log", "查看日志",
                    key + (TextUtil.isBlank(date) ? "" : ":" + date), auditParams);
            return vo;
        } catch (IOException e) {
            log.warn("[日志管理] 读取失败 key={}: {}", key, e.getMessage());
            throw new BusinessException(ResultCode.BUSINESS_ERROR, "日志读取失败：" + e.getMessage());
        }
    }

    /* ==================== traceId 全链路检索（三期补强） ==================== */

    /**
     * 取某档当天活动文件的尾部 {@code lines} 行原文（供错误聚合 / 告警扫描复用）。
     *
     * <p>把文件读取与路径越界防护收在本类一处（{@link #CATALOG} + {@link #safeResolve}），
     * 不让 monitor/alert 包自己另写一套拼接——安全口径只有一份。档不存在回空列表。
     */
    public List<String> tailRawLines(String key, int lines) {
        Definition def = CATALOG.get(key == null ? "" : key);
        if (def == null) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "未知的日志档：" + key);
        }
        Path file = safeResolve(logRoot(), def.relPath());
        if (!Files.isRegularFile(file)) {
            return List.of();
        }
        try {
            return readTail(file, Math.max(1, lines)).lines();
        } catch (IOException e) {
            log.warn("[日志管理] 尾部行读取失败 key={}: {}", key, e.getMessage());
            return List.of();
        }
    }

    /**
     * 按 traceId（或 userId）跨档拉一条时间线。
     *
     * <p>做法很轻：不依赖 ELK，只对 {@link #TRACE_CHANNELS} 每档取尾部 {@code traceScanLines} 行，
     * 用 {@link #TRACE_LINE} 解析出行首时间戳 / traceId / uid，按条件过滤后跨档合并按 ts 升序，
     * 超出 {@code trace-max-lines} 截断并置 {@code truncated=true}。
     *
     * @param traceId   要串的 traceId；与 {@code userId} 至少给一个（都在时按 AND 收窄）
     * @param userId    要串的用户 ID（比对 {@code [uid:x]} 段）
     * @param date      归档日期 yyyy-MM-dd，空表示读当天活动文件；非空则扫该天已滚存的全部分段
     * @param scanLines 单档尾读行数，null 取 {@code trace-scan-lines}
     */
    public LogTraceVO trace(String traceId, String userId, String date, Integer scanLines) {
        String wantTrace = TextUtil.isBlank(traceId) ? null : traceId.trim();
        String wantUser = TextUtil.isBlank(userId) ? null : userId.trim();
        BusinessException.throwIf(wantTrace == null && wantUser == null,
                ResultCode.BAD_REQUEST, "traceId 与 userId 至少提供一个");
        if (!TextUtil.isBlank(date)) {
            try {
                LocalDate.parse(date.trim(), ARCHIVE_DATE);
            } catch (Exception e) {
                throw new BusinessException(ResultCode.BAD_REQUEST, "归档日期格式必须是 yyyy-MM-dd");
            }
        }
        int maxScan = (int) Math.max(1, adminProperties.getTraceScanLines());
        int perChannel = scanLines == null ? maxScan : (int) Math.min(Math.max(1, scanLines), maxScan);
        int cap = (int) Math.max(1, adminProperties.getTraceMaxLines());

        boolean archive = !TextUtil.isBlank(date);
        List<LogTraceVO.Entry> all = new ArrayList<>();
        int matched = 0;
        for (String key : TRACE_CHANNELS) {
            Definition def = CATALOG.get(key);
            if (def == null) {
                continue;
            }
            for (Path file : traceFiles(def, archive ? date.trim() : null)) {
                try {
                    List<String> lines = readTail(file, perChannel).lines();
                    for (String line : lines) {
                        Matcher m = TRACE_LINE.matcher(line);
                        if (!m.matches()) {
                            continue;
                        }
                        String lineTrace = m.group(4);
                        String lineUid = m.group(5);
                        if (wantTrace != null && !wantTrace.equals(lineTrace)) {
                            continue;
                        }
                        if (wantUser != null && !wantUser.equals(lineUid)) {
                            continue;
                        }
                        matched++;
                        all.add(LogTraceVO.Entry.builder()
                                .ts(m.group(1))
                                .channel(key)
                                .level(m.group(2))
                                .logger(m.group(6))
                                // 落盘时已过 %piiMsg，这里再兜一次是为覆盖改造之前写下的旧文件（幂等）
                                .message(PiiScrubber.scrub(m.group(7)))
                                .build());
                    }
                } catch (IOException e) {
                    log.warn("[日志管理] 全链路读取失败 key={} file={}: {}", key, file, e.getMessage());
                }
            }
        }
        // 按时间戳升序归并；ts 同值时用 logger 兜一个稳定次序，避免不同档之间的抖动
        all.sort(Comparator.comparing(LogTraceVO.Entry::getTs)
                .thenComparing(LogTraceVO.Entry::getChannel));
        boolean truncated = all.size() > cap;
        List<LogTraceVO.Entry> entries = truncated
                ? new ArrayList<>(all.subList(all.size() - cap, all.size())) : all;
        // 全链路检索同样吐日志正文（跨五档），留痕与查看日志同性质
        Map<String, Object> traceAudit = new LinkedHashMap<>();
        traceAudit.put("traceId", wantTrace);
        traceAudit.put("userId", wantUser);
        traceAudit.put("date", archive ? date.trim() : null);
        traceAudit.put("matched", matched);
        readAuditor.record("log", "全链路检索",
                wantTrace != null ? wantTrace : ("uid:" + wantUser), traceAudit);
        return LogTraceVO.builder()
                .traceId(wantTrace)
                .userId(wantUser)
                .date(archive ? date.trim() : null)
                .matched(matched)
                .truncated(truncated)
                .entries(entries)
                .scannedChannels(String.join(",", TRACE_CHANNELS))
                .build();
    }

    /**
     * 解析某个档在全链路检索时要扫的文件集合。
     *
     * <p>当天：只有活动文件那一个（{@code def.relPath()}）。指定 date：扫该档目录下所有
     * {@code base-date.N.log} 分段（一天超 50MB 会滚多个序号，链路可能横跨分段，只扫 0 段会漏）。
     * 全部经 {@link #safeResolve} 兜底越界，且只读真实存在的常规文件。
     */
    private List<Path> traceFiles(Definition def, String date) {
        Path root = logRoot();
        if (date == null) {
            Path active = safeResolve(root, def.relPath());
            return Files.isRegularFile(active) ? List.of(active) : List.of();
        }
        Path dir = safeResolve(root, dirOf(def.relPath()).isEmpty() ? "." : dirOf(def.relPath()));
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        String base = baseOf(def.relPath());
        List<Path> files = new ArrayList<>();
        try (Stream<Path> stream = Files.list(dir)) {
            stream.forEach(p -> {
                String name = p.getFileName().toString();
                Matcher m = ARCHIVE_FILE.matcher(name);
                if (m.matches() && base.equals(m.group(1)) && date.equals(m.group(2)) && Files.isRegularFile(p)) {
                    files.add(p);
                }
            });
        } catch (IOException e) {
            log.warn("[日志管理] 全链路归档枚举失败 key={}: {}", base, e.getMessage());
        }
        files.sort(Comparator.comparing(p -> p.getFileName().toString()));
        return files;
    }

    /* ==================== 内部 ==================== */

    /**
     * 拼归档相对路径：{@code dir/base-yyyy-MM-dd.N.log}。
     *
     * <p>日期先过严格日历校验（{@code 2026-13-45} 这种「像日期」的直接 400），
     * 序号夹到 0~9999；拼出来的串与 logback fileNamePattern 同构，再经 safeResolve
     * 的越界断言落盘——三层都不信外界。
     */
    private String archiveRelPath(Definition def, String date, Integer index) {
        try {
            LocalDate.parse(date.trim(), ARCHIVE_DATE);
        } catch (Exception e) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "归档日期格式必须是 yyyy-MM-dd");
        }
        int seg = index == null ? 0 : index;
        BusinessException.throwIf(seg < 0 || seg > 9999, ResultCode.BAD_REQUEST, "归档分段序号越界");
        String relDir = dirOf(def.relPath());
        return (relDir.isEmpty() ? "" : relDir + "/")
                + baseOf(def.relPath()) + "-" + date.trim() + "." + seg + ".log";
    }

    /** {@code SQL/slow-sql.log} → {@code SQL}；{@code info.log} → 空串（根目录） */
    private String dirOf(String relPath) {
        int slash = relPath.lastIndexOf('/');
        return slash < 0 ? "" : relPath.substring(0, slash);
    }

    /** {@code SQL/slow-sql.log} → {@code slow-sql}（归档名前缀，与 logback pattern 的 %d 之前那段对应） */
    private String baseOf(String relPath) {
        String name = relPath.substring(relPath.lastIndexOf('/') + 1);
        return name.endsWith(".log") ? name.substring(0, name.length() - 4) : name;
    }

    /** 尾读结果：行集 + 窗口是否没覆盖到文件头（还有更早内容没读到） */
    private record TailResult(List<String> lines, boolean windowTruncated) {
    }

    private TailResult readTail(Path file, int want) throws IOException {
        long size = Files.size(file);
        long window = Math.min(size, INITIAL_WINDOW_BYTES);
        List<String> lines;
        boolean truncated;
        while (true) {
            long start = Math.max(0, size - window);
            lines = readLinesFrom(file, start);
            truncated = start > 0;
            // 行数够 或 已到文件头 或 窗口到上限，三种情况任一成立即收工
            if (lines.size() >= want || start == 0 || window >= MAX_WINDOW_BYTES) {
                break;
            }
            window = Math.min(size, window * 4);
        }
        if (lines.size() > want) {
            lines = new ArrayList<>(lines.subList(lines.size() - want, lines.size()));
        }
        return new TailResult(lines, truncated);
    }

    /** 从字节偏移处按行读到结尾；offset&gt;0 时丢掉第一行（多半是半行） */
    private List<String> readLinesFrom(Path file, long offset) throws IOException {
        byte[] buf;
        try (var ch = Files.newByteChannel(file)) {
            if (offset > 0) {
                ch.position(offset);
            }
            int len = (int) (Files.size(file) - offset);
            buf = new byte[len];
            int read = 0;
            while (read < len) {
                int n = ch.read(java.nio.ByteBuffer.wrap(buf, read, len - read));
                if (n < 0) {
                    break;
                }
                read += n;
            }
        }
        // 窗口永远截到文件尾，结尾必是完整字符；而开头若腰斩了多字节字符，
        // 解出 U+FFFD 也无所谓——offset>0 时第一行本来就要丢掉（见下）
        String text = new String(buf, StandardCharsets.UTF_8);
        List<String> lines = new ArrayList<>(Arrays.stream(text.split("\n", -1)).toList());
        if (offset > 0 && !lines.isEmpty()) {
            lines.remove(0);
        }
        // 去掉尾部空行（文件以 \n 结尾时 split 会多出一个空尾巴）
        while (!lines.isEmpty() && lines.get(lines.size() - 1).isEmpty()) {
            lines.remove(lines.size() - 1);
        }
        lines.replaceAll(s -> s.endsWith("\r") ? s.substring(0, s.length() - 1) : s);
        return lines;
    }

    private Path logRoot() {
        String home = imProperties.getLog().getHome();
        if (TextUtil.isBlank(home)) {
            throw new BusinessException(ResultCode.BUSINESS_ERROR, "日志根目录 im.log.home 未配置");
        }
        return Paths.get(home).toAbsolutePath().normalize();
    }

    /** 第二层保险：映射表出来的相对路径也要断言没逃出根目录 */
    private Path safeResolve(Path root, String relPath) {
        Path resolved = root.resolve(relPath).normalize();
        if (!resolved.startsWith(root)) {
            throw new BusinessException(ResultCode.FORBIDDEN, "日志路径越界，已拒绝");
        }
        return resolved;
    }

    private Long sizeOf(Path file) {
        try {
            return Files.size(file);
        } catch (IOException e) {
            return null;
        }
    }

    private LocalDateTime lastModified(Path file) {
        try {
            return LocalDateTime.ofInstant(Files.getLastModifiedTime(file).toInstant(), ZoneId.systemDefault());
        } catch (IOException e) {
            return null;
        }
    }
}
