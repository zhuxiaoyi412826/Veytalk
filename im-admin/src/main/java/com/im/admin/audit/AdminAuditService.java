package com.im.admin.audit;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.im.admin.audit.dto.AuditQuery;
import com.im.admin.audit.dto.AuditVO;
import com.im.admin.audit.dto.AuditVerifyVO;
import com.im.admin.entity.AdminOperationLog;
import com.im.admin.mapper.AdminOperationLogMapper;
import com.im.common.api.PageResult;
import com.im.common.api.ResultCode;
import com.im.common.exception.BusinessException;
import com.im.common.util.TextUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.HexFormat;
import java.util.List;

/**
 * 管理员操作审计的写链与验链（V1.0.12）。
 *
 * <p><b>为什么 record 用 REQUIRES_NEW</b>：审计必须比业务更顽强——业务事务回滚不能把
 * 「谁试过、失败了」一并带走（失败痕迹正是排障与追责的线索），审计写失败也不该把
 * 已成功的业务反滚掉。独立事务让两者各走各的；注解里的 {@code critical} 才是在
 * 应用层重新把它们绑在一起的开关（fail-closed 见 {@link AdminOperationAspect}）。
 *
 * <p><b>链序的串行化</b>：取上一行 row_hash 与插入必须原子，否则并发写会交错断链。
 * 这里用单例锁把写链串行——后台写频率是个位数每秒，代价可接受；
 * ★ 该方案默认单实例部署，若将来多实例需换成 DB 层咨询锁，注释留在这里警示后人。
 *
 * <p>本类是审计表唯一的写入口（record）与读入口（page/detail/verify）——
 * 全类没有任何更新/删除方法，「审计能被谁改」在代码层就是「不能」。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AdminAuditService {

    /** 链首 prev_hash：64 个 0（创世值，前后端与脚本注释口径一致，勿改） */
    static final String GENESIS_HASH = "0".repeat(64);

    /** 字段连接符取不可见分隔（ASCII 1）：直接拼串会让边界移位撞哈希，必须有分隔 */
    private static final String SEP = "\u0001";

    /** 单次验链最多重算的行数：链只能从头算，超限只验前缀并在结果里明说，不假装全验过 */
    private static final int VERIFY_MAX_ROWS = 20000;

    private final AdminOperationLogMapper auditMapper;
    private final DataSource dataSource;

    /** 仿 SchemaMigrationService：不自建 JdbcTemplate Bean，惰性包装现有 DataSource */
    private volatile JdbcTemplate jdbc;

    private JdbcTemplate jdbc() {
        JdbcTemplate it = jdbc;
        if (it == null) {
            synchronized (this) {
                if (jdbc == null) {
                    jdbc = new JdbcTemplate(dataSource);
                }
                it = jdbc;
            }
        }
        return it;
    }

    /** 写链串行锁（见类注释）；锁住「读链尾 + 计算 + 插入」整段 */
    private final Object chainLock = new Object();

    /**
     * 落一行审计并续上哈希链。独立事务（REQUIRES_NEW）：业务回滚带不走本行。
     *
     * <p>调用方（切面）已把除 seq/prevHash/rowHash 外的字段填好；createTime
     * 为空时在这里补——它参与哈希，必须在插入前定死，不能留给库默认值。
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void record(AdminOperationLog row) {
        synchronized (chainLock) {
            if (row.getCreateTime() == null) {
                row.setCreateTime(LocalDateTime.now());
            }
            AdminOperationLog last = auditMapper.selectOne(new LambdaQueryWrapper<AdminOperationLog>()
                    .select(AdminOperationLog::getRowHash)
                    .orderByDesc(AdminOperationLog::getSeq)
                    .last("LIMIT 1"));
            row.setPrevHash(last == null || last.getRowHash() == null ? GENESIS_HASH : last.getRowHash());
            row.setRowHash(chainHash(row));
            auditMapper.insert(row);
        }
    }

    /**
     * 重算一行的链哈希。参与字段与口径必须和 V1.0.12 表注释、verify() 三方一致，
     * 任何一方单方面改动都会把整条历史链判成被篡改。
     */
    static String chainHash(AdminOperationLog r) {
        String joined = String.join(SEP,
                nullToEmpty(r.getPrevHash()),
                nullToEmpty(r.getModule()),
                nullToEmpty(r.getAction()),
                r.getAdminId() == null ? "" : String.valueOf(r.getAdminId()),
                nullToEmpty(r.getTarget()),
                nullToEmpty(r.getParams()),
                r.getResult() == null ? "" : String.valueOf(r.getResult()),
                String.valueOf(toEpochSecond(r.getCreateTime())));
        return sha256Hex(joined);
    }

    static long toEpochSecond(LocalDateTime time) {
        return time == null ? 0L : time.atZone(ZoneId.systemDefault()).toEpochSecond();
    }

    static String sha256Hex(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            // JDK 不可能缺 SHA-256；真缺了也不能静默给个假哈希——那等于亲手断链
            throw new IllegalStateException("SHA-256 不可用，无法为审计行计算链哈希", e);
        }
    }

    static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    /**
     * 审计翻页：条件全部可选叠加 AND，按链序号倒序（最新在前）。
     *
     * <p>排序不用 create_time：同秒内的多行靠它分不出先后，而 seq 严格递增，
         * 翻页不会出现重复行——这张表的「时间序」定义就是插入序。
     */
    public PageResult<AuditVO> page(AuditQuery query) {
        LambdaQueryWrapper<AdminOperationLog> wrapper = new LambdaQueryWrapper<>();
        if (query.getAdminId() != null) {
            wrapper.eq(AdminOperationLog::getAdminId, query.getAdminId());
        }
        if (!TextUtil.isBlank(query.getModule())) {
            wrapper.eq(AdminOperationLog::getModule, query.getModule().trim());
        }
        if (!TextUtil.isBlank(query.getAction())) {
            wrapper.eq(AdminOperationLog::getAction, query.getAction().trim());
        }
        if (query.getResult() != null) {
            wrapper.eq(AdminOperationLog::getResult, query.getResult());
        }
        if (query.getStartTime() != null) {
            wrapper.ge(AdminOperationLog::getCreateTime, query.getStartTime());
        }
        if (query.getEndTime() != null) {
            wrapper.le(AdminOperationLog::getCreateTime, query.getEndTime());
        }
        String keyword = TextUtil.isBlank(query.getKeyword()) ? null : query.getKeyword().trim();
        if (keyword != null) {
            wrapper.and(w -> w.like(AdminOperationLog::getAdminName, keyword)
                    .or().like(AdminOperationLog::getTarget, keyword)
                    .or().like(AdminOperationLog::getUri, keyword));
        }
        wrapper.orderByDesc(AdminOperationLog::getSeq);
        Page<AdminOperationLog> page = auditMapper.selectPage(query.toPage(), wrapper);
        List<AuditVO> rows = page.getRecords().stream().map(this::toVO).toList();
        return PageResult.of(rows, page.getTotal(), page.getCurrent(), page.getSize());
    }

    public AuditVO detail(Long id) {
        BusinessException.throwIf(id == null, ResultCode.BAD_REQUEST, "审计行 ID 必填");
        AdminOperationLog row = auditMapper.selectById(id);
        if (row == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "审计记录不存在");
        }
        return toVO(row);
    }

    /**
     * 按 seq 升序重算整条链，报告首个异常。
     *
     * <p>两类异常分开报：CHAIN_BREAK（prev_hash 衔接不上，典型是有人在链中间插行/删行）
     * 与 HASH_MISMATCH（衔接正常但行内容与哈希对不上，典型是改了 params/result）。
     * 只报首个：一处被改后续必然全断，报全部只会把篡改范围指给攻击者。
     */
    public AuditVerifyVO verify() {
        long total = auditMapper.selectCount(null);
        List<AdminOperationLog> rows = auditMapper.selectList(
                new LambdaQueryWrapper<AdminOperationLog>()
                        .select(AdminOperationLog::getSeq, AdminOperationLog::getPrevHash,
                                AdminOperationLog::getRowHash, AdminOperationLog::getModule,
                                AdminOperationLog::getAction, AdminOperationLog::getAdminId,
                                AdminOperationLog::getTarget, AdminOperationLog::getParams,
                                AdminOperationLog::getResult, AdminOperationLog::getCreateTime)
                        .orderByAsc(AdminOperationLog::getSeq)
                        .last("LIMIT " + VERIFY_MAX_ROWS));
        String prev = GENESIS_HASH;
        for (AdminOperationLog row : rows) {
            if (!prev.equals(nullToEmpty(row.getPrevHash()))) {
                return verifyBroken(total, rows.size(), row.getSeq(), "CHAIN_BREAK",
                        "链在 seq=" + row.getSeq() + " 处衔接不上：该位置之前有行被删除、插入或重排");
            }
            if (!chainHash(row).equals(nullToEmpty(row.getRowHash()))) {
                return verifyBroken(total, rows.size(), row.getSeq(), "HASH_MISMATCH",
                        "seq=" + row.getSeq() + " 的行内容与哈希对不上：该行被篡改");
            }
            prev = nullToEmpty(row.getRowHash());
        }
        if (rows.size() < total) {
            return AuditVerifyVO.builder().ok(false).total(total).checked(rows.size())
                    .brokenType("TRUNCATED")
                    .message("已验前 " + rows.size() + "/" + total + " 行均一致，超出单次上限未全验").build();
        }
        return AuditVerifyVO.builder().ok(true).total(total).checked(rows.size())
                .message("共 " + total + " 行，哈希链完整可信").build();
    }

    /**
     * 取管理员展示名（冗余进 admin_name，账号后续注销也能追责）。
     * 查询失败不阻断审计写入，退化为 user:{id}——宁可名字粗也要留下行。
     */
    public String lookupAdminName(Long adminId) {
        try {
            String name = jdbc().queryForObject(
                    "SELECT IFNULL(nickname, username) FROM im_user WHERE id = ?", String.class, adminId);
            return name != null ? name : "user:" + adminId;
        } catch (Exception e) {
            return "user:" + adminId;
        }
    }

    private AuditVerifyVO verifyBroken(long total, long checked, Long seq, String type, String msg) {
        log.warn("[操作审计] 验链失败 type={} seq={} {}", type, seq, msg);
        return AuditVerifyVO.builder().ok(false).total(total).checked(checked)
                .brokenSeq(seq).brokenType(type).message(msg).build();
    }

    private AuditVO toVO(AdminOperationLog row) {
        return AuditVO.builder()
                .id(row.getId()).seq(row.getSeq())
                .adminId(row.getAdminId()).adminName(row.getAdminName())
                .module(row.getModule()).action(row.getAction()).target(row.getTarget())
                .method(row.getMethod()).uri(row.getUri()).params(row.getParams())
                .result(row.getResult()).errorMsg(row.getErrorMsg()).costMs(row.getCostMs())
                .clientIp(row.getClientIp()).userAgent(row.getUserAgent())
                .critical(row.getCritical())
                .prevHash(row.getPrevHash()).rowHash(row.getRowHash())
                .createTime(row.getCreateTime())
                .build();
    }
}
