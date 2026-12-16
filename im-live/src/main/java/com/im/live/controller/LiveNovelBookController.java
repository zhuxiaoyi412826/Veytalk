package com.im.live.controller;

import cn.dev33.satoken.annotation.SaCheckLogin;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.im.common.api.Result;
import com.im.common.security.ratelimit.RateLimit;
import com.im.live.dto.req.NovelBookCreateRequest;
import com.im.live.dto.req.NovelChapterMoveRequest;
import com.im.live.dto.req.NovelChapterUpdateRequest;
import com.im.live.dto.req.NovelChaptersAppendRequest;
import com.im.live.dto.vo.NovelBookItemVO;
import com.im.live.dto.vo.NovelChapterVO;
import com.im.live.service.LiveNovelBookService;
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

/**
 * 直播页「小说」板块的<b>书籍维度</b> REST 接口：书城分页、章节网格、建书与分批追加章节。
 *
 * <p>挂在 {@code /api/live/novel/book}，与章节维度的 {@link LiveNovelController}（{@code /api/live/novel}）
 * 分开：书城按书展示走这里，点进某一章读正文仍走 {@code GET /api/live/novel/{id}}（正文是 LONGTEXT，
 * 只能按需单取）。两者路径段数不同（{@code /book/page} 两段 vs {@code /{id}} 一段），不存在路由歧义。
 *
 * <p><b>限流是本次改造的重点</b>：老的逐章 {@code POST /api/live/novel} 是 10/60s，导入超过约 8 章就撞限流。
 * 建书与追加章节各用独立 key、放宽到 200/60s——整本导入改成「建书一次 + 分批追加」，一批塞多章，
 * 一本几百章的书也就十几次请求，远在配额内。
 */
@Tag(name = "10-直播", description = "小说书籍：书城分页、章节网格、建书与分批追加章节")
@RestController
@RequestMapping("/api/live/novel/book")
@RequiredArgsConstructor
@SaCheckLogin
public class LiveNovelBookController {

    private final LiveNovelBookService bookService;

    @Operation(summary = "书城分页",
            description = "按书展示：真正的书 ∪ 单篇（book_id=0 伪装成单章书），<b>响应不含正文</b>；category 精确过滤、keyword 只搜书名、sort=hot 按热度（阅读+点赞合并计分，V1.0.21）否则按时间、mine=true 只看本人")
    @GetMapping("/page")
    public Result<Page<NovelBookItemVO>> page(@RequestParam(defaultValue = "1") long current,
                                              @RequestParam(defaultValue = "15") long size,
                                              @RequestParam(required = false) String category,
                                              @RequestParam(required = false) String keyword,
                                              @RequestParam(required = false) String sort,
                                              @RequestParam(defaultValue = "false") boolean mine) {
        return Result.ok(bookService.pageBooks(current, Math.min(size, 100), category, keyword, sort, mine));
    }

    @Operation(summary = "书籍详情",
            description = "单本书的书壳信息（书名/分类/摘要/封面/作者/章节数/字数），<b>不含正文</b>；章节页头部与阅读页 meta 用。书不存在或已下架回 NOT_FOUND")
    @GetMapping("/{bookId}")
    public Result<NovelBookItemVO> book(@PathVariable("bookId") Long bookId) {
        return Result.ok(bookService.getBook(bookId));
    }

    @Operation(summary = "章节网格",
            description = "点进一本书取它的章节列表（按自定义章序 sort 升序，同值回退创建先后，<b>不含正文</b>）；作者视角含草稿章（status=0，带 volume/status/publishAt，前端按卷分组），读者只见正常章。点某一章再走 GET /api/live/novel/{id} 取正文。书不存在或已下架回 NOT_FOUND")
    @GetMapping("/{bookId}/chapters")
    public Result<List<NovelChapterVO>> chapters(@PathVariable("bookId") Long bookId) {
        return Result.ok(bookService.listChapters(bookId));
    }

    @Operation(summary = "建书",
            description = "只建书的壳（书名/分类/摘要/封面），返回新书 ID；章节随后分批追加。整本导入的第一步")
    @RateLimit(count = 200, seconds = 60, dimension = RateLimit.Dimension.USER, key = "live.novel.book.create")
    @PostMapping
    public Result<Long> createBook(@RequestBody @Valid NovelBookCreateRequest request) {
        return Result.ok(bookService.createBook(request));
    }

    @Operation(summary = "追加章节",
            description = "往一本书追加一批章节（仅作者本人），一个事务内落库并回写书的章节数/字数；每章正文仍受 20 万字符上限约束。整本导入按累计正文长度分批反复调本接口；带 afterChapterId 则整批插到该章后面（缺省追加书尾）")
    @RateLimit(count = 200, seconds = 60, dimension = RateLimit.Dimension.USER, key = "live.novel.book.append")
    @PostMapping("/{bookId}/chapters")
    public Result<Integer> appendChapters(@PathVariable("bookId") Long bookId,
                                          @RequestBody @Valid NovelChaptersAppendRequest request) {
        return Result.ok(bookService.appendChapters(bookId, request));
    }

