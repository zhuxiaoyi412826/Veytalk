package com.im.user.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.im.common.api.PageResult;
import com.im.common.api.ResultCode;
import com.im.common.config.ImProperties;
import com.im.common.constant.ImConstants;
import com.im.common.domain.GiftBriefDTO;
import com.im.common.exception.BusinessException;
import com.im.common.spi.PaymentSpi;
import com.im.common.util.TextUtil;
import com.im.user.dto.vo.WalletTxVO;
import com.im.user.dto.vo.AiPackageVO;
import com.im.user.dto.vo.WalletVO;
import com.im.user.entity.AiPackage;
import com.im.user.entity.Gift;
import com.im.user.entity.UserWallet;
import com.im.user.entity.WalletTransaction;
import com.im.user.mapper.GiftMapper;
import com.im.user.mapper.AiPackageMapper;
import com.im.user.mapper.UserWalletMapper;
import com.im.user.mapper.WalletTransactionMapper;
import com.im.user.service.WalletService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/**
 * 钱包领域服务实现。
 *
 * <p>余额变动全部经 {@link UserWalletMapper} 的条件 UPDATE 完成，再在<b>同一事务</b>里补一条账本流水，
 * 保证「钱动了、账也记了」这两件事原子生效——不会出现扣了钱没流水、或记了流水钱没扣的对不上账。
 * 送礼场景下 im-live 的 {@code GiftService} 会把自己的事务包进来（Spring {@code REQUIRED} 传播），
 * 于是「扣款 + 送礼流水 + 记录」三段一起提交或一起回滚。
 *
 * <p>{@code balanceAfter} 采用「UPDATE 生效后同事务内回读一次」的取法：本事务能读到自己刚写入的值，
 * 简单可靠，代价是多一次单行主键查询，可接受。
 *
 * <p>冻结总闸（V1.0.11）：{@link #credit}/{@link #deduct}/{@link #debit} 入口先查
 * {@code im_user_wallet.frozen}，冻住即抛 {@code WALLET_FROZEN}（13015）。拦截放在动钱的
 * service 而不是各自的 controller：后台 adjust、送礼扣款、红包退款回流等路径全从这三个
 * 方法穿过，一处拦截即处处拦截；后台解冻前谁都不能动账（风控优先的取舍，见方案决策 5）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WalletServiceImpl implements WalletService {

    /**
     * 积分明细单页上限。设置页那个列表一次只要 20 条，夹住 50 是为了不让一个
     * 「只看自己」的读接口被当成导账本用——账本行是只增的，一个活跃用户能有几万行。
     */
    private static final long TX_MAX_PAGE_SIZE = 50;

    private final UserWalletMapper walletMapper;
    private final WalletTransactionMapper transactionMapper;
    private final GiftMapper giftMapper;
    private final AiPackageMapper aiPackageMapper;
    private final ImProperties imProperties;
    /** 支付通道可能一个实现都没有（未接厂商且关了模拟桩）：用 ObjectProvider 优雅缺席，缺则充值回 PAYMENT_UNAVAILABLE */
    private final ObjectProvider<PaymentSpi> paymentSpiProvider;

    @Override
    public boolean enabled() {
        return imProperties.getWallet().isEnabled();
    }

    @Override
    public WalletVO getWallet(Long userId) {
        ImProperties.Wallet wallet = imProperties.getWallet();
        UserWallet row = walletMapper.selectById(userId);
        long balance = row == null || row.getBalance() == null ? 0L : row.getBalance();
        boolean signedToday = row != null && LocalDate.now().equals(row.getSignLastDate());
        return WalletVO.builder()
                .enabled(wallet.isEnabled())
                .balance(balance)
                .gifts(giftCatalog())
                .checkinBonus(wallet.getCheckinBonus())
                .signedToday(signedToday)
                .rechargeMin(wallet.getRechargeMin())
                .rechargeMax(wallet.getRechargeMax())
                .transferEnabled(wallet.isTransferEnabled())
                .transferMin(wallet.getTransferMin())
                .transferMax(wallet.getTransferMax())
                .packetMax(wallet.getPacketMax())
                .packetMaxCount(wallet.getPacketMaxCount())
                .packetExpireHours(wallet.getPacketExpireHours())
                .build();
    }

    @Override
    public long getBalance(Long userId) {
        if (userId == null) {
            return 0L;
        }
        Long balance = walletMapper.selectBalance(userId);
        return balance == null ? 0L : balance;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void credit(Long userId, long amount, String type, Long refId, String remark) {
        BusinessException.throwIf(userId == null, ResultCode.BAD_REQUEST, "userId 不能为空");
        BusinessException.throwIf(amount <= 0, ResultCode.BAD_REQUEST, "入账额必须为正数");
        checkFrozen(userId);
        walletMapper.insertIfAbsent(userId);
        // 充值单独走 recharge 以累计 total_recharged；其余入账类型（签到赠送、后台调整等）只加余额
        if (ImConstants.WALLET_TX_RECHARGE.equals(type)) {
            walletMapper.recharge(userId, amount);
        } else {
            walletMapper.creditBalance(userId, amount);
        }
        writeTransaction(userId, type, amount, refId, remark);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deduct(Long userId, long amount, String type, Long refId, String remark) {
        BusinessException.throwIf(userId == null, ResultCode.BAD_REQUEST, "userId 不能为空");
        BusinessException.throwIf(amount <= 0, ResultCode.BAD_REQUEST, "扣款额必须为正数");
        checkFrozen(userId);
        walletMapper.insertIfAbsent(userId);
        int rows = walletMapper.deduct(userId, amount);
        BusinessException.throwIf(rows == 0, ResultCode.WALLET_BALANCE_NOT_ENOUGH);
        writeTransaction(userId, type, -amount, refId, remark);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void debit(Long userId, long amount, String type, Long refId, String remark) {
        BusinessException.throwIf(userId == null, ResultCode.BAD_REQUEST, "userId 不能为空");
        BusinessException.throwIf(amount <= 0, ResultCode.BAD_REQUEST, "转出额必须为正数");
        checkFrozen(userId);
        walletMapper.insertIfAbsent(userId);
        int rows = walletMapper.debitBalance(userId, amount);
        BusinessException.throwIf(rows == 0, ResultCode.WALLET_BALANCE_NOT_ENOUGH);
        writeTransaction(userId, type, -amount, refId, remark);
    }

    @Override
    public WalletVO recharge(Long userId, long amount) {
        ImProperties.Wallet wallet = imProperties.getWallet();
        BusinessException.throwUnless(wallet.isEnabled(), ResultCode.WALLET_DISABLED);
        BusinessException.throwIf(
                amount < wallet.getRechargeMin() || amount > wallet.getRechargeMax(),
                ResultCode.RECHARGE_AMOUNT_INVALID);
        // 早拒：冻住的账户不该先走支付通道再被 credit 拦下（真实回调场景会留下「收了钱没入账」的对账尾巴）
        checkFrozen(userId);
        PaymentSpi payment = paymentSpiProvider.getIfAvailable();
        BusinessException.throwUnless(payment != null && payment.available(), ResultCode.PAYMENT_UNAVAILABLE);
        // 支付通道只负责收款/授权并返回应到账额，入账与流水统一交给钱包侧，避免真实回调与业务侧重复加钱
        long credited = payment.recharge(userId, amount);
        credit(userId, credited, ImConstants.WALLET_TX_RECHARGE, null, "充值到账");
        return getWallet(userId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public WalletVO checkin(Long userId) {
        ImProperties.Wallet wallet = imProperties.getWallet();
        BusinessException.throwUnless(wallet.isEnabled(), ResultCode.WALLET_DISABLED);
        long bonus = wallet.getCheckinBonus();
        walletMapper.insertIfAbsent(userId);
        // 去重与加钱合进一条 UPDATE：影响 0 行即代表今天已签过
        int rows = walletMapper.checkin(userId, bonus, LocalDate.now());
        BusinessException.throwIf(rows == 0, ResultCode.CHECKIN_ALREADY_DONE);
        writeTransaction(userId, ImConstants.WALLET_TX_CHECKIN, bonus, null, "每日签到赠送");
        return getWallet(userId);
    }

    @Override
    public PageResult<WalletTxVO> transactions(Long userId, String type, long current, long size) {
        BusinessException.throwIf(userId == null, ResultCode.BAD_REQUEST, "userId 不能为空");
        long pageNo = Math.max(1, current);
        long pageSize = Math.min(Math.max(1, size), TX_MAX_PAGE_SIZE);
        // 空串与空白串一律当「不筛类型」：前端那个「全部类型」下拉就是传空（或不传）
        String txType = TextUtil.isBlank(type) ? null : type.trim();

        LambdaQueryWrapper<WalletTransaction> wrapper = Wrappers.<WalletTransaction>lambdaQuery()
                .eq(WalletTransaction::getUserId, userId)
                .eq(txType != null, WalletTransaction::getType, txType)
                // 雪花 ID 随时间递增，倒着走主键就能边扫边停（命中 (user_id, id) 前缀）；
                // 按 create_time 排要把该用户的行全捞出来 filesort，与后台流水页同一口径
                .orderByDesc(WalletTransaction::getId);

        Page<WalletTransaction> page = transactionMapper.selectPage(new Page<>(pageNo, pageSize), wrapper);
        List<WalletTransaction> rows = page.getRecords();
        if (rows.isEmpty()) {
            return PageResult.empty(pageNo, pageSize);
        }
        List<WalletTxVO> records = rows.stream().map(WalletServiceImpl::toTxView).collect(Collectors.toList());
        return PageResult.of(records, page.getTotal(), page.getCurrent(), page.getSize());
    }

    @Override
    public List<GiftBriefDTO> giftCatalog() {
        List<Gift> gifts = giftMapper.selectList(Wrappers.<Gift>lambdaQuery()
                .eq(Gift::getStatus, Gift.STATUS_ON)
                .orderByAsc(Gift::getSort)
                .orderByAsc(Gift::getId));
        List<GiftBriefDTO> result = new ArrayList<>(gifts.size());
        for (Gift gift : gifts) {
            result.add(toBrief(gift));
        }
        return result;
    }

    @Override
    public GiftBriefDTO findGift(Long giftId) {
        if (giftId == null) {
            return null;
        }
        Gift gift = giftMapper.selectById(giftId);
        if (gift == null || !Integer.valueOf(Gift.STATUS_ON).equals(gift.getStatus())) {
            return null;
        }
        return toBrief(gift);
    }

    @Override
    public List<AiPackageVO> listPackages() {
        List<AiPackage> packages = aiPackageMapper.selectList(Wrappers.<AiPackage>lambdaQuery()
                .eq(AiPackage::getStatus, AiPackage.STATUS_ON)
                .orderByAsc(AiPackage::getSort)
                .orderByAsc(AiPackage::getId));
        List<AiPackageVO> result = new ArrayList<>(packages.size());
        for (AiPackage pkg : packages) {
            long points = pkg.getPoints() == null ? 0L : pkg.getPoints();
            long bonus = pkg.getBonus() == null ? 0L : pkg.getBonus();
            result.add(AiPackageVO.builder()
                    .id(pkg.getId())
                    .name(pkg.getName())
                    .price(pkg.getPrice() == null ? 0L : pkg.getPrice())
                    .points(points)
                    .bonus(bonus)
                    .total(points + bonus)
                    .tag(pkg.getTag())
                    .build());
        }
        return result;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public WalletVO buyPackage(Long userId, Long packageId) {
        ImProperties.Wallet wallet = imProperties.getWallet();
        BusinessException.throwUnless(wallet.isEnabled(), ResultCode.WALLET_DISABLED);
        BusinessException.throwIf(userId == null || packageId == null, ResultCode.BAD_REQUEST, "参数不完整");
        // 早拒：冻住的账户不该先走支付通道再被 credit 拦下
        checkFrozen(userId);
        AiPackage pkg = aiPackageMapper.selectById(packageId);
        if (pkg == null || !Integer.valueOf(AiPackage.STATUS_ON).equals(pkg.getStatus())) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "套餐不存在或已下架");
        }
        PaymentSpi payment = paymentSpiProvider.getIfAvailable();
        BusinessException.throwUnless(payment != null && payment.available(), ResultCode.PAYMENT_UNAVAILABLE);
        // 支付通道只负责模拟收款（以展示价为收款额、非真实资金），实际到账额由套餐决定
        payment.recharge(userId, pkg.getPrice() == null ? 0L : pkg.getPrice());
        long points = pkg.getPoints() == null ? 0L : pkg.getPoints();
        long bonus = pkg.getBonus() == null ? 0L : pkg.getBonus();
        long total = points + bonus;
        BusinessException.throwIf(total <= 0, ResultCode.BUSINESS_ERROR, "套餐到账积分异常，请联系管理员");
        credit(userId, total, ImConstants.WALLET_TX_RECHARGE, pkg.getId(), "购买" + pkg.getName());
        return getWallet(userId);
    }

    /** 冻结判据（V1.0.11）：单行主键读，低频金流入口可接受；行不存在视作未冻结（后续惰性建行）。 */
    private void checkFrozen(Long userId) {
        BusinessException.throwIf(Integer.valueOf(1).equals(walletMapper.selectFrozen(userId)),
                ResultCode.WALLET_FROZEN);
    }

    /** 余额 UPDATE 生效后同事务回读一次，写一条带余额快照的账本流水。amount 有符号（支出为负）。 */
    private void writeTransaction(Long userId, String type, long signedAmount, Long refId, String remark) {
        Long after = walletMapper.selectBalance(userId);
        WalletTransaction tx = new WalletTransaction();
        tx.setUserId(userId);
        tx.setType(type);
        tx.setAmount(signedAmount);
        tx.setBalanceAfter(after == null ? 0L : after);
        tx.setRefId(refId);
        tx.setRemark(remark);
        transactionMapper.insert(tx);
    }

    /** 流水行 → 本人视角视图：不拼昵称（永远是本人）、不下发 refId 与后台标记，理由写在 WalletTxVO 类注释里 */
    private static WalletTxVO toTxView(WalletTransaction tx) {
        return WalletTxVO.builder()
                .txId(tx.getId())
                .type(tx.getType())
                .amount(tx.getAmount())
                .balanceAfter(tx.getBalanceAfter())
                .remark(tx.getRemark())
                .createTime(tx.getCreateTime())
                .build();
    }

    private GiftBriefDTO toBrief(Gift gift) {
        return GiftBriefDTO.builder()
                .giftId(gift.getId())
                .name(gift.getName())
                .icon(gift.getIcon())
                .price(gift.getPrice())
                .kind(gift.getKind())
                .build();
    }
}
