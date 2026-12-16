package com.im.admin.service;

import com.im.common.api.PageResult;
import com.im.common.api.ResultCode;
import com.im.common.domain.AdminAiWalletOverviewDTO;
import com.im.common.domain.AdminAiWalletUsageDTO;
import com.im.common.domain.AdminBatchAdjustResultDTO;
import com.im.common.domain.AdminGiftDTO;
import com.im.common.domain.AdminGiftRecordDTO;
import com.im.common.domain.AdminGiftRecordQueryDTO;
import com.im.common.domain.AdminRechargePackageDTO;
import com.im.common.domain.AdminReconDiffDTO;
import com.im.common.domain.AdminReconDiffQueryDTO;
import com.im.common.domain.AdminReconRunDTO;
import com.im.common.domain.AdminWalletDTO;
import com.im.common.domain.AdminWalletOverviewDTO;
import com.im.common.domain.AdminWalletQueryDTO;
import com.im.common.domain.AdminWalletTxDTO;
import com.im.common.domain.AdminWalletTxFlagDTO;
import com.im.common.domain.AdminWalletTxQueryDTO;
import com.im.common.exception.BusinessException;
import com.im.common.spi.AdminLiveSpi;
import com.im.common.spi.AdminWalletSpi;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 后台钱包与礼物：账本、流水、调账、礼物目录与上下架、送礼流水。
 *
 * <p>薄封装，本类一行 SQL 都不写：钱在 {@code im_user_wallet}、礼物目录在 {@code im_gift}
 * 归 im-user，送礼流水在 {@code im_gift_record} 归 im-live，两边各经
 * {@link AdminWalletSpi} 与 {@link AdminLiveSpi} 交付。
 *
 * <p><b>为什么要拿两个 {@code ObjectProvider}</b>：「钱包与礼物」是一屏三个页签
 * （钱包台账 / 送礼流水 / 礼物目录），但底层两张表在两个模块里。把它们并成一个 SPI
 * 就得让 im-user 去读 {@code im_gift_record}，那是星型架构明确不允许的横向依赖；
 * 让送礼流水挂在直播那一屏的入口下，又会让「有 system:wallet 没 system:live 的人」
 * 看不到本该属于钱包视图的东西。所以由本类做装配：送礼页签只在 {@code AdminLiveSpi}
 * 装配上时可用，取不到时给一句明确的「直播模块未装配」而不是空列表——
 * 空列表会让人以为「今天没人送礼」，那是个假答案。
 *
 * <p>调账的落库与流水补充都在 im-user 内部完成（复用 {@code WalletService#credit/debit}），
 * 本类只负责把 {@code SecurityUtil} 取来的操作人 ID 传下去：钱的写路径必须有操作人。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AdminWalletService {

    private final ObjectProvider<AdminWalletSpi> walletSpiProvider;
    private final ObjectProvider<AdminLiveSpi> liveSpiProvider;

    public AdminWalletOverviewDTO overview() {
        return requireWalletSpi().overview();
    }

    public PageResult<AdminWalletDTO> page(AdminWalletQueryDTO query) {
        return requireWalletSpi().pageWallets(query);
    }

    /**
     * 单个用户的钱包档案。
     *
     * @return 该用户从未开过钱包行时为 {@code null}——不是错误：后台读一个没充过值的号，
     *         不该顺手往库里插一行（{@code detail} 的实现方也不惰性建行）
     */
    public AdminWalletDTO detail(Long userId) {
        BusinessException.throwIf(userId == null, ResultCode.BAD_REQUEST, "用户 ID 必填");
        return requireWalletSpi().detail(userId);
    }

    public PageResult<AdminWalletTxDTO> pageTransactions(AdminWalletTxQueryDTO query) {
        return requireWalletSpi().pageTransactions(query);
    }

    /**
     * 后台调账：正数入账、负数扣减、0 直接被实现方拒。
     *
     * <p>返回的是调整后的最新档案（含新余额与刚写入的那条流水），前端据此刷新那一行，
     * 不需要再查一次去猜「到底加成功了没有」。
     */
    public AdminWalletDTO adjust(Long userId, Long delta, String reason, Long adminId) {
        BusinessException.throwIf(userId == null, ResultCode.BAD_REQUEST, "用户 ID 必填");
        BusinessException.throwIf(delta == null, ResultCode.BAD_REQUEST, "调整额度必填");
        AdminWalletDTO wallet = requireWalletSpi().adjust(userId, delta, reason, adminId);
        log.info("[后台钱包管理] 调账完成: userId={}, delta={}, admin={}", userId, delta, adminId);
        return wallet;
    }

    /** 礼物目录全量，含已下架的（后台要能看到并重新上架） */
    public List<AdminGiftDTO> giftCatalog() {
        return requireWalletSpi().giftCatalog();
    }

    /** 礼物上架 / 下架：只改状态，不改价、不改名、不删行 */
    public AdminGiftDTO setGiftStatus(Long giftId, boolean onShelf) {
        BusinessException.throwIf(giftId == null, ResultCode.BAD_REQUEST, "礼物 ID 必填");
        AdminGiftDTO gift = requireWalletSpi().setGiftStatus(giftId, onShelf);
        if (gift == null) {
            throw new BusinessException(ResultCode.GIFT_NOT_FOUND);
        }
        log.info("[后台钱包管理] 礼物{}: giftId={}", onShelf ? "上架" : "下架", giftId);
        return gift;
    }

    /**
     * 送礼流水翻页：数据在 im-live 手里，所以走 {@link AdminLiveSpi}。
     *
     * <p>只读，原因写在 {@code AdminLiveSpi#pageGiftRecords} 的注释里——
     * 那是账本，改一笔等于篡改他人之间的交易记录。
     */
    public PageResult<AdminGiftRecordDTO> pageGiftRecords(AdminGiftRecordQueryDTO query) {
        AdminLiveSpi spi = liveSpiProvider.getIfAvailable();
        if (spi == null) {
            throw new BusinessException(ResultCode.BUSINESS_ERROR, "直播模块未装配，无法查询送礼流水");
        }
        return spi.pageGiftRecords(query);
    }

    /* ==================== 资金运营台（V1.0.11） ==================== */

    /**
     * 批量调整余额：名单去重与单批上限都在实现方（im-user）夹死，本层不重复校验。
     *
     * <p>不整批回滚：每人一个独立事务，失败行进结果明细——后台一百人里有三人被冻结跳过，
     * 操作人必须看见那三个名字，而不是收到一句笼统的失败。
     */
    public AdminBatchAdjustResultDTO batchAdjust(List<Long> userIds, Long delta, String reason, Long adminId) {
        BusinessException.throwIf(userIds == null || userIds.isEmpty(), ResultCode.BAD_REQUEST, "名单必填");
        BusinessException.throwIf(delta == null, ResultCode.BAD_REQUEST, "调整额度必填");
        AdminBatchAdjustResultDTO result = requireWalletSpi().batchAdjust(userIds, delta, reason, adminId);
        log.info("[后台钱包管理] 批量调账: admin={}, delta={}, attempted={}, success={}, fail={}",
                adminId, delta, result.getAttempted(), result.getSuccessCount(), result.getFailCount());
        return result;
    }

    /** 冻结 / 解冻钱包：事由必填（进审计），拦截语义见 {@code AdminWalletSpi#setFrozen} */
    public AdminWalletDTO setFrozen(Long userId, boolean frozen, String reason, Long adminId) {
        BusinessException.throwIf(userId == null, ResultCode.BAD_REQUEST, "用户 ID 必填");
        AdminWalletDTO wallet = requireWalletSpi().setFrozen(userId, frozen, reason, adminId);
        log.info("[后台钱包管理] 钱包{}: userId={}, admin={}", frozen ? "冻结" : "解冻", userId, adminId);
        return wallet;
    }

    /** 标记流水异常：写附表 im_wallet_tx_flag，账本本体不动 */
    public AdminWalletTxFlagDTO markTransactionFlag(Long txId, Integer status, String reason, Long adminId) {
        BusinessException.throwIf(txId == null, ResultCode.BAD_REQUEST, "流水 ID 必填");
        BusinessException.throwIf(status == null, ResultCode.BAD_REQUEST, "标记状态必填");
        return requireWalletSpi().markTransactionFlag(txId, status, reason, adminId);
    }

    /** 导出口径的流水全量：硬上限在实现方夹住（防把全表拉进内存），筛选与列表页同源 */
    public List<AdminWalletTxDTO> listTransactionsForExport(AdminWalletTxQueryDTO query, int limit) {
        return requireWalletSpi().listTransactionsForExport(query, limit);
    }

    /* ==================== AI 积分与充值套餐（V1.0.14） ==================== */

    /** AI 积分使用（按人聚合）：时间区间可空，总扣分倒序 */
    public PageResult<AdminAiWalletUsageDTO> aiUsagePage(LocalDateTime startTime, LocalDateTime endTime,
                                                         long current, long size) {
        return requireWalletSpi().aiUsagePage(startTime, endTime, current, size);
    }

    /** AI 积分使用顶部概览：全站 AI 总扣分/今日/分类与充值盘子 */
    public AdminAiWalletOverviewDTO aiOverview() {
        return requireWalletSpi().aiOverview();
    }

    /** 充值套餐列表（后台含已下架） */
    public List<AdminRechargePackageDTO> listPackages() {
        return requireWalletSpi().listPackages(true);
    }

    /** 新增 / 修改充值套餐 */
    public AdminRechargePackageDTO savePackage(AdminRechargePackageDTO pkg) {
        BusinessException.throwIf(pkg == null, ResultCode.BAD_REQUEST, "套餐内容必填");
        AdminRechargePackageDTO saved = requireWalletSpi().savePackage(pkg);
        log.info("[后台钱包管理] 保存套餐: id={}, name={}", saved == null ? null : saved.getId(),
                saved == null ? null : saved.getName());
        return saved;
    }

    /** 套餐上架 / 下架：只改状态，不删行 */
    public AdminRechargePackageDTO setPackageStatus(Long packageId, boolean onShelf) {
        BusinessException.throwIf(packageId == null, ResultCode.BAD_REQUEST, "套餐 ID 必填");
        AdminRechargePackageDTO pkg = requireWalletSpi().setPackageStatus(packageId, onShelf);
        if (pkg == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "套餐不存在");
        }
        log.info("[后台钱包管理] 套餐{}: packageId={}", onShelf ? "上架" : "下架", packageId);
        return pkg;
    }

    /* ==================== 钱包内部自洽对账（V1.0.23） ==================== */

    /**
     * 手动跑一轮对账：不受 {@code wallet.reconcile-enabled} 开关限制，便于后台随时核对。
     *
     * <p>全程只读钱包与流水、只往对账两张表写，绝不改 balance；抢不到互斥锁（已有一轮在跑）
     * 时实现方抛 {@code WALLET_RECONCILE_RUNNING}。
     */
    public AdminReconRunDTO reconcileNow(Long adminId) {
        AdminReconRunDTO run = requireWalletSpi().reconcileNow(adminId);
        log.info("[后台对账] 手动触发: admin={}, batch={}, 扫描={}, 差异={}",
                adminId, run.getBatchNo(), run.getCheckedUsers(), run.getDiffCount());
        return run;
    }

    /** 对账批次历史翻页 */
    public PageResult<AdminReconRunDTO> pageReconRuns(long current, long size) {
        return requireWalletSpi().pageReconRuns(current, size);
    }

    /** 差错队列翻页 */
    public PageResult<AdminReconDiffDTO> pageReconDiffs(AdminReconDiffQueryDTO query) {
        return requireWalletSpi().pageReconDiffs(query);
    }

    /**
     * 处置一条差异：{@code confirm} 已核实 / {@code ignore} 忽略 / {@code fix} 生成调整流水。
     *
     * <p>{@code fix} 是唯一碰账本的动作，且走的是「补一条不改余额的调整流水」或「拉平累计充值计数」，
     * 详见 {@code WalletReconcileService#handleDiff}。操作人由本层从 {@code SecurityUtil} 取后传下去。
     */
    public AdminReconDiffDTO handleReconDiff(Long diffId, String action, String remark, Long adminId) {
        BusinessException.throwIf(diffId == null, ResultCode.BAD_REQUEST, "差异 ID 必填");
        AdminReconDiffDTO diff = requireWalletSpi().handleReconDiff(diffId, action, remark, adminId);
        log.info("[后台对账] 处置差异: diffId={}, action={}, admin={}", diffId, action, adminId);
        return diff;
    }

    private AdminWalletSpi requireWalletSpi() {
        AdminWalletSpi spi = walletSpiProvider.getIfAvailable();
        if (spi == null) {
            throw new BusinessException(ResultCode.BUSINESS_ERROR, "钱包模块未装配，后台无法管理钱包");
        }
        return spi;
    }
}