    @Operation(summary = "修改章节",
            description = "仅作者本人：修改已发布章节的标题/正文（整章替换），服务端重算该章字数并把差值回写进书壳总字数；分类/隐藏/下架态不变，章节须真属于这本书")
    @RateLimit(count = 30, seconds = 60, dimension = RateLimit.Dimension.USER, key = "live.novel.book.chapter.update")
    @PutMapping("/{bookId}/chapters/{chapterId}")
    public Result<Void> updateChapter(@PathVariable("bookId") Long bookId,
                                      @PathVariable("chapterId") Long chapterId,
                                      @RequestBody @Valid NovelChapterUpdateRequest request) {
        bookService.updateChapter(bookId, chapterId, request);
        return Result.ok();
    }

    @Operation(summary = "移动章节",
            description = "仅作者本人：把一章挪到同书另一章的前面或后面（beforeChapterId/afterChapterId 二选一；章节页 ↑↓ 即挪到相邻章前/后），新顺序取两邻中点落位、挤不出时事务内重排该书；已在目标位置幂等")
    @RateLimit(count = 120, seconds = 60, dimension = RateLimit.Dimension.USER, key = "live.novel.book.chapter.move")
    @PutMapping("/{bookId}/chapters/{chapterId}/move")
    public Result<Void> moveChapter(@PathVariable("bookId") Long bookId,
                                    @PathVariable("chapterId") Long chapterId,
                                    @RequestBody @Valid NovelChapterMoveRequest request) {
        bookService.moveChapter(bookId, chapterId, request);
        return Result.ok();
    }

    @Operation(summary = "删除章节",
            description = "仅作者本人：逻辑删除一章（读者与作者均不再可见，行还在库里、误删可由后台恢复），并原子回写书壳章节数/总字数（草稿章没计入、不回卷）；章节须真属于这本书")
    @RateLimit(count = 30, seconds = 60, dimension = RateLimit.Dimension.USER, key = "live.novel.book.chapter.delete")
    @DeleteMapping("/{bookId}/chapters/{chapterId}")
    public Result<Void> deleteChapter(@PathVariable("bookId") Long bookId,
                                      @PathVariable("chapterId") Long chapterId) {
        bookService.deleteChapter(bookId, chapterId);
        return Result.ok();
    }

    @Operation(summary = "发布草稿章节",
            description = "仅作者本人（V1.0.21 草稿箱）：把 status=0 的草稿章转正式发布并补记书壳章节数/字数；已发布幂等，已下架章请走后台恢复")
    @RateLimit(count = 60, seconds = 60, dimension = RateLimit.Dimension.USER, key = "live.novel.book.chapter.publish")
    @PutMapping("/{bookId}/chapters/{chapterId}/publish")
    public Result<Void> publishChapter(@PathVariable("bookId") Long bookId,
                                       @PathVariable("chapterId") Long chapterId) {
        bookService.publishChapter(bookId, chapterId);
        return Result.ok();
    }

    @Operation(summary = "EPUB 导入章节",
            description = "仅作者本人（V1.0.21）：往已建好的书里导入整本 EPUB——服务端解包按 spine 章序转纯文本分批落库（全部正常发布）。≤64MB、≤2000 章；解析失败/空书回 BAD_REQUEST")
    @RateLimit(count = 10, seconds = 60, dimension = RateLimit.Dimension.USER, key = "live.novel.book.import.epub")
    @PostMapping(value = "/{bookId}/import/epub", consumes = "multipart/form-data")
    public Result<Integer> importEpub(@PathVariable("bookId") Long bookId,
                                      @RequestParam("file") org.springframework.web.multipart.MultipartFile file) {
        return Result.ok(bookService.importEpub(bookId, file));
    }

    @Operation(summary = "隐藏/取消隐藏整本书",
            description = "仅作者本人：隐藏后书城/书详情/章节网格对非作者不可见（级联同步章节行），本人「我的」仍可见可进；状态未变幂等")
    @PutMapping("/{bookId}/hidden")
    public Result<Void> updateHidden(@PathVariable("bookId") Long bookId,
                                     @RequestParam("hidden") boolean hidden) {
        bookService.updateHidden(bookId, hidden);
        return Result.ok();
    }

    @Operation(summary = "作者自助下架整本书",
            description = "仅作者本人：书与全部章节置已下架（status=2），下架后连作者本人也看不到；不提供自助恢复，恢复上架只能走后台；已下架幂等")
    @PutMapping("/{bookId}/offline")
    public Result<Void> offline(@PathVariable("bookId") Long bookId) {
        bookService.offline(bookId);
        return Result.ok();
    }

    @Operation(summary = "修改整本书分类",
            description = "仅作者本人：把书改挂到另一个启用的小说分类下；category 须是 /categories 里的启用项，停用/孤儿分类被拒；分类未变幂等")
    @PutMapping("/{bookId}/category")
    public Result<Void> updateCategory(@PathVariable("bookId") Long bookId,
                                       @RequestParam("category") String category) {
        bookService.updateCategory(bookId, category);
        return Result.ok();
    }
}
