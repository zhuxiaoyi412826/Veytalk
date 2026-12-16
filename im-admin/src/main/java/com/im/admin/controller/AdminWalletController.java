package com.im.admin.controller;

import cn.dev33.satoken.annotation.SaCheckLogin;
import cn.dev33.satoken.annotation.SaCheckPermission;
import com.im.admin.audit.AdminOperation;
import com.im.admin.service.AdminWalletService;
import com.im.common.api.PageResult;
import com.im.common.api.Result;
import com.im.common.constant.ImConstants;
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
import com.im.common.util.SecurityUtil;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * 后台的钱包与礼物（四期第五批）。
 *
 * <p>三个页签一张屏：钱包台账（含调账）、送礼流水、礼物目录（含上下架）。
 * 权限单设 {@code system:wallet} 而不并进 {@code system:user:manage}——
 * 管一个人的「能不能登录」和管他的「余额是多少」是两种风险：前者错了可以恢复，
 * 后者错了是<b>凭空造出货币</b>。
 *
 * <p>唯一的写动作是 {@code adjust}，它没有「只改数字不记一笔」这条路：
 * 每次调用都在 im-user 内复用 {@code WalletService} 的 {@code credit}/{@code debit}
 * （条件 UPDATE + 同事务补 {@code balance_after} 流水），事由必填、操作人进备注。
 * 扣减不能把余额调成负数——那条不变量是账本可信赖的前提，为管理员开后门等于取消它。
 *
 * <p>送礼流水<b>一个写动作都没有</b>：那是账本，改一笔等于篡改他人之间的交易记录。
 * 礼物目录也只改上下架，不改价、不改名、不删行（历史流水冗余了礼物名与成交单价，
 * 改价会让「今天卖 100、明天卖 10」变成两个人各执一词）。
 *
 * <p>{@code im_user_wallet} 与 {@code im_wallet_transaction} 的索引情况决定了
 * 排序与单页上限都由服务端写死，前端传不动它——理由写在对应的 DTO 类注释里。
 */
@Tag(name = "16-管理后台", description = "资金管理：钱包台账、流水、调账/批量调账、冻结、异常标记、礼物目录与 CSV 导出")
@Slf4j
@RestController
@RequestMapping("/api/admin/wallet")
@RequiredArgsConstructor
@SaCheckLogin
@SaCheckPermission(ImConstants.PERM_SYSTEM_WALLET)
public class AdminWalletController {

    /** CSV 导出硬上限：防把全表拉进内存；撞上限时响应头告知前端截断，让用户加时间窗分批导 */
    private static final int EXPORT_MAX_ROWS = 50000;
    private static final DateTimeFormatter FILE_STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");
    private static final DateTimeFormatter ROW_STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final AdminWalletService adminWalletService;

    /** CSV 字段统一加双引号并把内嵌引号翻倍（RFC 4180）：ID 列全数文本化，防 Excel 把雪花捏成科学计数 */
    private static String csv(Object value) {
        if (value == null) {
            return "\"\"";
        }
        return '"' + String.valueOf(value).replace("\"", "\"\"") + '"';
    }

    private static String flagText(Integer status) {
        if (status == null) {
            return "";
        }
        return switch (status) {
            case 1 -> "疑似异常";
            case 2 -> "已核实";
            default -> "已撤销";
        };
    }

    @Operation(summary = "概览数字",
            description = "钱包开关（运行态）、开户数、全站累计充值/消费/余额、今日流水笔数与净额、"
                    + "其中后台调账几笔。那几个 SUM 是全表扫描（这张表除主键无索引），"
                    + "行数等于用户数所以可接受，后端无缓存也不轮询——手点刷新")
    @GetMapping("/overview")
    public Result<AdminWalletOverviewDTO> overview() {
        return Result.ok(adminWalletService.overview());
    }

    @Operation(summary = "钱包台账",
            description = "排序固定「余额高的在前」（同额按用户 ID 升序，避免翻页出现重复行）；"
                    + "keyword 同时匹配昵称与用户 ID 数字。响应绝不含支付凭证类字段")
    @GetMapping("/page")
    public Result<PageResult<AdminWalletDTO>> page(AdminWalletQueryDTO query) {
        return Result.ok(adminWalletService.page(query));
    }

