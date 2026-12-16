package com.im.user.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.im.common.api.PageResult;
import com.im.common.api.ResultCode;
import com.im.common.config.ImProperties;
import com.im.common.constant.ImConstants;
import com.im.common.constant.RedisKeys;
import com.im.common.domain.AdminReconDiffDTO;
import com.im.common.domain.AdminReconDiffQueryDTO;
import com.im.common.domain.AdminReconRunDTO;
import com.im.common.exception.BusinessException;
import com.im.common.util.RedisUtil;
import com.im.common.util.TextUtil;
import com.im.user.entity.User;
import com.im.user.entity.UserWallet;
import com.im.user.entity.WalletReconDiff;
import com.im.user.entity.WalletReconRun;
import com.im.user.entity.WalletTransaction;
import com.im.user.mapper.UserMapper;
import com.im.user.mapper.UserWalletMapper;
import com.im.user.mapper.WalletReconDiffMapper;
import com.im.user.mapper.WalletReconRunMapper;
import com.im.user.mapper.WalletTransactionMapper;
import com.im.user.service.WalletReconcileService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 钱包内部自洽对账实现（V1.0.23）。
 *
 * <h2>一轮对账扫两遍，各一遍表</h2>
 *
 * <p><b>第一遍</b>按主键升序流式扫 {@code im_wallet_transaction}（雪花 ID 即时间序），
 * 在内存里为每个用户累计三样东西：Σamount、Σ(type=recharge 的 amount)、以及「上一笔的
 * balance_after」——顺带就地判快照链是否连续。用主键做游标分批（{@code id > lastId LIMIT n}），
 * 不一次性把整张只增的账本读进内存。<b>第二遍</b>按 user_id 升序流式扫 {@code im_user_wallet}，
 * 拿每个钱包的 balance / total_recharged 去和第一遍的累计值对，产出余额不符、累计充值不符、
 * 负余额三类差异；有流水却没钱包行的孤儿用户在这一遍之后补判。
 *
 * <p>内存里那张 {@code Map<userId, Acc>} 的规模等于「有过流水的用户数」，与钱包台账同量级，
 * 是本方案可接受的前提；真要撑到千万级流水，应把累计下沉成按日汇总表 + SQL GROUP BY，
 * 那属于未来的 DDL，不在这一版。
 *
 * <h2>为什么对账绝不改 balance</h2>
 *
 * <p>{@link #reconcile} 只往 {@code im_wallet_recon_*} 写 {@code pending} 行，钱包与流水全程只读，
 * 所以「跑对账」不可能把账弄坏——这是「保证不出问题」的落点。唯一动账本的是后台人工点的
 * {@code fix}，见 {@link #handleDiff}。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WalletReconcileServiceImpl implements WalletReconcileService {

    /** 互斥锁 TTL：进程崩溃没释锁时靠它兜底自动过期，比一轮对账的正常耗时留足余量 */
    private static final Duration LOCK_TTL = Duration.ofMinutes(30);
    /** 流水 / 钱包流式扫描的单批行数：主键游标分批，取满一批就停，避免深翻 OFFSET */
    private static final int SCAN_BATCH = 2000;
    /** 历史与差错队列的单页上限，与钱包台账同口径 */
    private static final long MAX_PAGE_SIZE = 100;
    /** {@code im_wallet_recon_diff.remark} 的列宽，自动判据说明超出的截掉 */
    private static final int REMARK_MAX = 255;
    private static final DateTimeFormatter BATCH_NO_FMT = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

    /** 处置动作 */
    private static final String ACTION_CONFIRM = "confirm";
    private static final String ACTION_IGNORE = "ignore";
    private static final String ACTION_FIX = "fix";

    /** 差异类型的人话标签，装配进 DTO 让前端不必自己维护映射 */
    private static final Map<String, String> DIFF_LABELS = Map.of(
            WalletReconDiff.TYPE_BALANCE_MISMATCH, "余额与流水不符",
            WalletReconDiff.TYPE_SNAPSHOT_BREAK, "余额快照断链",
            WalletReconDiff.TYPE_RECHARGE_MISMATCH, "累计充值不符",
            WalletReconDiff.TYPE_NEGATIVE_BALANCE, "负余额");

    private final WalletReconRunMapper runMapper;
    private final WalletReconDiffMapper diffMapper;
    private final UserWalletMapper walletMapper;
    private final WalletTransactionMapper transactionMapper;
    private final UserMapper userMapper;
    private final RedisUtil redisUtil;
    private final ImProperties imProperties;

    /* ==================== 对账主流程 ==================== */

    @Override
    public boolean autoReconcileIfEnabled() {
        if (!imProperties.getWallet().isReconcileEnabled()) {
            return false;
        }
        reconcile(WalletReconRun.TRIGGER_AUTO, null);
        return true;
    }

    @Override
    public AdminReconRunDTO reconcile(String triggerType, Long operatorId) {
        // 互斥锁：定时任务、后台手点、多实例之间同一时刻只允许一轮，抢不到直接抛给调用方
        BusinessException.throwUnless(
                redisUtil.setIfAbsent(RedisKeys.WALLET_RECON_LOCK, "1", LOCK_TTL),
                ResultCode.WALLET_RECONCILE_RUNNING);

        long startNanos = System.nanoTime();
        WalletReconRun run = new WalletReconRun();
        run.setBatchNo("RECON" + LocalDateTime.now().format(BATCH_NO_FMT));
        run.setTriggerType(triggerType);
        run.setStatus(WalletReconRun.STATUS_RUNNING);
        run.setCheckedUsers(0L);
        run.setDiffUsers(0);
        run.setDiffCount(0);
        run.setCostMs(0L);
        run.setOperatorId(operatorId);
        runMapper.insert(run);

        try {
            scan(run);
            run.setStatus(WalletReconRun.STATUS_DONE);
        } catch (Exception e) {
            // 中途炸：批次标 failed 并留原因，已写入的差异行保留（它们是真的），不把整轮差异回滚掉
            log.error("[对账] 批次 {} 异常", run.getBatchNo(), e);
            run.setStatus(WalletReconRun.STATUS_FAILED);
            run.setErrorMsg(truncate(e.getClass().getSimpleName() + ": " + e.getMessage(), 512));
        } finally {
            run.setCostMs((System.nanoTime() - startNanos) / 1_000_000L);
            runMapper.updateById(run);
            redisUtil.delete(RedisKeys.WALLET_RECON_LOCK);
        }
        log.info("[对账] 批次 {} 结束: status={}, 扫描={}, 差异用户={}, 差异条数={}, 耗时={}ms",
                run.getBatchNo(), run.getStatus(), run.getCheckedUsers(),
                run.getDiffUsers(), run.getDiffCount(), run.getCostMs());
        return toRunDTO(run);
    }

    /** 两遍流式扫描 + 差异落库。全程只读钱包与流水，只往对账两张表写。 */
    private void scan(WalletReconRun run) {
        Long runId = run.getId();
        // userId -> 累计（Σamount / Σrecharge / 上一笔 balance_after）
        Map<Long, Acc> agg = new HashMap<>();
        List<WalletReconDiff> diffs = new ArrayList<>();

        // 第一遍：流水按主键升序流式扫，就地累计并判快照链
        long lastTxId = 0L;
        while (true) {
            List<WalletTransaction> batch = transactionMapper.selectList(
                    Wrappers.<WalletTransaction>lambdaQuery()
                            .gt(WalletTransaction::getId, lastTxId)
                            .orderByAsc(WalletTransaction::getId)
                            .last("LIMIT " + SCAN_BATCH));
            if (batch.isEmpty()) {
                break;
            }
            for (WalletTransaction tx : batch) {
                long amount = tx.getAmount() == null ? 0L : tx.getAmount();
                long after = tx.getBalanceAfter() == null ? 0L : tx.getBalanceAfter();
                Acc acc = agg.computeIfAbsent(tx.getUserId(), k -> new Acc());
                // 快照链：本笔 balance_after 应等于上一笔快照 + 本笔 amount（首笔上一记 0）
                long expectedAfter = acc.lastAfter + amount;
                if (after != expectedAfter) {
                    diffs.add(newDiff(runId, tx.getUserId(), WalletReconDiff.TYPE_SNAPSHOT_BREAK,
                            expectedAfter, after, after - expectedAfter, tx.getId(),
                            "流水 #" + tx.getId() + " 快照断链：应为 " + expectedAfter + "，实为 " + after));
                }
                acc.lastAfter = after;
                acc.sum += amount;
                if (ImConstants.WALLET_TX_RECHARGE.equals(tx.getType())) {
                    acc.recharge += amount;
                }
                lastTxId = tx.getId();
            }
            if (batch.size() < SCAN_BATCH) {
                break;
            }
        }

        // 第二遍：钱包按 user_id 升序流式扫，与累计值对照
        Set<Long> walletSeen = new HashSet<>();
        long checked = 0L;
        long lastUserId = 0L;
        while (true) {
            List<UserWallet> batch = walletMapper.selectList(
                    Wrappers.<UserWallet>lambdaQuery()
                            .gt(UserWallet::getUserId, lastUserId)
                            .orderByAsc(UserWallet::getUserId)
                            .last("LIMIT " + SCAN_BATCH));
            if (batch.isEmpty()) {
                break;
            }
            for (UserWallet wallet : batch) {
                checked++;
                walletSeen.add(wallet.getUserId());
                Acc acc = agg.get(wallet.getUserId());
                long sum = acc == null ? 0L : acc.sum;
                long recharge = acc == null ? 0L : acc.recharge;
                long balance = wallet.getBalance() == null ? 0L : wallet.getBalance();
                long totalRecharged = wallet.getTotalRecharged() == null ? 0L : wallet.getTotalRecharged();

                if (balance != sum) {
                    diffs.add(newDiff(runId, wallet.getUserId(), WalletReconDiff.TYPE_BALANCE_MISMATCH,
                            sum, balance, balance - sum, null,
                            "余额 " + balance + " 与流水合计 " + sum + " 不符，差 " + (balance - sum)));
                }
                if (balance < 0) {
                    diffs.add(newDiff(runId, wallet.getUserId(), WalletReconDiff.TYPE_NEGATIVE_BALANCE,
                            0L, balance, balance, null,
                            "余额为负 " + balance + "（扣款条件 UPDATE 本该兜住）"));
                }
                if (totalRecharged != recharge) {
                    diffs.add(newDiff(runId, wallet.getUserId(), WalletReconDiff.TYPE_RECHARGE_MISMATCH,
                            recharge, totalRecharged, totalRecharged - recharge, null,
                            "累计充值 " + totalRecharged + " 与充值流水合计 " + recharge + " 不符"));
                }
                lastUserId = wallet.getUserId();
            }
            if (batch.size() < SCAN_BATCH) {
                break;
            }
        }

        // 有流水却没钱包行的孤儿用户：视作余额 0 与流水合计不符
        for (Map.Entry<Long, Acc> entry : agg.entrySet()) {
            if (!walletSeen.contains(entry.getKey())) {
                long sum = entry.getValue().sum;
                if (sum != 0L) {
                    diffs.add(newDiff(runId, entry.getKey(), WalletReconDiff.TYPE_BALANCE_MISMATCH,
                            sum, 0L, -sum, null,
                            "有流水合计 " + sum + " 但无钱包行（视作余额 0）"));
                }
            }
        }

        // 差异落库
        Set<Long> diffUsers = new HashSet<>();
        for (WalletReconDiff diff : diffs) {
            diffMapper.insert(diff);
            diffUsers.add(diff.getUserId());
        }
        run.setCheckedUsers(checked);
        run.setDiffUsers(diffUsers.size());
        run.setDiffCount(diffs.size());
    }

    private static WalletReconDiff newDiff(Long runId, Long userId, String type,
                                           long expected, long actual, long delta, Long refTxId, String remark) {
        WalletReconDiff diff = new WalletReconDiff();
        diff.setRunId(runId);
        diff.setUserId(userId);
        diff.setDiffType(type);
        diff.setExpectedValue(expected);
        diff.setActualValue(actual);
        diff.setDelta(delta);
        diff.setRefTxId(refTxId);
        diff.setStatus(WalletReconDiff.STATUS_PENDING);
        diff.setRemark(truncate(remark, REMARK_MAX));
        return diff;
    }

    /** 单个用户的流水累计载体：Σamount、Σrecharge、上一笔 balance_after（快照链游标） */
    private static final class Acc {
        private long sum;
        private long recharge;
        private long lastAfter;
    }

    /* ==================== 处置 ==================== */

    @Override
    @Transactional(rollbackFor = Exception.class)
    public AdminReconDiffDTO handleDiff(Long diffId, String action, String remark, Long adminId) {
        BusinessException.throwIf(diffId == null, ResultCode.BAD_REQUEST, "diffId 不能为空");
        WalletReconDiff diff = diffMapper.selectById(diffId);
        BusinessException.throwIf(diff == null, ResultCode.WALLET_RECON_DIFF_NOT_FOUND);
        String act = TextUtil.isBlank(action) ? "" : action.trim();

        String newStatus;
        Long fixTxId = null;
        String autoNote = null;
        switch (act) {
            case ACTION_CONFIRM -> newStatus = WalletReconDiff.STATUS_CONFIRMED;
            case ACTION_IGNORE -> newStatus = WalletReconDiff.STATUS_IGNORED;
            case ACTION_FIX -> {
                // 已修过的不能再修：重复补一条账本流水会把刚拉平的账又推歪
                BusinessException.throwIf(WalletReconDiff.STATUS_FIXED.equals(diff.getStatus()),
                        ResultCode.WALLET_RECON_DIFF_ACTION_INVALID);
                FixResult fixed = applyFix(diff);
                newStatus = WalletReconDiff.STATUS_FIXED;
                fixTxId = fixed.fixTxId();
                autoNote = fixed.note();
            }
            default -> throw new BusinessException(ResultCode.WALLET_RECON_DIFF_ACTION_INVALID,
                    "未知处置动作：" + act);
        }

        String finalRemark = pickRemark(remark, autoNote, diff.getRemark());
        diffMapper.update(null, Wrappers.<WalletReconDiff>lambdaUpdate()
                .set(WalletReconDiff::getStatus, newStatus)
                .set(WalletReconDiff::getOperatorId, adminId)
                .set(WalletReconDiff::getHandledTime, LocalDateTime.now())
                .set(fixTxId != null, WalletReconDiff::getFixTxId, fixTxId)
                .set(WalletReconDiff::getRemark, finalRemark)
                .set(WalletReconDiff::getUpdateTime, LocalDateTime.now())
                .eq(WalletReconDiff::getId, diffId));
        log.info("[对账处置] diffId={}, userId={}, type={}, action={}, 操作人={}",
                diffId, diff.getUserId(), diff.getDiffType(), act, adminId);
        return toDiffDTO(diffMapper.selectById(diffId), null, null);
    }

    /** fix 的产物：可能生成的调整流水 ID（计数修复为 null）+ 追加到备注的说明 */
    private record FixResult(Long fixTxId, String note) {
    }

    /**
     * 生成调整流水 / 拉平计数——两类可修差异各走各的、都<b>不动 balance</b>：
     *
     * <ul>
     *   <li><b>余额不符</b>：以「余额是用户实际能花的钱」为准，补一条 {@code type=adjust} 账本流水，
     *       金额 = 当前余额 − 当前流水合计，使 Σ流水 追平余额。<b>只记账本、不改余额</b>——对账不该替用户
     *       凭空增减可花的钱，它只把「账本少记/多记的那笔」补上，让 {@code balance == Σamount} 重新成立。
     *       金额在处置当下用实时余额与实时合计重算，不采信扫描时的旧快照，避免「扫完又动过账」修错。</li>
     *   <li><b>累计充值不符</b>：{@code total_recharged} 是运营口径的计数，不是钱。直接把它 UPDATE 成
     *       充值流水的实时合计即可，不产生账本流水（它本就不该有）。</li>
     * </ul>
     *
     * <p>快照断链与负余额不支持 fix：前者要改就得改写历史账本行（账本只增不改是铁律），后者要真调余额
     * 得走后台钱包页的 {@code adjust}（那是另一条带冻结校验、面向人的授权链）。这两类在这里只能确认/忽略。
     */
    private FixResult applyFix(WalletReconDiff diff) {
        String type = diff.getDiffType();
        if (WalletReconDiff.TYPE_BALANCE_MISMATCH.equals(type)) {
            long balance = nz(walletMapper.selectBalance(diff.getUserId()));
            long sum = sumTx(diff.getUserId());
            long amount = balance - sum;
            if (amount == 0L) {
                // 扫描后又被人调平了：无差可补，直接标 fixed，不插一条 0 额流水污染账本
                return new FixResult(null, "处置时余额已与流水合计一致（" + balance + "），无需补账");
            }
            WalletTransaction tx = new WalletTransaction();
            tx.setUserId(diff.getUserId());
            tx.setType(ImConstants.WALLET_TX_ADJUST);
            tx.setAmount(amount);
            tx.setBalanceAfter(balance);
            tx.setRefId(null);
            tx.setRemark(truncate("对账补差#" + diff.getId() + "：账本追平余额（余额 " + balance
                    + "，原流水合计 " + sum + "）", REMARK_MAX));
            transactionMapper.insert(tx);
            return new FixResult(tx.getId(),
                    "已补一条 type=adjust 流水 #" + tx.getId() + "（金额 " + amount + "，不改余额）使账本追平余额");
        }
        if (WalletReconDiff.TYPE_RECHARGE_MISMATCH.equals(type)) {
            long rechargeSum = sumRecharge(diff.getUserId());
            walletMapper.update(null, Wrappers.<UserWallet>lambdaUpdate()
                    .set(UserWallet::getTotalRecharged, rechargeSum)
                    .set(UserWallet::getUpdateTime, LocalDateTime.now())
                    .eq(UserWallet::getUserId, diff.getUserId()));
            return new FixResult(null, "已把累计充值拉平到充值流水合计 " + rechargeSum);
        }
        throw new BusinessException(ResultCode.WALLET_RECON_DIFF_ACTION_INVALID,
                "该差异类型（" + type + "）不支持生成调整流水，请确认/忽略；负余额请到钱包页用「调整余额」处理");
    }

    /** 实时 Σamount：处置当下重算，不采信扫描时的旧值 */
    private long sumTx(Long userId) {
        Map<String, Object> row = firstMap(transactionMapper.selectMaps(Wrappers.<WalletTransaction>query()
                .select("COALESCE(SUM(amount), 0) AS s")
                .eq("user_id", userId)));
        return asLong(row.get("s"));
    }

    /** 实时 Σ(type=recharge 的 amount) */
    private long sumRecharge(Long userId) {
        Map<String, Object> row = firstMap(transactionMapper.selectMaps(Wrappers.<WalletTransaction>query()
                .select("COALESCE(SUM(amount), 0) AS s")
                .eq("user_id", userId)
                .eq("type", ImConstants.WALLET_TX_RECHARGE)));
        return asLong(row.get("s"));
    }

    /* ==================== 查询 ==================== */

    @Override
    public PageResult<AdminReconRunDTO> pageRuns(long current, long size) {
        long page = Math.max(1, current);
        long limit = Math.min(Math.max(1, size), MAX_PAGE_SIZE);
        Page<WalletReconRun> result = runMapper.selectPage(new Page<>(page, limit),
                Wrappers.<WalletReconRun>lambdaQuery().orderByDesc(WalletReconRun::getId));
        List<WalletReconRun> rows = result.getRecords();
        if (rows.isEmpty()) {
            return PageResult.empty(page, limit);
        }
        List<AdminReconRunDTO> records = new ArrayList<>(rows.size());
        for (WalletReconRun run : rows) {
            records.add(toRunDTO(run));
        }
        return PageResult.of(records, result.getTotal(), result.getCurrent(), result.getSize());
    }

    @Override
    public PageResult<AdminReconDiffDTO> pageDiffs(AdminReconDiffQueryDTO query) {
        long page = Math.max(1, query.getCurrent());
        long limit = Math.min(Math.max(1, query.getSize()), MAX_PAGE_SIZE);
        LambdaQueryWrapper<WalletReconDiff> wrapper = Wrappers.<WalletReconDiff>lambdaQuery()
                .eq(!TextUtil.isBlank(query.getStatus()), WalletReconDiff::getStatus, trimTo(query.getStatus(), 16))
                .eq(!TextUtil.isBlank(query.getDiffType()), WalletReconDiff::getDiffType, trimTo(query.getDiffType(), 24))
                .eq(query.getRunId() != null, WalletReconDiff::getRunId, query.getRunId())
                .eq(query.getUserId() != null, WalletReconDiff::getUserId, query.getUserId())
                .orderByDesc(WalletReconDiff::getId);
        Page<WalletReconDiff> result = diffMapper.selectPage(new Page<>(page, limit), wrapper);
        List<WalletReconDiff> rows = result.getRecords();
        if (rows.isEmpty()) {
            return PageResult.empty(page, limit);
        }
        Map<Long, String> names = nicknamesOf(rows.stream().map(WalletReconDiff::getUserId).distinct().toList());
        Map<Long, String> batchNos = batchNosOf(rows.stream().map(WalletReconDiff::getRunId).distinct().toList());
        List<AdminReconDiffDTO> records = new ArrayList<>(rows.size());
        for (WalletReconDiff diff : rows) {
            records.add(toDiffDTO(diff, names.get(diff.getUserId()), batchNos.get(diff.getRunId())));
        }
        return PageResult.of(records, result.getTotal(), result.getCurrent(), result.getSize());
    }

    /* ==================== 装配与工具 ==================== */

    private AdminReconRunDTO toRunDTO(WalletReconRun run) {
        return AdminReconRunDTO.builder()
                .id(run.getId())
                .batchNo(run.getBatchNo())
                .triggerType(run.getTriggerType())
                .status(run.getStatus())
                .checkedUsers(run.getCheckedUsers())
                .diffUsers(run.getDiffUsers())
                .diffCount(run.getDiffCount())
                .costMs(run.getCostMs())
                .operatorId(run.getOperatorId())
                .errorMsg(run.getErrorMsg())
                .createTime(run.getCreateTime())
                .build();
    }

    private AdminReconDiffDTO toDiffDTO(WalletReconDiff diff, String userName, String batchNo) {
        return AdminReconDiffDTO.builder()
                .id(diff.getId())
                .runId(diff.getRunId())
                .batchNo(batchNo)
                .userId(diff.getUserId())
                .userName(userName)
                .diffType(diff.getDiffType())
                .diffTypeLabel(DIFF_LABELS.getOrDefault(diff.getDiffType(), diff.getDiffType()))
                .expectedValue(diff.getExpectedValue())
                .actualValue(diff.getActualValue())
                .delta(diff.getDelta())
                .refTxId(diff.getRefTxId())
                .status(diff.getStatus())
                .remark(diff.getRemark())
                .operatorId(diff.getOperatorId())
                .handledTime(diff.getHandledTime())
                .fixTxId(diff.getFixTxId())
                .createTime(diff.getCreateTime())
                .build();
    }

    private Map<Long, String> batchNosOf(Collection<Long> runIds) {
        List<Long> ids = runIds.stream().filter(java.util.Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) {
            return Map.of();
        }
        Map<Long, String> result = new HashMap<>(ids.size());
        for (WalletReconRun run : runMapper.selectByIds(ids)) {
            result.put(run.getId(), run.getBatchNo());
        }
        return result;
    }

    private Map<Long, String> nicknamesOf(Collection<Long> userIds) {
        List<Long> ids = userIds.stream().filter(java.util.Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) {
            return Map.of();
        }
        Map<Long, String> result = new HashMap<>(ids.size());
        for (User user : userMapper.selectByIds(ids)) {
            result.put(user.getId(), TextUtil.isBlank(user.getNickname()) ? user.getUsername() : user.getNickname());
        }
        return result;
    }

    /** 备注取值优先级：人工填写 > fix 自动说明 > 原扫描判据说明 */
    private static String pickRemark(String manual, String autoNote, String original) {
        if (!TextUtil.isBlank(manual)) {
            return truncate(manual.trim(), REMARK_MAX);
        }
        if (autoNote != null) {
            String base = original == null ? "" : original;
            return truncate(base + " | " + autoNote, REMARK_MAX);
        }
        return original;
    }

    private static Map<String, Object> firstMap(List<Map<String, Object>> rows) {
        return rows == null || rows.isEmpty() ? Map.of() : rows.get(0);
    }

    private static long asLong(Object value) {
        return value instanceof Number number ? number.longValue() : 0L;
    }

    private static long nz(Long value) {
        return value == null ? 0L : value;
    }

    private static String trimTo(String value, int max) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : truncate(trimmed, max);
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() > max ? value.substring(0, max) : value;
    }
}
