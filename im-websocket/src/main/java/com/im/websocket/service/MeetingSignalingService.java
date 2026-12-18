package com.im.websocket.service;

import com.im.common.api.ResultCode;
import com.im.common.config.ImProperties;
import com.im.common.domain.WsPacket;
import com.im.common.enums.WsMessageType;
import com.im.common.exception.BusinessException;
import com.im.common.spi.PushSpi;
import com.im.common.util.JsonUtil;
import com.im.common.util.RedisUtil;
import com.im.common.util.TextUtil;
import com.im.websocket.dto.WsMeetingPayload;
import com.im.websocket.manager.WsConnection;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.io.Serial;
import java.io.Serializable;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 多人会议信令编排：独立会议房间（不落库、零 DDL），9 人全 mesh，主持人 floor/mute/kick 控场。
 *
 * <h2>与群通话同源的两处内核，一处本质差别</h2>
 *
 * <p>mesh 协商规则与 {@code GroupCallSignalingService} 完全一致：<b>后进房者对每一个先到者发 offer</b>，
 * 花名册读写走同一套 Redis 短锁（读-改-写整个 JSON，不锁就会后写覆盖前写）。本质差别只有一个：
 * 群通话的成员资格锚定群（每帧回查 GroupSpi），会议的入场资格是「登录 + 房间未满」——
 * 凭 meetingId 或会议码即可加入任意进行中的会议，因此不依赖任何 SPI，也<b>不查好友关系</b>。
 *
 * <h2>强降级口径为什么必须在服务端立状态</h2>
 *
 * <p>9 人 mesh 若人人都传视频，每人 8 路上行必然把手机带宽打穿（项目文档对纯 mesh 的自限是 6 人）。
 * 口径是「所有人恒传音频，仅 floor（发言人）与屏幕共享者允许开视频轨」。这不是客户端自律能成立的约定：
 * 后进房者必须从 {@code roster} 里就知道「谁是当前发言人、谁在共享屏幕」才能对齐画面布局，
 * 所以 {@code floorUserId} 与成员条目的 {@code sharing} 都进服务端权威花名册。
 *
 * <h2>主持人即房主：离开即散会</h2>
 *
 * <p>{@code floor}/{@code mute}/{@code kick} 三个 action 只认 {@code hostUserId}（非主持人回 forbidden），
 * 主持人 leave 直接 {@link #terminate}（发起方控制的取舍，已写入开发指南）。其余成员离开只是
 * {@code member-leave}，房间留到最后一人走空或 {@code maxDurationSeconds} 到期。
 *
 * <h2>实时态全在 Redis，进程重启靠 TTL 收敛</h2>
 *
 * <p>{@code im:mtg:state:{meetingId}}（花名册）、{@code im:mtg:user:{userId}}（忙线指针）、
 * {@code im:mtg:code:{code}}（会议码索引）。与 call / groupcall / linkmic 的忙线键互不相认是
 * <b>已知取舍</b>（与群通话当年同一个理由），跨类型互斥靠前端 {@code ws/dispatch.js} 拦截。
 * 进行中的会议列表直接扫 {@code im:mtg:state:*}（并发量级是个位数，与 gcall 的清扫同口径），
 * 不再另维护 active 集合——少一处「集合里 id 已过期」的漂移点。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MeetingSignalingService {

    /** 会议态主键：meetingId → 花名册 JSON */
    private static final String STATE_PREFIX = "im:mtg:state:";
    /** 忙线指针：userId → meetingId，一人同时只允许一场会议 */
    private static final String USER_PREFIX = "im:mtg:user:";
    /** 会议码索引：code → meetingId，凭码加入与 info 查询的入口 */
    private static final String CODE_PREFIX = "im:mtg:code:";
    /** 读改写互斥锁：同群通话，花名册整体读-改-写必须串行 */
    private static final String LOCK_PREFIX = "im:mtg:lock:";

    private static final String STATUS_ACTIVE = "ACTIVE";
    private static final String MEDIA_VIDEO = "video";

    /** 锁参数照抄群通话：8 次 × 50ms，拿不到也照常执行并 warn（绝不让 WS 容器线程挂死） */
    private static final int LOCK_RETRY = 8;
    private static final long LOCK_RETRY_MS = 50L;
    private static final Duration LOCK_TTL = Duration.ofSeconds(3);

    /** 会议码字符集：去掉易混淆的 0/O/1/I，六位短码够用且可口头传达 */
    private static final char[] CODE_ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ".toCharArray();
    private static final int CODE_LENGTH = 6;
    /** 建房时会议码撞车的重试次数（6 位 32 进制约 10 亿组合，撞上纯属运气差，重摇即可） */
    private static final int CODE_RETRY = 5;

    private final RedisUtil redisUtil;
    private final PushSpi pushSpi;
    private final JsonUtil jsonUtil;
    private final ImProperties imProperties;

    /* ==================== REST：建房 / 列表 / 凭码查询 ==================== */

    /**
     * 建房（REST {@code POST /api/meeting} 调用）。只写 Redis 不碰任何表——会议是短时会话，
     * 落库既没必要也让「重启后库里一堆永远没结束的会议」成为运维噪音。
     *
     * <p>建完房主持人还要走 ws {@code join} 才真正进 mesh：建房与进房分开，
     * 建房失败（Redis 异常）是 REST 错误、有明确提示；进房失败（忙线/满员）走 failed 帧，与其余信令同形。
     */
    public MeetingState createRoom(Long hostUserId, String title, String mediaType) {
        if (!imProperties.getMeeting().isEnabled()) {
            throw new BusinessException(ResultCode.MEETING_DISABLED);
        }
        String meetingId = UUID.randomUUID().toString().replace("-", "");
        MeetingState state = new MeetingState();
        state.setMeetingId(meetingId);
        state.setHostUserId(hostUserId);
        state.setTitle(TextUtil.isBlank(title) ? "未命名会议" : title.trim());
        state.setMediaType(MEDIA_VIDEO.equals(mediaType) ? MEDIA_VIDEO : "audio");
        state.setFloorUserId(hostUserId);
        state.setCreatedAt(System.currentTimeMillis());
        // 建房即由服务端发码，setIfAbsent 撞车就重摇；会议码指向的 TTL 与状态同口径，
        // 状态过期后即使码残留，resolve 也会因 load 为空回「会议不存在」
        for (int i = 0; i < CODE_RETRY; i++) {
            String code = randomCode();
            if (redisUtil.setIfAbsent(CODE_PREFIX + code, meetingId, stateTtl())) {
                state.setMeetingCode(code);
                break;
            }
        }
        if (state.getMeetingCode() == null) {
            throw new BusinessException(ResultCode.SYSTEM_ERROR, "会议码生成失败，请重试");
        }
        redisUtil.setObject(STATE_PREFIX + meetingId, state, stateTtl());
        log.info("[多人会议] {} 建房 {}（{} 人上限）", hostUserId, meetingId, maxSlots());
        return state;
    }

    /**
     * 进行中的会议列表（板块展示用，任何登录用户可见基础信息——房间本就凭码可入，不存在泄密面）。
     * 扫 state 键而不是维护 active 集合：并发会议量级是个位数，keys 模式与定时清扫同一写法，
     * 条目为空的残房顺手收掉。
     */
    public List<MeetingSummary> listActive() {
        List<MeetingSummary> list = new ArrayList<>();
        if (!imProperties.getMeeting().isEnabled()) {
            return list;
        }
        for (String key : redisUtil.keys(STATE_PREFIX + "*")) {
            MeetingState state = redisUtil.getObject(key, MeetingState.class);
            if (state == null) {
                continue;
            }
            if (state.getMembers().isEmpty()) {
                closeRoom(state);
                continue;
            }
            MeetingSummary vo = new MeetingSummary();
            vo.setMeetingId(state.getMeetingId());
            vo.setMeetingCode(state.getMeetingCode());
            vo.setTitle(state.getTitle());
            vo.setHostUserId(state.getHostUserId());
            vo.setMediaType(state.getMediaType());
            vo.setFloorUserId(state.getFloorUserId());
            vo.setMemberCount(state.getMembers().size());
            vo.setCreatedAt(state.getCreatedAt());
            list.add(vo);
            if (list.size() >= 50) {
                break;
            }
        }
        return list;
    }

    /** 凭会议码查会议（加入前先校验存在与未满，REST {@code GET /api/meeting/info} 用）。不存在回 null。 */
    public MeetingSummary infoByCode(String code) {
        if (TextUtil.isBlank(code)) {
            return null;
        }
        String meetingId = redisUtil.get(CODE_PREFIX + code.trim().toUpperCase());
        if (meetingId == null) {
            return null;
        }
        MeetingState state = load(meetingId);
        if (state == null) {
            redisUtil.delete(CODE_PREFIX + code.trim().toUpperCase());
            return null;
        }
        MeetingSummary vo = new MeetingSummary();
        vo.setMeetingId(state.getMeetingId());
        vo.setMeetingCode(state.getMeetingCode());
        vo.setTitle(state.getTitle());
        vo.setHostUserId(state.getHostUserId());
        vo.setMediaType(state.getMediaType());
        vo.setFloorUserId(state.getFloorUserId());
        vo.setMemberCount(state.getMembers().size());
        vo.setCreatedAt(state.getCreatedAt());
        return vo;
    }

    /* ==================== WS 信令入口 ==================== */

    /**
     * 处理一帧上行 {@code meeting} 信令。异常交由 {@code WsInboundDispatcher} 统一翻译成 error 帧、
     * 不断连；协议级非法（缺 meetingId、未知 action、解析失败）抛异常，
     * 业务级拒绝（忙线 / 已满 / 非主持人 / 已散会）一律走 {@code meeting-signal} 的 failed 回帧。
     */
    public void handle(WsConnection connection, WsPacket packet) {
        if (!imProperties.getMeeting().isEnabled()) {
            // 关掉后连 failed 帧都不必发：前端本就应禁用入口，这里是兜底（与连麦的静默丢弃同口径）
            return;
        }
        WsMeetingPayload payload = jsonUtil.convert(packet.getData(), WsMeetingPayload.class);
        if (payload == null || TextUtil.isBlank(payload.getAction())) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "meeting 报文载荷无法解析");
        }
        Long me = connection.userId();
        String deviceId = connection.deviceId();
        switch (payload.getAction()) {
            case "join" -> handleJoin(me, deviceId, connection.sessionId(), payload);
            case "leave" -> handleLeave(me, deviceId, payload);
            case "offer", "answer", "ice" -> handleRelay(me, deviceId, payload);
            case "state" -> handleState(me, deviceId, payload);
            case "floor" -> handleFloor(me, deviceId, payload);
            case "mute" -> handleMute(me, deviceId, payload);
            case "kick" -> handleKick(me, deviceId, payload);
            case "request" -> handleRequest(me, deviceId, payload);
            case "approve" -> handleApprove(me, deviceId, payload);
            default -> throw new BusinessException(ResultCode.BAD_REQUEST, "未知的 meeting action: " + payload.getAction());
        }
    }

    /* ==================== join：凭 meetingId 或会议码进房 ==================== */

    private void handleJoin(Long me, String deviceId, String sessionId, WsMeetingPayload payload) {
        MeetingState state = resolve(payload);
        if (state == null) {
            signalFailed(me, deviceId, payload.getMeetingId(), "gone");
            return;
        }
        // 忙线：本人在另一场会议里（换设备重进时指针可能指向的就是本场，故比对值而不是只看存在性）
        String busy = redisUtil.get(USER_PREFIX + me);
        if (busy != null && !busy.equals(state.getMeetingId())) {
            signalFailed(me, deviceId, state.getMeetingId(), "self-busy");
            return;
        }
        int maxSlots = maxSlots();
        List<Long> notifyTargets = withState(state.getMeetingId(), fresh -> {
            WsMeetingPayload.MeetingMember self = member(fresh, me);
            if (self != null) {
                // 已在名单里（重复 join / 换设备重进）：钉成 ACTIVE 并改指到新设备，其余人无需再收 member-join
                self.setStatus(STATUS_ACTIVE);
                self.setDeviceId(deviceId);
                self.setSessionId(sessionId);
                self.setJoinedAt(System.currentTimeMillis());
                return List.of();
            }
            if (fresh.getMembers().size() >= maxSlots) {
                return null;
            }
            fresh.getMembers().add(activeMember(me, deviceId, sessionId, fresh));
            List<Long> targets = new ArrayList<>();
            for (WsMeetingPayload.MeetingMember m : fresh.getMembers()) {
                if (STATUS_ACTIVE.equals(m.getStatus()) && !me.equals(m.getUserId())) {
                    targets.add(m.getUserId());
                }
            }
            return targets;
        });
        if (notifyTargets == null) {
            signalFailed(me, deviceId, state.getMeetingId(), "full");
            return;
        }
        redisUtil.set(USER_PREFIX + me, state.getMeetingId(), stateTtl());
        redisUtil.expire(CODE_PREFIX + state.getMeetingCode(), stateTtl());

        // 等锁期间可能已排进别人的 join，下行一律以写回后的花名册为准（同群通话的教训）
        MeetingState after = load(state.getMeetingId());
        if (after == null) {
            return;
        }
        // 给新人花名册：据此对每个 ACTIVE 成员发起 offer；floor 与 sharing 状态一并带上，
        // 新人的界面第一帧就要知道该给谁摆大窗
        WsMeetingPayload roster = frame("roster", after, me);
        roster.setMembers(activeOthers(after, me));
        pushToDevice(me, deviceId, roster);
        // 把「当前谁持有发言权」单独再广播一次给新人之外的人没有必要（花名册里已有），
        // 但新人自己要按「我是不是 floor」决定开不开视频轨——roster 帧已带 floorUserId，前端自取。

        if (!notifyTargets.isEmpty()) {
            WsMeetingPayload joinFrame = frame("member-join", after, me);
            WsMeetingPayload.MeetingMember self = member(after, me);
            joinFrame.setMembers(self == null ? List.of() : List.of(copy(self)));
            for (Long target : notifyTargets) {
                pushToMember(after, target, joinFrame);
            }
        }
    }

    /* ==================== leave：退房；主持人离开即散会 ==================== */

    private void handleLeave(Long me, String deviceId, WsMeetingPayload payload) {
        MeetingState state = resolve(payload);
        if (state == null) {
            return;
        }
        if (member(state, me) == null) {
            signalFailed(me, deviceId, state.getMeetingId(), "forbidden");
            return;
        }
        // 主持人离场 = 散会：mesh 的汇聚点没了，留下半截房间只会让其余人面面相觑
        if (me.equals(state.getHostUserId())) {
            terminate(state, "host-left");
            return;
        }
        List<Long> notifyTargets = withState(state.getMeetingId(), fresh -> {
            fresh.getMembers().removeIf(m -> me.equals(m.getUserId()));
            // 被踢出花名册的人若正持有发言权，顺手收回（否则 floor 指向一个不在场的人）
            if (me.equals(fresh.getFloorUserId())) {
                fresh.setFloorUserId(null);
            }
            List<Long> targets = new ArrayList<>();
            for (WsMeetingPayload.MeetingMember m : fresh.getMembers()) {
                if (STATUS_ACTIVE.equals(m.getStatus())) {
                    targets.add(m.getUserId());
                }
            }
            return targets;
        });
        redisUtil.delete(USER_PREFIX + me);
        MeetingState after = load(state.getMeetingId());
        if (after != null) {
            WsMeetingPayload out = frame("member-leave", after, me);
            out.setReason(TextUtil.isBlank(payload.getReason()) ? "user-leave" : payload.getReason());
            for (Long target : notifyTargets) {
                pushToMember(after, target, out);
            }
            // 走空了就收房；收回过 floor 也要告知剩下的人（member-leave 帧带的是写回后的 floorUserId）
            if (!notifyTargets.isEmpty() && after.getFloorUserId() == null && state.getFloorUserId() != null) {
                WsMeetingPayload floorFrame = frame("floor-changed", after, me);
                for (Long target : notifyTargets) {
                    pushToMember(after, target, floorFrame);
                }
            }
        }
        closeIfEmpty(state.getMeetingId());
    }

    /* ==================== 断连补偿：关标签页 / 断网不走 leave 帧 ==================== */

    /**
     * 连接级离场补偿：关标签页、断网、进程崩溃都不会发 leave 帧，不补偿则花名册里
     * 永远留着一个 ACTIVE 幽灵——掉的是主持人时，房间就成了永不散会的孤儿房
     * （实案：主持人早已不在，会议还挂在列表里显示 1/9）。口径与 handleLeave 同轴：
     * 主持人掉线 = 散会；其他人掉线 = 摘花名册 + 广播 member-leave；花名册走空 = 收房。
     *
     * <p>只认 sessionId 匹配才收：页面刷新时新连接的 register 常先于旧连接的 close 回调到达，
     * 而同一浏览器多条连接共用 deviceId（多标签页），靠 deviceId 区分不开「会在的那条断了」
     * 与「同设备另一位标签页断了 / 新连接已接棒」；sessionId 连接级唯一，花名册里登记的
     * 正是 join 那一刻会在的连接。断连后重连并重新 join 的，花名册已改指新 sessionId，
     * 旧连接的迟到的 close 不会误摘活人。
     */
    public void handleDisconnect(Long userId, String deviceId, String sessionId) {
        String meetingId = redisUtil.get(USER_PREFIX + userId);
        if (TextUtil.isBlank(meetingId)) {
            return;
        }
        MeetingState state = load(meetingId);
        if (state == null) {
            redisUtil.delete(USER_PREFIX + userId);
            return;
        }
        WsMeetingPayload.MeetingMember self = member(state, userId);
        if (self == null || !sessionId.equals(self.getSessionId())) {
            return;
        }
        log.info("[多人会议] 断连补偿: userId={}, deviceId={}, meetingId={}, 主持人={}",
                userId, deviceId, meetingId, userId.equals(state.getHostUserId()));
        // 主持人掉线 = 散会：与显式 leave 同一出口，其余人收 end(host-left) 就地退会
        if (userId.equals(state.getHostUserId())) {
            terminate(state, "host-left");
            return;
        }
        List<Long> notifyTargets = withState(meetingId, fresh -> {
            fresh.getMembers().removeIf(m -> userId.equals(m.getUserId()));
            if (userId.equals(fresh.getFloorUserId())) {
                fresh.setFloorUserId(null);
            }
            List<Long> targets = new ArrayList<>();
            for (WsMeetingPayload.MeetingMember m : fresh.getMembers()) {
                if (STATUS_ACTIVE.equals(m.getStatus())) {
                    targets.add(m.getUserId());
                }
            }
            return targets;
        });
        redisUtil.delete(USER_PREFIX + userId);
        MeetingState after = load(meetingId);
        if (after != null) {
            WsMeetingPayload out = frame("member-leave", after, userId);
            out.setReason("user-leave");
            for (Long target : notifyTargets) {
                pushToMember(after, target, out);
            }
            if (!notifyTargets.isEmpty() && after.getFloorUserId() == null && state.getFloorUserId() != null) {
                WsMeetingPayload floorFrame = frame("floor-changed", after, userId);
                for (Long target : notifyTargets) {
                    pushToMember(after, target, floorFrame);
                }
            }
        }
        closeIfEmpty(meetingId);
    }

    /* ==================== offer / answer / ice：按 toUserId 精确中继 ==================== */

    private void handleRelay(Long me, String deviceId, WsMeetingPayload payload) {
        MeetingState state = resolve(payload);
        if (state == null) {
            signalFailed(me, deviceId, payload.getMeetingId(), "gone");
            return;
        }
        Long to = payload.getToUserId();
        if (to == null || to.equals(me)) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "中继帧的 toUserId 非法");
        }
        if (!isActiveMember(state, me) || !isActiveMember(state, to)) {
            signalFailed(me, deviceId, state.getMeetingId(), "forbidden");
            return;
        }
        WsMeetingPayload out = frame(payload.getAction(), state, me);
        out.setToUserId(to);
        out.setSdpType(payload.getSdpType());
        out.setSdp(payload.getSdp());
        out.setCandidate(payload.getCandidate());
        pushToDevice(to, deviceIdOf(state, to), out);
        // 活跃会议中每次协商续一次 TTL，让状态键不会比会议先到期
        redisUtil.expire(STATE_PREFIX + state.getMeetingId(), stateTtl());
    }

    /* ==================== state：静音 / 摄像头 / 屏幕共享自报，广播其余人 ==================== */

    private void handleState(Long me, String deviceId, WsMeetingPayload payload) {
        MeetingState state = resolve(payload);
        if (state == null || !isActiveMember(state, me)) {
            return;
        }
        // 投屏闸门：非主持人自报 sharing=true 必须先经主持人批准（approve 落进花名册 shareAllowed）。
        // 媒体流服务端拦不住，但花名册是其余所有人摆投屏大窗的唯一依据——拒写即拒播，
        // 并回一帧 failed 让发起方 UI 能解释为什么共享没生效
        boolean shareBlocked = Boolean.TRUE.equals(payload.getSharing())
                && !me.equals(state.getHostUserId())
                && !Boolean.TRUE.equals(member(state, me).getShareAllowed());
        withState(state.getMeetingId(), fresh -> {
            WsMeetingPayload.MeetingMember self = member(fresh, me);
            if (self != null) {
                if (payload.getMuted() != null) {
                    self.setMuted(payload.getMuted());
                }
                if (payload.getCameraOff() != null) {
                    self.setCameraOff(payload.getCameraOff());
                }
                if (payload.getSharing() != null && !shareBlocked) {
                    self.setSharing(payload.getSharing());
                }
            }
            return List.of();
        });
        MeetingState after = load(state.getMeetingId());
        if (after == null) {
            return;
        }
        WsMeetingPayload out = frame("state", after, me);
        out.setMuted(payload.getMuted());
        out.setCameraOff(payload.getCameraOff());
        out.setSharing(shareBlocked ? null : payload.getSharing());
        for (WsMeetingPayload.MeetingMember m : after.getMembers()) {
            if (STATUS_ACTIVE.equals(m.getStatus()) && !me.equals(m.getUserId())) {
                pushToDevice(m.getUserId(), m.getDeviceId(), out);
            }
        }
        if (shareBlocked) {
            signalFailed(me, deviceId, state.getMeetingId(), "share-not-allowed");
        }
    }

    /* ==================== floor：仅主持人授予 / 收回发言权 ==================== */

    private void handleFloor(Long me, String deviceId, WsMeetingPayload payload) {
        MeetingState state = resolve(payload);
        if (state == null) {
            signalFailed(me, deviceId, payload.getMeetingId(), "gone");
            return;
        }
        if (!me.equals(state.getHostUserId())) {
            signalFailed(me, deviceId, state.getMeetingId(), "not-host");
            return;
        }
        Long floor = payload.getFloorUserId();
        if (floor != null && !floor.equals(me) && member(state, floor) == null) {
            // 只能授给在场成员；授给自己（主持人自兼发言人）与收回（null）都放行
            signalFailed(me, deviceId, state.getMeetingId(), "not-member");
            return;
        }
        MeetingState after = withStateAndGet(state.getMeetingId(), fresh -> {
            fresh.setFloorUserId(floor != null && isActiveMember(fresh, floor) ? floor : null);
            return List.of();
        });
        if (after == null) {
            return;
        }
        // 广播给全员（含主持人自己，界面要同步）；null 表示无人持有发言权，所有人的视频轨全关
        WsMeetingPayload out = frame("floor-changed", after, me);
        for (WsMeetingPayload.MeetingMember m : after.getMembers()) {
            if (STATUS_ACTIVE.equals(m.getStatus())) {
                pushToDevice(m.getUserId(), m.getDeviceId(), out);
            }
        }
    }

    /* ==================== mute：仅主持人远程静音 / 解除（含取消） ==================== */

    /**
     * 主持人对某成员置 muted。落两件事：写进花名册（新来者 roster 里能看到 TA 被静音），
     * 再以 {@code fromUserId=目标} 广播 state 帧——目标本人也会收到，其前端发现
     * fromUserId 是自己就地静音本地麦克风（主持人控制因此对「不点确认」的旧前端也生效于状态展示）。
     */
    private void handleMute(Long me, String deviceId, WsMeetingPayload payload) {
        MeetingState state = resolve(payload);
        if (state == null) {
            signalFailed(me, deviceId, payload.getMeetingId(), "gone");
            return;
        }
        if (!me.equals(state.getHostUserId())) {
            signalFailed(me, deviceId, state.getMeetingId(), "not-host");
            return;
        }
        Long target = payload.getToUserId();
        if (target == null || payload.getMuted() == null) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "mute 缺少 toUserId 或 muted");
        }
        if (member(state, target) == null) {
            signalFailed(me, deviceId, state.getMeetingId(), "not-member");
            return;
        }
        boolean muted = payload.getMuted();
        MeetingState after = withStateAndGet(state.getMeetingId(), fresh -> {
            WsMeetingPayload.MeetingMember m = member(fresh, target);
            if (m != null) {
                m.setMuted(muted);
            }
            return List.of();
        });
        if (after == null) {
            return;
        }
        WsMeetingPayload out = frame("state", after, target);
        out.setMuted(muted);
        for (WsMeetingPayload.MeetingMember m : after.getMembers()) {
            if (STATUS_ACTIVE.equals(m.getStatus())) {
                pushToDevice(m.getUserId(), m.getDeviceId(), out);
            }
        }
    }

    /* ==================== kick：仅主持人移人 ==================== */

    private void handleKick(Long me, String deviceId, WsMeetingPayload payload) {
        MeetingState state = resolve(payload);
        if (state == null) {
            signalFailed(me, deviceId, payload.getMeetingId(), "gone");
            return;
        }
        if (!me.equals(state.getHostUserId())) {
            signalFailed(me, deviceId, state.getMeetingId(), "not-host");
            return;
        }
        Long target = payload.getToUserId();
        if (target == null || target.equals(me)) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "kick 的 toUserId 非法");
        }
        String targetDevice = deviceIdOf(state, target);
        MeetingState after = withStateAndGet(state.getMeetingId(), fresh -> {
            if (!fresh.getMembers().removeIf(m -> target.equals(m.getUserId()))) {
                return null;
            }
            if (target.equals(fresh.getFloorUserId())) {
                fresh.setFloorUserId(null);
            }
            return List.of();
        });
        if (after == null) {
            signalFailed(me, deviceId, state.getMeetingId(), "not-member");
            return;
        }
        redisUtil.delete(USER_PREFIX + target);
        WsMeetingPayload out = frame("member-leave", after, target);
        out.setReason("kicked");
        for (WsMeetingPayload.MeetingMember m : after.getMembers()) {
            if (STATUS_ACTIVE.equals(m.getStatus())) {
                pushToDevice(m.getUserId(), m.getDeviceId(), out);
            }
        }
        // 被踢者收 failed（而不是 member-leave）：与群通话的失败帧同形，前端一条分支处理「我被迫离场」
        signalFailed(target, targetDevice, state.getMeetingId(), "kicked");
    }

    /* ==================== request / approve：非主持人发言·视频·投屏须主持人同意 ==================== */

    /**
     * 成员向主持人申请发言 / 开视频 / 投屏。申请不入花名册也不排队：
     * 原样转发一帧 {@code request} 给主持人所在设备，批不批全在主持人的 {@code approve}。
     * 主持人自己三项天然允许，申请无意义；已持有发言权再申请发言同样拒。
     */
    private void handleRequest(Long me, String deviceId, WsMeetingPayload payload) {
        MeetingState state = resolve(payload);
        if (state == null) {
            signalFailed(me, deviceId, payload.getMeetingId(), "gone");
            return;
        }
        if (!isActiveMember(state, me)) {
            signalFailed(me, deviceId, state.getMeetingId(), "forbidden");
            return;
        }
        String kind = normalizeKind(payload.getKind());
        if (me.equals(state.getHostUserId())) {
            signalFailed(me, deviceId, state.getMeetingId(), "not-needed");
            return;
        }
        if ("floor".equals(kind) && me.equals(state.getFloorUserId())) {
            signalFailed(me, deviceId, state.getMeetingId(), "already");
            return;
        }
        WsMeetingPayload out = frame("request", state, me);
        out.setKind(kind);
        pushToDevice(state.getHostUserId(), deviceIdOf(state, state.getHostUserId()), out);
    }

    /**
     * 主持人批复申请。kind=floor 同意即直接授发言权（与 handleFloor 同一套写回与广播，
     * 全员收 floor-changed）；kind=video/share 同意或拒绝都落进花名册许可位并广播
     * {@code permission} 帧（后进房者的 roster 里也能看到谁已获准），
     * video 许可由前端 videoWanted 纳入上行视频轨资格，share 许可另有 handleState 的服务端闸门兜底。
     */
    private void handleApprove(Long me, String deviceId, WsMeetingPayload payload) {
        MeetingState state = resolve(payload);
        if (state == null) {
            signalFailed(me, deviceId, payload.getMeetingId(), "gone");
            return;
        }
        if (!me.equals(state.getHostUserId())) {
            signalFailed(me, deviceId, state.getMeetingId(), "not-host");
            return;
        }
        Long target = payload.getToUserId();
        String kind = normalizeKind(payload.getKind());
        if (target == null || target.equals(me) || payload.getAllow() == null) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "approve 缺少 toUserId/kind/allow");
        }
        if (!isActiveMember(state, target)) {
            signalFailed(me, deviceId, state.getMeetingId(), "not-member");
            return;
        }
        boolean allow = payload.getAllow();
        if ("floor".equals(kind)) {
            if (!allow) {
                WsMeetingPayload out = frame("permission", state, me);
                out.setToUserId(target);
                out.setKind(kind);
                out.setAllow(false);
                pushToDevice(target, deviceIdOf(state, target), out);
                return;
            }
            MeetingState after = withStateAndGet(state.getMeetingId(), fresh -> {
                fresh.setFloorUserId(isActiveMember(fresh, target) ? target : null);
                return List.of();
            });
            if (after == null) {
                return;
            }
            WsMeetingPayload out = frame("floor-changed", after, me);
            for (WsMeetingPayload.MeetingMember m : after.getMembers()) {
                if (STATUS_ACTIVE.equals(m.getStatus())) {
                    pushToDevice(m.getUserId(), m.getDeviceId(), out);
                }
            }
            return;
        }
        MeetingState after = withStateAndGet(state.getMeetingId(), fresh -> {
            WsMeetingPayload.MeetingMember m = member(fresh, target);
            if (m != null) {
                if ("video".equals(kind)) {
                    m.setVideoAllowed(allow);
                } else {
                    m.setShareAllowed(allow);
                }
            }
            return List.of();
        });
        if (after == null) {
            return;
        }
        WsMeetingPayload out = frame("permission", after, me);
        out.setToUserId(target);
        out.setKind(kind);
        out.setAllow(allow);
        for (WsMeetingPayload.MeetingMember m : after.getMembers()) {
            if (STATUS_ACTIVE.equals(m.getStatus())) {
                pushToDevice(m.getUserId(), m.getDeviceId(), out);
            }
        }
    }

    /** kind 白名单：只认 floor/video/share，其余一律协议错误 */
    private String normalizeKind(String kind) {
        if ("floor".equals(kind) || "video".equals(kind) || "share".equals(kind)) {
            return kind;
        }
        throw new BusinessException(ResultCode.BAD_REQUEST, "非法的申请类型 kind: " + kind);
    }

    /* ==================== 定时清扫：超长会议与残房 ==================== */

    /**
     * 每 5 秒扫一遍进行中的会议。与群通话同一个理由：超时是「没有任何信令进来」时才发生的事件，
     * 帧驱动等不到触发点；TTL 会让键自己消失，但散会帧必须推给还挂在界面上的人。
     */
    @Scheduled(fixedDelay = 5000)
    public void sweepExpired() {
        if (!imProperties.getMeeting().isEnabled()) {
            return;
        }
        long now = System.currentTimeMillis();
        long maxMs = imProperties.getMeeting().getMaxDurationSeconds() * 1000L;
        for (String key : redisUtil.keys(STATE_PREFIX + "*")) {
            MeetingState state = redisUtil.getObject(key, MeetingState.class);
            if (state == null) {
                continue;
            }
            if (now - state.getCreatedAt() >= maxMs) {
                terminate(state, "max-duration");
                continue;
            }
            if (state.getMembers().isEmpty()) {
                closeRoom(state);
            }
        }
    }

    /** 散会：向全员下发 end 并清所有键（含主持人自己的忙线指针）。 */
    private void terminate(MeetingState state, String reason) {
        WsMeetingPayload out = frame("end", state, state.getHostUserId());
        out.setReason(reason);
        for (WsMeetingPayload.MeetingMember m : state.getMembers()) {
            pushToDevice(m.getUserId(), m.getDeviceId(), out);
            redisUtil.delete(USER_PREFIX + m.getUserId());
        }
        closeRoom(state);
        log.info("[多人会议] {} 散会（{}）", state.getMeetingId(), reason);
    }

    private void closeRoom(MeetingState state) {
        redisUtil.delete(STATE_PREFIX + state.getMeetingId());
        if (TextUtil.isNotBlank(state.getMeetingCode())) {
            redisUtil.delete(CODE_PREFIX + state.getMeetingCode());
        }
    }

    private void closeIfEmpty(String meetingId) {
        MeetingState state = load(meetingId);
        if (state == null || !state.getMembers().isEmpty()) {
            return;
        }
        closeRoom(state);
        log.debug("[多人会议] {} 成员已走空，收房", meetingId);
    }

    /* ==================== 花名册读写 ==================== */

    /** 与群通话同款的短锁读改写；mutator 返回 null 表示业务拒绝（不写回），targets 由调用方在锁外发 */
    private List<Long> withState(String meetingId, java.util.function.Function<MeetingState, List<Long>> mutator) {
        String lockKey = LOCK_PREFIX + meetingId;
        boolean locked = false;
        for (int i = 0; i < LOCK_RETRY && !locked; i++) {
            locked = redisUtil.setIfAbsent(lockKey, "1", LOCK_TTL);
            if (!locked) {
                try {
                    Thread.sleep(LOCK_RETRY_MS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        if (!locked) {
            log.warn("[多人会议] 花名册锁未拿到，直接改（并发下可能被覆盖）: meetingId={}", meetingId);
        }
        try {
            MeetingState fresh = load(meetingId);
            if (fresh == null) {
                return List.of();
            }
            List<Long> targets = mutator.apply(fresh);
            if (targets != null) {
                redisUtil.setObject(STATE_PREFIX + meetingId, fresh, stateTtl());
            }
            return targets == null ? List.of() : targets;
        } finally {
            if (locked) {
                redisUtil.delete(lockKey);
            }
        }
    }

    /** floor/mute/kick 这类「改完就要以新状态广播」的操作专用：返回写回后的状态，拒绝（mutator 回 null）回 null */
    private MeetingState withStateAndGet(String meetingId, java.util.function.Function<MeetingState, List<Long>> mutator) {
        String lockKey = LOCK_PREFIX + meetingId;
        boolean locked = false;
        for (int i = 0; i < LOCK_RETRY && !locked; i++) {
            locked = redisUtil.setIfAbsent(lockKey, "1", LOCK_TTL);
            if (!locked) {
                try {
                    Thread.sleep(LOCK_RETRY_MS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        try {
            MeetingState fresh = load(meetingId);
            if (fresh == null) {
                return null;
            }
            List<Long> targets = mutator.apply(fresh);
            if (targets == null) {
                return null;
            }
            redisUtil.setObject(STATE_PREFIX + meetingId, fresh, stateTtl());
            return fresh;
        } finally {
            if (locked) {
                redisUtil.delete(lockKey);
            }
        }
    }

    private MeetingState load(String meetingId) {
        if (TextUtil.isBlank(meetingId)) {
            return null;
        }
        return redisUtil.getObject(STATE_PREFIX + meetingId, MeetingState.class);
    }

    /** 上行帧一律带 meetingId 或 meetingCode（至少一个），解析后以服务端状态为准 */
    private MeetingState resolve(WsMeetingPayload payload) {
        MeetingState state = load(payload.getMeetingId());
        if (state != null) {
            return state;
        }
        if (TextUtil.isNotBlank(payload.getMeetingCode())) {
            String meetingId = redisUtil.get(CODE_PREFIX + payload.getMeetingCode().trim().toUpperCase());
            return load(meetingId);
        }
        return null;
    }

    private WsMeetingPayload.MeetingMember member(MeetingState state, Long userId) {
        for (WsMeetingPayload.MeetingMember m : state.getMembers()) {
            if (userId != null && userId.equals(m.getUserId())) {
                return m;
            }
        }
        return null;
    }

    private boolean isActiveMember(MeetingState state, Long userId) {
        WsMeetingPayload.MeetingMember m = member(state, userId);
        return m != null && STATUS_ACTIVE.equals(m.getStatus());
    }

    private String deviceIdOf(MeetingState state, Long userId) {
        WsMeetingPayload.MeetingMember m = member(state, userId);
        return m == null ? null : m.getDeviceId();
    }

    private List<WsMeetingPayload.MeetingMember> activeOthers(MeetingState state, Long selfId) {
        List<WsMeetingPayload.MeetingMember> list = new ArrayList<>();
        for (WsMeetingPayload.MeetingMember m : state.getMembers()) {
            if (STATUS_ACTIVE.equals(m.getStatus()) && (selfId == null || !selfId.equals(m.getUserId()))) {
                list.add(copy(m));
            }
        }
        return list;
    }

    private WsMeetingPayload.MeetingMember copy(WsMeetingPayload.MeetingMember m) {
        WsMeetingPayload.MeetingMember c = new WsMeetingPayload.MeetingMember();
        c.setUserId(m.getUserId());
        c.setStatus(m.getStatus());
        c.setMuted(m.getMuted());
        c.setCameraOff(m.getCameraOff());
        c.setSharing(m.getSharing());
        c.setVideoAllowed(m.getVideoAllowed());
        c.setShareAllowed(m.getShareAllowed());
        c.setJoinedAt(m.getJoinedAt());
        return c;
    }

    private WsMeetingPayload.MeetingMember activeMember(Long userId, String deviceId, String sessionId, MeetingState state) {
        WsMeetingPayload.MeetingMember m = new WsMeetingPayload.MeetingMember();
        m.setUserId(userId);
        m.setDeviceId(deviceId);
        m.setSessionId(sessionId);
        m.setStatus(STATUS_ACTIVE);
        // 进房默认静音关闭、无画面：强降级口径下视频轨由前端按「我是否 floor / 是否在共享」现算，
        // 服务端记的 cameraOff=true 只是给后来者摆格子用的初始态
        m.setMuted(false);
        m.setCameraOff(true);
        m.setSharing(false);
        // 视频与投屏许可一律从「未批准」起步：非主持人要用这两项得走 request → 主持人 approve
        m.setVideoAllowed(false);
        m.setShareAllowed(false);
        m.setJoinedAt(System.currentTimeMillis());
        return m;
    }

    /* ==================== 组帧与投递 ==================== */

    private WsMeetingPayload frame(String action, MeetingState state, Long fromUserId) {
        WsMeetingPayload out = new WsMeetingPayload();
        out.setAction(action);
        out.setMeetingId(state.getMeetingId());
        out.setMeetingCode(state.getMeetingCode());
        out.setTitle(state.getTitle());
        out.setHostUserId(state.getHostUserId());
        out.setMediaType(state.getMediaType());
        out.setFloorUserId(state.getFloorUserId());
        out.setFromUserId(fromUserId);
        return out;
    }

    private WsPacket packet(WsMeetingPayload payload) {
        return WsPacket.of(WsMessageType.MEETING_SIGNAL, payload);
    }

    private void signalFailed(Long targetUser, String targetDevice, String meetingId, String reason) {
        WsMeetingPayload out = new WsMeetingPayload();
        out.setAction("failed");
        out.setMeetingId(meetingId);
        out.setReason(reason);
        if (TextUtil.isNotBlank(targetDevice)) {
            pushToDevice(targetUser, targetDevice, out);
        } else {
            pushSpi.pushToUser(targetUser, packet(out));
        }
    }

    private void pushToDevice(Long userId, String deviceId, WsMeetingPayload payload) {
        if (TextUtil.isNotBlank(deviceId)) {
            pushSpi.pushToDevice(userId, deviceId, packet(payload));
        } else {
            pushSpi.pushToUser(userId, packet(payload));
        }
    }

    /** 推给花名册里的某一位，按 TA 进房那台设备精确投递，跳过发起者自己（同群通话的理由） */
    private void pushToMember(MeetingState state, Long userId, WsMeetingPayload payload) {
        if (userId == null || userId.equals(payload.getFromUserId())) {
            return;
        }
        pushToDevice(userId, deviceIdOf(state, userId), payload);
    }

    /**
     * 本场会议的人数上限（含主持人）。公开给 MeetingController 下发，让两端数字只有一个出处。
     * 硬夹 [2, 9]：9 是「强降级（仅发言人/共享者开视频）下 mesh 上行尚可一试」的经验上限，
     * 再高即便只传音频，信令与音频路数也会让弱网卡死——更大规模必须 SFU（另立项）。
     */
    public int maxSlots() {
        int configured = imProperties.getMeeting().getMaxSlots();
        if (configured < 2) {
            return 2;
        }
        return Math.min(configured, 9);
    }

    private Duration stateTtl() {
        return Duration.ofSeconds(imProperties.getMeeting().getMaxDurationSeconds() + 120L);
    }

    private String randomCode() {
        StringBuilder sb = new StringBuilder(CODE_LENGTH);
        for (int i = 0; i < CODE_LENGTH; i++) {
            sb.append(CODE_ALPHABET[ThreadLocalRandom.current().nextInt(CODE_ALPHABET.length)]);
        }
        return sb.toString();
    }

    /**
     * 一场会议的实时态，序列化成 JSON 存 Redis（不落库、零 DDL，重启靠 TTL 收敛）。
     * members 用 List：JSON 里 Long 键会写成字符串，而成员上限 9、线性查找免费，顺序还顺便回答「谁先进房」。
     */
    @Data
    public static class MeetingState implements Serializable {
        @Serial
        private static final long serialVersionUID = 1L;

        private String meetingId;
        private String meetingCode;
        private String title;
        private Long hostUserId;
        private String mediaType;
        /** 当前发言人；null = 无人持有（全员只传音频） */
        private Long floorUserId;
        private long createdAt;
        private List<WsMeetingPayload.MeetingMember> members = new ArrayList<>();
    }

    /** REST 侧的精简视图（列表与凭码查询），不含花名册细节 */
    @Data
    public static class MeetingSummary implements Serializable {
        @Serial
        private static final long serialVersionUID = 1L;

        private String meetingId;
        private String meetingCode;
        private String title;
        private Long hostUserId;
        private String mediaType;
        private Long floorUserId;
        private int memberCount;
        private long createdAt;
    }
}