    @Operation(summary = "单人钱包档案",
            description = "带最近 10 条流水。该用户从未开过钱包行时 data 为 null——"
                    + "读一个没充过值的号不该顺手往库里插一行，前端按「未开户」空态展示")
    @GetMapping("/{userId}")
    public Result<AdminWalletDTO> detail(@Parameter(description = "用户 ID") @PathVariable("userId") Long userId) {
        return Result.ok(adminWalletService.detail(userId));
    }

    @Operation(summary = "账本流水",
            description = "userId 留空即全站检索；按主键倒序（雪花 ID 即时间序）。"
                    + "全站口径单页上限比单人口径更严，因为那张表只有 idx_user_time 一条索引")
    @GetMapping("/tx/page")
    public Result<PageResult<AdminWalletTxDTO>> txPage(AdminWalletTxQueryDTO query) {
        return Result.ok(adminWalletService.pageTransactions(query));
    }

    @Operation(summary = "调整余额",
            description = "delta 为正入账、为负扣减、0 被拒；reason 必填并写进流水备注（含操作人）。"
                    + "不受 im.wallet.recharge-max 约束——那个上限管的是「用户能自己往口袋里塞多少」。"
                    + "账户被冻结时同样拒绝（风控优先，先解冻再调账）。返回调整后的最新档案，前端直接刷新那一行")
    @AdminOperation(module = "wallet", action = "调整余额", critical = true, targetExpr = "#userId")
    @PostMapping("/{userId}/adjust")
    public Result<AdminWalletDTO> adjust(@Parameter(description = "用户 ID") @PathVariable("userId") Long userId,
                                        @Parameter(description = "变动额：正数入账、负数扣减")
                                        @RequestParam("delta") Long delta,
                                        @Parameter(description = "调账事由，必填")
                                        @RequestParam(value = "reason", required = false) String reason) {
        return Result.ok(adminWalletService.adjust(userId, delta, reason, SecurityUtil.getUserId()), "余额已调整");
    }

    @Operation(summary = "礼物目录",
            description = "全量含已下架（后台要能看到并把它重新上架），按 sort 升序；"
                    + "送礼即消耗、无逆向退款通道，所以这里没有价格与库存的写入口")
    @GetMapping("/gifts")
    public Result<List<AdminGiftDTO>> gifts() {
        return Result.ok(adminWalletService.giftCatalog());
    }

    @Operation(summary = "礼物上架 / 下架",
            description = "只改状态：下架只是让用户的礼簿里看不见，历史送礼流水不受影响"
                    + "（那行冗余了礼物名与成交单价）。礼物 ID 不存在回 13003")
    @AdminOperation(module = "wallet", action = "礼物上下架", critical = true, targetExpr = "#giftId")
    @PostMapping("/gift/{giftId}/status")
    public Result<AdminGiftDTO> giftStatus(@Parameter(description = "礼物 ID") @PathVariable("giftId") Long giftId,
                                          @Parameter(description = "true 上架、false 下架")
                                          @RequestParam("onShelf") boolean onShelf) {
        AdminGiftDTO gift = adminWalletService.setGiftStatus(giftId, onShelf);
        return Result.ok(gift, onShelf ? "礼物已上架" : "礼物已下架");
    }

    @Operation(summary = "送礼流水",
            description = "只读账本（im_gift_record 在 im-live 手里，由本屏装配）。"
                    + "每行带双方昵称与房间标题；用户注销不影响该行出现，房间已清理则标题为 null。"
                    + "那张表只有 idx_room_time / idx_receiver_time，所以单页 50 且建议带时间窗")
    @GetMapping("/gift-record/page")
    public Result<PageResult<AdminGiftRecordDTO>> giftRecordPage(AdminGiftRecordQueryDTO query) {
        return Result.ok(adminWalletService.pageGiftRecords(query));
    }

    /* ==================== 资金运营台（V1.0.11） ==================== */

