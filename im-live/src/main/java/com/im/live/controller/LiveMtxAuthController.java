package com.im.live.controller;

import com.im.live.service.LiveMediaAuthService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 手机开播（方案 B：WHIP / MediaMTX）的媒体服务器鉴权端点。
 *
 * <p><b>匿名可达</b>：这是 MediaMTX 自己发起的机器对机器 POST，没有、也不可能有主播登录态，故不加
 * {@code @SaCheckLogin}，并在 {@code SaTokenConfigure} 白名单放行 {@code /api/live/mtx/**}。安全：MediaMTX
 * 只在本机经 127.0.0.1 调用本接口，可选再叠 {@code ?secret=} 兜底（见 {@link LiveMediaAuthService}）。
 *
 * <p>返回值是 MediaMTX 认的 <b>HTTP 状态码</b>：200 放行、401 拒绝，无响应体。
 */
@Tag(name = "10-直播", description = "手机开播（WHIP/MediaMTX）的推流鉴权回调，机器对机器、匿名可达")
@RestController
@RequestMapping("/api/live/mtx")
@RequiredArgsConstructor
public class LiveMtxAuthController {

    private final LiveMediaAuthService authService;

    @Operation(summary = "推流/播放鉴权（MediaMTX authHTTPAddress）",
            description = "MediaMTX 每次 publish/read 前回调：publish 校验 path↔直播中 camera 房并抢单流锁，read 放行；200 放行、401 拒绝")
    @PostMapping("/auth")
    public ResponseEntity<Void> auth(@RequestParam(value = "secret", required = false) String secret,
                                     @RequestBody Map<String, Object> body) {
        return authService.authorize(secret, body)
                ? ResponseEntity.ok().build()
                : ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
    }

    @Operation(summary = "断流关播回调（MediaMTX runOnUnpublish，可选）",
            description = "仅在 mediamtx.yml 配了 runOnUnpublish 时启用：MediaMTX 推流断开时 POST path，后端幂等内部关播；始终回 200 不干扰媒体服务器")
    @PostMapping("/unpublish")
    public ResponseEntity<Void> unpublish(@RequestParam(value = "path", required = false) String path) {
        authService.unpublish(path);
        return ResponseEntity.ok().build();
    }
}
