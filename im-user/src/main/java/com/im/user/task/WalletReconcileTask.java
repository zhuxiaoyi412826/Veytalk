package com.im.user.task;

import com.im.user.service.WalletReconcileService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 钱包对账定时任务（V1.0.23）：每天凌晨自动跑一轮「流水↔余额」内部自洽对账。
 *
 * <p>每天一轮而不是每几分钟：对账要全表扫流水与钱包，是重读操作，而账本自洽是「一天核一次就够」
 * 的运维诉求，不是实时业务。凌晨 3 点是全站低峰，避开签到（跨零点）与红包退款（每 5 分钟）的节拍。
 *
 * <p>是否真的跑由 {@code wallet.reconcile-enabled} 开关决定（默认关），判断在
 * {@link WalletReconcileService#autoReconcileIfEnabled()} 里；本任务只负责按点触发与吞异常。
 *
 * <p>吞掉一切异常的理由与 {@link RedPacketRefundTask} 相同：调度线程里抛出未捕获异常会让后续执行
 * 静默停摆，表现为「对账再也不跑」而日志无线索。对账本身只发现不改钱，某一轮失败不影响账目，
 * 下一轮会原样重新扫出来；批次表里也会留下一行 {@code failed} 供后台追查。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class WalletReconcileTask {

    private final WalletReconcileService walletReconcileService;

    /** cron：秒 分 时 日 月 周 —— 每天 03:00:00 触发 */
    @Scheduled(cron = "0 0 3 * * ?")
    public void reconcile() {
        try {
            if (walletReconcileService.autoReconcileIfEnabled()) {
                log.info("[对账] 定时对账完成一轮");
            }
        } catch (Exception e) {
            log.error("[对账] 定时对账异常", e);
        }
    }
}
