package com.im.file.transcode;

import com.im.common.config.ImProperties;
import com.im.file.entity.FileEntity;
import com.im.file.enums.FileBizType;
import com.im.file.mapper.FileMapper;
import com.im.file.storage.FileStorage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 启动存量回填：服务就绪后把 {@code im_file} 里已有的视频逐条重新提交转码，
 * 一次性修好上线前已经传上去、当前「有音无画」的 HEVC 存量。
 *
 * <p>用 {@link ApplicationReadyEvent} 而非 {@code ApplicationRunner}：本模块与 im-common 的既有口径一致，
 * 且事件监听不依赖 spring-boot 的 Runner 排序机制，装配更轻。回填在就绪后跑，不影响健康检查就绪时机。
 *
 * <p>幂等且 fail-safe：真正要不要重转由 {@link VideoTranscodeService} 任务体里的 re-probe 决定——
 * 已是 H.264+mp4 的当场跳过，损坏文件探测失败即保留原片。{@code submit} 只是把任务投进线程池立即返回，
 * 所以本方法不会阻塞启动；ffmpeg 缺失时 {@code submit} 内部判活直接整体跳过，一个任务都不会白投。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class VideoTranscodeBackfillRunner {

    private final ImProperties imProperties;
    private final FileMapper fileMapper;
    private final FileStorage fileStorage;
    private final VideoTranscodeService videoTranscodeService;

    @EventListener(ApplicationReadyEvent.class)
    public void backfill() {
        ImProperties.File.Transcode cfg = imProperties.getFile().getTranscode();
        if (!cfg.isEnabled() || !cfg.isBackfillOnStart()) {
            return;
        }
        List<FileEntity> files = fileMapper.selectByBizTypesForStorage(
                List.of(FileBizType.VIDEO.getCode(), FileBizType.MOMENT_VIDEO.getCode()),
                fileStorage.type().getCode());
        if (files.isEmpty()) {
            log.info("[转码回填] 无存量视频，跳过");
            return;
        }
        log.info("[转码回填] 启动回填开始，共 {} 条视频待探测（已可播的会自行跳过）", files.size());
        for (FileEntity file : files) {
            videoTranscodeService.submit(file);
        }
        log.info("[转码回填] 任务已投递完毕，转码在后台线程池异步进行");
    }
}
