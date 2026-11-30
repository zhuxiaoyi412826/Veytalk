package com.im.live.service;

import com.im.common.constant.RedisKeys;
import com.im.common.util.RedisUtil;
import com.im.live.config.LiveProperties;
import com.im.live.entity.LiveRoom;
import com.im.live.mapper.LiveRoomMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.Map;

/**
 * 手机开播（方案 B：WHIP / WebRTC，媒体服务器为 MediaMTX）的推流鉴权与断流处理。
 *
 * <p>与 SRS 的 {@code http_hooks}（回调后凭 {@code code:0/1} 放行）不同，MediaMTX 用「推流鉴权」模型：
 * 每次 publish/read 前向 {@code authHTTPAddress} POST 一条 {@code {action,path,protocol,id,...}}，
 * 后端以 <b>HTTP 状态码</b>裁决——2xx 放行、401/403 拒绝。本服务负责两件事：
 * <ol>
 *   <li><b>publish 鉴权</b>：{@code path=live/{roomId}_{streamKey}} 必须对得上一个正在直播的 camera 房、
 *       streamKey 逐字相等，再用 Redis SETNX 抢单流锁（同房间第二路直接拒）；放行时记下该 path 供关播踢流。</li>
 *   <li><b>read 放行</b>：对外播放地址已带 Nginx 签名，未签名根本到不了 MediaMTX，故播放鉴权一律放行。</li>
 * </ol>
 *
 * <p>断流关播默认走心跳超时兜底（{@link LiveRoomService#closeInternal}）；MediaMTX 的 {@code runOnUnpublish}
 * 是可选的实时方案，见 {@link #unpublish(String)}。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LiveMediaAuthService {

    private final LiveProperties properties;
    private final RedisUtil redisUtil;
    private final LiveRoomMapper roomMapper;
    private final LiveRoomService roomService;

    /**
     * MediaMTX 鉴权裁决：返回 {@code true} → HTTP 200 放行，{@code false} → 401 拒绝。
     *
     * @param secret {@code authHTTPAddress} 上拼的 {@code ?secret=}；配置留空则不校验（本机自测环境）
     * @param body   MediaMTX 请求体（{@code action/path/protocol/id/query...}）
     */
    public boolean authorize(String secret, Map<String, Object> body) {
        if (!hookSecretOk(secret)) {
            log.warn("MediaMTX 鉴权被拒: secret 不匹配");
            return false;
        }
        String action = str(body.get("action"));
        String path = str(body.get("path"));
        if (path == null || path.isBlank()) {
            return false;
        }
        // 播放类动作（read / hlsRead 等）一律放行：访问控制靠 Nginx 签名地址，不靠这里
        if (action != null && action.toLowerCase().contains("read")) {
            return true;
        }
        // 其余按推流处理：path 末段是 {roomId}_{streamKey}
        Long roomId = parseRoomId(path);
        if (roomId == null) {
            return false;
        }
        String stream = path.substring(path.lastIndexOf('/') + 1);
        LiveRoom room = roomMapper.selectById(roomId);
        if (room == null || !room.isLiving()) {
            return false;
        }
        if (!LiveRoom.SOURCE_CAMERA.equals(room.getSourceType())) {
            return reject(roomId, "not camera room");
        }
        String streamKey = room.getStreamKey();
        // 关播后 streamKey 置空，这里对空/不匹配即拒：老地址不能复活一场已结束的直播
        if (streamKey == null || !stream.equals(roomId + "_" + streamKey)) {
            return reject(roomId, "stream mismatch");
        }
        // 单流占用：SETNX 抢到才算第一个推流端；TTL 用心跳超时量级兜底，进程崩了也能自动释放
        Duration lockTtl = Duration.ofSeconds(
                (long) properties.getHeartbeatSeconds() * properties.getHeartbeatTimeoutFactor());
        if (!redisUtil.setIfAbsent(RedisKeys.liveMediaPublisher(roomId), path, lockTtl)) {
            return reject(roomId, "already publishing");
        }
        // 记下当前推流 path，供关播按 path 找 webrtcsession 踢流。TTL 覆盖一场直播上限
        redisUtil.set(RedisKeys.liveMediaClient(roomId), path, Duration.ofHours(12));
        log.info("MediaMTX 推流鉴权通过: roomId={}, path={}", roomId, path);
        return true;
    }

    /**
     * 断流实时关播（可选，仅在 mediamtx.yml 配了 {@code runOnUnpublish} 时才会被调）。
     * 只认 path 解析出的 roomId；关播本身幂等（{@code closeInternal} 对非直播中房间直接返回）。
     */
    public void unpublish(String path) {
        if (path == null || path.isBlank()) {
            return;
        }
        Long roomId = parseRoomId(path);
        if (roomId == null) {
            return;
        }
        redisUtil.delete(RedisKeys.liveMediaPublisher(roomId));
        redisUtil.delete(RedisKeys.liveMediaClient(roomId));
        roomService.closeInternal(roomId, "mtx-unpublish");
        log.info("MediaMTX 断流自动关播: roomId={}, path={}", roomId, path);
    }

    /* ==================== 内部 ==================== */

    private boolean hookSecretOk(String secret) {
        String configured = properties.getMtxHookSecret();
        // 未配密钥 = 不校验（自测：鉴权端点仅被本机 MediaMTX 经 127.0.0.1 调用）；配了则必须逐字相等
        return configured == null || configured.isBlank() || configured.equals(secret);
    }

    /** 从 MediaMTX path（{@code live/{roomId}_{streamKey}}）取末段的 roomId；取不到返回 null */
    private Long parseRoomId(String path) {
        String stream = path.substring(path.lastIndexOf('/') + 1);
        int idx = stream.indexOf('_');
        if (idx <= 0) {
            return null;
        }
        try {
            return Long.parseLong(stream.substring(0, idx));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private boolean reject(Long roomId, String reason) {
        log.info("MediaMTX 推流鉴权被拒: roomId={}, reason={}", roomId, reason);
        return false;
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }
}
