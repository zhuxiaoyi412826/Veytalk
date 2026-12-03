package com.im.websocket.controller;

import cn.dev33.satoken.annotation.SaCheckLogin;
import com.im.common.api.Result;
import com.im.common.config.ImProperties;
import com.im.common.util.SecurityUtil;
import com.im.websocket.dto.vo.MeetingConfigVO;
import com.im.websocket.service.CallSignalingService;
import com.im.websocket.service.MeetingSignalingService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 多人会议的 HTTP 支撑端点。
 *
 * <p>与 {@code CallController} 同一个取向：只有「建房 / 拉配置 / 查列表 / 凭码校验」这四件静态事走 REST，
 * 真正的 mesh 信令（join/offer/answer/ice/state/floor/mute/kick）全走已认证的 WebSocket 长连接
 * （见 {@code MeetingSignalingService} 与 {@code WsInboundDispatcher} 的 MEETING 分支），不在这里重复。
 *
 * <p>建房走 REST 而不走 ws {@code create}：会议不落库、只写 Redis，但「拿到 meetingId + 会议码」
 * 是一次同步的请求-响应，用 REST 语义最清楚；主持人拿到 id 后再经 ws {@code join} 把自己放进 mesh。
 */
@Tag(name = "24-多人会议", description = "会议建房、配置下发、进行中列表与凭码查询")
@RestController
@RequestMapping("/api/meeting")
@RequiredArgsConstructor
@SaCheckLogin
public class MeetingController {

    private final MeetingSignalingService meetingSignalingService;
    private final CallSignalingService callSignalingService;
    private final ImProperties imProperties;

    @Operation(summary = "获取会议配置",
            description = "需登录。返回会议开关、人数上限（服务端夹过 [2,9]）与 RTCConfiguration.iceServers；"
                    + "TURN 启用时凭据按当前用户临时签发。关闭时不下发 ICE 清单")
    @GetMapping("/config")
    public Result<MeetingConfigVO> config() {
        MeetingConfigVO vo = new MeetingConfigVO();
        boolean enabled = imProperties.getMeeting().isEnabled();
        vo.setEnabled(enabled);
        vo.setMaxSlots(meetingSignalingService.maxSlots());
        vo.setIceServers(enabled
                ? callSignalingService.buildIceServers(SecurityUtil.getUserId())
                : List.of());
        return Result.ok(vo);
    }

    @Operation(summary = "发起一场会议",
            description = "需登录。建房（只写 Redis、不落库、零 DDL），返回 meetingId 与 6 位会议码；"
                    + "主持人随后经 ws meeting/join 进入 mesh。mediaType=video 仅表示允许视频，"
                    + "强降级口径下非发言人仍只传音频")
    @PostMapping
    public Result<Map<String, Object>> create(@RequestParam(required = false) String title,
                                              @RequestParam(required = false) String mediaType) {
        MeetingSignalingService.MeetingState state =
                meetingSignalingService.createRoom(SecurityUtil.getUserId(), title, mediaType);
        return Result.ok(Map.of(
                "meetingId", state.getMeetingId(),
                "meetingCode", state.getMeetingCode(),
                "title", state.getTitle(),
                "mediaType", state.getMediaType(),
                "hostUserId", state.getHostUserId()));
    }

    @Operation(summary = "进行中的会议列表",
            description = "需登录。扫 Redis 返回进行中会议（标题/人数/主持人/会议码），供「会议」板块展示与一键加入")
    @GetMapping("/active")
    public Result<List<MeetingSignalingService.MeetingSummary>> active() {
        return Result.ok(meetingSignalingService.listActive());
    }

    @Operation(summary = "凭会议码查询会议",
            description = "需登录。加入前用会议码校验会议是否存在/未满，返回精简信息；不存在或已散会时 data 为空")
    @GetMapping("/info")
    public Result<MeetingSignalingService.MeetingSummary> info(@RequestParam String code) {
        return Result.ok(meetingSignalingService.infoByCode(code));
    }
}
