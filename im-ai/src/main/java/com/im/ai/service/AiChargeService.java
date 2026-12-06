package com.im.ai.service;

import com.im.common.api.ResultCode;
import com.im.common.config.ImProperties;
import com.im.common.constant.ImConstants;
import com.im.common.exception.BusinessException;
import com.im.common.spi.WalletSpi;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

/**
 * AI 积分扣费服务（V1.0.14 · 纯积分制）。
 *
 * <p>把「面试 AI 一律扣钱包积分」这件事收在一个类里：余额查询、可支付校验、扣分动作。
 * 跨模块经 {@link WalletSpi} 落到 im-user 的钱包（条件 UPDATE + 同事务补流水），im-ai 不碰账本本体。
 *
 * <p>{@code ai-guard.enabled=false} 是「不限且不扣」的应急/开发总闸：此时本类所有扣费与校验都短路放行
 * （沿用旧语义）。{@code WalletSpi} 用 {@code ObjectProvider} 优雅缺席——单独部署 im-ai（无 im-user）时，
 * 视为「无钱包可扣」，校验一律放行、扣费静默跳过，绝不因缺依赖把面试功能拖死。
 *
 * <p>扣费失败只 warn 不阻断（与护栏「账本失败不拦路」一致）：一次已经发生的模型调用，
 * 不该因扣分抖动而把正在进行的对话整体打断；宁可漏扣一笔，也不误伤体验。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AiChargeService {

    private final ImProperties imProperties;
    private final ObjectProvider<WalletSpi> walletSpiProvider;

    /** 是否处于「扣积分」模式：护栏总开关开着 且 钱包 SPI 可用 */
    public boolean pointsEnabled() {
        return imProperties.getAiGuard().isEnabled() && walletSpi() != null;
    }

    /** 文字每条单价（运行态） */
    public long textPoints() {
        return Math.max(0L, imProperties.getAiGuard().getTextPoints());
    }

    /** 通话每分钟单价：voice/video 各取各的（运行态） */
    public long ratePerMinute(boolean video) {
        long rate = video ? imProperties.getAiGuard().getVideoPointsPerMinute()
                : imProperties.getAiGuard().getVoicePointsPerMinute();
        return Math.max(0L, rate);
    }

    /** 取当前余额；钱包 SPI 缺席时按 0（此时 pointsEnabled()=false，调用方不会据此拦截） */
    public long balance(long userId) {
        WalletSpi spi = walletSpi();
        return spi == null ? 0L : spi.getBalance(userId);
    }

    /**
     * 开讲/开通话前的可支付校验：够付则放行，不足抛 {@code AI_POINTS_INSUFFICIENT}。
     * 总闸关或无钱包时直接放行（不扣即不需余额）。
     */
    public void assertAffordable(long userId, long cost) {
        if (cost <= 0 || !pointsEnabled()) {
            return;
        }
        if (balance(userId) < cost) {
            throw new BusinessException(ResultCode.AI_POINTS_INSUFFICIENT);
        }
    }

    /**
     * 一条面试文字发送成功后的扣分：扣 {@code textPoints} 记 {@code ai_text} 流水。
     * 全程 try 包裹，失败只 warn——已完成的对话不因扣分故障回滚。
     */
    public void chargeText(long userId) {
        long cost = textPoints();
        if (cost <= 0 || !pointsEnabled()) {
            return;
        }
        try {
            walletSpi().deduct(userId, cost, ImConstants.WALLET_TX_AI_TEXT, null, "面试文字扣费");
        } catch (Exception e) {
            log.warn("[AI 积分] 文字扣分失败 userId={} cost={}: {}", userId, cost, e.getMessage());
        }
    }

    /**
     * 实时通话结算扣分：按分钟数 × 单价扣，语音 {@code ai_voice}、视频 {@code ai_video}。
     * 全程 try 包裹，失败只 warn 不脏账（余额恒非负由钱包侧条件 UPDATE 兜底）。
     *
     * @param minutes 向上取整后的计费分钟数（&gt;0 才扣）
     * @param video   true 视频、false 语音
     * @return 实际扣分额（跳过时为 0）
     */
    public long settleRealtime(long userId, long minutes, boolean video) {
        if (minutes <= 0 || !pointsEnabled()) {
            return 0L;
        }
        long rate = ratePerMinute(video);
        long cost = minutes * rate;
        if (cost <= 0) {
            return 0L;
        }
        try {
            walletSpi().deduct(userId, cost,
                    video ? ImConstants.WALLET_TX_AI_VIDEO : ImConstants.WALLET_TX_AI_VOICE,
                    null, video ? "面试视频通话扣费" : "面试语音通话扣费");
            return cost;
        } catch (Exception e) {
            log.warn("[AI 积分] 通话扣分失败 userId={} minutes={} video={} cost={}: {}",
                    userId, minutes, video, cost, e.getMessage());
            return 0L;
        }
    }

    private WalletSpi walletSpi() {
        return walletSpiProvider.getIfAvailable();
    }
}
