package com.im.file.transcode;

import com.im.common.config.ImProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * ffmpeg 执行器：把任意输入视频转成浏览器通用的 H.264+AAC faststart MP4。
 *
 * <p>输出参数口径：{@code libx264 + yuv420p + aac 128k + +faststart} 是浏览器兼容的最小充分集——
 * {@code yuv420p} 缺了它 Safari 与部分安卓内核会黑屏，{@code +faststart} 缺了它
 * {@code <video>} 拖拽进度条要等整个文件下完才响应。高度超过 {@code max-height} 时按比例
 * 缩到上限（宽度取 -2 保证 yuv420p 要求的偶数），既是画质兜底更是服务器体积兜底。
 *
 * <p>不做多码率阶梯、不改帧率：一次软编归一就够本模块的用途，参数越多失败面越大。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class FfmpegRunner {

    private final ImProperties imProperties;

    /**
     * ffmpeg 是否可用（配置的路径或 PATH 上的 ffmpeg 能跑出 -version）。
     * 供 {@link VideoTranscodeService} 在提交前一次性判活，避免每条存量都空跑一趟下载。
     */
    public boolean isAvailable() {
        try {
            Process process = new ProcessBuilder(ffmpegExe(), "-version")
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start();
            return process.waitFor(15, TimeUnit.SECONDS) && process.exitValue() == 0;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 同步执行一次转码。
     *
     * @return 成功（退出码 0 且产物非空）返回 {@code true}；超时、非零退出、进程起不来都返回 {@code false}，
     *         调用方保留原片即可，这里不抛异常
     */
    public boolean transcode(Path input, Path output) {
        ImProperties.File.Transcode cfg = imProperties.getFile().getTranscode();
        List<String> cmd = new ArrayList<>(List.of(
                ffmpegExe(), "-nostdin", "-y",
                "-i", input.toString(),
                "-c:v", "libx264",
                "-preset", cfg.getPreset(),
                "-crf", String.valueOf(cfg.getCrf()),
                "-pix_fmt", "yuv420p"));
        if (cfg.getMaxHeight() > 0) {
            // 单引号是给 ffmpeg 自己的 filter 解析器看的（进程直启不过 shell），
            // 用来保护 min(1080,ih) 里那个逗号不被当成 filter 链分隔符
            cmd.add("-vf");
            cmd.add("scale=-2:'min(" + cfg.getMaxHeight() + ",ih)'");
        }
        cmd.addAll(List.of(
                "-c:a", "aac", "-b:a", "128k",
                "-movflags", "+faststart",
                output.toString()));
        Process process = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD);
            process = pb.start();
            if (!process.waitFor(cfg.getTimeoutSeconds(), TimeUnit.SECONDS)) {
                process.destroyForcibly();
                log.warn("[转码] ffmpeg 超时({}s)已强制结束，保留原片: input={}", cfg.getTimeoutSeconds(), input);
                return false;
            }
            if (process.exitValue() != 0) {
                log.warn("[转码] ffmpeg 退出码 {}，保留原片: input={}", process.exitValue(), input);
                return false;
            }
            // 个别损坏输入能让 ffmpeg 报 0 却产出 0 字节文件，产物校验必须跟足
            return Files.isRegularFile(output) && Files.size(output) > 0;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (Exception e) {
            log.warn("[转码] ffmpeg 启动失败（未安装或路径不对？），保留原片: err={}", e.getMessage());
            return false;
        } finally {
            if (process != null && process.isAlive()) {
                process.destroyForcibly();
            }
        }
    }

    private String ffmpegExe() {
        String path = imProperties.getFile().getTranscode().getFfmpegPath();
        return (path == null || path.isBlank()) ? "ffmpeg" : path;
    }
}