    @Operation(summary = "批量调整余额",
            description = "userIds 逗号分隔（前端粘名单即可），服务端去重、单批上限 200、delta 为 0 直拒。"
                    + "不整批回滚：每人一个独立事务，冻结/余额不够扣的人进失败明细不牵连其余，"
                    + "响应里的 failures 就是「到底哪几个人没动到」的答案")
    @AdminOperation(module = "wallet", action = "批量调整", critical = true, targetExpr = "#userIds")
    @PostMapping("/batch-adjust")
    public Result<AdminBatchAdjustResultDTO> batchAdjust(
            @Parameter(description = "用户 ID 名单，逗号分隔") @RequestParam("userIds") String userIds,
            @Parameter(description = "变动额：正数入账、负数扣减") @RequestParam("delta") Long delta,
            @Parameter(description = "事由，必填，每人那条流水备注都写它")
            @RequestParam(value = "reason", required = false) String reason) {
        List<Long> ids = new ArrayList<>();
        for (String part : userIds.split(",")) {
            String token = part.trim();
            if (token.isEmpty()) {
                continue;
            }
            try {
                ids.add(Long.parseLong(token));
            } catch (NumberFormatException e) {
                throw new com.im.common.exception.BusinessException(
                        com.im.common.api.ResultCode.BAD_REQUEST, "名单含非数字段：" + token);
            }
        }
        return Result.ok(adminWalletService.batchAdjust(ids, delta, reason, SecurityUtil.getUserId()));
    }

    @Operation(summary = "冻结 / 解冻钱包",
            description = "冻结拦的是用户侧全部金流（充值/送礼/转账/签到统一回 13015），"
                    + "后台 adjust 同受控——风控优先，解冻前谁都不能动账。没开过户的号冻结时会惰性建一行零余额"
                    + "（拦一个没钱包的号也是合法风控），解冻则要求行必须存在")
    @AdminOperation(module = "wallet", action = "冻结/解冻", critical = true, targetExpr = "#userId")
    @PostMapping("/{userId}/frozen")
    public Result<AdminWalletDTO> setFrozen(@Parameter(description = "用户 ID") @PathVariable("userId") Long userId,
                                            @Parameter(description = "true 冻结、false 解冻")
                                            @RequestParam("on") boolean on,
                                            @Parameter(description = "事由，必填，进审计")
                                            @RequestParam(value = "reason", required = false) String reason) {
        AdminWalletDTO wallet = adminWalletService.setFrozen(userId, on, reason, SecurityUtil.getUserId());
        return Result.ok(wallet, on ? "资金功能已冻结" : "资金功能已解冻");
    }

    @Operation(summary = "标记流水异常",
            description = "写附表 im_wallet_tx_flag，账本本体一个字不动（只增不改是铁律）。"
                    + "status：1 疑似异常、2 已核实、0 撤销标记（行保留不删，谁撤的也要能追问）；"
                    + "打标记必须带事由，流水 ID 不存在报错不建孤儿行")
    @AdminOperation(module = "wallet", action = "流水标记", critical = true, targetExpr = "#txId")
    @PostMapping("/tx/{txId}/flag")
    public Result<AdminWalletTxFlagDTO> txFlag(@Parameter(description = "流水 ID") @PathVariable("txId") Long txId,
                                               @Parameter(description = "0 撤销 / 1 疑似 / 2 已核实")
                                               @RequestParam("status") Integer status,
                                               @Parameter(description = "事由")
                                               @RequestParam(value = "reason", required = false) String reason) {
        return Result.ok(adminWalletService.markTransactionFlag(txId, status, reason, SecurityUtil.getUserId()));
    }

