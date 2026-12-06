package com.im.file.transcode;

import com.im.common.config.ImProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 媒体探测：调外部 ffprobe 读出视频轨 / 音频轨的编码名。
 *
 * <p>不引第三方 Java ffmpeg 库：本模块只关心「编码是什么、要不要转」这两个标量，
 * 为一个字段解析引入上百 KB 的依赖与本地库分发问题不值得，ProcessBuilder 调系统
 * ffprobe 一条命令就够，且与 {@link FfmpegRunner} 共用同一条「可执行文件从配置或 PATH 来」的路径口径。
 *
 * <p>全程 fail-safe：ffprobe 不存在、超时、非零退出都只归为 {@code unknown}，
 * 由调用方（{@link VideoTranscodeService}）决定放弃转码保留原片，绝不向上传播异常。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MediaProbe {

    /** 探测是元数据级读取，正常在秒级完成；给 60 秒上限只为兜住异常慢的磁盘 */
    private static final long PROBE_TIMEOUT_SECONDS = 60;

    /** 探测失败（ffprobe 缺失 / 超时 / 文件损坏读不出）时的编码名 */
    public static final String UNKNOWN = "unknown";

    /** 该轨不存在（如无声视频没有音频轨）时的编码名 */
    public static final String NONE = "none";

    private final ImProperties imProperties;

    /**
     * 一条媒体的轨编码信息。值全部小写：ffprobe 给出的是 {@code h264 / hevc / aac} 这类小写名。
     *
     * @param videoCodec 视频轨编码名，{@link #UNKNOWN} 表示探不出，{@link #NONE} 表示没有视频轨
     * @param audioCodec 音频轨编码名，取值口径同上
     */
    public record Codecs(String videoCodec, String audioCodec) {

        public static Codecs unknown() {
            return new Codecs(UNKNOWN, UNKNOWN);
        }
    }

    /**
     * 探测文件的第一视频轨与第一音频轨编码。
     *
     * @return 永不返回 {@code null}；探不出时相应轨为 {@link #UNKNOWN}
     */
    public Codecs probe(Path file) {
        String video = readCodec(file, "v:0");
        String audio = readCodec(file, "a:0");
        return new Codecs(video, audio);
    }

    /**
     * 判断 {@code (扩展名, 编码组合)} 是否已满足浏览器原生播放（H.264 + AAC 装在 mp4 里），
     * 满足则无需转码。
     *
     * <p>刻意只认这一种组合：HEVC/VP9/AV1、非 mp4 容器、探不出编码（文件损坏或 ffprobe 缺失）
     * 全部判「要转」——后者会随即在 {@link FfmpegRunner} 处失败并保留原片，代价只是一次多余的进程调用。
     * 无声视频（{@code audio=none}）算可播，浏览器 {@code <video>} 播 H.264 静像没问题。
     */
    public static boolean needsTranscode(String ext, Codecs codecs) {
        boolean browserPlayable = "mp4".equalsIgnoreCase(ext)
                && "h264".equals(codecs.videoCodec())
                && ("aac".equals(codecs.audioCodec()) || NONE.equals(codecs.audioCodec()));
        return !browserPlayable;
    }

    /**
     * 跑一次 ffprobe 取指定流的 codec_name，任何异常都折叠为 {@link #UNKNOWN}。
     */
    private String readCodec(Path file, String streamSelector) {
        String ffprobe = imProperties.getFile().getTranscode().getFfprobePath();
        String exe = (ffprobe == null || ffprobe.isBlank()) ? "ffprobe" : ffprobe;
        try {
            List<String> cmd = List.of(exe, "-v", "error",
                    "-select_streams", streamSelector,
                    "-show_entries", "stream=codec_name",
                    "-of", "csv=p=0",
                    file.toString());
            Process process = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
            if (!process.waitFor(PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                log.debug("[转码探测] ffprobe 超时: stream={}, file={}", streamSelector, file);
                return UNKNOWN;
            }
            if (process.exitValue() != 0) {
                log.debug("[转码探测] ffprobe 非零退出: stream={}, file={}, output={}", streamSelector, file, output);
                return UNKNOWN;
            }
            // 退出码 0 且输出为空：该类型流不存在（如无音频轨），与「探不出」是两回事
            if (output.isEmpty()) {
                return NONE;
            }
            return output.split("\r?\n")[0].trim().toLowerCase();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return UNKNOWN;
        } catch (Exception e) {
            // ffprobe 不在 PATH 上时 ProcessBuilder.start 抛 IOException，属于预期内的部署形态，只留 debug
            log.debug("[转码探测] ffprobe 执行失败: stream={}, file={}, err={}", streamSelector, file, e.getMessage());
            return UNKNOWN;
        }
    }
}
