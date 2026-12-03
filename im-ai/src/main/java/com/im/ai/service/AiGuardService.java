package com.im.ai.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.im.ai.entity.AiGuard;
import com.im.ai.entity.AiUsage;
import com.im.ai.mapper.AiGuardMapper;
import com.im.ai.mapper.AiUsageMapper;
import com.im.common.api.ResultCode;
import com.im.common.config.ImProperties;
import com.im.common.exception.BusinessException;
import com.im.common.util.RedisUtil;
import com.im.common.util.SecurityUtil;
import com.im.common.util.TextUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 大模型用量护栏（四期第六批 · V1.0.14 改纯积分制）：付费 AI 能力的闸门与账本。
 *
 * <h2>为什么闸门收在 im-ai 而不是各控制器</h2>
 *
 * <p>所有按量计费的模型调用最终都汇到本模块的三个出口
 * （{@code DashScopeChatClient.streamChat} / {@code AudioService.transcribe} /
 * {@code AudioService.synthesize}），聊天侧的「转文字」也经 SPI 落进 {@code AudioService}。
 * 闸门与记账收在出口上，新加一个 AI 功能想绕开管控，就得刻意绕开这三个方法本身。
 *
 * <h2>纯积分制（V1.0.14，取代上一批的「文字 10 条 / 实时 3 分钟」免费额度）</h2>
 *
 * <p>面试三种模式一律扣钱包积分，单价运行态可配（{@code ImProperties.AiGuard}）：
 * <ul>
 *   <li><b>文字</b>：每条固定 {@code textPoints}（默认 10）。{@code checkAllowed} 预检够不够一条，
 *       一轮成功后由 {@code AiChargeService.chargeText} 实扣，记 {@code ai_text} 流水。</li>
 *   <li><b>电话 / 视频</b>：按通话墙上分钟数<b>向上取整</b> × 各自单价（默认 100 / 500 每分钟）。
 *       {@code realtimeStart(userId, mode)} 用余额推导最长可通话时长并写入进行中键，
 *       {@code realtimeStop} 结算扣分，记 {@code ai_voice} / {@code ai_video} 流水。</li>
 * </ul>
 * 旧的累计模型耗时预算（{@code im:ai:used:{userId}} / {@code trialSeconds}）现在<b>只</b>服务
 * 聊天语音转文字（{@code message_to_text}），面试不再从中扣，也不受 admin 豁免（admin 同样扣积分）。
 *
 * <p>{@code ai-guard.enabled=false} 仍是「不限且不扣」的应急/开发总闸：此时闸门与扣分全部短路放行。
 * {@code WalletSpi} 缺席（单独部署 im-ai）时按「无钱包可扣」放行，绝不因缺依赖把面试拖死。
 *
 * <h2>账本失败不拦路，也不发善心</h2>
 *
 * <p>{@link #recordUsage} 与结算扣分（{@code AiChargeService} 内部 try 包裹）落库失败只记 warn：
 * 护栏是增强，不该让「流水表暂时写不进 / 扣分抖动」演变成面试功能整体不可用。同理判定里查询异常时
 * 按「未封禁」放行（fail-open）——表还没建就先上了新代码，不能因此把所有人关在门外。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AiGuardService {

    /** 面试对话单轮（SSE 流式，qwen 系列）：观测流水（带 token），扣分走 ai_text 钱包流水 */
    public static final String SCENE_INTERVIEW_CHAT = "interview_chat";
    /** 面试「按住说话」的语音转文字（历史默认场景） */
    public static final String SCENE_INTERVIEW_ASR = "interview_asr";
    /** 电话面试的文字合成朗读（历史默认场景） */
    public static final String SCENE_INTERVIEW_TTS = "interview_tts";
    /** 聊天语音消息转文字（经 DashScopeSpeechToTextSpi 落到同一个 ASR 模型），走旧模型耗时预算 */
    public static final String SCENE_MESSAGE_TO_TEXT = "message_to_text";
    /** 面试文字通道：门控预检 + 成功一轮后扣 textPoints（不再写计数流水，扣分在钱包侧留痕） */
    public static final String SCENE_INTERVIEW_TEXT = "interview_text";
    /** 面试实时门控：通话内每一轮 /chat、/asr、/tts 都用它门控，不逐次扣（时长由 start/stop 结算） */
    public static final String SCENE_INTERVIEW_RT_CHAT = "interview_rt_chat";
    /** 面试实时观测流水：一次通话收尾写一行 duration_ms=墙上毫秒（已按余额上限钳制） */
    public static final String SCENE_INTERVIEW_REALTIME = "interview_realtime";

    /** 旧累计模型耗时计数器（现仅 message_to_text）；不带 TTL——它是累计预算的分子，过期即等于预算重置 */
    private static final String USED_KEY_PREFIX = "im:ai:used:";
    /**
     * 进行中的实时通话标记，值格式 {@code startEpoch|mode|maxBillableMs}：
     * mode∈{voice,video}；maxBillableMs 由开通话时余额推导（防客户端长跑白嫖），
     * 不扣模式（总闸关/无钱包）下写 Long.MAX_VALUE 表示不设上限。
     */
    private static final String RT_OPEN_KEY_PREFIX = "im:ai:rt:open:";
    /** 进行中通话键的兜底 TTL：防止客户端崩溃后这个键永久滞留 */
    private static final Duration RT_OPEN_TTL = Duration.ofHours(6);
    private static final int ERROR_MSG_MAX = 255;
    private static final String MODE_VIDEO = "video";

    private final ImProperties imProperties;
    private final AiUsageMapper usageMapper;
    private final AiGuardMapper guardMapper;
    private final RedisUtil redisUtil;
    /** 纯积分制扣费出口（V1.0.14）：余额、可支付校验、扣分动作全在它那边 */
    private final AiChargeService chargeService;

    /**
     * 付费调用前的闸门：封禁 + 可支付检查，放行即返回发起人 ID 供后续记账。
     *
     * <p>必须在<b>带请求上下文</b>的线程上调（读 satoken 登录态与角色）；
     * SSE 的虚拟线程里读不到，所以 {@code InterviewService.chatAsync} 在进线程池前完成本检查，
     * 把 userId 一路带进推流任务记账。
     */
    public long checkAllowed(String scene) {
        long userId = SecurityUtil.getUserId();
        if (!imProperties.getAiGuard().isEnabled()) {
            return userId;
        }
        try {
            AiGuard guard = guardMapper.selectById(userId);
            if (guard != null && Integer.valueOf(1).equals(guard.getBanned())) {
                throw new BusinessException(ResultCode.AI_USAGE_BANNED);
            }
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            log.warn("[AI 护栏] 查询封禁状态失败，按未封禁放行 userId={}: {}", userId, e.getMessage());
        }
        if (SCENE_INTERVIEW_TEXT.equals(scene)) {
            // 纯积分：文字场景预检余额够不够发一条（admin 同样扣，不再豁免）；实扣在成功后由 AiChargeService 做
            chargeService.assertAffordable(userId, chargeService.textPoints());
        } else if (SCENE_INTERVIEW_RT_CHAT.equals(scene) || SCENE_INTERVIEW_REALTIME.equals(scene)) {
            // 实时场景：可支付由 realtimeStart 负责（这里只留上面的封禁检查）
        } else {
            // message_to_text 与任何未识别场景：维持旧的累计模型耗时预算口径，且沿用 admin 豁免（本次不改这块）
            if (SecurityUtil.isAdmin()) {
                return userId;
            }
            checkLegacyBudget(userId);
        }
        return userId;
    }

    /* ==================== 实时通话：按余额推导时长 + 结算扣分 ==================== */

    /**
     * 开一通实时通话：先结算遗留未收尾的，再按当前余额推导「最多能打多久」并写入进行中键。
     *
     * @param mode {@code "video"} 走视频单价，其余（含 {@code "voice"} / null）走语音单价
     * @return 本通开始时的积分概况（余额、所用单价、最长可通话秒数）
     */
    public Map<String, Object> realtimeStart(long userId, String mode) {
        boolean video = MODE_VIDEO.equalsIgnoreCase(mode);
        settleOpenRealtime(userId); // 遗留未收尾的先结算掉（扣分）
        long maxBillableMs;
        if (!chargeService.pointsEnabled()) {
            // 不扣（总闸关 / 无钱包）：不设上限，仅记录开始时刻与模式供观测流水
            maxBillableMs = Long.MAX_VALUE;
        } else {
            long rate = chargeService.ratePerMinute(video);
            // 至少够打一分钟才让开
            chargeService.assertAffordable(userId, rate);
            long balance = chargeService.balance(userId);
            maxBillableMs = rate > 0 ? (balance / rate) * 60000L : 0L;
            if (maxBillableMs <= 0) {
                throw new BusinessException(ResultCode.AI_POINTS_INSUFFICIENT);
            }
        }
        redisUtil.set(RT_OPEN_KEY_PREFIX + userId,
                System.currentTimeMillis() + "|" + (video ? MODE_VIDEO : "voice") + "|" + maxBillableMs, RT_OPEN_TTL);
        return realtimeView(userId, video, maxBillableMs);
    }

    /** 收尾一通实时通话：按墙钟结算扣分并清进行中键，返回最新积分概况 */
    public Map<String, Object> realtimeStop(long userId) {
        settleOpenRealtime(userId);
        return realtimeView(userId, null, 0L);
    }

    /**
     * 把进行中的这一通话按墙钟结算：写一行观测流水（duration=墙上毫秒，钳在余额上限内），
     * 再按「向上取整分钟 × 单价」扣分（记 ai_voice/ai_video 钱包流水）。扣分失败只 warn 不脏账。
     */
    private void settleOpenRealtime(long userId) {
        String key = RT_OPEN_KEY_PREFIX + userId;
        String raw = redisUtil.get(key);
        if (raw == null) {
            return;
        }
        redisUtil.delete(key);
        String[] parts = raw.split("\\|");
        if (parts.length < 2) {
            return;
        }
        long start;
        try {
            start = Long.parseLong(parts[0]);
        } catch (NumberFormatException e) {
            return;
        }
        boolean video = MODE_VIDEO.equals(parts[1]);
        long maxBillableMs = Long.MAX_VALUE;
        if (parts.length >= 3) {
            try {
                maxBillableMs = Long.parseLong(parts[2]);
            } catch (NumberFormatException ignored) {
                // 解析不了就当作不设上限
            }
        }
        long elapsed = Math.max(0L, System.currentTimeMillis() - start);
        long capped = Math.min(elapsed, maxBillableMs);
        try {
            usageMapper.insert(AiUsage.builder()
                    .userId(userId)
                    .scene(SCENE_INTERVIEW_REALTIME)
                    .durationMs(capped)
                    .promptTokens(0L)
                    .completionTokens(0L)
                    .totalTokens(0L)
                    .success(1)
                    .build());
        } catch (Exception e) {
            log.warn("[AI 护栏] 实时观测流水落库失败 userId={} elapsed={}: {}", userId, capped, e.getMessage());
        }
        if (capped > 0) {
            long minutes = (capped + 60000L - 1L) / 60000L; // 向上取整
            chargeService.settleRealtime(userId, minutes, video);
        }
    }

    /**
     * 实时通话的积分概况。start 带 mode/maxBillableMs 回「此刻能撑多久」；stop 传 null 只回余额。
     * 前端据此显示「预计可通话 mm:ss」并在到点自动挂断。
     */
    private Map<String, Object> realtimeView(long userId, Boolean video, long maxBillableMs) {
        boolean pointsEnabled = chargeService.pointsEnabled();
        long balance = chargeService.balance(userId);
        Map<String, Object> view = new HashMap<>();
        view.put("pointsEnabled", pointsEnabled);
        view.put("balance", balance);
        if (video != null) {
            long rate = chargeService.ratePerMinute(video);
            view.put("mode", video ? MODE_VIDEO : "voice");
            view.put("rate", rate);
            view.put("maxSeconds", pointsEnabled && maxBillableMs > 0 && maxBillableMs != Long.MAX_VALUE
                    ? maxBillableMs / 1000L : -1L);
        }
        return view;
    }

    /* ==================== 旧累计模型耗时预算（仅 message_to_text） ==================== */

    private void checkLegacyBudget(long userId) {
        long budgetMs = imProperties.getAiGuard().getTrialSeconds() * 1000L;
        if (budgetMs <= 0) {
            // 预算调成 0 就是对所有非 admin 一刀切停用，比「关掉护栏」安全，见配置项注释
            throw new BusinessException(ResultCode.AI_QUOTA_EXCEEDED);
        }
        if (usedMillis(userId) >= budgetMs) {
            throw new BusinessException(ResultCode.AI_QUOTA_EXCEEDED);
        }
    }

    /**
     * 记一笔调用流水（带 token，V1.0.14）：只有 message_to_text 扣旧的累计模型耗时预算；
     * 面试场景只留观测行（含 token）不动计数器，扣分在钱包侧另有 ai_* 流水。
     * 本方法不抛异常（护栏故障不拦业务主路）。
     */
    public void recordUsage(long userId, String scene, long durationMs, boolean success, String errorMsg,
                            long promptTokens, long completionTokens, long totalTokens) {
        long elapsed = Math.max(0L, durationMs);
        long pt = Math.max(0L, promptTokens);
        long ct = Math.max(0L, completionTokens);
        long tt = totalTokens > 0 ? totalTokens : pt + ct;
        try {
            AiUsage row = AiUsage.builder()
                    .userId(userId)
                    .scene(scene)
                    .durationMs(elapsed)
                    .promptTokens(pt)
                    .completionTokens(ct)
                    .totalTokens(tt)
                    .success(success ? 1 : 0)
                    .errorMsg(cut(errorMsg))
                    .build();
            usageMapper.insert(row);
            // 只有聊天转文字沿用旧累计模型耗时计数器；面试已迁到纯积分制，别误扣旧账
            if (success && SCENE_MESSAGE_TO_TEXT.equals(scene)) {
                redisUtil.increment(USED_KEY_PREFIX + userId, elapsed);
            }
        } catch (Exception e) {
            log.warn("[AI 护栏] 用量落库失败 userId={} scene={} elapsed={}: {}", userId, scene, elapsed, e.getMessage());
        }
    }

    /** 该账号在旧口径下此刻已花的预算毫秒数（Redis 优先，miss 时按 message_to_text 流水重建） */
    public long usedMillis(long userId) {
        String key = USED_KEY_PREFIX + userId;
        String cached = redisUtil.get(key);
        if (cached != null) {
            try {
                return Long.parseLong(cached);
            } catch (NumberFormatException ignored) {
                // 脏值当 miss 处理，下面用库里的权威数字覆盖回去
            }
        }
        long sum = 0L;
        try {
            List<Map<String, Object>> rows = usageMapper.selectMaps(Wrappers.<AiUsage>query()
                    .select("COALESCE(SUM(duration_ms), 0) AS used")
                    .eq("user_id", userId)
                    .eq("scene", SCENE_MESSAGE_TO_TEXT)
                    .eq("success", 1));
            if (!rows.isEmpty() && rows.get(0).get("used") instanceof Number number) {
                sum = number.longValue();
            }
        } catch (Exception e) {
            log.warn("[AI 护栏] 重算已用预算失败 userId={}，按 0 放行: {}", userId, e.getMessage());
            return 0L;
        }
        redisUtil.raiseToAtLeast(key, sum);
        return sum;
    }

    /**
     * 配额概况（V1.0.14 改积分口径），挂进 {@code /api/ai/interview/status} 让前端显示
     * 「积分余额 + 预计可发条数 / 可通话时长」；也供后台聚合页复用。
     *
     * <p>返回积分口径为主（{@code balance/textPoints/.../affordable*}），并保留旧的
     * {@code budgetMs/usedMs/remainingMs} 三键（message_to_text 的旧预算口径），让聊天转文字那屏不炸。
     */
    public Map<String, Object> quotaView(long userId) {
        boolean enabled = imProperties.getAiGuard().isEnabled();
        boolean pointsEnabled = chargeService.pointsEnabled();
        long balance = chargeService.balance(userId);
        long textPoints = chargeService.textPoints();
        long voiceRate = chargeService.ratePerMinute(false);
        long videoRate = chargeService.ratePerMinute(true);

        Map<String, Object> view = new HashMap<>();
        view.put("enabled", enabled);
        view.put("pointsEnabled", pointsEnabled);
        view.put("unlimited", !pointsEnabled); // 不扣（关闸/无钱包）即视为不限
        view.put("balance", balance);
        view.put("textPoints", textPoints);
        view.put("voicePointsPerMinute", voiceRate);
        view.put("videoPointsPerMinute", videoRate);
        view.put("affordableText", textPoints > 0 ? balance / textPoints : -1L);
        view.put("affordableVoiceSeconds", voiceRate > 0 ? (balance / voiceRate) * 60L : -1L);
        view.put("affordableVideoSeconds", videoRate > 0 ? (balance / videoRate) * 60L : -1L);

        // 旧累计模型耗时口径（message_to_text）：保留字段名，前端与后台老逻辑不炸
        long legacyBudgetMs = imProperties.getAiGuard().getTrialSeconds() * 1000L;
        long legacyUsedMs = usedMillis(userId);
        boolean unlimited = !enabled || SecurityUtil.isAdmin();
        view.put("budgetMs", legacyBudgetMs);
        view.put("usedMs", legacyUsedMs);
        view.put("remainingMs", unlimited ? -1L : Math.max(0L, legacyBudgetMs - legacyUsedMs));
        return view;
    }

    private static String cut(String value) {
        if (TextUtil.isBlank(value)) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.length() > ERROR_MSG_MAX ? trimmed.substring(0, ERROR_MSG_MAX) : trimmed;
    }
}
