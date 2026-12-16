package com.im.ai.spi;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.im.ai.entity.AiGuard;
import com.im.ai.entity.AiUsage;
import com.im.ai.mapper.AiGuardMapper;
import com.im.ai.mapper.AiUsageMapper;
import com.im.ai.service.AiGuardService;
import com.im.common.api.PageResult;
import com.im.common.config.ImProperties;
import com.im.common.domain.AdminAiOverviewDTO;
import com.im.common.domain.AdminAiTokenQueryDTO;
import com.im.common.domain.AdminAiTokenStatsDTO;
import com.im.common.domain.AdminAiUsageDTO;
import com.im.common.domain.AdminAiUsageQueryDTO;
import com.im.common.domain.AdminAiUserDTO;
import com.im.common.domain.AdminAiUserQueryDTO;
import com.im.common.domain.UserBriefDTO;
import com.im.common.spi.AdminAiGuardSpi;
import com.im.common.spi.UserQuerySpi;
import com.im.common.util.TextUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * AI 用量管控契约的实现（{@link AdminAiGuardSpi}），读 {@code im_ai_usage} / {@code im_ai_guard}。
 *
 * <p>概览与聚合的数字都来自<b>单条</b>带 {@code CASE} 的聚合或一次 {@code GROUP BY user_id}，
 * 理由与 {@code InterviewAdminSpiImpl} 一样：流水表除了索引就是全表，把同一趟扫描的代价
 * 付两次是浪费。时间口径统一用数据库 {@code CURDATE()}——「今日」只该有一个权威时钟。
 *
 * <p>封禁写动作走主键 {@code selectById + insert/updateById}：一行一人、没封过就没有行，
 * upsert 语义两条语句搞定，不需要 MySQL 的 ON DUPLICATE 方言。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AiGuardAdminSpiImpl implements AdminAiGuardSpi {

    /** 单页上限，与面试 / 直播后台同口径 */
    private static final long MAX_PAGE_SIZE = 100;
    /** 大模型消耗「按人榜」取前几名 */
    private static final int TOP_USERS = 10;
    /** 用户名模糊反查的 ID 集合上限，与审核记录页同口径 */
    private static final int USER_NAME_MAX = 50;
    private static final String DELETED_NICKNAME = "已注销用户";
    private static final String DEFAULT_BAN_REASON = "违反使用规范，AI 功能被封禁";

    private final AiUsageMapper usageMapper;
    private final AiGuardMapper guardMapper;
    private final ImProperties imProperties;
    private final UserQuerySpi userQuerySpi;

    @Override
    public AdminAiOverviewDTO overview() {
        Map<String, Object> row = firstMap(usageMapper.selectMaps(Wrappers.<AiUsage>query()
                .select("COUNT(*) AS totalCalls",
                        "COALESCE(SUM(CASE WHEN create_time >= CURDATE() THEN 1 ELSE 0 END), 0) AS todayCalls",
                        "COALESCE(SUM(CASE WHEN success = 1 THEN duration_ms ELSE 0 END), 0) AS totalMs",
                        "COALESCE(SUM(CASE WHEN create_time >= CURDATE() THEN duration_ms ELSE 0 END), 0) AS todayMs",
                        "COALESCE(SUM(total_tokens), 0) AS totalTokens",
                        "COALESCE(SUM(CASE WHEN create_time >= CURDATE() THEN total_tokens ELSE 0 END), 0) AS todayTokens",
                        "COUNT(DISTINCT user_id) AS activeUsers",
                        "COALESCE(COUNT(DISTINCT CASE WHEN create_time >= CURDATE() THEN user_id END), 0) AS todayActiveUsers")));
        ImProperties.AiGuard config = imProperties.getAiGuard();
        return AdminAiOverviewDTO.builder()
                .guardEnabled(config.isEnabled())
                .totalCalls(asLong(row.get("totalCalls")))
                .todayCalls(asLong(row.get("todayCalls")))
                .totalMs(asLong(row.get("totalMs")))
                .todayMs(asLong(row.get("todayMs")))
                .totalTokens(asLong(row.get("totalTokens")))
                .todayTokens(asLong(row.get("todayTokens")))
                .activeUsers(asLong(row.get("activeUsers")))
                .todayActiveUsers(asLong(row.get("todayActiveUsers")))
                .bannedUsers(guardMapper.selectCount(Wrappers.<AiGuard>lambdaQuery()
                        .eq(AiGuard::getBanned, 1)))
                .generatedAt(LocalDateTime.now())
                .build();
    }

    @Override
    public PageResult<AdminAiUserDTO> pageUsers(AdminAiUserQueryDTO query) {
        long current = Math.max(1, query.getCurrent());
        long size = Math.min(Math.max(1, query.getSize()), MAX_PAGE_SIZE);

        // 用户名模糊筛：先把名字反查成 ID 集合再拼 IN；给了名字却一个没搜到直接空页
        String userName = trimTo(query.getUserName(), 40);
        List<Long> nameUserIds = userName == null ? List.of()
                : userQuerySpi.searchUserIds(userName, USER_NAME_MAX);
        if (userName != null && nameUserIds.isEmpty()) {
            return PageResult.empty(current, size);
        }

        // bannedOnly 的候选集就是封禁表本身：全员也才一人一行，IN 列表不会失控
        List<Long> bannedIds = null;
        if (Boolean.TRUE.equals(query.getBannedOnly())) {
            bannedIds = bannedUserIds();
            if (bannedIds.isEmpty()) {
                return PageResult.empty(current, size);
            }
        }
        // 聚合翻页走手写 SQL：往实体映射会把没有对应字段的聚合别名静默丢成 0
        Page<Map<String, Object>> page = new Page<>(current, size);
        IPage<Map<String, Object>> result = usageMapper.pageUserAgg(page, query.getUserId(), nameUserIds, bannedIds,
                query.getStartTime(), query.getEndTime(), trimTo(query.getSortBy(), 16));
        List<Map<String, Object>> rows = result.getRecords();
        if (rows.isEmpty()) {
            return PageResult.empty(current, size);
        }

        Set<Long> userIds = new HashSet<>();
        for (Map<String, Object> row : rows) {
            userIds.add(asLong(row.get("user_id")));
        }
        Map<Long, UserBriefDTO> briefs = userQuerySpi.listByIds(userIds);
        Map<Long, AiGuard> guards = guardMap(userIds);

        long budgetMs = imProperties.getAiGuard().getTrialSeconds() * 1000L;
        boolean guardEnabled = imProperties.getAiGuard().isEnabled();
        List<AdminAiUserDTO> records = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) {
            long userId = asLong(row.get("user_id"));
            AiGuard guard = guards.get(userId);
            boolean banned = guard != null && Integer.valueOf(1).equals(guard.getBanned());
            long usedMs = asLong(row.get("total_ms"));
            // admin 豁免在这一屏的体现：角色信息不在本模块，不跨模块查角色；
            // unlimited 只反映总开关，admin 的行靠「同预算下耗时还在涨」自然识别
            boolean unlimited = !guardEnabled;
            records.add(AdminAiUserDTO.builder()
                    .userId(userId)
                    .userName(displayOf(briefs.get(userId)))
                    .totalCalls(asLong(row.get("total_calls")))
                    .successCalls(asLong(row.get("success_calls")))
                    .totalMs(usedMs)
                    .todayMs(asLong(row.get("today_ms")))
                    .totalTokens(asLong(row.get("total_tokens")))
                    .lastUsedTime(asDateTime(row.get("last_used_time")))
                    .budgetMs(budgetMs)
                    .remainingMs(unlimited ? -1L : Math.max(0L, budgetMs - usedMs))
                    .unlimited(unlimited)
                    .banned(banned)
                    .banReason(banned ? guard.getReason() : null)
                    .build());
        }
        long total = result.getTotal();
        return PageResult.of(records, total, current, size);
    }

    @Override
    public PageResult<AdminAiUsageDTO> pageUsage(AdminAiUsageQueryDTO query) {
        long current = Math.max(1, query.getCurrent());
        long size = Math.min(Math.max(1, query.getSize()), MAX_PAGE_SIZE);
        String scene = trimTo(query.getScene(), 40);

        // 排序白名单：时间或 token 的正/倒序，非法值退回缺省的时间倒序
        String sort = trimTo(query.getSort(), 16);
        boolean byTokens = "tokens_asc".equals(sort) || "tokens_desc".equals(sort);
        boolean asc = "time_asc".equals(sort) || "tokens_asc".equals(sort);

        LambdaQueryWrapper<AiUsage> wrapper = Wrappers.<AiUsage>lambdaQuery()
                .eq(query.getUserId() != null, AiUsage::getUserId, query.getUserId())
                .eq(scene != null, AiUsage::getScene, scene)
                .eq(query.getSuccess() != null, AiUsage::getSuccess,
                        query.getSuccess() != null && query.getSuccess() ? 1 : 0)
                .ge(query.getStartTime() != null, AiUsage::getCreateTime, query.getStartTime())
                .le(query.getEndTime() != null, AiUsage::getCreateTime, query.getEndTime());
        if (byTokens) {
            // token 档同值多（未回计 0），次键用 id 倒序兜稳定翻页
            wrapper.orderBy(true, asc, AiUsage::getTotalTokens).orderByDesc(AiUsage::getId);
        } else if (asc) {
            wrapper.orderByAsc(AiUsage::getCreateTime).orderByAsc(AiUsage::getId);
        } else {
            wrapper.orderByDesc(AiUsage::getCreateTime).orderByDesc(AiUsage::getId);
        }
        Page<AiUsage> page = usageMapper.selectPage(new Page<>(current, size), wrapper);
        List<AiUsage> rows = page.getRecords();
        if (rows.isEmpty()) {
            return PageResult.empty(current, size);
        }
        Set<Long> userIds = new HashSet<>();
        for (AiUsage row : rows) {
            if (row.getUserId() != null) {
                userIds.add(row.getUserId());
            }
        }
        Map<Long, UserBriefDTO> briefs = userQuerySpi.listByIds(userIds);
        List<AdminAiUsageDTO> records = new ArrayList<>(rows.size());
        for (AiUsage row : rows) {
            records.add(AdminAiUsageDTO.builder()
                    .usageId(row.getId())
                    .userId(row.getUserId())
                    .userName(displayOf(briefs.get(row.getUserId())))
                    .scene(row.getScene())
                    .durationMs(row.getDurationMs())
                    // token 三列裸 NULL（厂商未回 usage / V1.0.14 前的存量行）按「未回计 0」口径兜底，
                    // 否则 token 正序时 NULL 排最前，整页渲成「—」看着像没数据
                    .promptTokens(asLong(row.getPromptTokens()))
                    .completionTokens(asLong(row.getCompletionTokens()))
                    .totalTokens(asLong(row.getTotalTokens()))
                    .success(row.getSuccess())
                    .errorMsg(row.getErrorMsg())
                    .createTime(row.getCreateTime())
                    .build());
        }
        return PageResult.of(records, page.getTotal(), page.getCurrent(), page.getSize());
    }

    @Override
    public void ban(Long userId, String reason, Long operatorId) {
        if (userId == null) {
            return;
        }
        String text = trimTo(reason, 200);
        AiGuard guard = guardMapper.selectById(userId);
        if (guard == null) {
            guardMapper.insert(AiGuard.builder()
                    .userId(userId)
                    .banned(1)
                    .reason(text == null ? DEFAULT_BAN_REASON : text)
                    .updateBy(operatorId)
                    .build());
        } else {
            // 幂等：已封禁再封只更新原因与操作人，不重复插行
            guardMapper.updateById(AiGuard.builder()
                    .userId(userId)
                    .banned(1)
                    .reason(text == null ? DEFAULT_BAN_REASON : text)
                    .updateBy(operatorId)
                    .build());
        }
        log.info("[AI 护栏] 封禁 userId={}, operator={}, reason={}", userId, operatorId, text);
    }

    @Override
    public void unban(Long userId, Long operatorId) {
        if (userId == null) {
            return;
        }
        AiGuard guard = guardMapper.selectById(userId);
        if (guard == null || !Integer.valueOf(1).equals(guard.getBanned())) {
            // 没封过：幂等直返，不插一行 banned=0 去污染「查不到即未封」的最短路径
            return;
        }
        guardMapper.updateById(AiGuard.builder()
                .userId(userId)
                .banned(0)
                .updateBy(operatorId)
                .build());
        log.info("[AI 护栏] 解封 userId={}, operator={}", userId, operatorId);
    }

    @Override
    public AdminAiTokenStatsDTO tokenStats(AdminAiTokenQueryDTO query) {
        String scene = query == null ? null : trimTo(query.getScene(), 40);
        Long userId = query == null ? null : query.getUserId();
        LocalDateTime startTime = query == null ? null : query.getStartTime();
        LocalDateTime endTime = query == null ? null : query.getEndTime();
        // 用户名模糊筛：与按人聚合同口径，给了名字却无命中回空聚合不退化成全表扫
        String userName = query == null ? null : trimTo(query.getUserName(), 40);
        List<Long> nameUserIds = userName == null ? List.of()
                : userQuerySpi.searchUserIds(userName, USER_NAME_MAX);
        if (userName != null && nameUserIds.isEmpty()) {
            return AdminAiTokenStatsDTO.builder()
                    .totalCalls(0L).totalPromptTokens(0L).totalCompletionTokens(0L)
                    .totalTokens(0L).activeUsers(0L)
                    .byScene(List.of()).byUser(List.of())
                    .build();
        }
        // 总量一行聚合（命中区间的调用数 + 三项 token + 去重人数）
        Map<String, Object> total = firstMap(usageMapper.selectMaps(tokenScope(Wrappers.<AiUsage>query()
                .select("COUNT(*) AS totalCalls",
                        "COALESCE(SUM(prompt_tokens), 0) AS totalPromptTokens",
                        "COALESCE(SUM(completion_tokens), 0) AS totalCompletionTokens",
                        "COALESCE(SUM(total_tokens), 0) AS totalTokens",
                        "COUNT(DISTINCT user_id) AS activeUsers"), scene, userId, nameUserIds, startTime, endTime)));
        // 分场景：GROUP BY scene，总 token 倒序（同一次扫描，不叠下推 LIMIT）
        List<Map<String, Object>> sceneRows = usageMapper.selectMaps(tokenScope(Wrappers.<AiUsage>query()
                .select("scene",
                        "COUNT(*) AS calls",
                        "COALESCE(SUM(prompt_tokens), 0) AS promptTokens",
                        "COALESCE(SUM(completion_tokens), 0) AS completionTokens",
                        "COALESCE(SUM(total_tokens), 0) AS totalTokens")
                .groupBy("scene").orderByDesc("totalTokens"), scene, userId, nameUserIds, startTime, endTime));
        // 按人：只在未限定单个人时取榜（限定单人时榜无意义），总 token 倒序取前若干名
        List<Map<String, Object>> userRows = userId != null ? List.of()
                : usageMapper.selectMaps(tokenScope(Wrappers.<AiUsage>query()
                        .select("user_id",
                                "COUNT(*) AS calls",
                                "COALESCE(SUM(prompt_tokens), 0) AS promptTokens",
                                "COALESCE(SUM(completion_tokens), 0) AS completionTokens",
                                "COALESCE(SUM(total_tokens), 0) AS totalTokens")
                        .groupBy("user_id").orderByDesc("totalTokens")
                        .last("LIMIT " + TOP_USERS), scene, userId, nameUserIds, startTime, endTime));

        List<AdminAiTokenStatsDTO.SceneToken> byScene = new ArrayList<>(sceneRows.size());
        for (Map<String, Object> r : sceneRows) {
            byScene.add(AdminAiTokenStatsDTO.SceneToken.builder()
                    .scene((String) r.get("scene"))
                    .calls(asLong(r.get("calls")))
                    .promptTokens(asLong(r.get("promptTokens")))
                    .completionTokens(asLong(r.get("completionTokens")))
                    .totalTokens(asLong(r.get("totalTokens")))
                    .build());
        }
        List<AdminAiTokenStatsDTO.UserToken> byUser = new ArrayList<>(userRows.size());
        if (!userRows.isEmpty()) {
            Set<Long> userIds = new HashSet<>();
            for (Map<String, Object> r : userRows) {
                userIds.add(asLong(r.get("user_id")));
            }
            Map<Long, UserBriefDTO> briefs = userQuerySpi.listByIds(userIds);
            for (Map<String, Object> r : userRows) {
                long uid = asLong(r.get("user_id"));
                byUser.add(AdminAiTokenStatsDTO.UserToken.builder()
                        .userId(uid)
                        .userName(displayOf(briefs.get(uid)))
                        .calls(asLong(r.get("calls")))
                        .promptTokens(asLong(r.get("promptTokens")))
                        .completionTokens(asLong(r.get("completionTokens")))
                        .totalTokens(asLong(r.get("totalTokens")))
                        .build());
            }
        }
        return AdminAiTokenStatsDTO.builder()
                .totalCalls(asLong(total.get("totalCalls")))
                .totalPromptTokens(asLong(total.get("totalPromptTokens")))
                .totalCompletionTokens(asLong(total.get("totalCompletionTokens")))
                .totalTokens(asLong(total.get("totalTokens")))
                .activeUsers(asLong(total.get("activeUsers")))
                .byScene(byScene)
                .byUser(byUser)
                .build();
    }

    /* ==================== 内部装配 ==================== */

    /** token 统计三块查询共用的过滤条件（时间区间/场景/用户/用户名反查 ID 集均可空） */
    private static com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<AiUsage> tokenScope(
            com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<AiUsage> wrapper,
            String scene, Long userId, List<Long> userIds, LocalDateTime startTime, LocalDateTime endTime) {
        return wrapper
                .eq(scene != null, "scene", scene)
                .eq(userId != null, "user_id", userId)
                .in(userIds != null && !userIds.isEmpty(), "user_id", userIds)
                .ge(startTime != null, "create_time", startTime)
                .le(endTime != null, "create_time", endTime);
    }

    private List<Long> bannedUserIds() {
        return guardMapper.selectList(Wrappers.<AiGuard>lambdaQuery()
                        .select(AiGuard::getUserId).eq(AiGuard::getBanned, 1))
                .stream().map(AiGuard::getUserId).toList();
    }

    private Map<Long, AiGuard> guardMap(Set<Long> userIds) {
        if (userIds.isEmpty()) {
            return Map.of();
        }
        return guardMapper.selectList(Wrappers.<AiGuard>lambdaQuery().in(AiGuard::getUserId, userIds))
                .stream().collect(java.util.stream.Collectors.toMap(AiGuard::getUserId, g -> g));
    }

    /** 昵称优先，昵称空着退到账号，查不到这个人就是「已注销用户」 */
    private static String displayOf(UserBriefDTO user) {
        if (user == null) {
            return DELETED_NICKNAME;
        }
        return TextUtil.isBlank(user.getNickname()) ? user.getUsername() : user.getNickname();
    }

    private static Map<String, Object> firstMap(List<Map<String, Object>> rows) {
        return rows == null || rows.isEmpty() ? Map.of() : rows.get(0);
    }

    /** MySQL 的 SUM 回来是 BigDecimal，COUNT 与 BIGINT 列是 Long，统一收成 long */
    private static long asLong(Object value) {
        return value instanceof Number number ? number.longValue() : 0L;
    }

    private static LocalDateTime asDateTime(Object value) {
        if (value instanceof LocalDateTime time) {
            return time;
        }
        if (value instanceof java.sql.Timestamp timestamp) {
            return timestamp.toLocalDateTime();
        }
        return null;
    }

    private static String trimTo(String value, int max) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        return trimmed.length() > max ? trimmed.substring(0, max) : trimmed;
    }
}
