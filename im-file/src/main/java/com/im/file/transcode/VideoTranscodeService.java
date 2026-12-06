package com.im.file.transcode;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.im.common.config.ImProperties;
import com.im.file.convert.FileConvert;
import com.im.file.entity.FileEntity;
import com.im.file.enums.FileBizType;
import com.im.file.mapper.FileMapper;
import com.im.file.storage.FileStorage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Service;
import org.springframework.util.DigestUtils;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.concurrent.RejectedExecutionException;

/**
 * 视频异步转码服务：上传落库后把非浏览器通用的视频统一转成 H.264+AAC MP4，
 * 转码成功后<b>原地替换</b>同一行 {@code im_file} 的 objectKey / ext / contentType / size / md5。
 *
 * <p>为什么替换字段而不是新增记录再改业务表：{@code im_live_video.file_url} 等下游引用的是
 * {@code /api/file/download/{fileId}}（按 fileId 取字节），原地换对象键让所有引用方零改动地
 * 拿到可播版本——这就是「不加列、不加表、不动任何业务表」的由来。
 *
 * <p>★ 全程 fail-safe，任何一环出问题都保留原片只记一次日志：
 * ffmpeg 缺失 → submit 前判活直接跳过；队满 → 放弃这条；下载 / 探测 / 编码 / 上传 / 更新失败 →
 * 捕获后返回；超时 → 杀进程返回。没有哪个分支值得让上传报错或服务起不来，
 * 最坏结果只是「这条视频维持现状（可能播不出）」，与上线前无区别。
 *
 * <p>幂等：任务体先重读行再探测，已是 H.264+mp4 的跳过，所以 backfill 每次重启重跑都安全，
 * 只补转上次没转成的。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class VideoTranscodeService {

    private final ImProperties imProperties;
    private final FileMapper fileMapper;
    private final FileStorage fileStorage;
    private final MediaProbe mediaProbe;
    private final FfmpegRunner ffmpegRunner;
    private final ThreadPoolTaskExecutor transcodeExecutor;

    /** ffmpeg 可用性判一次缓存到底：进程生命周期内 PATH 不会变，缺失就整体静默降级 */
    private volatile Boolean ffmpegAvailable;

    /**
     * 提交一条视频等待转码（立即返回，转码在独立线程池里跑）。
     *
     * <p>调用方保证 bizType 是视频类，这里只判开关与可用性——上传主链路绝不能被转码拖住或带崩，
     * 所以本方法不抛任何异常。
     */
    public void submit(FileEntity file) {
        if (file == null || file.getId() == null) {
            return;
        }
        if (!imProperties.getFile().getTranscode().isEnabled()) {
            return;
        }
        if (!isFfmpegAvailable()) {
            return;
        }
        try {
            transcodeExecutor.execute(() -> transcodeOne(file.getId()));
        } catch (RejectedExecutionException e) {
            log.warn("[转码] 队列已满，放弃本条转码并保留原片: fileId={}", file.getId());
        }
    }

    /**
     * 任务体：下载原片 → 探测 → 需要则转码 → 上传产物 → 原地更新元数据。
     * 任何异常都收口在这里，保原片退出。
     */
    private void transcodeOne(Long fileId) {
        ImProperties.File.Transcode cfg = imProperties.getFile().getTranscode();
        Path tmpDir;
        Path tmpIn = null;
        Path tmpOut = null;
        try {
            FileEntity file = fileMapper.selectById(fileId);
            if (file == null) {
                return;
            }
            // 存储实现换过（local ↔ minio）的旧行跳过：当前 fileStorage 摸不到那些字节
            if (!fileStorage.type().getCode().equals(file.getStorageType())) {
                log.debug("[转码] 存储实现不匹配，跳过: fileId={}, 记录={}, 当前={}",
                        fileId, file.getStorageType(), fileStorage.type().getCode());
                return;
            }
            tmpDir = Paths.get(cfg.getTmpDir());
            Files.createDirectories(tmpDir);
            String ext = file.getExt() == null ? "" : file.getExt().toLowerCase();

            tmpIn = Files.createTempFile(tmpDir, "in-" + fileId + "-", ext.isEmpty() ? ".bin" : "." + ext);
            try (InputStream in = fileStorage.download(file.getObjectKey());
                 OutputStream out = Files.newOutputStream(tmpIn)) {
                in.transferTo(out);
            }

            MediaProbe.Codecs codecs = mediaProbe.probe(tmpIn);
            if (!MediaProbe.needsTranscode(ext, codecs)) {
                log.debug("[转码] 已是浏览器可播格式，跳过: fileId={}, v={}, a={}",
                        fileId, codecs.videoCodec(), codecs.audioCodec());
                return;
            }

            tmpOut = tmpDir.resolve("out-" + fileId + "-" + System.nanoTime() + ".mp4");
            if (!ffmpegRunner.transcode(tmpIn, tmpOut)) {
                // 探不出编码的损坏文件（如上传截断）会稳定走到这里，日志给出可操作提示
                log.warn("[转码] 转码失败（文件损坏或 ffmpeg 异常？），保留原片: fileId={}, objectKey={}, v={}, a={}",
                        fileId, file.getObjectKey(), codecs.videoCodec(), codecs.audioCodec());
                return;
            }
            long newSize = Files.size(tmpOut);
            String newMd5;
            try (InputStream in = Files.newInputStream(tmpOut)) {
                newMd5 = DigestUtils.md5DigestAsHex(in);
            }

            String oldKey = file.getObjectKey();
            String newKey = FileConvert.newObjectKey("mp4");
            try (InputStream in = Files.newInputStream(tmpOut)) {
                fileStorage.upload(in, newSize, FileConvert.safeContentType("mp4"), newKey);
            }

            // update-strategy=not_null：只设要改的非空字段，其余列原样保留
            FileEntity patch = new FileEntity();
            patch.setId(fileId);
            patch.setObjectKey(newKey);
            patch.setExt("mp4");
            patch.setContentType(FileConvert.safeContentType("mp4"));
            patch.setSize(newSize);
            patch.setMd5(newMd5);
            fileMapper.updateById(patch);
            log.info("[转码] 完成，已原地替换: fileId={}, {} -> {}, size {} -> {} ({} -> {} 视频轨)",
                    fileId, oldKey, newKey, file.getSize(), newSize, codecs.videoCodec(), "h264");

            if (!cfg.isKeepOriginal()) {
                deleteOriginalIfUnused(oldKey, fileId, file.getStorageType());
            }
        } catch (Throwable t) {
            log.warn("[转码] 任务异常，保留原片: fileId={}, err={}", fileId, t.toString());
        } finally {
            deleteQuietly(tmpIn);
            deleteQuietly(tmpOut);
        }
    }

    /**
     * 秒传会让多行共享同一 objectKey，删除前必须确认没有别的未删行还在引用它。
     */
    private void deleteOriginalIfUnused(String oldKey, Long fileId, String storageType) {
        try {
            Long others = fileMapper.selectCount(Wrappers.<FileEntity>lambdaQuery()
                    .eq(FileEntity::getObjectKey, oldKey)
                    .eq(FileEntity::getStorageType, storageType)
                    .ne(FileEntity::getId, fileId));
            if (others != null && others > 0) {
                log.info("[转码] 原对象仍被 {} 行引用，不删除: objectKey={}", others, oldKey);
                return;
            }
            fileStorage.delete(oldKey);
            log.info("[转码] keepOriginal=false，已删除原对象: objectKey={}", oldKey);
        } catch (Exception e) {
            // 删除失败只是留了个孤儿对象，转码本身已成功，不值得再折腾
            log.warn("[转码] 删除原对象失败（忽略）: objectKey={}, err={}", oldKey, e.getMessage());
        }
    }

    private boolean isFfmpegAvailable() {
        Boolean cached = ffmpegAvailable;
        if (cached != null) {
            return cached;
        }
        synchronized (this) {
            if (ffmpegAvailable == null) {
                ffmpegAvailable = ffmpegRunner.isAvailable();
                if (!ffmpegAvailable) {
                    log.warn("[转码] 未找到可用的 ffmpeg（未安装或 im.file.transcode.ffmpeg-path 配错），"
                            + "视频转码整体停用、上传照常保留原片；HEVC 视频将退回「有音无画」现状");
                }
            }
            return ffmpegAvailable;
        }
    }

    private void deleteQuietly(Path path) {
        if (path == null) {
            return;
        }
        try {
            Files.deleteIfExists(path);
        } catch (IOException e) {
            log.debug("[转码] 临时文件清理失败（忽略）: {}", path);
        }
    }
}

