package com.im.common.spi;

import com.im.common.api.PageResult;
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

import java.time.LocalDateTime;
import java.util.List;

/**
 * 后台钱包与礼物目录契约，由 im-user 实现（{@code WalletAdminSpiImpl}）。
 *
 * <h2>为什么钱要单独设一个点，而不并进 {@code system:user:manage}</h2>
 *
 * <p>管一个人的「能不能登录」和管他的「余额是多少」是两种风险：前者错了可以恢复，
 * 后者错了是<b>凭空造出货币</b>。所以 {@code adjust} 是本批唯一带钱的写方法，
 * 挂在 {@code ImConstants.PERM_SYSTEM_WALLET} 上，且每次调用都由实现方落一条
 * {@code type=adjust} 的账本流水——<b>后台调账没有「只改数字不记一笔」这条路</b>，
 * 想抹掉痕迹只能删库，而删库是另一个更严重的罪名。
 *
 * <h2>调账走的是用户侧同一套代码</h2>
 *
 * <p>入账与扣款都复用 {@code WalletService} 的 {@code credit} / {@code debit}，
 * 也就是<b>条件 UPDATE + 同事务补流水</b>那一段：余额恒为非负（{@code balance >= 扣款额}），
 * {@code balance_after} 是同事务回读的快照。后台不另开一条「直接写 balance」的捷径，
 * 否则账本与余额就会有两套口径，对账时谁也说服不了谁。
 *
 * <h2>充值上限那条配置项管不到这里</h2>
 *
 * <p>{@code im.wallet.recharge-max} 只约束用户自助充值（{@code recharge()} 里校验）。
 * 本契约的 {@code adjust} 刻意<b>不受</b>那个上限约束——它约束的是「用户能自己往口袋里塞多少」，
 * 而管理员调账是另一条授权链，把上限套上去只会逼管理员把一笔大额调成十几笔小额、
 * 反而把账本搞花。要夹住它靠的是权限点本身与 {@code remark} 必填。
 *
 * <h2>概览那几个 SUM 是全表扫描</h2>
 *
 * <p>{@code im_user_wallet} 只有主键，没有余额索引，{@code overview()} 里的
 * {@code SUM(balance)} / {@code SUM(total_recharged)} / {@code SUM(total_consumed)}
 * 必然扫全表。可接受的理由是行数等于用户数且列都是定长 BIGINT，与
 * {@code AdminMetricsSpi} 那几个计数同量级；<b>不缓存</b>，因为后台一进这一屏就想看当下的数，
 * 缓存反而会让「刚调完账概览没变」变成一条假故障。真要优化是加覆盖索引，属于未来 DDL。
 *
 * <p>{@code giftCatalog()} 返回<b>含已下架</b>的全量目录：下架只是让用户的礼簿里看不见，
 * 后台要能看到并把它重新上架；历史送礼流水冗余了礼物名与成交单价，下架与改价都不会影响历史展示。
 *
 * <h2>资金运营台三件事（V1.0.11，全部复用 {@code system:wallet}，不新增权限点）</h2>
 *
 * <p><b>冻结</b>是用户侧金流的总闸：实现方在 credit/debit/recharge 入口统一拦（抛 13015），
 * 后台 {@code adjust} 走同一路径<b>同样受控</b>——风控优先，解冻前谁都不能动账，
 * 免得「冻结」只拦半边变成假闸门。<b>异常标记</b>写的是附表 {@code im_wallet_tx_flag}，
 * 账本本体一个字不动；<b>批量调整</b>是单笔 adjust 的循环而非新发一条捷径——
 * 每人各落一条 {@code type=adjust} 流水，失败行收集进结果不整批回滚（补偿事务语义，
 * 详见方法注释）。
 */
public interface AdminWalletSpi {

    /**
     * 顶部概览：钱包开关、开户数、三项累计、今日流水与今日调账笔数。
     *
     * <p>{@code walletEnabled} 取的是运行态 {@code ImProperties.wallet.enabled}，
     * 也就是「系统配置」那一屏改完生效后的值，而不是配置文件里的初值——
     * 后台看到关着就真的关着。
     */
    AdminWalletOverviewDTO overview();

