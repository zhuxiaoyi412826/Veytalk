package com.im.user.service;

import com.im.common.api.PageResult;
import com.im.common.domain.AdminReconDiffDTO;
import com.im.common.domain.AdminReconDiffQueryDTO;
import com.im.common.domain.AdminReconRunDTO;

/**
 * 钱包内部自洽对账（V1.0.23）：核对①流水 {@code im_wallet_transaction} 与②余额 {@code im_user_wallet}
 * 是否对得上，把差异写进对账两张表。
 *
 * <h2>为什么这套逻辑放在 im-user 而不是 im-admin</h2>
 *
 * <p>被核对的两张表都在 im-user 域，星型架构下 im-admin 不直接读业务模块的表——所以对账的
 * 「扫描 + 判据 + 处置」全落在 im-user，im-admin 只经 {@code AdminWalletSpi} 把结果透传给后台页面。
 * 处置里唯一碰账本的「生成调整流水」也在这一层，紧挨着它要修正的数据。
 *
 * <h2>对账只发现、不自动改钱</h2>
 *
 * <p>{@link #reconcile} 全程只读钱包与流水、只往 {@code im_wallet_recon_*} 写 {@code pending} 差异行，
 * 绝不改 {@code balance}——「跑对账」这件事本身不可能把账弄坏。改钱只发生在后台人工点
 * {@link #handleDiff} 的 {@code fix} 动作里，且走的是「补一条账本流水使 Σ 追平当前余额」这条
 * <b>不动余额</b>的路（详见实现类注释），处置动作本身也是一笔可追溯的流水。
 */
public interface WalletReconcileService {

    /**
     * 跑一轮对账。
     *
     * @param triggerType {@code auto} 定时 / {@code manual} 后台手点
     * @param operatorId  手动触发时的管理员用户 ID；auto 传 null
     * @return 本轮批次汇总
     * @throws com.im.common.exception.BusinessException 抢不到互斥锁时抛 {@code WALLET_RECONCILE_RUNNING}
     */
    AdminReconRunDTO reconcile(String triggerType, Long operatorId);

    /**
     * 定时任务入口：先读 {@code wallet.reconcile-enabled} 开关，关着直接返回 {@code false} 不跑；
     * 开着则以 {@code auto} 触发一轮。开关判断放在这里而非任务类，是为了让「手动对账不受开关限制」
     * 与「自动对账受开关限制」共用同一个 {@link #reconcile} 而分道于入口。
     *
     * @return 是否真的跑了一轮（开关关着或被别的实例抢了锁都算没跑）
     */
    boolean autoReconcileIfEnabled();

    /** 对账批次历史翻页，按 {@code id DESC}（最新一轮在前）。 */
    PageResult<AdminReconRunDTO> pageRuns(long current, long size);

    /** 差错队列翻页，按 {@code id DESC}（最新发现的在前），过滤项见 {@link AdminReconDiffQueryDTO}。 */
    PageResult<AdminReconDiffDTO> pageDiffs(AdminReconDiffQueryDTO query);

    /**
     * 后台人工处置一条差异。
     *
     * @param diffId  差异 ID
     * @param action  {@code confirm} 标记已核实 / {@code ignore} 判为噪声 / {@code fix} 生成调整流水
     * @param remark  人工结论，非空则覆写差异备注；空则保留自动判据说明
     * @param adminId 操作人用户 ID
     * @return 处置后的差异行
     */
    AdminReconDiffDTO handleDiff(Long diffId, String action, String remark, Long adminId);
}