    @Operation(summary = "导出流水 CSV",
            description = "与 /tx/page 同一套筛选；UTF-8 BOM 开头防 Excel 双击乱码，雪花 ID 列强制文本化防捏成科学计数。"
                    + "硬上限 5 万行，撞上限时响应头 X-Export-Truncated: 1（前端提示加时间窗）。"
                    + "只读导出不加 @AdminOperation——审计只收写端点，口径见方案决策 7")
    @GetMapping("/tx/export")
    public void txExport(AdminWalletTxQueryDTO query, HttpServletResponse response) throws IOException {
        List<AdminWalletTxDTO> rows = adminWalletService.listTransactionsForExport(query, EXPORT_MAX_ROWS);
        response.setCharacterEncoding("UTF-8");
        response.setContentType("text/csv;charset=UTF-8");
        response.setHeader("Content-Disposition",
                "attachment; filename=\"wallet-tx-" + LocalDateTime.now().format(FILE_STAMP) + ".csv\"");
        response.setHeader("X-Export-Truncated", rows.size() >= EXPORT_MAX_ROWS ? "1" : "0");
        try (OutputStream out = response.getOutputStream()) {
            // BOM 必须是写进去的第一个字节，Excel 双击才认 UTF-8
            out.write(new byte[]{(byte) 0xEF, (byte) 0xBB, (byte) 0xBF});
            StringBuilder sb = new StringBuilder(64 << 10);
            sb.append("流水ID,用户ID,昵称,类型,变动额,交易后余额,关联ID,备注,异常标记,标记事由,时间\r\n");
            for (AdminWalletTxDTO tx : rows) {
                sb.append(csv(tx.getTxId())).append(',')
                        .append(csv(tx.getUserId())).append(',')
                        .append(csv(tx.getNickname())).append(',')
                        .append(csv(tx.getType())).append(',')
                        .append(tx.getAmount() == null ? "" : tx.getAmount()).append(',')
                        .append(tx.getBalanceAfter() == null ? "" : tx.getBalanceAfter()).append(',')
                        .append(csv(tx.getRefId())).append(',')
                        .append(csv(tx.getRemark())).append(',')
                        .append(csv(flagText(tx.getFlagStatus()))).append(',')
                        .append(csv(tx.getFlagReason())).append(',')
                        .append(csv(tx.getCreateTime() == null ? ""
                                : tx.getCreateTime().format(ROW_STAMP))).append("\r\n");
            }
            out.write(sb.toString().getBytes(StandardCharsets.UTF_8));
            out.flush();
        }
        log.info("[后台钱包管理] 流水导出: rows={}, truncated={}, userId={}",
                rows.size(), rows.size() >= EXPORT_MAX_ROWS, SecurityUtil.getUserIdOrNull());
    }

    /* ==================== AI 积分与充值套餐（V1.0.14） ==================== */

    @Operation(summary = "AI 积分使用（按人聚合）",
            description = "V1.0.14：按人聚合 type∈{ai_text,ai_voice,ai_video} 的扣分流水，总扣分倒序。"
                    + "startTime/endTime 按 yyyy-MM-ddTHH:mm:ss 收敛（不传即全历史）；"
                    + "voiceMinutes/videoMinutes 按当前单价折算为近似值，balance/rechargeTotal 反映此刻钱包")
    @GetMapping("/ai")
    public Result<PageResult<AdminAiWalletUsageDTO>> aiPage(
            @Parameter(description = "起始时间 yyyy-MM-ddTHH:mm:ss，可空")
            @RequestParam(value = "startTime", required = false)
            @DateTimeFormat(pattern = "yyyy-MM-dd'T'HH:mm:ss") LocalDateTime startTime,
            @Parameter(description = "结束时间 yyyy-MM-ddTHH:mm:ss，可空")
            @RequestParam(value = "endTime", required = false)
            @DateTimeFormat(pattern = "yyyy-MM-dd'T'HH:mm:ss") LocalDateTime endTime,
            @RequestParam(value = "current", defaultValue = "1") long current,
            @RequestParam(value = "size", defaultValue = "20") long size) {
        return Result.ok(adminWalletService.aiUsagePage(startTime, endTime, current, size));
    }

    @Operation(summary = "AI 积分使用概览",
            description = "V1.0.14：全站 AI 总扣分/今日/三类扣分/流水条数/扣费人数，与全站充值盘子、余额合计")
    @GetMapping("/ai/overview")
    public Result<AdminAiWalletOverviewDTO> aiOverview() {
        return Result.ok(adminWalletService.aiOverview());
    }

    @Operation(summary = "充值套餐列表",
            description = "V1.0.14：后台口径含已下架，按 sort 升序；前台只看到上架的走 /api/wallet/packages")
    @GetMapping("/package")
    public Result<List<AdminRechargePackageDTO>> packageList() {
        return Result.ok(adminWalletService.listPackages());
    }

