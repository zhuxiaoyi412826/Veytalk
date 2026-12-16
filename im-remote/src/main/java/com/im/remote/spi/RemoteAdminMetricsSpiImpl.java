package com.im.remote.spi;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.im.common.domain.AdminMetricDTO;
import com.im.common.spi.AdminMetricsSpi;
import com.im.remote.entity.RemoteDevice;
import com.im.remote.entity.RemoteSession;
import com.im.remote.manager.AgentRegistry;
import com.im.remote.mapper.RemoteDeviceMapper;
import com.im.remote.mapper.RemoteSessionMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 远程控制模块贡献给后台看板的数字：设备总量、进行中的会话、今日会话、在线 Agent。
 *
 * <p>会话与设备是 {@code im_remote_session} / {@code im_remote_device} 两张表的既有事实，直接 COUNT；
 * 在线 Agent 取 {@link AgentRegistry} 的内存注册表（此刻已认证且连接打开），与 {@code RemoteAdminSpiImpl#overview}
 * 同一口径，<b>只反映当前实例</b>，多实例部署会低报。
 *
 * <p>类名带模块前缀是必需的，原因见 {@code AdminMetricsSpi} 接口注释。
 */
@Service
@RequiredArgsConstructor
public class RemoteAdminMetricsSpiImpl implements AdminMetricsSpi {

    private final RemoteSessionMapper sessionMapper;
    private final RemoteDeviceMapper deviceMapper;
    private final AgentRegistry agentRegistry;

    @Override
    public String source() {
        return "remote";
    }

    @Override
    public String sectionTitle() {
        return "远程控制";
    }

    @Override
    public List<AdminMetricDTO> metrics() {
        LocalDateTime todayStart = LocalDate.now().atStartOfDay();
        long onlineAgents = agentRegistry.snapshot().stream()
                .filter(info -> info.isAuthed() && info.getSession().isOpen())
                .count();
        List<AdminMetricDTO> metrics = new ArrayList<>(4);
        metrics.add(metric("onlineAgents", "在线 Agent", onlineAgents,
                "此刻已认证且连接打开的被控端 Agent 数，取自本实例内存注册表"));
        metrics.add(metric("activeRemoteSessions", "进行中会话",
                sessionMapper.selectCount(new LambdaQueryWrapper<RemoteSession>()
                        .eq(RemoteSession::getStatus, RemoteSession.STATUS_ACTIVE)),
                "状态为 active（中继工作中）的远程会话数"));
        metrics.add(metric("todayRemoteSessions", "今日新建会话",
                sessionMapper.selectCount(new LambdaQueryWrapper<RemoteSession>()
                        .ge(RemoteSession::getCreateTime, todayStart)),
                "按创建时间统计，口径为今日零点起，含各状态"));
        metrics.add(metric("totalRemoteDevices", "已登记设备",
                deviceMapper.selectCount(new LambdaQueryWrapper<RemoteDevice>()),
                "im_remote_device 累计登记的设备数，含离线设备"));
        return metrics;
    }

    private AdminMetricDTO metric(String key, String label, Long value, String hint) {
        return AdminMetricDTO.builder()
                .key(key)
                .label(label)
                .value(value)
                .hint(hint)
                .build();
    }
}
