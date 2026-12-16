package com.im.live.controller;

import cn.dev33.satoken.annotation.SaCheckLogin;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.im.common.api.Result;
import com.im.common.security.ratelimit.RateLimit;
import com.im.live.dto.req.CommentAddRequest;
import com.im.live.dto.req.HistoryRecordRequest;
import com.im.live.dto.vo.WorkCommentVO;
import com.im.live.dto.vo.WorkInteractItemVO;
import com.im.live.dto.vo.WorkInteractStatusVO;
import com.im.live.service.WorkInteractionService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 全板块互动 REST 接口（V1.0.21）：收藏 / 点赞 / 评论 / 浏览历史 / 小说续读进度。
 *
 * <p>统一挂 {@code /api/live/interaction}：五个板块共用一套，board 走路径段
 * （video / image / music / article / novel / novel_book），不再每板块复制一组 CRUD。
 *
 * <p>信息流卡片渲染完一页后调一次 {@code GET /status} 批量补互动态；历史上报由前端在
 * 点开内容时静默发送（小说阅读页另带 progress 节流上报），都按用户维度限流防刷。
 */
@Tag(name = "10-直播", description = "全板块互动：收藏、点赞、评论、浏览历史与小说跨设备续读进度")
@RestController
@RequestMapping("/api/live/interaction")
@RequiredArgsConstructor
@SaCheckLogin
public class WorkInteractionController {

    private final WorkInteractionService interactionService;

    @Operation(summary = "收藏/取消收藏（toggle）",
            description = "board 定位板块、targetId 定位作品，返回操作后是否已收藏；收藏行带服务端反查的标题/封面快照。书架收藏即 board=novel_book")
    @RateLimit(count = 120, seconds = 60, dimension = RateLimit.Dimension.USER, key = "live.interaction.favorite")
    @PutMapping("/{board}/{targetId}/favorite")
    public Result<Boolean> toggleFavorite(@PathVariable String board, @PathVariable Long targetId) {
        return Result.ok(interactionService.toggleFavorite(board, targetId));
    }

    @Operation(summary = "点赞/取消点赞（toggle）",
            description = "同事务内对目标表 like_count 原子 ±1；novel=章节/单篇点赞，novel_book=书籍推荐票（同一口径）")
    @RateLimit(count = 120, seconds = 60, dimension = RateLimit.Dimension.USER, key = "live.interaction.like")
    @PutMapping("/{board}/{targetId}/like")
    public Result<Boolean> toggleLike(@PathVariable String board, @PathVariable Long targetId) {
        return Result.ok(interactionService.toggleLike(board, targetId));
    }

    @Operation(summary = "批量查互动状态",
            description = "信息流卡片渲染后按 board + ids（≤100）一次补齐当页的收藏/点赞态与点赞数；key 为目标 ID")
    @GetMapping("/status")
    public Result<Map<Long, WorkInteractStatusVO>> status(@RequestParam String board,
                                                          @RequestParam List<Long> ids) {
        return Result.ok(interactionService.statusBatch(board, ids));
    }

    @Operation(summary = "发表评论/回复",
            description = "content 必填 ≤500 字；回复带 parentId（楼中楼归一到顶层评论，仅记被回复人）；返回补全昵称头像的完整行")
    @RateLimit(count = 20, seconds = 60, dimension = RateLimit.Dimension.USER, key = "live.interaction.comment.add")
    @PostMapping("/{board}/{targetId}/comments")
    public Result<WorkCommentVO> addComment(@PathVariable String board, @PathVariable Long targetId,
                                            @Valid @RequestBody CommentAddRequest request) {
        return Result.ok(interactionService.addComment(board, targetId, request));
    }

    @Operation(summary = "评论区分页",
            description = "按评论时间升序（雪花 ID 即时间序），一级与楼中楼一起返回，前端按 parentId 分组缩进；仅正常状态可见")
    @GetMapping("/{board}/{targetId}/comments")
    public Result<Page<WorkCommentVO>> pageComments(@PathVariable String board, @PathVariable Long targetId,
                                                    @RequestParam(defaultValue = "1") long current,
                                                    @RequestParam(defaultValue = "20") long size) {
        return Result.ok(interactionService.pageComments(board, targetId, current, Math.min(size, 50)));
    }

    @Operation(summary = "删除自己的评论",
            description = "逻辑删；删不存在的 ID 幂等返回成功，他人评论回 FORBIDDEN")
    @RateLimit(count = 60, seconds = 60, dimension = RateLimit.Dimension.USER, key = "live.interaction.comment.delete")
    @DeleteMapping("/comments/{id}")
    public Result<Void> deleteComment(@PathVariable Long id) {
        interactionService.deleteComment(id);
        return Result.ok();
    }

    @Operation(summary = "浏览历史上报（upsert）",
            description = "同 (board,targetId) 重复上报只把最近浏览时间顶新；小说章节另带 bookId + 章内 progress(0~100)，兼作跨设备续读进度")
    @RateLimit(count = 300, seconds = 60, dimension = RateLimit.Dimension.USER, key = "live.interaction.history")
    @PostMapping("/history")
    public Result<Void> recordHistory(@Valid @RequestBody HistoryRecordRequest request) {
        interactionService.recordHistory(request);
        return Result.ok();
    }

    @Operation(summary = "我的收藏分页",
            description = "board 空则全板块，按收藏时间倒序；行内快照标题/封面 + board/targetId 定位，点击现查目标")
    @GetMapping("/favorites")
    public Result<Page<WorkInteractItemVO>> pageFavorites(@RequestParam(required = false) String board,
                                                          @RequestParam(defaultValue = "1") long current,
                                                          @RequestParam(defaultValue = "15") long size) {
        return Result.ok(interactionService.pageFavorites(board, current, Math.min(size, 50)));
    }

    @Operation(summary = "浏览历史分页",
            description = "board 空则全板块，按最近浏览时间倒序；同人同目标只留一行")
    @GetMapping("/history")
    public Result<Page<WorkInteractItemVO>> pageHistory(@RequestParam(required = false) String board,
                                                        @RequestParam(defaultValue = "1") long current,
                                                        @RequestParam(defaultValue = "15") long size) {
        return Result.ok(interactionService.pageHistory(board, current, Math.min(size, 50)));
    }

    @Operation(summary = "清空浏览历史",
            description = "物理删（自己的隐私数据）；board 空则全板块清")
    @RateLimit(count = 10, seconds = 60, dimension = RateLimit.Dimension.USER, key = "live.interaction.history.clear")
    @DeleteMapping("/history")
    public Result<Void> clearHistory(@RequestParam(required = false) String board) {
        interactionService.clearHistory(board);
        return Result.ok();
    }

    @Operation(summary = "小说按书查续读进度",
            description = "返回该书最近一次浏览的章节行与章内百分比（跨设备一致）；没读过回 data=null")
    @GetMapping("/progress")
    public Result<WorkInteractItemVO> getNovelProgress(@RequestParam Long bookId) {
        return Result.ok(interactionService.getNovelProgress(bookId));
    }

    @Operation(summary = "现查目标打开信息",
            description = "收藏/历史列表点击时用：快照不含 imageUrls/fileUrl 等打开字段，按 board 现查目标行的最小集；目标已删回 NOT_FOUND，前端提示并刷新列表")
    @GetMapping("/target/{board}/{targetId}")
    public Result<Map<String, Object>> target(@PathVariable String board, @PathVariable Long targetId) {
        return Result.ok(interactionService.getTarget(board, targetId));
    }
}