    /**
     * 钱包台账翻页。
     *
     * <p>排序固定 {@code balance DESC, user_id ASC}：这一屏第一眼看的是「谁口袋里钱最多」，
     * 那既是运营关心的重点，也是异常调账最可能的落点。{@code user_id} 兜底是因为
     * 余额相同的人很多，排序键不唯一会让翻页出现重复行或漏行。
     */
    PageResult<AdminWalletDTO> pageWallets(AdminWalletQueryDTO query);

    /**
     * 单个用户的钱包档案，带最近若干条流水。
     *
     * @return 该用户从未有过钱包行时返回 {@code null}（不惰性建行——后台读一个没充过值的号
     *         不应该顺手往库里插一行）
     */
    AdminWalletDTO detail(Long userId);

    /**
     * 账本流水翻页，全站口径（{@code query.userId} 为空时跨用户检索）。
     *
     * <p>倒序按主键（雪花 ID 随时间递增）而不是 {@code create_time}：后者只在
     * {@code idx_user_time} 的第二列，跨用户排序用不上，走主键倒扫能边扫边停。
     */
    PageResult<AdminWalletTxDTO> pageTransactions(AdminWalletTxQueryDTO query);

    /**
     * 后台调整余额：{@code delta} 为正入账、为负扣减，为 0 直接被拒。
     *
     * <p>扣减时余额不足会抛 {@code WALLET_BALANCE_NOT_ENOUGH}——后台<b>不能</b>把余额调成负数，
     * 那条不变量是整个账本可信赖的前提，为管理员开后门等于取消它。
     *
     * @param delta   有符号变动额
     * @param remark  事由，实现方夹为必填并截断到列宽
     * @param adminId 操作人用户 ID，写进流水备注，供事后追责
     * @return 调整后的最新档案（含变动后的余额与刚写入的那条流水）
     */
    AdminWalletDTO adjust(Long userId, long delta, String remark, Long adminId);

    /** 礼物目录全量（含已下架），按 {@code sort} 升序、{@code id} 升序 */
    List<AdminGiftDTO> giftCatalog();

    /**
     * 礼物上架 / 下架。
     *
     * <p>只改 {@code status}，不改价格、不改名、不删行：改价会让「今天卖 100、明天卖 10」
     * 这种问题变成两个人各执一词，而删除会让历史送礼流水的 {@code gift_id} 指向一个空位。
     *
     * @return 改动后的礼物行；{@code giftId} 不存在时返回 {@code null}
     */
    AdminGiftDTO setGiftStatus(Long giftId, boolean onShelf);

    /**
     * 批量调整余额（V1.0.11）：{@code userIds} 去重后逐个走单笔 {@link #adjust} 同一段代码，
     * 每人各落一条 {@code type=adjust} 流水。
     *
     * <p><b>不整批回滚</b>：每人一个独立事务，某人不成功（不存在/被冻结/余额不够扣）
     * 不牵连其余——批中途炸全回退会让操作人摸不清到底哪几步生效了，而失败明细里
     * 每人都有原因。成败全量进 {@code AdminBatchAdjustResultDTO}，调用方把整个名单落审计。
     *
     * @param userIds 目标用户 ID（实现方去重并夹单批上限）
     * @param delta   有符号变动额，为 0 直接拒
     * @param remark  事由，必填（与单笔 adjust 同口径）
     * @param adminId 操作人，写进每条流水备注
     */
    AdminBatchAdjustResultDTO batchAdjust(List<Long> userIds, long delta, String remark, Long adminId);

    /**
     * 冻结 / 解冻钱包（V1.0.11）：写 {@code im_user_wallet.frozen}，事由进审计不进表。
     *
     * <p>无钱包行的用户会惰性建一行零余额再冻（冻一个没开过户的号也是合法的风控动作）。
     *
     * @return 改动后的钱包档案（含新 frozen 值）
     */
    AdminWalletDTO setFrozen(Long userId, boolean frozen, String reason, Long adminId);

    /**
     * 标记流水异常（V1.0.11）：写附表 {@code im_wallet_tx_flag}，<b>不动账本本体</b>。
     *
     * <p>同一笔流水重复标记走 UPDATE（uk_tx_id 兜一行一笔）；status 取 0 即撤销标记。
     * 流水不存在时抛异常——标记是指纹对不上就不能落笔，静默建孤儿标记只会污染流水页。
     */
    AdminWalletTxFlagDTO markTransactionFlag(Long txId, int status, String reason, Long adminId);

