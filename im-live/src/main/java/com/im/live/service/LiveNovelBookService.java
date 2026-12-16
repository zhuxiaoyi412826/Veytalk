package com.im.live.service;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.im.live.dto.req.NovelBookCreateRequest;
import com.im.live.dto.req.NovelChapterMoveRequest;
import com.im.live.dto.req.NovelChapterUpdateRequest;
import com.im.live.dto.req.NovelChaptersAppendRequest;
import com.im.live.dto.vo.NovelBookItemVO;
import com.im.live.dto.vo.NovelChapterVO;

import java.util.List;

/**
 * 小说板块的<b>书籍维度</b>服务（用户侧）：书城按书分页、点书取章节网格、建书与分批追加章节。
 *
 * <p>与 {@link LiveNovelService}（章节维度：单篇的读写、阅读器详情）互补——书城列表走这里，
 * 点进某一章读正文仍走 {@code LiveNovelService.detail}（{@code GET /api/live/novel/{id}}），
 * 因为正文是 LONGTEXT，只能按需单取，不随书/章节列表下发。
 *
 * <p>只管用户侧，后台侧走 {@code WorkAdminSpiImpl}，分工理由同 {@link LiveNovelService}。
 */
public interface LiveNovelBookService {

    /**
     * 书城信息流分页：真正的书 ∪ 单篇（{@code book_id=0} 伪装成 {@code chapterCount=1} 的单章书），
     * 统一按发布时间/热度排序。<b>不取任何正文</b>。公开书城过滤已隐藏（hidden=1），「我的」含已隐藏；其余参数口径同 {@link LiveNovelService#page}。
     */
    Page<NovelBookItemVO> pageBooks(long current, long size, String category, String keyword, String sort, boolean mine);

    /**
     * 单本书的详情（章节页头部与阅读页 meta 用）：书名/分类/摘要/封面/作者/章节数/字数。
     * <b>不取正文</b>。书不存在、已下架或作者已隐藏（非作者）回 {@code NOT_FOUND}；{@code bookId<=0}（单篇）也回 {@code NOT_FOUND}。
     */
    NovelBookItemVO getBook(Long bookId);

    /**
     * 一本书的章节网格：{@code book_id=bookId} 的章节按 {@code sort} 升序（同值回退雪花 {@code id}
     * 升序即创建先后），<b>不含正文</b>。
     *
     * <p>书不存在或已下架回 {@code NOT_FOUND}（与用户端「任何入口都看不到下架内容」同口径）；
     * {@code bookId<=0} 不是真书（单篇不进章节层），回空列表。
     */
    List<NovelChapterVO> listChapters(Long bookId);

    /**
     * 建书（只建壳：书名/分类/摘要/封面），作者取当前登录用户，返回新书 ID。
     * 章节随后由 {@link #appendChapters} 分批追加。
     */
    Long createBook(NovelBookCreateRequest request);

    /**
     * 往一本书追加<b>一批</b>章节（仅作者本人）：一个事务内把整批章节落库，再原子回写书的
     * {@code chapter_count/word_count}。返回本批实际追加的章节数。
     *
     * <p>批可带插入锚点 {@code afterChapterId}：整批插到锚点章后面（缺省追加书尾），
     * 新章 sort 取中点法落位，挤不出时事务内重排该书。
     *
     * <p>书不存在回 {@code NOT_FOUND}，非本人回 {@code FORBIDDEN}；批内任一章正文超
     * {@code LiveNovel.CONTENT_MAX} 即整批拒绝（不截断、不落半本书）；锚点章不属于这本书也整批拒绝。
     */
    int appendChapters(Long bookId, NovelChaptersAppendRequest request);

