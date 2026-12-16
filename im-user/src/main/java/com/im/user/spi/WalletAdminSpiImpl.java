package com.im.user.spi;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.im.common.api.PageResult;
import com.im.common.api.ResultCode;
import com.im.common.config.ImProperties;
import com.im.common.constant.ImConstants;
import com.im.common.domain.AdminAiWalletOverviewDTO;
import com.im.common.domain.AdminAiWalletUsageDTO;
import com.im.common.domain.AdminBatchAdjustResultDTO;
import com.im.common.domain.AdminGiftDTO;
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
import com.im.common.spi.AdminWalletSpi;
import com.im.common.util.TextUtil;
import com.im.user.entity.AiPackage;
import com.im.user.entity.Gift;
import com.im.user.entity.User;
import com.im.user.entity.UserWallet;
import com.im.user.entity.WalletTransaction;
import com.im.user.entity.WalletTxFlag;
import com.im.user.mapper.AiPackageMapper;
import com.im.user.mapper.GiftMapper;
import com.im.user.mapper.UserMapper;
import com.im.user.mapper.UserWalletMapper;
import com.im.user.mapper.WalletTransactionMapper;
import com.im.user.mapper.WalletTxFlagMapper;
import com.im.user.service.WalletService;
import com.im.user.service.WalletReconcileService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 后台钱包与礼物目录的实现，读 {@code im_user_wallet} / {@code im_wallet_transaction} / {@code im_gift}。
 *
 * <p>钱的变动一律不在这个类里写 SQL：{@link #adjust} 把入账与扣款都交回
 * {@link WalletService}，也就是用户侧充值/送礼用的同一具身体（条件 UPDATE + 同事务补流水）。
 * 在这里重拄一遍「UPDATE balance = balance + ?」能少写十行，代价是账本与余额出现两套口径，
 * 而这两套口径迟早要在对账时相互指认对方是错的。
 *
 * <p>资金运营台（V1.0.11）的四件事里，只有冻结与标记直接写表（都是状态列不是钱），
 * 批量调整仍是单笔 {@link #adjust} 的循环——每人一个独立事务（本类方法刻意不带
 * {@code @Transactional}，每次 adjust 经 Spring 代理各开一事务），失败行收集进结果而不整批回滚。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WalletAdminSpiImpl implements AdminWalletSpi {

    /** 台账与流水的单页上限，与视频 / 直播 / 远程控制后台同口径 */
    private static final long MAX_PAGE_SIZE = 100;
    /** 全站流水检索的单页上限，比带 userId 的更严，理由见 {@code AdminWalletTxQueryDTO} 的类注释 */
    private static final long MAX_GLOBAL_TX_PAGE_SIZE = 50;
    private static final int KEYWORD_MAX = 30;
    /** 昵称反查用户 ID 的行数上限：撞名的人再多，也只为台账取最近注册的这些 */
    private static final int USER_NAME_HIT_LIMIT = 500;
    /** 档案里带几条最近流水，见 {@code AdminWalletDTO#recentTransactions} 的字段注释 */
    private static final int RECENT_TX = 10;
    /** {@code im_wallet_transaction.remark} 的列宽，超出的事由被截掉而不是让插入报错 */
    private static final int REMARK_MAX = 128;
    /** 批量调整单批人数上限（去重后计）：宁拒不截，静默吞掉名单尾部比报错更危险 */
    private static final int BATCH_ADJUST_MAX_USERS = 200;
    /** {@code im_wallet_tx_flag.reason} 的列宽 */
    private static final int FLAG_REASON_MAX = 255;
    /** 昵称占位：用户注销后钱包行与流水都还在，那一行仍然要能显示出来 */
    private static final String DELETED_NICKNAME = "已注销用户";

    private final UserWalletMapper walletMapper;
    private final WalletTransactionMapper transactionMapper;
    private final GiftMapper giftMapper;
    private final UserMapper userMapper;
    private final WalletTxFlagMapper txFlagMapper;
    private final WalletService walletService;
    private final AiPackageMapper aiPackageMapper;
    private final ImProperties imProperties;
    private final WalletReconcileService walletReconcileService;

    @Override
    public AdminWalletOverviewDTO overview() {
        LocalDateTime todayStart = LocalDate.now().atStartOfDay();

        // 三个 SUM 一次拿全：这张表除主键外没有索引，扫一遍和扫三遍是同一个代价
        Map<String, Object> walletTotals = firstMap(walletMapper.selectMaps(Wrappers.<UserWallet>query()
                .select("COUNT(*) AS accountCount",
                        "COALESCE(SUM(balance), 0) AS totalBalance",
                        "COALESCE(SUM(total_recharged), 0) AS totalRecharged",
                        "COALESCE(SUM(total_consumed), 0) AS totalConsumed")));
        // 今日三个数字同一条聚合：条数、净额、其中后台调整了几笔
        Map<String, Object> todayTotals = firstMap(transactionMapper.selectMaps(Wrappers.<WalletTransaction>query()
                .select("COUNT(*) AS txCount",
                        "COALESCE(SUM(amount), 0) AS txAmount",
                        "COALESCE(SUM(CASE WHEN type = '" + ImConstants.WALLET_TX_ADJUST
                                + "' THEN 1 ELSE 0 END), 0) AS adjustCount")
                .ge("create_time", todayStart)));

        return AdminWalletOverviewDTO.builder()
                .walletEnabled(walletService.enabled())
                .accountCount(asLong(walletTotals.get("accountCount")))
                .totalBalance(asLong(walletTotals.get("totalBalance")))
                .totalRecharged(asLong(walletTotals.get("totalRecharged")))
                .totalConsumed(asLong(walletTotals.get("totalConsumed")))
                .todayTxCount(asLong(todayTotals.get("txCount")))
                .todayTxAmount(asLong(todayTotals.get("txAmount")))
                .todayAdjustCount(asLong(todayTotals.get("adjustCount")))
                .generatedAt(LocalDateTime.now())
                .build();
    }

    @Override
    public PageResult<AdminWalletDTO> pageWallets(AdminWalletQueryDTO query) {
        long current = Math.max(1, query.getCurrent());
        long size = Math.min(Math.max(1, query.getSize()), MAX_PAGE_SIZE);

        LambdaQueryWrapper<UserWallet> wrapper = Wrappers.<UserWallet>lambdaQuery()
                .eq(query.getUserId() != null, UserWallet::getUserId, query.getUserId())
                .ge(query.getMinBalance() != null, UserWallet::getBalance, query.getMinBalance());

        String keyword = trimTo(query.getKeyword(), KEYWORD_MAX);
        if (keyword != null) {
            // 昵称在 im_user 上、钱在 im_user_wallet 上，所以关键词要先变成一批 ID。
            // 数字另算一条：管理员手上的往往是那个 ID 本身，不是花名。
            List<Long> nameHits = userIdsByNameLike(keyword);
            Long asId = parseLongOrNull(keyword);
            wrapper.and(w -> {
                boolean opened = false;
                if (asId != null) {
                    w.eq(UserWallet::getUserId, asId);
                    opened = true;
                }
                if (!nameHits.isEmpty()) {
                    if (opened) {
                        w.or();
                    }
                    w.in(UserWallet::getUserId, nameHits);
                    opened = true;
                }
                if (!opened) {
                    // 一个都没命中：给个恒不成立的条件下推，别让整页退化成「无过滤」
                    w.eq(UserWallet::getUserId, -1L);
                }
            });
        }

        // 固定「余额高的在前」，不接受排序参数：理由写在 AdminWalletQueryDTO 的类注释里
        wrapper.orderByDesc(UserWallet::getBalance).orderByAsc(UserWallet::getUserId);

        Page<UserWallet> page = walletMapper.selectPage(new Page<>(current, size), wrapper);
        List<UserWallet> rows = page.getRecords();
        if (rows.isEmpty()) {
            return PageResult.empty(current, size);
        }
        Map<Long, String> names = nicknamesOf(rows.stream().map(UserWallet::getUserId).toList());
        List<AdminWalletDTO> records = new ArrayList<>(rows.size());
        for (UserWallet row : rows) {
            records.add(toView(row, names.get(row.getUserId()), null));
        }
        return PageResult.of(records, page.getTotal(), page.getCurrent(), page.getSize());
    }

    @Override
    public AdminWalletDTO detail(Long userId) {
        if (userId == null) {
            return null;
        }
        UserWallet row = walletMapper.selectById(userId);
        if (row == null) {
            // 没开过钱包的号在这里就是「无此行」，不惰性建行：后台读一个账户不该往库里写东西
            return null;
        }
        return toView(row, nicknameOf(userId), recentTransactions(userId, RECENT_TX));
    }

    @Override
    public PageResult<AdminWalletTxDTO> pageTransactions(AdminWalletTxQueryDTO query) {
        boolean global = query.getUserId() == null;
        long current = Math.max(1, query.getCurrent());
        long size = Math.min(Math.max(1, query.getSize()),
                global ? MAX_GLOBAL_TX_PAGE_SIZE : MAX_PAGE_SIZE);

        LambdaQueryWrapper<WalletTransaction> wrapper = Wrappers.<WalletTransaction>lambdaQuery()
                .eq(!global, WalletTransaction::getUserId, query.getUserId())
                .eq(!TextUtil.isBlank(query.getType()), WalletTransaction::getType, trimTo(query.getType(), 16))
                .lt(Boolean.TRUE.equals(query.getMinusOnly()), WalletTransaction::getAmount, 0L)
                .ge(query.getStartTime() != null, WalletTransaction::getCreateTime, query.getStartTime())
                .le(query.getEndTime() != null, WalletTransaction::getCreateTime, query.getEndTime());
        String keyword = trimTo(query.getKeyword(), KEYWORD_MAX);
        wrapper.like(keyword != null, WalletTransaction::getRemark, keyword);
        // 雪花 ID 随时间递增，倒着走主键就能边扫边停；按 create_time 排要把命中行全捞出来 filesort
        wrapper.orderByDesc(WalletTransaction::getId);

        Page<WalletTransaction> page = transactionMapper.selectPage(new Page<>(current, size), wrapper);
        List<WalletTransaction> rows = page.getRecords();
        if (rows.isEmpty()) {
            return PageResult.empty(current, size);
        }
        Map<Long, String> names = nicknamesOf(rows.stream().map(WalletTransaction::getUserId).distinct().toList());
        List<AdminWalletTxDTO> records = new ArrayList<>(rows.size());
        for (WalletTransaction tx : rows) {
            records.add(toTxView(tx, names.get(tx.getUserId())));
        }
        fillFlags(records);
        return PageResult.of(records, page.getTotal(), page.getCurrent(), page.getSize());
    }

    @Override
    public AdminWalletDTO adjust(Long userId, long delta, String remark, Long adminId) {
        BusinessException.throwIf(userId == null, ResultCode.BAD_REQUEST, "userId 不能为空");
        BusinessException.throwIf(delta == 0, ResultCode.BAD_REQUEST, "调整额不能为 0（要不变就别提交）");
        BusinessException.throwIf(!walletService.enabled(), ResultCode.WALLET_DISABLED);
        String composed = buildRemark(remark, adminId);

        // 正数入账、负数扣减，两条路都走 WalletService：那里有 balance >= ? 的兜底
        // 和「同事务补一条带 balance_after 的流水」，本方法只负责事由与操作人
        if (delta > 0) {
            walletService.credit(userId, delta, ImConstants.WALLET_TX_ADJUST, null, composed);
        } else {
            walletService.debit(userId, -delta, ImConstants.WALLET_TX_ADJUST, null, composed);
        }
        log.info("[后台调账] userId={}, delta={}, 操作人={}, 事由={}", userId, delta, adminId, composed);
        return detail(userId);
    }

    @Override
    public List<AdminGiftDTO> giftCatalog() {
        List<Gift> gifts = giftMapper.selectList(Wrappers.<Gift>lambdaQuery()
                .orderByAsc(Gift::getSort)
                .orderByAsc(Gift::getId));
        List<AdminGiftDTO> result = new ArrayList<>(gifts.size());
        for (Gift gift : gifts) {
            result.add(toGiftView(gift));
        }
        return result;
    }

    @Override
    public AdminGiftDTO setGiftStatus(Long giftId, boolean onShelf) {
        BusinessException.throwIf(giftId == null, ResultCode.BAD_REQUEST, "giftId 不能为空");
        Gift gift = giftMapper.selectById(giftId);
        if (gift == null) {
            return null;
        }
        int status = onShelf ? Gift.STATUS_ON : Gift.STATUS_OFF;
        if (!Integer.valueOf(status).equals(gift.getStatus())) {
            giftMapper.update(null, Wrappers.<Gift>lambdaUpdate()
                    .set(Gift::getStatus, status)
                    .eq(Gift::getId, giftId));
            log.info("[礼物{}] giftId={}, name={}", onShelf ? "上架" : "下架", giftId, gift.getName());
        }
        return toGiftView(giftMapper.selectById(giftId));
    }

    @Override
    public AdminBatchAdjustResultDTO batchAdjust(List<Long> userIds, long delta, String remark, Long adminId) {
        BusinessException.throwIf(userIds == null || userIds.isEmpty(), ResultCode.BAD_REQUEST, "名单不能为空");
        BusinessException.throwIf(delta == 0, ResultCode.BAD_REQUEST, "调整额不能为 0（要不变就别提交）");
        BusinessException.throwIf(!walletService.enabled(), ResultCode.WALLET_DISABLED);
        List<Long> distinct = new ArrayList<>(new LinkedHashSet<>(userIds));
        BusinessException.throwIf(distinct.size() > BATCH_ADJUST_MAX_USERS,
                ResultCode.BAD_REQUEST, "单批最多 " + BATCH_ADJUST_MAX_USERS + " 人（去重后 " + distinct.size() + "），请分批提交");
        String composed = buildRemark(remark, adminId);
        int success = 0;
        List<String> failures = new ArrayList<>();
        for (Long userId : distinct) {
            try {
                // 本方法不带事务：每次 adjust 经 Spring 代理各开一个独立事务，
                // 炸一个人不掩盖前几个人已生效的事实——这正是「补偿而非回滚」的形态
                adjust(userId, delta, composed, adminId);
                success++;
            } catch (BusinessException e) {
                failures.add(userId + ": " + e.getMessage());
            } catch (Exception e) {
                log.error("[批量调账] 意外失败 userId={}, delta={}", userId, delta, e);
                failures.add(userId + ": 服务异常（" + e.getClass().getSimpleName() + "）");
            }
        }
        log.info("[后台批量调账] 操作人={}, delta={}, 去重后={}, 成功={}, 失败={}",
                adminId, delta, distinct.size(), success, failures.size());
        return AdminBatchAdjustResultDTO.builder()
                .attempted(distinct.size()).successCount(success)
                .failCount(failures.size()).failures(failures)
                .build();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public AdminWalletDTO setFrozen(Long userId, boolean frozen, String reason, Long adminId) {
        BusinessException.throwIf(userId == null, ResultCode.BAD_REQUEST, "userId 不能为空");
        String memo = trimTo(reason, 80);
        BusinessException.throwIf(memo == null, ResultCode.BAD_REQUEST, "冻结/解冻事由必填（会进审计与操作日志）");
        UserWallet row = walletMapper.selectById(userId);
        if (row == null) {
            if (!frozen) {
                // 从没开过户的对象谈不上解冻：不给他造一行，免得冻结功能变成造行入口
                throw new BusinessException(ResultCode.NOT_FOUND, "该用户还没有钱包行，无从解冻");
            }
            // 冻一个没开过户的号也是合法风控：惰性建一行零余额再拨开关
            walletMapper.insertIfAbsent(userId);
            row = walletMapper.selectById(userId);
        }
        int target = frozen ? 1 : 0;
        if (!Integer.valueOf(target).equals(row.getFrozen())) {
            walletMapper.update(null, Wrappers.<UserWallet>lambdaUpdate()
                    .set(UserWallet::getFrozen, target)
                    .set(UserWallet::getUpdateTime, LocalDateTime.now())
                    .eq(UserWallet::getUserId, userId));
        }
        log.info("[钱包{}] userId={}, 操作人={}, 事由={}", frozen ? "冻结" : "解冻", userId, adminId, memo);
        return detail(userId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public AdminWalletTxFlagDTO markTransactionFlag(Long txId, int status, String reason, Long adminId) {
        BusinessException.throwIf(txId == null, ResultCode.BAD_REQUEST, "txId 不能为空");
        BusinessException.throwIf(status < WalletTxFlag.STATUS_NONE || status > WalletTxFlag.STATUS_CONFIRMED,
                ResultCode.BAD_REQUEST, "标记状态只认 0 撤销 / 1 疑似 / 2 已核实");
        BusinessException.throwIf(status != WalletTxFlag.STATUS_NONE && trimTo(reason, 80) == null,
                ResultCode.BAD_REQUEST, "打标记必须写事由（后来人要知道当初为什么标）");
        // 标记指向不存在的流水就是指纹对不上，宁报错不建孤儿行
        BusinessException.throwIf(transactionMapper.selectById(txId) == null,
                ResultCode.NOT_FOUND, "流水不存在，不能落标记");
        String memo = trimTo(reason, FLAG_REASON_MAX);
        WalletTxFlag flag = txFlagMapper.selectOne(Wrappers.<WalletTxFlag>lambdaQuery()
                .eq(WalletTxFlag::getTxId, txId));
        if (flag == null) {
            flag = new WalletTxFlag();
            flag.setTxId(txId);
            flag.setStatus(status);
            flag.setReason(memo);
            flag.setOperatorId(adminId);
            txFlagMapper.insert(flag);
        } else {
            // 重复标记走 UPDATE：一行一笔由 uk_tx_id 兜底，撤销是改回 0 而不是删行（谁撤的也要能追问）
            txFlagMapper.update(null, Wrappers.<WalletTxFlag>lambdaUpdate()
                    .set(WalletTxFlag::getStatus, status)
                    .set(WalletTxFlag::getReason, memo)
                    .set(WalletTxFlag::getOperatorId, adminId)
                    .set(WalletTxFlag::getUpdateTime, LocalDateTime.now())
                    .eq(WalletTxFlag::getTxId, txId));
        }
        log.info("[流水标记] txId={}, status={}, 操作人={}, 事由={}", txId, status, adminId, memo);
        return toFlagView(txFlagMapper.selectOne(Wrappers.<WalletTxFlag>lambdaQuery()
                .eq(WalletTxFlag::getTxId, txId)));
    }

    @Override
    public List<AdminWalletTxDTO> listTransactionsForExport(AdminWalletTxQueryDTO query, int limit) {
        // 与 pageTransactions 同一套筛选条件；导出走游标式分批，不走 OFFSET 深翻
        LambdaQueryWrapper<WalletTransaction> wrapper = Wrappers.<WalletTransaction>lambdaQuery()
                .eq(query.getUserId() != null, WalletTransaction::getUserId, query.getUserId())
                .eq(!TextUtil.isBlank(query.getType()), WalletTransaction::getType, trimTo(query.getType(), 16))
                .lt(Boolean.TRUE.equals(query.getMinusOnly()), WalletTransaction::getAmount, 0L)
                .ge(query.getStartTime() != null, WalletTransaction::getCreateTime, query.getStartTime())
                .le(query.getEndTime() != null, WalletTransaction::getCreateTime, query.getEndTime())
                .like(query.getKeyword() != null, WalletTransaction::getRemark, trimTo(query.getKeyword(), KEYWORD_MAX))
                .orderByDesc(WalletTransaction::getId);
        int cap = Math.min(Math.max(1, limit), 50000);
        List<WalletTransaction> rows = transactionMapper.selectList(wrapper.last("LIMIT " + cap));
        if (rows.isEmpty()) {
            return List.of();
        }
        Map<Long, String> names = nicknamesOf(rows.stream().map(WalletTransaction::getUserId).distinct().toList());
        List<AdminWalletTxDTO> result = new ArrayList<>(rows.size());
        for (WalletTransaction tx : rows) {
            result.add(toTxView(tx, names.get(tx.getUserId())));
        }
        fillFlags(result);
        return result;
    }

    /* ==================== AI 积分与套餐（V1.0.14） ==================== */

    @Override
    public PageResult<AdminAiWalletUsageDTO> aiUsagePage(LocalDateTime startTime, LocalDateTime endTime,
                                                         long current, long size) {
        long page = Math.max(1, current);
        long limit = Math.min(Math.max(1, size), MAX_PAGE_SIZE);
        // 先把三类 AI 扣分按人 GROUP BY 聚合，扣分额存负数、这里取绝对值累加
        List<Map<String, Object>> rows = transactionMapper.selectMaps(Wrappers.<WalletTransaction>query()
                .select("user_id AS userId",
                        "COALESCE(SUM(CASE WHEN type = '" + ImConstants.WALLET_TX_AI_TEXT
                                + "' THEN 1 ELSE 0 END), 0) AS textCount",
                        "COALESCE(SUM(CASE WHEN type = '" + ImConstants.WALLET_TX_AI_VOICE
                                + "' THEN 1 ELSE 0 END), 0) AS voiceCount",
                        "COALESCE(SUM(CASE WHEN type = '" + ImConstants.WALLET_TX_AI_VIDEO
                                + "' THEN 1 ELSE 0 END), 0) AS videoCount",
                        "COALESCE(-SUM(CASE WHEN type = '" + ImConstants.WALLET_TX_AI_TEXT
                                + "' THEN amount ELSE 0 END), 0) AS textSpent",
                        "COALESCE(-SUM(CASE WHEN type = '" + ImConstants.WALLET_TX_AI_VOICE
                                + "' THEN amount ELSE 0 END), 0) AS voiceSpent",
                        "COALESCE(-SUM(CASE WHEN type = '" + ImConstants.WALLET_TX_AI_VIDEO
                                + "' THEN amount ELSE 0 END), 0) AS videoSpent",
                        "COALESCE(-SUM(amount), 0) AS totalSpent",
                        "MAX(create_time) AS lastUsedTime")
                .in("type", ImConstants.WALLET_TX_AI_TEXT, ImConstants.WALLET_TX_AI_VOICE, ImConstants.WALLET_TX_AI_VIDEO)
                .ge(startTime != null, "create_time", startTime)
                .le(endTime != null, "create_time", endTime)
                .groupBy("user_id")
                .orderByDesc("totalSpent")
                .orderByAsc("user_id"));
        if (rows.isEmpty()) {
            return PageResult.empty(page, limit);
        }
        // 聚合行数按人收敛（远小于流水行数），内存分页即可，避免再叠一层 LIMIT OFFSET 深翻
        int from = (int) Math.min((long) rows.size(), (page - 1) * limit);
        int to = (int) Math.min((long) rows.size(), from + limit);
        List<Map<String, Object>> window = rows.subList(from, to);
        List<Long> userIds = new ArrayList<>(window.size());
        for (Map<String, Object> row : window) {
            long uid = asLong(row.get("userId"));
            userIds.add(uid);
        }
        Map<Long, String> names = nicknamesOf(userIds);
        Map<Long, UserWallet> wallets = walletByIds(userIds);
        long voiceRate = Math.max(1L, imProperties.getAiGuard().getVoicePointsPerMinute());
        long videoRate = Math.max(1L, imProperties.getAiGuard().getVideoPointsPerMinute());
        List<AdminAiWalletUsageDTO> records = new ArrayList<>(window.size());
        for (Map<String, Object> row : window) {
            long uid = asLong(row.get("userId"));
            UserWallet wallet = wallets.get(uid);
            long voiceSpent = asLong(row.get("voiceSpent"));
            long videoSpent = asLong(row.get("videoSpent"));
            records.add(AdminAiWalletUsageDTO.builder()
                    .userId(uid)
                    .userName(names.getOrDefault(uid, DELETED_NICKNAME))
                    .textCount(asLong(row.get("textCount")))
                    .voiceCount(asLong(row.get("voiceCount")))
                    .videoCount(asLong(row.get("videoCount")))
                    .voiceMinutes(voiceSpent / voiceRate)
                    .videoMinutes(videoSpent / videoRate)
                    .textSpent(asLong(row.get("textSpent")))
                    .voiceSpent(voiceSpent)
                    .videoSpent(videoSpent)
                    .totalSpent(asLong(row.get("totalSpent")))
                    .balance(wallet == null || wallet.getBalance() == null ? 0L : wallet.getBalance())
                    .rechargeTotal(wallet == null || wallet.getTotalRecharged() == null ? 0L : wallet.getTotalRecharged())
                    .lastUsedTime(asDateTime(row.get("lastUsedTime")))
                    .build());
        }
        return PageResult.of(records, rows.size(), page, limit);
    }

    @Override
    public AdminAiWalletOverviewDTO aiOverview() {
        LocalDateTime todayStart = LocalDate.now().atStartOfDay();
        // 一条聚合拿全全站 AI 扣分的分类、今日、人数：type 三选一 + 负额取正
        Map<String, Object> spend = firstMap(transactionMapper.selectMaps(Wrappers.<WalletTransaction>query()
                .select("COALESCE(-SUM(amount), 0) AS totalSpent",
                        "COUNT(*) AS totalTxCount",
                        "COUNT(DISTINCT user_id) AS spendUsers",
                        "COALESCE(-SUM(CASE WHEN type = '" + ImConstants.WALLET_TX_AI_TEXT
                                + "' THEN amount ELSE 0 END), 0) AS textSpent",
                        "COALESCE(-SUM(CASE WHEN type = '" + ImConstants.WALLET_TX_AI_VOICE
                                + "' THEN amount ELSE 0 END), 0) AS voiceSpent",
                        "COALESCE(-SUM(CASE WHEN type = '" + ImConstants.WALLET_TX_AI_VIDEO
                                + "' THEN amount ELSE 0 END), 0) AS videoSpent")
                .in("type", ImConstants.WALLET_TX_AI_TEXT, ImConstants.WALLET_TX_AI_VOICE, ImConstants.WALLET_TX_AI_VIDEO)));
        Map<String, Object> today = firstMap(transactionMapper.selectMaps(Wrappers.<WalletTransaction>query()
                .select("COALESCE(-SUM(amount), 0) AS todaySpent")
                .in("type", ImConstants.WALLET_TX_AI_TEXT, ImConstants.WALLET_TX_AI_VOICE, ImConstants.WALLET_TX_AI_VIDEO)
                .ge("create_time", todayStart)));
        // 充值盘子与余额合计来自钱包主表，与 overview() 同源口径
        Map<String, Object> walletTotals = firstMap(walletMapper.selectMaps(Wrappers.<UserWallet>query()
                .select("COALESCE(SUM(total_recharged), 0) AS rechargeTotal",
                        "COALESCE(SUM(balance), 0) AS balanceTotal")));
        return AdminAiWalletOverviewDTO.builder()
                .totalSpent(asLong(spend.get("totalSpent")))
                .todaySpent(asLong(today.get("todaySpent")))
                .textSpent(asLong(spend.get("textSpent")))
                .voiceSpent(asLong(spend.get("voiceSpent")))
                .videoSpent(asLong(spend.get("videoSpent")))
                .totalTxCount(asLong(spend.get("totalTxCount")))
                .spendUsers(asLong(spend.get("spendUsers")))
                .rechargeTotal(asLong(walletTotals.get("rechargeTotal")))
                .balanceTotal(asLong(walletTotals.get("balanceTotal")))
                .build();
    }

    @Override
    public List<AdminRechargePackageDTO> listPackages(boolean includeOffline) {
        List<AiPackage> packages = aiPackageMapper.selectList(Wrappers.<AiPackage>lambdaQuery()
                .eq(!includeOffline, AiPackage::getStatus, AiPackage.STATUS_ON)
                .orderByAsc(AiPackage::getSort)
                .orderByAsc(AiPackage::getId));
        List<AdminRechargePackageDTO> result = new ArrayList<>(packages.size());
        for (AiPackage pkg : packages) {
            result.add(toPackageView(pkg));
        }
        return result;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public AdminRechargePackageDTO savePackage(AdminRechargePackageDTO pkg) {
        BusinessException.throwIf(pkg == null, ResultCode.BAD_REQUEST, "套餐内容不能为空");
        String name = trimTo(pkg.getName(), 40);
        BusinessException.throwIf(name == null, ResultCode.BAD_REQUEST, "套餐名必填");
        long points = pkg.getPoints() == null ? 0L : pkg.getPoints();
        long bonus = pkg.getBonus() == null ? 0L : pkg.getBonus();
        long price = pkg.getPrice() == null ? 0L : pkg.getPrice();
        BusinessException.throwIf(points <= 0, ResultCode.BAD_REQUEST, "到账积分必须为正数");
        BusinessException.throwIf(bonus < 0 || price < 0, ResultCode.BAD_REQUEST, "赠送与价格不能为负");
        int status = pkg.getStatus() == null ? AiPackage.STATUS_ON : pkg.getStatus();
        int sort = pkg.getSort() == null ? 0 : pkg.getSort();
        String tag = trimTo(pkg.getTag(), 20);
        if (pkg.getId() == null) {
            AiPackage row = new AiPackage();
            row.setName(name);
            row.setPrice(price);
            row.setPoints(points);
            row.setBonus(bonus);
            row.setTag(tag);
            row.setSort(sort);
            row.setStatus(status);
            aiPackageMapper.insert(row);
            log.info("[套餐新增] id={}, name={}, points={}+{}", row.getId(), name, points, bonus);
            return toPackageView(aiPackageMapper.selectById(row.getId()));
        }
        AiPackage existing = aiPackageMapper.selectById(pkg.getId());
        BusinessException.throwIf(existing == null, ResultCode.NOT_FOUND, "套餐不存在");
        aiPackageMapper.update(null, Wrappers.<AiPackage>lambdaUpdate()
                .set(AiPackage::getName, name)
                .set(AiPackage::getPrice, price)
                .set(AiPackage::getPoints, points)
                .set(AiPackage::getBonus, bonus)
                .set(AiPackage::getTag, tag)
                .set(AiPackage::getSort, sort)
                .set(AiPackage::getStatus, status)
                .set(AiPackage::getUpdateTime, LocalDateTime.now())
                .eq(AiPackage::getId, pkg.getId()));
        log.info("[套餐修改] id={}, name={}", pkg.getId(), name);
        return toPackageView(aiPackageMapper.selectById(pkg.getId()));
    }

    @Override
    public AdminRechargePackageDTO setPackageStatus(Long packageId, boolean onShelf) {
        BusinessException.throwIf(packageId == null, ResultCode.BAD_REQUEST, "packageId 不能为空");
        AiPackage pkg = aiPackageMapper.selectById(packageId);
        if (pkg == null) {
            return null;
        }
        int status = onShelf ? AiPackage.STATUS_ON : AiPackage.STATUS_OFF;
        if (!Integer.valueOf(status).equals(pkg.getStatus())) {
            aiPackageMapper.update(null, Wrappers.<AiPackage>lambdaUpdate()
                    .set(AiPackage::getStatus, status)
                    .set(AiPackage::getUpdateTime, LocalDateTime.now())
                    .eq(AiPackage::getId, packageId));
            log.info("[套餐{}] id={}, name={}", onShelf ? "上架" : "下架", packageId, pkg.getName());
        }
        return toPackageView(aiPackageMapper.selectById(packageId));
    }

    /* ==================== 钱包内部自洽对账（V1.0.23，逻辑在 WalletReconcileService，这里只做透传） ==================== */

    @Override
    public AdminReconRunDTO reconcileNow(Long adminId) {
        return walletReconcileService.reconcile(com.im.user.entity.WalletReconRun.TRIGGER_MANUAL, adminId);
    }

    @Override
    public PageResult<AdminReconRunDTO> pageReconRuns(long current, long size) {
        return walletReconcileService.pageRuns(current, size);
    }

    @Override
    public PageResult<AdminReconDiffDTO> pageReconDiffs(AdminReconDiffQueryDTO query) {
        return walletReconcileService.pageDiffs(query);
    }

    @Override
    public AdminReconDiffDTO handleReconDiff(Long diffId, String action, String remark, Long adminId) {
        return walletReconcileService.handleDiff(diffId, action, remark, adminId);
    }

    private AdminRechargePackageDTO toPackageView(AiPackage pkg) {
        if (pkg == null) {
            return null;
        }
        return AdminRechargePackageDTO.builder()
                .id(pkg.getId())
                .name(pkg.getName())
                .price(pkg.getPrice())
                .points(pkg.getPoints())
                .bonus(pkg.getBonus())
                .tag(pkg.getTag())
                .sort(pkg.getSort())
                .status(pkg.getStatus())
                .createTime(pkg.getCreateTime())
                .updateTime(pkg.getUpdateTime())
                .build();
    }

    /** 按 ID 批取钱包行，装配 AI 积分页的余额与累计充值 */
    private Map<Long, UserWallet> walletByIds(List<Long> userIds) {
        if (userIds.isEmpty()) {
            return Map.of();
        }
        Map<Long, UserWallet> result = new HashMap<>(userIds.size());
        for (UserWallet wallet : walletMapper.selectByIds(userIds)) {
            result.put(wallet.getUserId(), wallet);
        }
        return result;
    }

    /** JDBC 回读的 MAX(create_time) 可能是 LocalDateTime 也可能是 Timestamp，统一收成 LocalDateTime */
    private static LocalDateTime asDateTime(Object value) {
        if (value instanceof LocalDateTime time) {
            return time;
        }
        if (value instanceof java.sql.Timestamp ts) {
            return ts.toLocalDateTime();
        }
        return null;
    }

    /* ==================== 内部工具 ==================== */

    /** 按当页 txId 一次 in 批补异常标记（V1.0.11）：没标过的行保持 null，不为它多开一次回表 */
    private void fillFlags(List<AdminWalletTxDTO> records) {
        List<Long> txIds = records.stream().map(AdminWalletTxDTO::getTxId).toList();
        if (txIds.isEmpty()) {
            return;
        }
        Map<Long, WalletTxFlag> flags = txFlagMapper.selectList(Wrappers.<WalletTxFlag>lambdaQuery()
                        .in(WalletTxFlag::getTxId, txIds)).stream()
                .collect(Collectors.toMap(WalletTxFlag::getTxId, Function.identity(), (a, b) -> a));
        for (AdminWalletTxDTO tx : records) {
            WalletTxFlag flag = flags.get(tx.getTxId());
            if (flag != null && !Integer.valueOf(WalletTxFlag.STATUS_NONE).equals(flag.getStatus())) {
                tx.setFlagStatus(flag.getStatus());
                tx.setFlagReason(flag.getReason());
            }
        }
    }

    private AdminWalletTxFlagDTO toFlagView(WalletTxFlag flag) {
        if (flag == null) {
            return null;
        }
        return AdminWalletTxFlagDTO.builder()
                .id(flag.getId())
                .txId(flag.getTxId())
                .status(flag.getStatus())
                .reason(flag.getReason())
                .operatorId(flag.getOperatorId())
                .createTime(flag.getCreateTime())
                .updateTime(flag.getUpdateTime())
                .build();
    }

    /** 档案装配：{@code recent} 为空即列表行 */
    private AdminWalletDTO toView(UserWallet row, String nickname, List<AdminWalletTxDTO> recent) {
        return AdminWalletDTO.builder()
                .userId(row.getUserId())
                .nickname(nickname == null ? DELETED_NICKNAME : nickname)
                .balance(row.getBalance() == null ? 0L : row.getBalance())
                .totalRecharged(row.getTotalRecharged() == null ? 0L : row.getTotalRecharged())
                .totalConsumed(row.getTotalConsumed() == null ? 0L : row.getTotalConsumed())
                .signLastDate(row.getSignLastDate())
                .frozen(row.getFrozen() == null ? 0 : row.getFrozen())
                .createTime(row.getCreateTime())
                .updateTime(row.getUpdateTime())
                .recentTransactions(recent)
                .build();
    }

    private AdminWalletTxDTO toTxView(WalletTransaction tx, String nickname) {
        return AdminWalletTxDTO.builder()
                .txId(tx.getId())
                .userId(tx.getUserId())
                .nickname(nickname == null ? DELETED_NICKNAME : nickname)
                .type(tx.getType())
                .amount(tx.getAmount())
                .balanceAfter(tx.getBalanceAfter())
                .refId(tx.getRefId())
                .remark(tx.getRemark())
                .createTime(tx.getCreateTime())
                .build();
    }

    private AdminGiftDTO toGiftView(Gift gift) {
        return AdminGiftDTO.builder()
                .giftId(gift.getId())
                .name(gift.getName())
                .icon(gift.getIcon())
                .price(gift.getPrice())
                .kind(gift.getKind())
                .sort(gift.getSort())
                .status(gift.getStatus())
                .createTime(gift.getCreateTime())
                .updateTime(gift.getUpdateTime())
                .build();
    }

    private List<AdminWalletTxDTO> recentTransactions(Long userId, int limit) {
        Page<WalletTransaction> page = transactionMapper.selectPage(new Page<>(1, limit),
                Wrappers.<WalletTransaction>lambdaQuery()
                        .eq(WalletTransaction::getUserId, userId)
                        .orderByDesc(WalletTransaction::getId));
        List<WalletTransaction> rows = page.getRecords();
        if (rows.isEmpty()) {
            return List.of();
        }
        String name = nicknameOf(userId);
        List<AdminWalletTxDTO> result = new ArrayList<>(rows.size());
        for (WalletTransaction tx : rows) {
            result.add(toTxView(tx, name));
        }
        return result;
    }

    private String nicknameOf(Long userId) {
        User user = userMapper.selectById(userId);
        return user == null ? null : displayOf(user);
    }

    private Map<Long, String> nicknamesOf(Collection<Long> userIds) {
        return nicknameMap(new ArrayList<>(userIds));
    }

    private Map<Long, String> nicknameMap(List<Long> userIds) {
        if (userIds.isEmpty()) {
            return Map.of();
        }
        Map<Long, String> result = new HashMap<>(userIds.size());
        for (User user : userMapper.selectByIds(userIds)) {
            result.put(user.getId(), displayOf(user));
        }
        return result;
    }

    /** 展示名用昵称，昵称空着退到用户名——和登录页那套显示口径保持一致 */
    private static String displayOf(User user) {
        return TextUtil.isBlank(user.getNickname()) ? user.getUsername() : user.getNickname();
    }

    private List<Long> userIdsByNameLike(String keyword) {
        Page<User> page = userMapper.selectPage(new Page<>(1, USER_NAME_HIT_LIMIT),
                Wrappers.<User>lambdaQuery()
                        .select(User::getId)
                        .like(User::getNickname, keyword)
                        .orderByDesc(User::getId));
        List<Long> ids = new ArrayList<>(page.getRecords().size());
        for (User user : page.getRecords()) {
            ids.add(user.getId());
        }
        return ids;
    }

    /** 事由拼成「事由（后台：操作人昵称 #ID）」，长度夹到列宽，超出的截掉而不是让插入报错 */
    private String buildRemark(String remark, Long adminId) {
        String reason = trimTo(remark, 80);
        BusinessException.throwIf(reason == null, ResultCode.BAD_REQUEST, "调账事由必填");
        String operator = "未知";
        if (adminId != null) {
            String name = nicknameOf(adminId);
            operator = (name == null ? DELETED_NICKNAME : name) + " #" + adminId;
        }
        String composed = reason + "（后台：" + operator + "）";
        return composed.length() > REMARK_MAX ? composed.substring(0, REMARK_MAX) : composed;
    }

    private static Map<String, Object> firstMap(List<Map<String, Object>> rows) {
        return rows == null || rows.isEmpty() ? Map.of() : rows.get(0);
    }

    /** MySQL 的 SUM 回来是 BigDecimal，COUNT 是 Long，统一收成 long */
    private static long asLong(Object value) {
        return value instanceof Number number ? number.longValue() : 0L;
    }

    private static Long parseLongOrNull(String value) {
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException e) {
            return null;
        }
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