    /**
     * 导出口径的流水全量（V1.0.11）：复用 {@code pageTransactions} 的同一套筛选，
     * 硬上限由调用方夹（防把全表拉进内存），昵称批量补齐与列表页同源。
     */
    List<AdminWalletTxDTO> listTransactionsForExport(AdminWalletTxQueryDTO query, int limit);

    /**
     * AI 积分使用（V1.0.14）：按人聚合 {@code type∈{ai_text,ai_voice,ai_video}} 的扣分流水，
     * 总扣分倒序。时间区间可空（不过滤）；昵称/余额/累计充值由实现方装配。
     */
    PageResult<AdminAiWalletUsageDTO> aiUsagePage(LocalDateTime startTime, LocalDateTime endTime, long current, long size);

    /** AI 积分使用顶部概览（V1.0.14）：全站 AI 总扣分/今日/分类与充值盘子。 */
    AdminAiWalletOverviewDTO aiOverview();

    /**
     * 充值套餐列表（V1.0.14）。
     *
     * @param includeOffline true 含已下架（后台管理用），false 仅上架（前台用，按 sort 升序）
     */
    List<AdminRechargePackageDTO> listPackages(boolean includeOffline);

    /**
     * 新增或修改套餐（V1.0.14）：{@code pkg.id} 为空新增（雪花），否则更新。
     * 实现方校验 name/points 必填、price/bonus 非负；status 为空默认上架。
     */
    AdminRechargePackageDTO savePackage(AdminRechargePackageDTO pkg);

    /**
     * 套餐上架 / 下架（V1.0.14）：只改 {@code status}，不删行——下架仅前台隐藏，
     * 历史充值流水（refId=packageId）不受影响。{@code packageId} 不存在时返回 {@code null}。
     */
    AdminRechargePackageDTO setPackageStatus(Long packageId, boolean onShelf);

    /* ==================== 钱包内部自洽对账（V1.0.23，复用 system:wallet，不新增权限点） ==================== */

    /**
     * 手动跑一轮「流水↔余额」内部自洽对账（不受 {@code wallet.reconcile-enabled} 开关限制，
     * 便于后台随时核对）。全程只读钱包与流水、只往对账两张表写，<b>绝不改 balance</b>。
     *
     * <p>并发保护：同一时刻只允许一轮在跑（实现方抢 Redis 锁 {@code im:wallet:recon:lock}），
     * 抢不到抛 {@code WALLET_RECONCILE_RUNNING}，避免两轮同时写差异表。
     *
     * @param adminId 操作人用户 ID，落进批次 {@code operator_id}
     * @return 本轮批次汇总（含查了多少人、发现多少差异）
     */
    AdminReconRunDTO reconcileNow(Long adminId);

    /** 对账批次历史翻页，按 {@code id DESC}（最新一轮在前）。 */
    PageResult<AdminReconRunDTO> pageReconRuns(long current, long size);

    /** 差错队列翻页，按 {@code id DESC}（最新发现的在前），过滤项见 {@link AdminReconDiffQueryDTO}。 */
    PageResult<AdminReconDiffDTO> pageReconDiffs(AdminReconDiffQueryDTO query);

    /**
     * 处置一条差异（后台人工，不改钱的三条路）。
     *
     * <p>{@code action} 取值：{@code confirm}（标记已核实）/{@code ignore}（判为噪声）/
     * {@code fix}（生成调整流水）。
     *
     * <p>{@code fix} 是这里唯一碰余额的动作，但走的仍是 {@link #adjust} 那段「条件 UPDATE +
     * 同事务补一条 {@code type=adjust} 流水」的既有代码——把余额拉平到流水推算的应有值，
     * 回填 {@code fix_tx_id}、状态置 {@code fixed}。<b>原账本行一个字不动</b>，处置动作本身也是一笔可追溯的流水。
     *
     * @param diffId  差异 ID
     * @param action  confirm / ignore / fix
     * @param remark  人工结论，非空则覆写 {@code remark}；空则保留自动判据说明
     * @param adminId 操作人，写进流水备注与差异 {@code operator_id}
     * @return 处置后的差异行
     */
    AdminReconDiffDTO handleReconDiff(Long diffId, String action, String remark, Long adminId);
}
