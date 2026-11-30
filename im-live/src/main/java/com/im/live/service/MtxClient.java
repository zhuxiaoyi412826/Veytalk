package com.im.live.service;

import com.im.common.util.JsonUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * MediaMTX 管理 API 客户端（仅用于「主动踢流」这一件控制面小事）。
 *
 * <p>关播是主流程，踢流是尽力而为：主播点结束时房间状态已在库里翻成已结束、观众端随即黑屏，
 * 但 MediaMTX 上的 WebRTC 推流会话不会自己断——不踢会白耗一段带宽，推流端也会多推一会儿。
 * MediaMTX 没有 SRS 那种「按 client_id 直删」的接口，得先列会话再按 path 匹配：
 * {@code GET /v3/webrtcsessions/list} 找 {@code path} 命中的 {@code id}，逐个 {@code DELETE /v3/webrtcsessions/{id}}。
 *
 * <p>刻意不引第三方 HTTP 库：本模块只依赖 im-common，JDK {@link HttpClient} 足够。超时压到 1s 且不抛异常：
 * MediaMTX 不可达时不能把关播接口一起拖挂——不踢也能用（关播后 streamKey 置空、观众签名地址立即失效），
 * 靠 App 侧断开或心跳超时兜底即可。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MtxClient {

    /** 复用同一个 HttpClient（内部连接池线程安全），不为每次踢流新建 */
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(1))
            .build();

    private final JsonUtil json;

    /**
     * 关闭 MediaMTX 上某个 path 的 WebRTC 推流会话。尽力而为、失败不抛：任何异常只记 warn 后返回 {@code false}。
     *
     * @param apiBase MediaMTX 管理 API 基址（内网），形如 {@code http://127.0.0.1:9997}
     * @param path    推流路径（= WHIP 路径名），形如 {@code live/{roomId}_{streamKey}}
     */
    public boolean kick(String apiBase, String path) {
        if (apiBase == null || apiBase.isBlank() || path == null || path.isBlank()) {
            return false;
        }
        String base = apiBase.endsWith("/") ? apiBase.substring(0, apiBase.length() - 1) : apiBase;
        try {
            HttpResponse<String> listResp = send(HttpRequest.newBuilder(URI.create(base + "/v3/webrtcsessions/list"))
                    .timeout(Duration.ofSeconds(1)).GET().build());
            if (listResp == null || listResp.statusCode() / 100 != 2) {
                log.warn("MediaMTX 查询会话失败: path={}, status={}", path,
                        listResp == null ? "n/a" : listResp.statusCode());
                return false;
            }
            Object items = json.toMap(listResp.body()).get("items");
            if (!(items instanceof List<?> list)) {
                return false;
            }
            boolean kicked = false;
            for (Object o : list) {
                if (o instanceof Map<?, ?> item && path.equals(String.valueOf(item.get("path")))) {
                    Object id = item.get("id");
                    if (id != null && delete(base + "/v3/webrtcsessions/" + id)) {
                        kicked = true;
                    }
                }
            }
            if (kicked) {
                log.info("MediaMTX 踢流成功: path={}", path);
            }
            return kicked;
        } catch (Exception e) {
            // 连接失败、超时、URL 非法一律吞掉：踢流失败不该让关播报错
            log.warn("MediaMTX 踢流失败（忽略，靠 App 断开/心跳超时兜底）: path={}, err={}", path, e.toString());
            return false;
        }
    }

    private boolean delete(String url) throws Exception {
        HttpResponse<String> resp = send(HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(1)).DELETE().build());
        // MediaMTX 对已消失的会话也可能回幂等码，非 2xx 才当失败（多半是 API 地址或端口配错）
        if (resp == null || resp.statusCode() / 100 != 2) {
            log.warn("MediaMTX 删除会话返回非 2xx: url={}, status={}", url,
                    resp == null ? "n/a" : resp.statusCode());
            return false;
        }
        return true;
    }

    private HttpResponse<String> send(HttpRequest req) throws Exception {
        try {
            return HTTP.send(req, HttpResponse.BodyHandlers.ofString());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw e;
        }
    }
}
