package com.im.websocket.spi;

import com.im.common.domain.AdminMetricDTO;
import com.im.common.spi.AdminMetricsSpi;
import com.im.websocket.service.CallSignalingService;
import com.im.websocket.service.GroupCallSignalingService;
import com.im.websocket.service.MeetingSignalingService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * 音视频通话与会议贡献给后台看板的数字：此刻有多少路 1v1 通话、多少场群通话、多少场会议在进行。
 *
 * <p>这三类实时态都<b>只在 im-websocket 自己知道</b>：通话/会议是纯 WebRTC 信令中继，实时态落在
 * Redis（{@code im:call:state:*} / {@code im:gcall:state:*} / {@code im:mtg:state:*}），没有业务表可查，
 * 别的模块想报也只能猜。取数逻辑收敛在各信令 Service 的 {@code activeCount()} / {@code listActive()} 里，
 * 本类只做「调用 + 打包」，不去自己扫 Redis，避免前缀常量在两处漂移。
 *
 * <p>口径边界与「连接」分区一致：都是<b>本实例</b>视角。多实例部署下每格只看得见本进程 Redis 客户端扫到的
 * 那一份，会低报；真要跨实例统计得把在线/在建态收敛到全局键，那是另一道题，不该混进这里。
 *
 * <p>类名带模块前缀是必需的，原因见 {@code AdminMetricsSpi} 接口注释。
 */
@Service
@RequiredArgsConstructor
public class CallAdminMetricsSpiImpl implements AdminMetricsSpi {

    private final CallSignalingService callSignalingService;
    private final GroupCallSignalingService groupCallSignalingService;
    private final MeetingSignalingService meetingSignalingService;

    @Override
    public String source() {
        return "call";
    }

    @Override
    public String sectionTitle() {
        return "通话与会议";
    }

    @Override
    public List<AdminMetricDTO> metrics() {
        List<AdminMetricDTO> metrics = new ArrayList<>(3);
        metrics.add(metric("activeCalls", "1v1 通话中", callSignalingService.activeCount(),
                "此刻已接通的点对点通话数，实时态取自 Redis，仅统计当前实例"));
        metrics.add(metric("activeGroupCalls", "群通话中", groupCallSignalingService.activeCount(),
                "至少一人已接通的群通话路数，纯等待接听的不计入"));
        metrics.add(metric("activeMeetings", "会议中", (long) meetingSignalingService.listActive().size(),
                "此刻进行中的多方会议场数，会议为 Redis 瞬态、无常驻表"));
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