    @Operation(summary = "新增 / 修改充值套餐",
            description = "V1.0.14：id 为空新增（雪花），否则更新。name/points 必填、price/bonus 非负；"
                    + "price 单位分仅展示与模拟支付，实际入账 = points + bonus；status 为空默认上架")
    @AdminOperation(module = "wallet", action = "保存充值套餐", critical = true, targetExpr = "#pkg?.id")
    @PostMapping("/package")
    public Result<AdminRechargePackageDTO> packageSave(@RequestBody AdminRechargePackageDTO pkg) {
        return Result.ok(adminWalletService.savePackage(pkg), "套餐已保存");
    }

    @Operation(summary = "套餐上架 / 下架",
            description = "V1.0.14：只改 status，不删行。下架仅前台隐藏，历史充值流水（refId=packageId）不受影响")
    @AdminOperation(module = "wallet", action = "套餐上下架", critical = true, targetExpr = "#packageId")
    @PostMapping("/package/{packageId}/status")
    public Result<AdminRechargePackageDTO> packageStatus(
            @Parameter(description = "套餐 ID") @PathVariable("packageId") Long packageId,
            @Parameter(description = "true 上架、false 下架") @RequestParam("onShelf") boolean onShelf) {
        AdminRechargePackageDTO pkg = adminWalletService.setPackageStatus(packageId, onShelf);
        return Result.ok(pkg, onShelf ? "套餐已上架" : "套餐已下架");
    }

    /* ==================== 钱包内部自洽对账（V1.0.23，复用 system:wallet，不新增权限点） ==================== */

    @Operation(summary = "立即对账",
            description = "V1.0.23：手动跑一轮「流水↔余额」内部自洽对账（余额自洽/快照链/累计充值/负余额四条不变量）。"
                    + "不受 wallet.reconcile-enabled 开关限制；全程只读钱包与流水、只往对账表写 pending 差异，绝不改余额。"
                    + "已有一轮在跑（定时任务/别的实例）时抢不到互斥锁，回 13030")
    @AdminOperation(module = "wallet", action = "立即对账", critical = false)
    @PostMapping("/reconcile/run")
    public Result<AdminReconRunDTO> reconcileRun() {
        return Result.ok(adminWalletService.reconcileNow(SecurityUtil.getUserId()), "对账已完成");
    }

    @Operation(summary = "对账批次历史",
            description = "V1.0.23：按 id 倒序（最新一轮在前），每行含触发方式、状态、扫描人数、差异数、耗时")
    @GetMapping("/reconcile/runs")
    public Result<PageResult<AdminReconRunDTO>> reconcileRuns(
            @RequestParam(value = "current", defaultValue = "1") long current,
            @RequestParam(value = "size", defaultValue = "20") long size) {
        return Result.ok(adminWalletService.pageReconRuns(current, size));
    }

    @Operation(summary = "对账差错队列",
            description = "V1.0.23：按 id 倒序（最新发现的在前），可按处置状态/差异类型/批次/用户过滤。"
                    + "每行带昵称、批次号、应有值/实际值/差值与人话类型标签")
    @GetMapping("/reconcile/diffs")
    public Result<PageResult<AdminReconDiffDTO>> reconcileDiffs(AdminReconDiffQueryDTO query) {
        return Result.ok(adminWalletService.pageReconDiffs(query));
    }

    @Operation(summary = "处置对账差异",
            description = "V1.0.23：action=confirm 标记已核实 / ignore 判为噪声 / fix 生成调整流水。"
                    + "fix 只对「余额不符」（补一条不改余额的 type=adjust 流水使账本追平余额）与"
                    + "「累计充值不符」（把 total_recharged 拉平到流水口径）开放；快照断链与负余额只能 confirm/ignore（回 13032）。"
                    + "原账本行一个字不动，处置动作本身也是一笔可追溯的流水")
    @AdminOperation(module = "wallet", action = "对账差异处置", critical = true, targetExpr = "#diffId")
    @PostMapping("/reconcile/diff/{diffId}/handle")
    public Result<AdminReconDiffDTO> reconcileHandle(
            @Parameter(description = "差异 ID") @PathVariable("diffId") Long diffId,
            @Parameter(description = "confirm / ignore / fix") @RequestParam("action") String action,
            @Parameter(description = "人工结论，可空（空则保留自动判据说明）")
            @RequestParam(value = "remark", required = false) String remark) {
        return Result.ok(adminWalletService.handleReconDiff(diffId, action, remark, SecurityUtil.getUserId()), "已处置");
    }
}
