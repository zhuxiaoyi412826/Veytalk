package com.im.admin.alert.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.im.admin.alert.entity.SystemAlert;
import com.im.admin.config.AdminProperties;
import com.im.admin.dto.vo.SystemAlertVO;
import com.im.admin.mapper.SystemAlertMapper;
import com.im.common.api.PageResult;
import com.im.common.api.ResultCode;
import com.im.common.domain.PageQuery;
import com.im.common.exception.BusinessException;
import com.im.common.util.TextUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 应用内告警的落库、去重冷却、翻页与确认（三期补强）。
 *
 * <p>与外部 Alertmanager 的分工：本服务是「无监控基建也能跑起来」的那一层——
 * 定时扫描判定（{@code AlertScanner}）把结果写进 {@code im_system_alert}，监控页展示 + 管理员 ack。
 * 它不承诺「送达」，只承诺「不丢、可查、可处置」，因此没有重试/升级策略这些外部告警系统才有的东西。
 *
 * <p><b>去重冷却</b>（{@link #raise}）：同一 {@code dedupKey} 距上次 {@code lastTime} 未过
 * {@code im.admin.alert-cooldown-seconds} 时，只更新 {@code lastTime/occurCount}（并按需升级 {@code severity}、
 * 刷新标题/明细），不新插一行。这样一条告警代表一段持续故障期，而不是每扫一次刷一行把列表淹掉。
 * 单实例定时任务串行调用，无需并发锁。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SystemAlertService {

    private final SystemAlertMapper alertMapper;
    private final AdminProperties adminProperties;

    /**
     * 触发/累加一条告警。命中冷却窗内的同键行则更新之，否则新插一行 FIRING。
     *
     * @param type       告警类型（{@code SystemAlert.TYPE_*}）
     * @param dedupKey   去重键（同类型 + 稳定子维度，如磁盘档位）
     * @param severity   本次严重级别
     * @param title      人看标题
     * @param detailJson 结构化明细（JSON 字符串，可空）
     */
    public void raise(String type, String dedupKey, String severity, String title, String detailJson) {
        LocalDateTime now = LocalDateTime.now();
        SystemAlert recent = findRecentInCooldown(dedupKey, now);
        if (recent != null) {
            recent.setLastTime(now);
            recent.setOccurCount((recent.getOccurCount() == null ? 0 : recent.getOccurCount()) + 1);
            recent.setTitle(title);
            if (!TextUtil.isBlank(detailJson)) {
                recent.setDetail(detailJson);
            }
            // 只升不降：一段持续期内问题恶化要立刻反映，短暂回落不该把已见的 CRITICAL 抹成 WARN
            if (severityRank(severity) > severityRank(recent.getSeverity())) {
                recent.setSeverity(severity);
            }
            alertMapper.updateById(recent);
            return;
        }
        SystemAlert row = new SystemAlert();
        row.setType(type);
        row.setDedupKey(dedupKey);
        row.setSeverity(severity);
        row.setTitle(title);
        row.setDetail(detailJson);
        row.setStatus(SystemAlert.STATUS_FIRING);
        row.setOccurCount(1);
        row.setFirstTime(now);
        row.setLastTime(now);
        row.setCreateTime(now);
        alertMapper.insert(row);
        log.warn("[告警引擎] 新告警 type={} severity={} title={}", type, severity, title);
    }

    /**
     * 告警翻页：可按类型 / 状态过滤，缺省按 {@code lastTime} 倒序（活跃告警因每轮扫描刷新时间自然置顶）。
     *
     * <p>不额外做「FIRING 严格优先」的自定义排序：持续中的告警每轮都更新 lastTime，本就在最前；
     * 真要只看未确认的，前端传 status=FIRING 即可，比在 SQL 里塞 raw ORDER BY 更稳。
     */
    public PageResult<SystemAlertVO> page(String type, String status, PageQuery query) {
        LambdaQueryWrapper<SystemAlert> wrapper = new LambdaQueryWrapper<>();
        if (!TextUtil.isBlank(type)) {
            wrapper.eq(SystemAlert::getType, type.trim());
        }
        if (!TextUtil.isBlank(status)) {
            wrapper.eq(SystemAlert::getStatus, status.trim());
        }
        wrapper.orderByDesc(SystemAlert::getLastTime).orderByDesc(SystemAlert::getId);
        Page<SystemAlert> page = alertMapper.selectPage(query.toPage(), wrapper);
        List<SystemAlertVO> rows = page.getRecords().stream().map(this::toVO).toList();
        return PageResult.of(rows, page.getTotal(), page.getCurrent(), page.getSize());
    }

    /** 未确认（FIRING）告警条数：监控页红点用，比翻整页便宜 */
    public long firingCount() {
        Long count = alertMapper.selectCount(new LambdaQueryWrapper<SystemAlert>()
                .eq(SystemAlert::getStatus, SystemAlert.STATUS_FIRING));
        return count == null ? 0L : count;
    }

    /**
     * 确认一条告警：FIRING → ACK，记确认人与时刻。已确认或非 FIRING 的直接拒绝——
     * ack 是幂等语义的处置动作，重复点不该静默改数据，让前端明确看到「已确认」。
     */
    public void ack(Long id, Long adminId) {
        BusinessException.throwIf(id == null, ResultCode.BAD_REQUEST, "告警 ID 必填");
        SystemAlert row = alertMapper.selectById(id);
        if (row == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "告警不存在");
        }
        if (!SystemAlert.STATUS_FIRING.equals(row.getStatus())) {
            throw new BusinessException(ResultCode.BUSINESS_ERROR, "该告警已处置，无需重复确认");
        }
        LocalDateTime now = LocalDateTime.now();
        row.setStatus(SystemAlert.STATUS_ACK);
        row.setAckBy(adminId);
        row.setAckTime(now);
        alertMapper.updateById(row);
    }

    /** 取冷却窗内该 dedupKey 的最近一行（含已 ACK 的：ack 后仍持续命中要并入本行而非再起一条） */
    private SystemAlert findRecentInCooldown(String dedupKey, LocalDateTime now) {
        if (TextUtil.isBlank(dedupKey)) {
            return null;
        }
        int cooldown = Math.max(1, adminProperties.getAlertCooldownSeconds());
        LocalDateTime since = now.minusSeconds(cooldown);
        return alertMapper.selectOne(new LambdaQueryWrapper<SystemAlert>()
                .eq(SystemAlert::getDedupKey, dedupKey)
                .ge(SystemAlert::getLastTime, since)
                .orderByDesc(SystemAlert::getLastTime)
                .last("LIMIT 1"));
    }

    private static int severityRank(String severity) {
        if (SystemAlert.SEVERITY_CRITICAL.equals(severity)) {
            return 3;
        }
        if (SystemAlert.SEVERITY_WARN.equals(severity)) {
            return 2;
        }
        return 1;
    }

    private SystemAlertVO toVO(SystemAlert row) {
        return SystemAlertVO.builder()
                .id(row.getId())
                .type(row.getType())
                .severity(row.getSeverity())
                .title(row.getTitle())
                .detail(row.getDetail())
                .dedupKey(row.getDedupKey())
                .status(row.getStatus())
                .occurCount(row.getOccurCount())
                .firstTime(row.getFirstTime())
                .lastTime(row.getLastTime())
                .ackBy(row.getAckBy())
                .ackTime(row.getAckTime())
                .createTime(row.getCreateTime())
                .build();
    }
}
