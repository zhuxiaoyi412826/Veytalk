package com.im.websocket.dto.vo;

import lombok.Data;

import java.util.List;
import java.util.Map;

/**
 * 多人会议配置返回体（{@code GET /api/meeting/config}）。
 *
 * <p>ICE 清单与 1:1 通话同一出处（{@code CallSignalingService.buildIceServers} 现签）：
 * 会议与通话共用同一套 STUN/TURN 配置，TURN 临时凭据按登录用户签发，不落前端。
 */
@Data
public class MeetingConfigVO {

    /** 会议总开关（{@code im.meeting.enabled}）：false 时前端隐藏「会议」板块入口 */
    private boolean enabled;

    /** 人数上限（含主持人），下发服务端夹过 [2,9] 之后的真实值，两端只有一个出处 */
    private int maxSlots;

    /** ICE 服务器清单，形状同 {@link CallConfigVO#getIceServers()}；开关关闭时为空清单 */
    private List<Map<String, Object>> iceServers;
}
