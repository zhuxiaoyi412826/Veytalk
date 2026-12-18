package com.im.websocket.dto;

import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.util.List;

/**
 * 多人会议信令载荷，上行 {@code meeting} 与下行 {@code meeting-signal} 共用一个类。
 *
 * <p>形状以 {@link WsGroupCallPayload} 为模板（同为 mesh：每一帧协商按 {@link #toUserId} 精确中继、
 * 靠 {@link #members} 花名册定协商方向），差别在会话标识与控场字段：
 * 群通话的资格锚点是 {@code groupId}（查 GroupSpi），会议的锚点是 {@link #meetingId} /
 * {@link #meetingCode}（独立房间、凭码加入，不落库）；另多出 floor（发言人）与屏幕共享两类状态——
 * 9 人 mesh 靠「只有发言人与共享者开视频轨」才站得住，这两件事必须进服务端权威状态而不只是本地表现。
 *
 * <p>各 action 只用到其中一部分字段，合法性（会议是否存在、满员、发送方在不在花名册、
 * 是不是主持人）全部在 {@code MeetingSignalingService} 里判，不依赖这里的字段约束。
 *
 * <ul>
 *   <li>{@code join} —— {@link #meetingId} 或 {@link #meetingCode}（REST 建房后主持人自己也走 join 进房）</li>
 *   <li>{@code leave} —— {@link #meetingId}（主持人 leave 即散会，{@link #reason} 用于文案）</li>
 *   <li>{@code offer} / {@code answer} / {@code ice} —— {@link #meetingId} + {@link #toUserId} + SDP 或 candidate</li>
 *   <li>{@code state} —— {@link #meetingId} + {@link #muted} / {@link #cameraOff} / {@link #sharing}（自报，服务端写花名册并广播）</li>
 *   <li>{@code floor} / {@code mute} / {@code kick} —— 仅主持人：{@link #floorUserId} / {@link #toUserId}</li>
 *   <li>{@code request} —— 非主持人向主持人申请：{@link #kind}（floor 发言 / video 视频 / share 投屏）</li>
 *   <li>{@code approve} —— 仅主持人批复申请：{@link #toUserId} + {@link #kind} + {@link #allow}</li>
 * </ul>
 */
@Data
public class WsMeetingPayload implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 信令子类型。上行受理这些值：
     * join / leave / offer / answer / ice / state / floor / mute / kick / request / approve；
     * 下行还会多出 roster / member-join / member-leave / floor-changed / permission / failed / end。
     */
    private String action;

    /** 会议 ID，REST 建房时由服务端生成的 uuid，整场会议的所有信令共享 */
    private String meetingId;

    /** 会议码（短码，凭码加入用），服务端生成、全局唯一，仅 create/join/info 相关帧携带 */
    private String meetingCode;

    /** 会议标题，建房时定，仅用于板块列表与界面展示 */
    private String title;

    /** 主持人用户 ID：floor/mute/kick 的权限锚点，主持人离开即散会 */
    private Long hostUserId;

    /** 成员 ID 清单（预留：进行中定向邀请），当前阶段以凭码/列表加入为主 */
    private List<Long> calleeUserIds;

    /**
     * 这一帧转发给房间里的哪一位成员，仅 offer / answer / ice 使用；
     * 上行的 {@code mute} / {@code kick} 也用它指明目标成员。
     */
    private Long toUserId;

    /** 媒体类型：audio / video，建房时定；强降级口径下它只决定「允许开视频」而非全程开 */
    private String mediaType;

    /** SDP 类型：offer / answer */
    private String sdpType;

    /** SDP 原文 */
    private String sdp;

    /**
     * ICE 候选，前端 {@code RTCPandidate.toJSON()} 的形状（{candidate, sdpMid, sdpMLineIndex}）。
     * 用 Object 原样透传：服务端不理解其内部结构，只负责搬运。
     */
    private Object candidate;

    /** 静音状态，{@code state} 自报与 {@code mute} 远程置位共用；null 表示本帧不改这一项 */
    private Boolean muted;

    /** 摄像头状态，仅 {@code state} 使用；null 表示本帧不改这一项 */
    private Boolean cameraOff;

    /** 屏幕共享状态，仅 {@code state} 使用：进花名册，新来者据此知道该向共享者要画面 */
    private Boolean sharing;

    /** 当前发言人（floor）用户 ID；null 表示无人持有发言权。下行 {@code floor-changed} 携带 */
    private Long floorUserId;

    /**
     * 申请 / 批复的类型：{@code floor}（发言）/ {@code video}（开视频）/ {@code share}（投屏），
     * 仅 {@code request} / {@code approve} / 下行 {@code permission} 帧使用
     */
    private String kind;

    /** 主持人的批复结果，仅 {@code approve} 上行与下行 {@code permission} 帧使用 */
    private Boolean allow;

    /** 挂断 / 离开 / 被踢 / 拒绝原因，可选，用于前端文案（如 host-left / kicked / max-duration / full） */
    private String reason;

    /**
     * 信令发起方用户 ID，仅下行由服务端按连接身份填充，客户端上行填了也会被丢弃。
     * {@code mute}/{@code state} 帧里若它等于接收者自己，前端要就地执行（主持人远程静音我）。
     */
    private Long fromUserId;

    /** 花名册，仅下行的 {@code roster} / {@code member-join} 携带（同群通话：roster 给新人，member-join 只带新来那一名） */
    private List<MeetingMember> members;

    /**
     * 花名册条目：「谁在会议里、处于什么状态」的服务端权威视图。
     * 昵称与头像由前端自己按 userId 取（前端本就加载过用户信息），每帧信令不重复搬运。
     */
    @Data
    public static class MeetingMember implements Serializable {

        @Serial
        private static final long serialVersionUID = 1L;

        private Long userId;

        /** 该成员进房那台设备的 deviceId，中继帧按它精确投递（同一人多端只有一端在会） */
        private String deviceId;

        /**
         * 该成员进房那条 WS 连接的 sessionId（连接级唯一，同浏览器多标签页共用 deviceId 区分不开）。
         * 服务端在连接断开补偿时按它核对「断的是不是会在的那条连接」；下发给客户端无害。
         */
        private String sessionId;

        /** ACTIVE（会议里没有振铃态，凭码即入）；保留字段与群通话同形，便于将来加邀请制 */
        private String status;

        private Boolean muted;

        private Boolean cameraOff;

        private Boolean sharing;

        /** 主持人已批准的开视频许可（非 floor 也能传画面）；null/false 都视为未批准 */
        private Boolean videoAllowed;

        /** 主持人已批准的投屏许可；服务端在 state 帧上闸：未批准者自报 sharing=true 会被拒收 */
        private Boolean shareAllowed;

        /** 进房时间戳（毫秒），用于花名册排序与「谁先进房」的展示 */
        private long joinedAt;
    }
}
