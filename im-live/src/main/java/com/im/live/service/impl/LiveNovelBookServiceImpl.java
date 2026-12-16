package com.im.live.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableFieldInfo;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.im.common.api.ResultCode;
import com.im.common.domain.UserBriefDTO;
import com.im.common.enums.WorkBoardType;
import com.im.common.exception.BusinessException;
import com.im.common.spi.UserQuerySpi;
import com.im.common.util.SecurityUtil;
import com.im.common.util.TextUtil;
import com.im.live.dto.req.NovelBookCreateRequest;
import com.im.live.dto.req.NovelChapterMoveRequest;
import com.im.live.dto.req.NovelChapterUpdateRequest;
import com.im.live.dto.req.NovelChaptersAppendRequest;
import com.im.live.dto.vo.NovelBookItemVO;
import com.im.live.dto.vo.NovelChapterVO;
import com.im.live.entity.LiveNovel;
import com.im.live.entity.LiveNovelBook;
import com.im.live.mapper.LiveNovelBookMapper;
import com.im.live.mapper.LiveNovelMapper;
import com.im.live.service.LiveNovelBookService;
import com.im.live.service.LiveVideoCategoryService;
import com.im.live.service.WorkAccessUrls;
import com.im.live.service.WorkRules;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 小说书籍维度服务实现（书城分页 / 章节网格 / 建书 / 分批追加与插入 / 单章改・移・删）。
 *
 * <p>两条性能纪律与 {@code LiveNovelServiceImpl} 一脉相承：
 * <ol>
 *   <li><b>书/章节列表都不取正文</b>：{@link #pageBooks} 走 {@code LiveNovelBookMapper} 的 UNION
 *       （两张表的元数据列，压根没有 content）；{@link #listChapters} 用
 *       {@code select(...)} 显式排除 {@code content}，正文只在点某一章时经 {@code detail} 单取。</li>
 *   <li><b>书的计数不采信前端</b>：{@link #appendChapters} 落完一批章节后，用原子
 *       {@code chapter_count = chapter_count + N} 回写，字数同理累加服务端现算的 {@code word_count}。</li>
 * </ol>
 *
 * <p>{@link #appendChapters} 是「导入约 8 章就报错」的正解：整本 TXT 改成建书一次 + 分批追加，
 * 每批一个事务，绕开逐章 {@code POST /api/live/novel} 的 10/60s 限流。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LiveNovelBookServiceImpl implements LiveNovelBookService {

    /** 建书时书名留空的占位后缀（{@code WorkRules.title} 拼成「未命名小说」） */
    private static final String BOOK_NAME = "小说";
    /** 追加章节时标题留空的占位后缀（拼成「未命名章节」） */
    private static final String CHAPTER_NAME = "章节";
    /** 章内 sort 步长：回填与重排都编 10/20/30…，中间插入取两邻中点不动其余行 */
    private static final int SORT_STEP = 10;

    private final LiveNovelBookMapper bookMapper;
    private final LiveNovelMapper novelMapper;
    private final UserQuerySpi userQuerySpi;
    private final WorkAccessUrls accessUrls;
    private final LiveVideoCategoryService categoryService;

    @Override
    public Page<NovelBookItemVO> pageBooks(long current, long size, String category, String keyword,
                                           String sort, boolean mine) {
        Long me = SecurityUtil.getUserIdOrNull();
        Long uploaderFilter = null;
        if (mine) {
            if (me == null) {
                Page<NovelBookItemVO> empty = new Page<>(current, size, 0);
                empty.setRecords(List.of());
                return empty;
            }
            uploaderFilter = me;
        }
        String cat = TextUtil.isNotBlank(category) ? category.trim() : null;
        String kw = TextUtil.isNotBlank(keyword) ? keyword.trim() : null;
        boolean hot = "hot".equalsIgnoreCase(sort);

        // 关掉 MP 自动 count（会把整条 UNION 含热榜子查询原样包一层再数），改用与 WHERE 同口径的独立 count
        Page<NovelBookItemVO> page = new Page<>(current, size);
        page.setSearchCount(false);
        // pageBooks 把记录填进传入的 page 并原样返回（MP 分页插件的既定行为），故直接用 page，不做向下转型
        bookMapper.pageBooks(page, cat, kw, uploaderFilter, hot);
        Long total = bookMapper.countBooks(cat, kw, uploaderFilter);
        page.setTotal(total == null ? 0L : total);

        List<NovelBookItemVO> records = page.getRecords();
        if (records.isEmpty()) {
            return page;
        }
        Set<Long> uploaderIds = new HashSet<>();
        for (NovelBookItemVO vo : records) {
            if (vo.getUploaderId() != null) {
                uploaderIds.add(vo.getUploaderId());
            }
        }
        Map<Long, UserBriefDTO> briefs = userQuerySpi.listByIds(uploaderIds);
        for (NovelBookItemVO vo : records) {
            UserBriefDTO brief = briefs.get(vo.getUploaderId());
            if (brief != null) {
                vo.setUploaderName(brief.getNickname());
                vo.setUploaderAvatar(brief.getAvatar());
            }
            vo.setMine(vo.getUploaderId() != null && vo.getUploaderId().equals(me));
        }
        return page;
    }

    @Override
    public NovelBookItemVO getBook(Long bookId) {
        if (bookId == null || bookId <= 0) {
            throw new BusinessException(ResultCode.NOT_FOUND, "书籍不存在或已下架");
        }
        LiveNovelBook book = bookMapper.selectById(bookId);
        if (book == null || !Integer.valueOf(LiveNovelBook.STATUS_NORMAL).equals(book.getStatus())) {
            throw new BusinessException(ResultCode.NOT_FOUND, "书籍不存在或已下架");
        }
        Long me = SecurityUtil.getUserIdOrNull();
        // 作者自助隐藏的书对非作者回不存在（与下架同一个错，不把「存在但隐藏」漏出去）；作者本人可进
        if (Integer.valueOf(LiveNovelBook.HIDDEN_YES).equals(book.getHidden()) && !book.ownedBy(me)) {
            throw new BusinessException(ResultCode.NOT_FOUND, "书籍不存在或已下架");
        }
        NovelBookItemVO vo = new NovelBookItemVO();
        vo.setBookId(book.getId());
        vo.setTitle(book.getTitle());
        vo.setCategory(book.getCategory());
        vo.setSummary(book.getSummary());
        vo.setCoverFileId(book.getCoverFileId());
        vo.setCoverUrl(book.getCoverUrl());
        vo.setUploaderId(book.getUploaderId());
        vo.setChapterCount(book.getChapterCount());
        vo.setWordCount(book.getWordCount());
        vo.setLikeCount(book.getLikeCount());
        vo.setStatus(book.getStatus());
        vo.setHidden(book.getHidden());
        vo.setCreateTime(book.getCreateTime());
        UserBriefDTO brief = userQuerySpi.getById(book.getUploaderId());
        if (brief != null) {
            vo.setUploaderName(brief.getNickname());
            vo.setUploaderAvatar(brief.getAvatar());
        }
        vo.setMine(book.getUploaderId() != null && book.getUploaderId().equals(me));
        return vo;
    }

    @Override
    public List<NovelChapterVO> listChapters(Long bookId) {
        // bookId<=0 不是真书（单篇直接进阅读器，不进章节层）；空/0 一律回空列表而不是报错
        if (bookId == null || bookId <= 0) {
            return List.of();
        }
        LiveNovelBook book = bookMapper.selectById(bookId);
        // 已下架与不存在回同一个错：书城点进来的 URL 可被直接构造，不能把「存在但下架」漏出去
        if (book == null || !Integer.valueOf(LiveNovelBook.STATUS_NORMAL).equals(book.getStatus())) {
            throw new BusinessException(ResultCode.NOT_FOUND, "书籍不存在或已下架");
        }
        // 隐藏的书对非作者同样回不存在；作者本人可进自己的隐藏书继续维护
        if (Integer.valueOf(LiveNovelBook.HIDDEN_YES).equals(book.getHidden()) && !book.ownedBy(SecurityUtil.getUserIdOrNull())) {
            throw new BusinessException(ResultCode.NOT_FOUND, "书籍不存在或已下架");
        }
        Long me = SecurityUtil.getUserIdOrNull();
        List<LiveNovel> chapters = novelMapper.selectList(new LambdaQueryWrapper<LiveNovel>()
                // 显式排除 LONGTEXT 正文：网格只要标题/字数，点某章时再单取正文
                .select(LiveNovel.class, (TableFieldInfo field) -> !"content".equals(field.getColumn()))
                .eq(LiveNovel::getBookId, bookId)
                // 草稿章（V1.0.21）只有作者可见：非作者仍只看正常章；已下架章对谁都不进网格
                .eq(!book.ownedBy(me), LiveNovel::getStatus, LiveNovel.STATUS_NORMAL)
                .ne(LiveNovel::getStatus, LiveNovel.STATUS_OFF)
                // 自定义章序（V1.0.20 sort 列）；sort 同值/未回填（0）回退雪花 id 升序即创建先后
                .orderByAsc(LiveNovel::getSort)
                .orderByAsc(LiveNovel::getId));
        List<NovelChapterVO> vos = new ArrayList<>(chapters.size());
        for (LiveNovel chapter : chapters) {
            NovelChapterVO vo = new NovelChapterVO();
            vo.setId(chapter.getId());
            vo.setTitle(chapter.getTitle());
            vo.setVolume(chapter.getVolume());
            vo.setStatus(chapter.getStatus());
            vo.setPublishAt(chapter.getPublishAt());
            vo.setWordCount(chapter.getWordCount());
            vo.setCreateTime(chapter.getCreateTime());
            vos.add(vo);
        }
        return vos;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Long createBook(NovelBookCreateRequest request) {
        Long userId = SecurityUtil.getUserId();
        LiveNovelBook book = new LiveNovelBook();
        book.setUploaderId(userId);
        book.setTitle(WorkRules.title(request.getTitle(), BOOK_NAME));
        book.setCategory(WorkRules.category(request.getCategory()));
        // 建书时还没有章节，摘要留空即空串（展示端空则回退取首章摘要）
        book.setSummary(WorkRules.summary(request.getSummary(), ""));
        if (request.getCoverFileId() != null) {
            book.setCoverFileId(request.getCoverFileId());
            book.setCoverUrl(accessUrls.of(request.getCoverFileId()));
        }
        book.setChapterCount(0);
        book.setWordCount(0);
        book.setStatus(LiveNovelBook.STATUS_NORMAL);
        book.setHidden(LiveNovelBook.HIDDEN_NO);
        // 封面合规缺省合规；显式落 1 而不是靠库缺省，免得列被回填脚本动过时新建书拿到 null
        book.setCoverStatus(LiveNovelBook.COVER_OK);
        bookMapper.insert(book);
        log.info("建书: bookId={}, uploaderId={}, title={}", book.getId(), userId, book.getTitle());
        return book.getId();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public int appendChapters(Long bookId, NovelChaptersAppendRequest request) {
        Long userId = SecurityUtil.getUserId();
        LiveNovelBook book = bookMapper.selectById(bookId);
        if (book == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "书籍不存在或已删除");
        }
        if (!book.ownedBy(userId)) {
            throw new BusinessException(ResultCode.FORBIDDEN);
        }
        List<NovelChaptersAppendRequest.ChapterItem> items = request.getChapters();
        // 插入锚点（可空）：整批插到锚点章后面；缺省追加书尾（整本 TXT 导入不传，行为不变）
        Long afterId = request.getAfterChapterId();
        List<LiveNovel> ordered = orderedChapters(bookId);
        LiveNovel anchor = null;
        if (afterId != null) {
            for (LiveNovel c : ordered) {
                if (afterId.equals(c.getId())) {
                    anchor = c;
                    break;
                }
            }
            // 锚点章必须真属于这本书：防猜 URL 把章节插进别人的书（口径同 updateChapter）
            if (anchor == null) {
                throw new BusinessException(ResultCode.NOT_FOUND, "插入位置章节不存在或不属于这本书");
            }
        }
        // 先一次性算出整批的 sort（锚点与后邻的中点起步逐章递增；挤不出则重排该书后再算）
        long[] sorts = allocateSorts(ordered, anchor == null ? null : anchor.getId(), items.size());
        int added = 0;
        int published = 0;
        int addedWords = 0;
        for (NovelChaptersAppendRequest.ChapterItem item : items) {
            // 每章正文单独走 WorkRules.content：非空 + ≤ CONTENT_MAX，超限整批拒绝（不截断、不落半本书）
            String content = WorkRules.content(item.getContent());
            // 草稿章（V1.0.21）：进草稿箱不公开，也不计入书壳章节数/字数，发布时才补记
            boolean draft = Boolean.TRUE.equals(item.getDraft());
            LiveNovel chapter = new LiveNovel();
            chapter.setUploaderId(userId);
            chapter.setBookId(bookId);
            chapter.setSort((int) sorts[added]);
            chapter.setTitle(WorkRules.title(item.getTitle(), CHAPTER_NAME));
            chapter.setVolume(TextUtil.isNotBlank(item.getVolume()) ? item.getVolume().trim() : null);
            chapter.setCategory(book.getCategory());
            chapter.setContent(content);
            chapter.setAuthorNote(TextUtil.isNotBlank(item.getAuthorNote()) ? item.getAuthorNote().trim() : null);
            chapter.setWordCount(WorkRules.wordCount(content));
            chapter.setSize(WorkRules.utf8Size(content));
            chapter.setPlayCount(0);
            chapter.setLikeCount(0);
            chapter.setStatus(draft ? LiveNovel.STATUS_DRAFT : LiveNovel.STATUS_NORMAL);
            // 定时发布只对草稿有意义；已过去的时刻落 null，免得建出来就是「来不及发」的死草稿
            if (draft && item.getPublishAt() != null && item.getPublishAt().isAfter(java.time.LocalDateTime.now())) {
                chapter.setPublishAt(item.getPublishAt());
            }
            // 新章继承书的隐藏态：书处于隐藏时追加的章节不能再单独公开漏出去
            chapter.setHidden(Integer.valueOf(LiveNovelBook.HIDDEN_YES).equals(book.getHidden())
                    ? LiveNovel.HIDDEN_YES : LiveNovel.HIDDEN_NO);
            novelMapper.insert(chapter);
            added++;
            if (!draft) {
                published++;
                addedWords += chapter.getWordCount();
            }
        }
        // 原子回写书计数：只记已发布章（草稿发布时再补），都是服务端算出的 int，拼进 setSql 无注入面
        bookMapper.update(null, new LambdaUpdateWrapper<LiveNovelBook>()
                .eq(LiveNovelBook::getId, bookId)
                .setSql("chapter_count = chapter_count + " + published + ", word_count = word_count + " + addedWords));
        log.info("追加章节: bookId={}, added={}, published={}, addedWords={}, uploaderId={}, afterChapterId={}",
                bookId, added, published, addedWords, userId, afterId);
        return added;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void updateChapter(Long bookId, Long chapterId, NovelChapterUpdateRequest request) {
        Long userId = SecurityUtil.getUserId();
        LiveNovelBook book = bookMapper.selectById(bookId);
        if (book == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "书籍不存在或已删除");
        }
        if (!book.ownedBy(userId)) {
            throw new BusinessException(ResultCode.FORBIDDEN);
        }
        LiveNovel chapter = novelMapper.selectById(chapterId);
        // 章节必须真属于这本书：防猜 URL 改到别的书（book_id=0 的单篇行也在这里被挡掉，单篇编辑走单篇端点）
        if (chapter == null || !bookId.equals(chapter.getBookId())) {
            throw new BusinessException(ResultCode.NOT_FOUND, "章节不存在或不属于这本书");
        }
        String content = WorkRules.content(request.getContent());
        int oldWords = chapter.getWordCount() == null ? 0 : chapter.getWordCount();
        int newWords = WorkRules.wordCount(content);
        chapter.setTitle(WorkRules.title(request.getTitle(), CHAPTER_NAME));
        // 分卷/作者说（V1.0.21）：传空串=清除，未传（null）=不动，与既有列的整表单替换语义区分开
        if (request.getVolume() != null) {
            chapter.setVolume(request.getVolume().isBlank() ? null : request.getVolume().trim());
        }
        if (request.getAuthorNote() != null) {
            chapter.setAuthorNote(request.getAuthorNote().isBlank() ? null : request.getAuthorNote().trim());
        }
        chapter.setContent(content);
        chapter.setWordCount(newWords);
        chapter.setSize(WorkRules.utf8Size(content));
        novelMapper.updateById(chapter);
        // 书壳总字数同步：草稿章（V1.0.21）本就没计入汇总，改它不动书壳；已发布/已下架章才回写。
        // 差值可负（改短了），GREATEST 兜住反复改写可能出现的下溢
        int delta = newWords - oldWords;
        if (delta != 0 && !Integer.valueOf(LiveNovel.STATUS_DRAFT).equals(chapter.getStatus())) {
            bookMapper.update(null, new LambdaUpdateWrapper<LiveNovelBook>()
                    .eq(LiveNovelBook::getId, bookId)
                    .setSql(delta > 0
                            ? "word_count = word_count + " + delta
                            : "word_count = GREATEST(0, word_count - " + -delta + ")"));
        }
        log.info("修改章节: bookId={}, chapterId={}, uploaderId={}, wordDelta={}", bookId, chapterId, userId, delta);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void moveChapter(Long bookId, Long chapterId, NovelChapterMoveRequest request) {
        Long userId = SecurityUtil.getUserId();
        LiveNovelBook book = bookMapper.selectById(bookId);
        if (book == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "书籍不存在或已删除");
        }
        if (!book.ownedBy(userId)) {
            throw new BusinessException(ResultCode.FORBIDDEN);
        }
        Long beforeId = request.getBeforeChapterId();
        Long afterId = request.getAfterChapterId();
        // 互斥二选一：都填或都不填都是乱指挥，直接拒（Bean Validation 表达不了互斥，落服务层）
        if ((beforeId == null) == (afterId == null)) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "beforeChapterId 与 afterChapterId 须二选一");
        }
        Long anchorId = beforeId != null ? beforeId : afterId;
        if (anchorId.equals(chapterId)) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "不能挪到自己前后");
        }
        List<LiveNovel> ordered = orderedChapters(bookId);
        LiveNovel chapter = null;
        LiveNovel anchor = null;
        for (LiveNovel c : ordered) {
            if (c.getId().equals(chapterId)) {
                chapter = c;
            }
            if (c.getId().equals(anchorId)) {
                anchor = c;
            }
        }
        // 章节与锚点章都必须真属于这本书（口径同 updateChapter，防猜 URL 跨书挪章）
        if (chapter == null || anchor == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "章节不存在或不属于这本书");
        }
        // 幂等：已在目标位置（挪到后邻前面 / 前邻后面）不写库
        boolean before = beforeId != null;
        int ai = indexOf(ordered, anchorId);
        int ci = indexOf(ordered, chapterId);
        if ((before && ci == ai - 1) || (!before && ci == ai + 1)) {
            return;
        }
        // 目标槽位＝锚点前（before）或锚点后（after）；把锚点本身从序列里挖掉后，
        // 「挪到锚点前」＝插到锚点所在位置，「挪到锚点后」＝插到锚点位置之后，两种都归一成插入点
        ordered.remove(ai);
        int insertAt = before ? Math.min(ai, ordered.size()) : Math.min(ai + 1, ordered.size());
        long newSort = allocateSorts(ordered, null, 1, insertAt)[0];
        LiveNovel patch = new LiveNovel();
        patch.setId(chapterId);
        patch.setSort((int) newSort);
        novelMapper.updateById(patch);
        log.info("移动章节: bookId={}, chapterId={}, uploaderId={}, newSort={}, before={}, anchorId={}",
                bookId, chapterId, userId, newSort, before, anchorId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteChapter(Long bookId, Long chapterId) {
        Long userId = SecurityUtil.getUserId();
        LiveNovelBook book = bookMapper.selectById(bookId);
        if (book == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "书籍不存在或已删除");
        }
        if (!book.ownedBy(userId)) {
            throw new BusinessException(ResultCode.FORBIDDEN);
        }
        LiveNovel chapter = novelMapper.selectById(chapterId);
        // 章节必须真属于这本书（口径同 updateChapter，book_id=0 的单篇行也在这里被挡掉）
        if (chapter == null || !bookId.equals(chapter.getBookId())) {
            throw new BusinessException(ResultCode.NOT_FOUND, "章节不存在或不属于这本书");
        }
        // MP 逻辑删除（deleted=1）：读者与作者均不再可见，行还在库里，误删可由后台恢复
        novelMapper.deleteById(chapterId);
        // 草稿章（V1.0.21）没计入书壳汇总，删了不回卷；已发布/下架章才减
        int words = chapter.getWordCount() == null ? 0 : chapter.getWordCount();
        if (!Integer.valueOf(LiveNovel.STATUS_DRAFT).equals(chapter.getStatus())) {
            bookMapper.update(null, new LambdaUpdateWrapper<LiveNovelBook>()
                    .eq(LiveNovelBook::getId, bookId)
                    .setSql("chapter_count = GREATEST(0, chapter_count - 1), word_count = GREATEST(0, word_count - " + words + ")"));
        }
        log.info("删除章节: bookId={}, chapterId={}, uploaderId={}, words={}", bookId, chapterId, userId, words);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void publishChapter(Long bookId, Long chapterId) {
        Long userId = SecurityUtil.getUserId();
        LiveNovelBook book = bookMapper.selectById(bookId);
        if (book == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "书籍不存在或已删除");
        }
        if (!book.ownedBy(userId)) {
            throw new BusinessException(ResultCode.FORBIDDEN);
        }
        LiveNovel chapter = novelMapper.selectById(chapterId);
        if (chapter == null || !bookId.equals(chapter.getBookId())) {
            throw new BusinessException(ResultCode.NOT_FOUND, "章节不存在或不属于这本书");
        }
        // 幂等：已发布不重复写库；已下架章不走自助发布（恢复上架归后台管，口径同整本书）
        if (Integer.valueOf(LiveNovel.STATUS_NORMAL).equals(chapter.getStatus())) {
            return;
        }
        if (Integer.valueOf(LiveNovel.STATUS_OFF).equals(chapter.getStatus())) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "已下架章节请走后台恢复");
        }
        novelMapper.update(null, new LambdaUpdateWrapper<LiveNovel>()
                .eq(LiveNovel::getId, chapterId)
                .set(LiveNovel::getStatus, LiveNovel.STATUS_NORMAL)
                .set(LiveNovel::getPublishAt, null));
        int words = chapter.getWordCount() == null ? 0 : chapter.getWordCount();
        bookMapper.update(null, new LambdaUpdateWrapper<LiveNovelBook>()
                .eq(LiveNovelBook::getId, bookId)
                .setSql("chapter_count = chapter_count + 1, word_count = word_count + " + words));
        log.info("发布草稿章: bookId={}, chapterId={}, uploaderId={}, words={}", bookId, chapterId, userId, words);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public int publishDueDrafts() {
        // 只取需要的列：这批行要按书聚合回卷，正文根本用不上（LONGTEXT 纪律同列表查询）
        List<LiveNovel> due = novelMapper.selectList(new LambdaQueryWrapper<LiveNovel>()
                .select(LiveNovel::getId, LiveNovel::getBookId, LiveNovel::getWordCount)
                .eq(LiveNovel::getStatus, LiveNovel.STATUS_DRAFT)
                .isNotNull(LiveNovel::getPublishAt)
                .le(LiveNovel::getPublishAt, java.time.LocalDateTime.now())
                .orderByAsc(LiveNovel::getPublishAt)
                .last("LIMIT 200"));
        if (due.isEmpty()) {
            return 0;
        }
        // 按书聚合后再回卷：整批同书几百章时从几百条 UPDATE 压成一条
        Map<Long, int[]> byBook = new java.util.LinkedHashMap<>();
        List<Long> ids = new ArrayList<>(due.size());
        for (LiveNovel c : due) {
            ids.add(c.getId());
            int[] agg = byBook.computeIfAbsent(c.getBookId(), k -> new int[2]);
            agg[0]++;
            agg[1] += c.getWordCount() == null ? 0 : c.getWordCount();
        }
        novelMapper.update(null, new LambdaUpdateWrapper<LiveNovel>()
                .in(LiveNovel::getId, ids)
                .set(LiveNovel::getStatus, LiveNovel.STATUS_NORMAL)
                .set(LiveNovel::getPublishAt, null));
        for (Map.Entry<Long, int[]> e : byBook.entrySet()) {
            bookMapper.update(null, new LambdaUpdateWrapper<LiveNovelBook>()
                    .eq(LiveNovelBook::getId, e.getKey())
                    .setSql("chapter_count = chapter_count + " + e.getValue()[0]
                            + ", word_count = word_count + " + e.getValue()[1]));
        }
        log.info("定时发布草稿章: count={}, books={}", due.size(), byBook.keySet());
        return due.size();
    }

    /** EPUB 导入的单文件大小上限（防恶意构造的巨型包打爆内存；章数护栏在 EpubReader 里） */
    private static final long EPUB_MAX_BYTES = 64L * 1024 * 1024;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public int importEpub(Long bookId, org.springframework.web.multipart.MultipartFile file) {
        Long userId = SecurityUtil.getUserId();
        LiveNovelBook book = bookMapper.selectById(bookId);
        if (book == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "书籍不存在或已删除");
        }
        if (!book.ownedBy(userId)) {
            throw new BusinessException(ResultCode.FORBIDDEN);
        }
        if (file == null || file.isEmpty()) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "EPUB 文件为空");
        }
        if (file.getSize() > EPUB_MAX_BYTES) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "EPUB 文件超过 64MB 上限");
        }
        List<EpubReader.EpubChapter> parsed;
        try {
            parsed = EpubReader.read(file.getInputStream());
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            log.warn("EPUB 解析失败: bookId={}, err={}", bookId, e.getMessage());
            throw new BusinessException(ResultCode.BAD_REQUEST, "EPUB 解析失败，请确认文件完整且未加密");
        }
        if (parsed.isEmpty()) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "EPUB 里没有可用的正文内容");
        }
        // 复用追加分批的既有链路：排序分配/批事务/计数回卷全走 appendChapters，导入章全部正常发布；
        // 超过单批护栏（500）时按批切开依次追加，同处本方法事务内，要么全进要么全不进
        List<NovelChaptersAppendRequest.ChapterItem> items = new ArrayList<>();
        for (EpubReader.EpubChapter c : parsed) {
            NovelChaptersAppendRequest.ChapterItem item = new NovelChaptersAppendRequest.ChapterItem();
            item.setTitle(c.title());
            item.setContent(c.content());
            items.add(item);
        }
        int done = 0;
        for (int from = 0; from < items.size(); from += NovelChaptersAppendRequest.MAX_CHAPTERS) {
            NovelChaptersAppendRequest req = new NovelChaptersAppendRequest();
            req.setChapters(items.subList(from, Math.min(from + NovelChaptersAppendRequest.MAX_CHAPTERS, items.size())));
            done += appendChapters(bookId, req);
        }
        return done;
    }

    /** 该书全部章节的轻量列表（不含正文，sort,id 升序＝显示序），插入/移动/重排的共用底料 */
    private List<LiveNovel> orderedChapters(Long bookId) {
        return novelMapper.selectList(new LambdaQueryWrapper<LiveNovel>()
                .select(LiveNovel.class, (TableFieldInfo field) -> !"content".equals(field.getColumn()))
                .eq(LiveNovel::getBookId, bookId)
                .orderByAsc(LiveNovel::getSort)
                .orderByAsc(LiveNovel::getId));
    }

    private static int indexOf(List<LiveNovel> list, Long id) {
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).getId().equals(id)) {
                return i;
            }
        }
        return -1;
    }

    private static int sortOf(LiveNovel c) {
        return c.getSort() == null ? 0 : c.getSort();
    }

    /** 插到锚点章后面（委托给指定插入点的重载，插入点＝锚点位置 + 1） */
    private long[] allocateSorts(List<LiveNovel> ordered, Long afterId, int count) {
        int insertAt = ordered.size();
        if (afterId != null) {
            insertAt = indexOf(ordered, afterId) + 1;
        }
        return allocateSorts(ordered, null, count, insertAt);
    }

    /**
     * 给 count 个新章算 sort，使它们整体落在有序序列（不含待挪章本身，excludeId 挖掉）的
     * insertAt 位置：取前后两邻中点起步、批内步长 1 递增。两邻间隙 ≤ count 时中点法挤不出
     *（同一位置反复插入会逐渐耗尽步长空隙），先在事务内把该书存量章重排回 10/20/30… 再算。
     */
    private long[] allocateSorts(List<LiveNovel> ordered, Long excludeId, int count, int insertAt) {
        List<LiveNovel> list = new ArrayList<>(ordered.size());
        for (LiveNovel c : ordered) {
            if (!c.getId().equals(excludeId)) {
                list.add(c);
            }
        }
        int pos = Math.max(0, Math.min(insertAt, list.size()));
        long prev = pos > 0 ? sortOf(list.get(pos - 1)) : 0;
        long next = pos < list.size() ? sortOf(list.get(pos)) : prev + (long) (count + 1) * SORT_STEP;
        if (next - prev <= count) {
            renumberSorts(list);
            prev = pos > 0 ? sortOf(list.get(pos - 1)) : 0;
            next = pos < list.size() ? sortOf(list.get(pos)) : prev + (long) (count + 1) * SORT_STEP;
        }
        long gap = (next - prev) / (count + 1);
        long[] sorts = new long[count];
        for (int i = 0; i < count; i++) {
            sorts[i] = prev + gap * (i + 1);
        }
        return sorts;
    }

    /** 把一本书的存量章按当前显示序重编 10/20/30…（只动 sort 变的行；事务内与后续插入同提交） */
    private void renumberSorts(List<LiveNovel> ordered) {
        int n = 1;
        for (LiveNovel c : ordered) {
            int want = n * SORT_STEP;
            if (sortOf(c) != want) {
                LiveNovel patch = new LiveNovel();
                patch.setId(c.getId());
                patch.setSort(want);
                novelMapper.updateById(patch);
                c.setSort(want);
            }
            n++;
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void updateHidden(Long bookId, boolean hidden) {
        Long userId = SecurityUtil.getUserId();
        LiveNovelBook book = bookMapper.selectById(bookId);
        if (book == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "书籍不存在或已删除");
        }
        if (!book.ownedBy(userId)) {
            throw new BusinessException(ResultCode.FORBIDDEN);
        }
        int value = hidden ? LiveNovelBook.HIDDEN_YES : LiveNovelBook.HIDDEN_NO;
        // 幂等：状态没变不重复写库（也不重复级联刷章节行）
        if (Integer.valueOf(value).equals(book.getHidden())) {
            return;
        }
        LiveNovelBook patch = new LiveNovelBook();
        patch.setId(book.getId());
        patch.setHidden(value);
        bookMapper.updateById(patch);
        // 级联同步章节行：章节详情（LiveNovelService.detail）只看章节自身的 hidden，
        // 不联查书表，所以书隐藏/取消隐藏时必须把全部章节刷成同值，否则章节阅读页会成后门
        novelMapper.update(null, new LambdaUpdateWrapper<LiveNovel>()
                .eq(LiveNovel::getBookId, bookId)
                .set(LiveNovel::getHidden, value));
        log.info("{}书籍: bookId={}, uploaderId={}", hidden ? "隐藏" : "取消隐藏", bookId, userId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void updateCategory(Long bookId, String category) {
        Long userId = SecurityUtil.getUserId();
        LiveNovelBook book = bookMapper.selectById(bookId);
        if (book == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "书籍不存在或已删除");
        }
        if (!book.ownedBy(userId)) {
            throw new BusinessException(ResultCode.FORBIDDEN);
        }
        String value = categoryService.requireEnabledName(WorkBoardType.NOVEL.getCode(), category);
        // 幂等：分类没变不重复写库——弹层里原样点保存不该产出一条无意义的更新
        if (value.equals(book.getCategory())) {
            return;
        }
        LiveNovelBook patch = new LiveNovelBook();
        patch.setId(book.getId());
        patch.setCategory(value);
        bookMapper.updateById(patch);
        log.info("修改书籍分类: bookId={}, uploaderId={}, {} -> {}", bookId, userId, book.getCategory(), value);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void offline(Long bookId) {
        Long userId = SecurityUtil.getUserId();
        LiveNovelBook book = bookMapper.selectById(bookId);
        if (book == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "书籍不存在或已删除");
        }
        if (!book.ownedBy(userId)) {
            throw new BusinessException(ResultCode.FORBIDDEN);
        }
        // 幂等：已下架不重复写库
        if (Integer.valueOf(LiveNovelBook.STATUS_OFF).equals(book.getStatus())) {
            return;
        }
        LiveNovelBook patch = new LiveNovelBook();
        patch.setId(book.getId());
        patch.setStatus(LiveNovelBook.STATUS_OFF);
        bookMapper.updateById(patch);
        // 章节行同步下架：章节阅读页的状态闸只看章节自身的 status，不联查书表。
        // 自助下架不提供自助恢复：恢复走后台（书籍编辑置 status=1 拉回书壳，各章再逐个上架）
        novelMapper.update(null, new LambdaUpdateWrapper<LiveNovel>()
                .eq(LiveNovel::getBookId, bookId)
                .set(LiveNovel::getStatus, LiveNovel.STATUS_OFF));
        log.info("作者自助下架书籍: bookId={}, uploaderId={}", bookId, userId);
    }
}
