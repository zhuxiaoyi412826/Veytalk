package com.im.live.task;

import com.im.live.service.LiveNovelBookService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 小说草稿定时发布（V1.0.21）：每分钟扫一批 {@code status=0 AND publish_at<=now} 的草稿章，
 * 转正式发布并按书回卷书壳计数（落在 {@link LiveNovelBookService#publishDueDrafts()} 的事务里）。
 *
 * <p>60 秒节拍是「定时发布」语义够用的精度；单批 200 章，积压时下批继续消化。
 * 吞异常的理由同 {@link LivePkTask}：调度线程里抛出未捕获异常会让后续执行静默停摆，
 * 表现为「预约的章节永远发不出去」而日志里没有线索。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class NovelDraftPublishTask {

    private final LiveNovelBookService bookService;

    @Scheduled(fixedDelay = 60_000L)
    public void tick() {
        try {
            int published = bookService.publishDueDrafts();
            if (published > 0) {
                log.info("草稿定时发布: {} 章", published);
            }
        } catch (Exception e) {
            log.error("草稿定时发布异常", e);
        }
    }
}