    /**
     * 修改单章（仅作者本人）：整章替换标题/正文，服务端重算该章字数/字节数并把字数差
     * 回写进书壳 {@code word_count} 汇总（不改分类/隐藏/下架态，那些归书壳与既有端点管）。
     *
     * <p>书不存在回 {@code NOT_FOUND}，非本人回 {@code FORBIDDEN}；章节不存在或
     * {@code book_id} 与路径 bookId 对不上（含单篇行）回 {@code NOT_FOUND}，防猜 URL 改到别的书。
     */
    void updateChapter(Long bookId, Long chapterId, NovelChapterUpdateRequest request);

    /**
     * 移动单章（仅作者本人）：把一章挪到同书另一章的前面或后面（beforeChapterId /
     * afterChapterId 二选一，都填或都不填拒绝）。新 sort 取目标位置两邻中点，
     * 挤不出时事务内重排该书后再落位；已在目标位置/书只有一章幂等直接返回。
     *
     * <p>校验口径同 {@link #updateChapter}：书不存在 {@code NOT_FOUND}、非本人 {@code FORBIDDEN}、
     * 章节或锚点章不属于这本书 {@code NOT_FOUND}。
     */
    void moveChapter(Long bookId, Long chapterId, NovelChapterMoveRequest request);

    /**
     * 删除单章（仅作者本人，<b>逻辑删除</b>）：读者与作者均不再可见，行还在库里，
     * 误删可由后台恢复。删的是<b>已发布章</b>才原子回写书壳 {@code chapter_count - 1} 与
     * {@code word_count} 减去该章字数（{@code GREATEST(0,…)} 兜下溢）；草稿章本就没计入，删了不回卷。
     * 校验口径同 {@link #updateChapter}。
     */
    void deleteChapter(Long bookId, Long chapterId);

    /**
     * 发布草稿章（V1.0.21，仅作者本人）：{@code status 0→1}，同时把该章字数/章数补记进书壳汇总。
     * 章不存在或不属于这本书回 {@code NOT_FOUND}，非本人回 {@code FORBIDDEN}，已发布幂等不写库。
     */
    void publishChapter(Long bookId, Long chapterId);

    /**
     * 定时发布扫描（V1.0.21，由 {@code NovelDraftPublishTask} 每分钟调一次）：把
     * {@code status=0 AND publish_at<=now} 的草稿章转正式发布并按书聚合回卷书壳计数。
     * 返回本次发布的章数；单批上限 200，积压时下批继续消化。
     */
    int publishDueDrafts();

    /**
     * EPUB 导入（V1.0.21，仅作者本人）：服务端用 {@code java.util.zip} 解析 EPUB（container.xml →
     * OPF → spine 章节顺序），HTML 去标签转纯文本后分批落进这本已建好的书（全部正常状态）。
     * 零新依赖；返回实际导入的章数。解析失败/空书回 {@code BAD_REQUEST}。
     */
    int importEpub(Long bookId, org.springframework.web.multipart.MultipartFile file);

    /**
     * 隐藏/取消隐藏整本书（仅作者本人）：同步把该书全部章节行的 {@code hidden} 刷成同值
     *（章节详情只看章节自身的 hidden、不联查书表，不级联就会从章节阅读页漏出去）。
     * 隐藏后书城/书详情/章节网格对非作者均 {@code NOT_FOUND}，作者本人可进；状态未变幂等不写库。
     */
    void updateHidden(Long bookId, boolean hidden);

    /**
     * 改分类整本书（仅作者本人）：把书改挂到另一个启用的小说分类下；category 须为启用字典项，
     * 分类未变幂等不写库。只改书壳的分类，章节行的 category 不参与书城筛选（书城按书展示）。
     */
    void updateCategory(Long bookId, String category);

    /**
     * 作者自助下架整本书（仅作者本人）：书与其全部章节行 {@code status} 置 {@code STATUS_OFF}。
     * 下架后连作者本人也看不到（getBook/listChapters 对 status!=1 一律 {@code NOT_FOUND}）；
     * <b>不提供自助恢复</b>，恢复上架只能走后台。已下架幂等不写库。
     */
    void offline(Long bookId);
}
