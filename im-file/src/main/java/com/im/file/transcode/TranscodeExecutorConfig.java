package com.im.file.transcode;

import com.im.common.config.ImProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/**
 * 转码线程池。
 *
 * <p>为什么单独一个池而不是复用 Spring 的 applicationTaskExecutor：libx264 软编是 CPU 密集
 * 且单条要跑几分钟的任务，混进通用池会把别的异步业务一起饿死；独立池还能用
 * {@code im.file.transcode.concurrency} 精确控制同时转码路数（默认 1，防止打满服务器 CPU）。
 *
 * <p>队列刻意有界且拒绝策略用默认的 Abort（抛 {@link java.util.concurrent.RejectedExecutionException}）：
 * 队满说明转码已经积压，第 N+1 条排队用户等得起就等、等不起保留原片也比无界堆积把整台机器拖垮好，
 * 由 {@link VideoTranscodeService#submit} 捕获后放弃并记 warn。
 */
@Configuration
public class TranscodeExecutorConfig {

    /** 有界排队上限：单路转码数分钟，200 条排队已够消化大半天，再排队不如直接放弃保原片 */
    private static final int QUEUE_CAPACITY = 200;

    @Bean
    public ThreadPoolTaskExecutor transcodeExecutor(ImProperties imProperties) {
        int concurrency = Math.max(1, imProperties.getFile().getTranscode().getConcurrency());
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(concurrency);
        executor.setMaxPoolSize(concurrency);
        executor.setQueueCapacity(QUEUE_CAPACITY);
        executor.setThreadNamePrefix("transcode-");
        // 优雅停机：正在转的任务给它最多 60 秒收尾，收不了尾就放弃——原片还在，下次启动的 backfill 会补
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(60);
        executor.initialize();
        return executor;
    }
}
