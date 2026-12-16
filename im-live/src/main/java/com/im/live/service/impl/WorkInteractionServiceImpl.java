package com.im.live.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.im.common.api.ResultCode;
import com.im.common.domain.UserBriefDTO;
import com.im.common.exception.BusinessException;
import com.im.common.spi.UserQuerySpi;
import com.im.common.util.SecurityUtil;
import com.im.live.dto.req.CommentAddRequest;
import com.im.live.dto.req.HistoryRecordRequest;
import com.im.live.dto.vo.WorkCommentVO;
import com.im.live.dto.vo.WorkInteractItemVO;
import com.im.live.dto.vo.WorkInteractStatusVO;
import com.im.live.entity.Article;
import com.im.live.entity.LiveImage;
import com.im.live.entity.LiveMusic;
import com.im.live.entity.LiveNovel;
import com.im.live.entity.LiveNovelBook;
import com.im.live.entity.LiveVideo;
import com.im.live.entity.WorkComment;
import com.im.live.entity.WorkFavorite;
import com.im.live.entity.WorkHistory;
import com.im.live.entity.WorkLike;
import com.im.live.mapper.ArticleMapper;
import com.im.live.mapper.LiveImageMapper;
import com.im.live.mapper.LiveMusicMapper;
import com.im.live.mapper.LiveNovelBookMapper;
import com.im.live.mapper.LiveNovelMapper;
import com.im.live.mapper.LiveVideoMapper;
import com.im.live.mapper.WorkCommentMapper;
import com.im.live.mapper.WorkFavoriteMapper;
import com.im.live.mapper.WorkHistoryMapper;
import com.im.live.mapper.WorkLikeMapper;
import com.im.live.service.WorkInteractionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 全板块互动实现（V1.0.21）：收藏 / 点赞 / 评论 / 浏览历史。
 *
 * <p>五个板块的差异全部收敛在两处私有方法里：{@link #requireTarget}（反查目标行拿标题/封面快照）
 * 与 {@link #bumpLikeCount}（点赞数 ±1 落在哪张目标表）。新增板块加两个 case 即可，
 * 互动表本身与接口层都不用动。
 *
 * <p>快照列宽约束：title 列 VARCHAR(200)，各目标表标题列最长 200（书壳/章节 60），
 * {@link #snap} 里统一截断兜底；coverUrl 列 VARCHAR(1024)，受控地址远短于此。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WorkInteractionServiceImpl implements WorkInteractionService {

    /** 合法板块集合：非法值直接 BAD_REQUEST，避免互动表混进无人认领的 board */
    private static final Set<String> BOARDS = Set.of("video", "image", "music", "article", "novel", "novel_book");

    /** 快照标题列宽（im_work_*.title VARCHAR(200)） */
    private static final int TITLE_MAX = 200;

    private final WorkFavoriteMapper favoriteMapper;
    private final WorkLikeMapper likeMapper;
    private final WorkCommentMapper commentMapper;
    private final WorkHistoryMapper historyMapper;
    private final LiveVideoMapper videoMapper;
    private final LiveImageMapper imageMapper;
    private final LiveMusicMapper musicMapper;
    private final ArticleMapper articleMapper;
    private final LiveNovelMapper novelMapper;
    private final LiveNovelBookMapper novelBookMapper;
    private final UserQuerySpi userQuerySpi;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean toggleFavorite(String board, Long targetId) {
        Long userId = SecurityUtil.getUserId();
        requireBoard(board);
        TargetSnap snap = requireTarget(board, targetId);
        WorkFavorite exist = favoriteMapper.selectOne(new LambdaQueryWrapper<WorkFavorite>()
                .eq(WorkFavorite::getUserId, userId)
                .eq(WorkFavorite::getBoard, board)
                .eq(WorkFavorite::getTargetId, targetId));
        if (exist != null) {
            favoriteMapper.deleteById(exist.getId());
            return false;
        }
        WorkFavorite row = new WorkFavorite();
        row.setUserId(userId);
        row.setBoard(board);
        row.setTargetId(targetId);
        row.setTitle(snap.title);
        row.setCoverUrl(snap.coverUrl);
        favoriteMapper.insert(row);
        return true;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean toggleLike(String board, Long targetId) {
        Long userId = SecurityUtil.getUserId();
        requireBoard(board);
        requireTarget(board, targetId);
        WorkLike exist = likeMapper.selectOne(new LambdaQueryWrapper<WorkLike>()
                .eq(WorkLike::getUserId, userId)
                .eq(WorkLike::getBoard, board)
                .eq(WorkLike::getTargetId, targetId));
        if (exist != null) {
            likeMapper.deleteById(exist.getId());
            bumpLikeCount(board, targetId, false);
            return false;
        }
        likeMapper.insert(buildLike(userId, board, targetId));
        bumpLikeCount(board, targetId, true);
        return true;
    }

    /** 单独抽出是为了让 toggleLike 的插入与计数 ±1 处于同一事务（异常整体回滚） */
    private WorkLike buildLike(Long userId, String board, Long targetId) {
        WorkLike row = new WorkLike();
        row.setUserId(userId);
        row.setBoard(board);
        row.setTargetId(targetId);
        return row;
    }

    @Override
    public Map<Long, WorkInteractStatusVO> statusBatch(String board, List<Long> targetIds) {
        Long userId = SecurityUtil.getUserId();
        requireBoard(board);
        Map<Long, WorkInteractStatusVO> result = new HashMap<>();
        if (targetIds == null || targetIds.isEmpty()) {
            return result;
        }
        List<Long> ids = targetIds.stream().filter(java.util.Objects::nonNull).distinct().limit(100).toList();
        for (Long id : ids) {
            WorkInteractStatusVO vo = new WorkInteractStatusVO();
            vo.setFavorited(false);
            vo.setLiked(false);
            vo.setLikeCount(0);
            result.put(id, vo);
        }
        if (ids.isEmpty()) {
            return result;
        }
        for (WorkFavorite fav : favoriteMapper.selectList(new LambdaQueryWrapper<WorkFavorite>()
                .select(WorkFavorite::getTargetId)
                .eq(WorkFavorite::getUserId, userId)
                .eq(WorkFavorite::getBoard, board)
                .in(WorkFavorite::getTargetId, ids))) {
            result.get(fav.getTargetId()).setFavorited(true);
        }
        Set<Long> likedIds = new HashSet<>();
        for (WorkLike like : likeMapper.selectList(new LambdaQueryWrapper<WorkLike>()
                .select(WorkLike::getTargetId)
                .eq(WorkLike::getUserId, userId)
                .eq(WorkLike::getBoard, board)
                .in(WorkLike::getTargetId, ids))) {
            likedIds.add(like.getTargetId());
        }
        // 点赞数直接批量读目标表的反范式列（只取 id/like_count 两列，绝不带正文）
        Map<Long, Integer> counts = likeCountBatch(board, ids);
        for (Long id : ids) {
            WorkInteractStatusVO vo = result.get(id);
            vo.setLiked(likedIds.contains(id));
            vo.setLikeCount(counts.getOrDefault(id, 0));
        }
        return result;
    }

    private Map<Long, Integer> likeCountBatch(String board, List<Long> ids) {
        Map<Long, Integer> counts = new HashMap<>();
        switch (board) {
            case "video" -> videoMapper.selectList(new LambdaQueryWrapper<LiveVideo>()
                            .select(LiveVideo::getId, LiveVideo::getLikeCount).in(LiveVideo::getId, ids))
                    .forEach(r -> counts.put(r.getId(), r.getLikeCount()));
            case "image" -> imageMapper.selectList(new LambdaQueryWrapper<LiveImage>()
                            .select(LiveImage::getId, LiveImage::getLikeCount).in(LiveImage::getId, ids))
                    .forEach(r -> counts.put(r.getId(), r.getLikeCount()));
            case "music" -> musicMapper.selectList(new LambdaQueryWrapper<LiveMusic>()
                            .select(LiveMusic::getId, LiveMusic::getLikeCount).in(LiveMusic::getId, ids))
                    .forEach(r -> counts.put(r.getId(), r.getLikeCount()));
            case "article" -> articleMapper.selectList(new LambdaQueryWrapper<Article>()
                            .select(Article::getId, Article::getLikeCount).in(Article::getId, ids))
                    .forEach(r -> counts.put(r.getId(), r.getLikeCount()));
            case "novel" -> novelMapper.selectList(new LambdaQueryWrapper<LiveNovel>()
                            .select(LiveNovel::getId, LiveNovel::getLikeCount).in(LiveNovel::getId, ids))
                    .forEach(r -> counts.put(r.getId(), r.getLikeCount()));
            case "novel_book" -> novelBookMapper.selectList(new LambdaQueryWrapper<LiveNovelBook>()
                            .select(LiveNovelBook::getId, LiveNovelBook::getLikeCount).in(LiveNovelBook::getId, ids))
                    .forEach(r -> counts.put(r.getId(), r.getLikeCount()));
            default -> { }
        }
        return counts;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public WorkCommentVO addComment(String board, Long targetId, CommentAddRequest request) {
        Long userId = SecurityUtil.getUserId();
        requireBoard(board);
        requireTarget(board, targetId);
        String content = request.getContent() == null ? "" : request.getContent().trim();
        if (content.isEmpty() || content.length() > WorkComment.CONTENT_MAX) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "评论内容不能为空且不超过 " + WorkComment.CONTENT_MAX + " 字");
        }
        WorkComment row = new WorkComment();
        row.setBoard(board);
        row.setTargetId(targetId);
        row.setUserId(userId);
        row.setContent(content);
        row.setParentId(0L);
        row.setReplyToUserId(0L);
        row.setStatus(WorkComment.STATUS_NORMAL);
        Long parentId = request.getParentId();
        if (parentId != null && parentId > 0) {
            WorkComment parent = commentMapper.selectById(parentId);
            // 父评论必须存在且与目标同 board 同 target；跨目标串楼直接拒
            if (parent == null || !parent.getBoard().equals(board) || !parent.getTargetId().equals(targetId)) {
                throw new BusinessException(ResultCode.NOT_FOUND, "被回复的评论不存在");
            }
            // 一层楼中楼：回复楼中楼时 parentId 归一到顶层，仅 replyToUserId 指向被回复人
            row.setParentId(parent.getParentId() != null && parent.getParentId() > 0 ? parent.getParentId() : parent.getId());
            row.setReplyToUserId(parent.getUserId());
        }
        commentMapper.insert(row);
        // 一级评论 replyToUserId=0，作者与「被回复人」是同一人；Set.of 遇重复会抛异常，这里用 HashSet 去重
        Set<Long> briefIds = new HashSet<>();
        briefIds.add(userId);
        if (row.getReplyToUserId() != null && row.getReplyToUserId() > 0) {
            briefIds.add(row.getReplyToUserId());
        }
        return toCommentVO(row, loadBriefs(briefIds), userId);
    }

    @Override
    public Page<WorkCommentVO> pageComments(String board, Long targetId, long current, long size) {
        Long userId = SecurityUtil.getUserId();
        requireBoard(board);
        Page<WorkComment> page = commentMapper.selectPage(new Page<>(current, size),
                new LambdaQueryWrapper<WorkComment>()
                        .eq(WorkComment::getBoard, board)
                        .eq(WorkComment::getTargetId, targetId)
                        .eq(WorkComment::getStatus, WorkComment.STATUS_NORMAL)
                        .orderByAsc(WorkComment::getId));
        Set<Long> userIds = new HashSet<>();
        for (WorkComment c : page.getRecords()) {
            userIds.add(c.getUserId());
            if (c.getReplyToUserId() != null && c.getReplyToUserId() > 0) {
                userIds.add(c.getReplyToUserId());
            }
        }
        Map<Long, UserBriefDTO> briefs = loadBriefs(userIds);
        Page<WorkCommentVO> voPage = new Page<>(page.getCurrent(), page.getSize(), page.getTotal());
        List<WorkCommentVO> vos = new ArrayList<>(page.getRecords().size());
        for (WorkComment c : page.getRecords()) {
            vos.add(toCommentVO(c, briefs, userId));
        }
        voPage.setRecords(vos);
        return voPage;
    }

    @Override
    public void deleteComment(Long id) {
        Long userId = SecurityUtil.getUserId();
        WorkComment comment = commentMapper.selectById(id);
        if (comment == null) {
            return;
        }
        if (!comment.getUserId().equals(userId)) {
            throw new BusinessException(ResultCode.FORBIDDEN, "只能删除自己的评论");
        }
        commentMapper.deleteById(id);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void recordHistory(HistoryRecordRequest request) {
        Long userId = SecurityUtil.getUserId();
        String board = request.getBoard();
        requireBoard(board);
        Long targetId = request.getTargetId();
        TargetSnap snap = requireTarget(board, targetId);
        // 书关联仅小说章节行有意义，其余板块恒 0（按书查续读时不会误命中）
        long bookId = "novel".equals(board) && request.getBookId() != null ? request.getBookId() : 0L;
        WorkHistory exist = historyMapper.selectOne(new LambdaQueryWrapper<WorkHistory>()
                .eq(WorkHistory::getUserId, userId)
                .eq(WorkHistory::getBoard, board)
                .eq(WorkHistory::getTargetId, targetId));
        if (exist != null) {
            // 重复浏览只顶 update_time（列表按它倒序）；快照不回刷，与收藏同一口径
            exist.setBookId(bookId);
            // progress 缺省=仅注册浏览不动既有进度（重开章节不把进度清零）；显式传入才刷新
            if (request.getProgress() != null) {
                exist.setProgress(Math.max(0, Math.min(100, request.getProgress())));
            }
            historyMapper.updateById(exist);
            return;
        }
        WorkHistory row = new WorkHistory();
        row.setUserId(userId);
        row.setBoard(board);
        row.setTargetId(targetId);
        row.setBookId(bookId);
        row.setProgress(request.getProgress() == null ? 0 : Math.max(0, Math.min(100, request.getProgress())));
        row.setTitle(snap.title);
        row.setCoverUrl(snap.coverUrl);
        historyMapper.insert(row);
    }

    @Override
    public Page<WorkInteractItemVO> pageFavorites(String board, long current, long size) {
        Long userId = SecurityUtil.getUserId();
        List<String> boards = parseBoards(board);
        Page<WorkFavorite> page = favoriteMapper.selectPage(new Page<>(current, size),
                new LambdaQueryWrapper<WorkFavorite>()
                        .eq(WorkFavorite::getUserId, userId)
                        .in(boards != null, WorkFavorite::getBoard, boards)
                        .orderByDesc(WorkFavorite::getId));
        Page<WorkInteractItemVO> voPage = new Page<>(page.getCurrent(), page.getSize(), page.getTotal());
        List<WorkInteractItemVO> vos = new ArrayList<>(page.getRecords().size());
        for (WorkFavorite fav : page.getRecords()) {
            WorkInteractItemVO vo = new WorkInteractItemVO();
            vo.setBoard(fav.getBoard());
            vo.setTargetId(fav.getTargetId());
            vo.setBookId(0L);
            vo.setProgress(0);
            vo.setTitle(fav.getTitle());
            vo.setCoverUrl(fav.getCoverUrl());
            vo.setTime(fav.getCreateTime());
            vos.add(vo);
        }
        voPage.setRecords(vos);
        return voPage;
    }

    @Override
    public Page<WorkInteractItemVO> pageHistory(String board, long current, long size) {
        Long userId = SecurityUtil.getUserId();
        List<String> boards = parseBoards(board);
        Page<WorkHistory> page = historyMapper.selectPage(new Page<>(current, size),
                new LambdaQueryWrapper<WorkHistory>()
                        .eq(WorkHistory::getUserId, userId)
                        .in(boards != null, WorkHistory::getBoard, boards)
                        .orderByDesc(WorkHistory::getUpdateTime));
        Page<WorkInteractItemVO> voPage = new Page<>(page.getCurrent(), page.getSize(), page.getTotal());
        List<WorkInteractItemVO> vos = new ArrayList<>(page.getRecords().size());
        for (WorkHistory h : page.getRecords()) {
            vos.add(toItem(h));
        }
        voPage.setRecords(vos);
        return voPage;
    }

    @Override
    public void clearHistory(String board) {
        Long userId = SecurityUtil.getUserId();
        // 非法 board 在 parseBoards 里逐个校验，防「board=xxx,yyy」绕开白名单
        List<String> boards = parseBoards(board);
        historyMapper.delete(new LambdaQueryWrapper<WorkHistory>()
                .eq(WorkHistory::getUserId, userId)
                .in(boards != null, WorkHistory::getBoard, boards));
    }

    @Override
    public WorkInteractItemVO getNovelProgress(Long bookId) {
        Long userId = SecurityUtil.getUserId();
        WorkHistory latest = historyMapper.selectOne(new LambdaQueryWrapper<WorkHistory>()
                .eq(WorkHistory::getUserId, userId)
                .eq(WorkHistory::getBoard, "novel")
                .eq(WorkHistory::getBookId, bookId)
                .orderByDesc(WorkHistory::getUpdateTime)
                .last("LIMIT 1"));
        return latest == null ? null : toItem(latest);
    }

    private WorkInteractItemVO toItem(WorkHistory h) {
        WorkInteractItemVO vo = new WorkInteractItemVO();
        vo.setBoard(h.getBoard());
        vo.setTargetId(h.getTargetId());
        vo.setBookId(h.getBookId());
        vo.setProgress(h.getProgress());
        vo.setTitle(h.getTitle());
        vo.setCoverUrl(h.getCoverUrl());
        vo.setTime(h.getUpdateTime());
        return vo;
    }

    @Override
    public Map<String, Object> getTarget(String board, Long targetId) {
        requireBoard(board);
        Map<String, Object> out = new HashMap<>();
        out.put("board", board);
        out.put("id", targetId);
        // 只回填「打开所需」的列（同样排除 LONGTEXT）：前端据此重建弹层对象，目标已删回 NOT_FOUND
        switch (board) {
            case "video" -> {
                LiveVideo v = videoMapper.selectById(targetId);
                if (v == null) throw targetNotFound();
                out.put("title", v.getTitle());
                out.put("coverUrl", v.getCoverUrl());
                out.put("fileUrl", v.getFileUrl());
                out.put("duration", v.getDuration());
            }
            case "image" -> {
                LiveImage v = imageMapper.selectById(targetId);
                if (v == null) throw targetNotFound();
                out.put("title", v.getTitle());
                out.put("coverUrl", v.getCoverUrl());
                out.put("imageUrls", v.urlList());
            }
            case "music" -> {
                LiveMusic v = musicMapper.selectById(targetId);
                if (v == null) throw targetNotFound();
                out.put("title", v.getTitle());
                out.put("coverUrl", v.getCoverUrl());
                out.put("fileUrl", v.getFileUrl());
                out.put("duration", v.getDuration());
            }
            case "article" -> {
                Article v = articleMapper.selectOne(new LambdaQueryWrapper<Article>()
                        .select(Article::getId, Article::getTitle, Article::getCoverUrl, Article::getStatus)
                        .eq(Article::getId, targetId));
                if (v == null) throw targetNotFound();
                out.put("title", v.getTitle());
                out.put("coverUrl", v.getCoverUrl());
                out.put("status", v.getStatus());
            }
            case "novel" -> {
                LiveNovel v = novelMapper.selectOne(new LambdaQueryWrapper<LiveNovel>()
                        .select(LiveNovel::getId, LiveNovel::getTitle, LiveNovel::getBookId, LiveNovel::getStatus)
                        .eq(LiveNovel::getId, targetId));
                if (v == null) throw targetNotFound();
                out.put("title", v.getTitle());
                out.put("bookId", v.getBookId());
                out.put("status", v.getStatus());
            }
            case "novel_book" -> {
                LiveNovelBook v = novelBookMapper.selectById(targetId);
                if (v == null) throw targetNotFound();
                out.put("title", v.getTitle());
                out.put("coverUrl", v.getCoverUrl());
                out.put("status", v.getStatus());
            }
            default -> throw targetNotFound();
        }
        return out;
    }

    private boolean hasBoard(String board) {
        return board != null && !board.isBlank();
    }

    /** board 参数支持逗号多板块（小说页要同时看 novel + novel_book）；空回 null=不限 */
    private List<String> parseBoards(String board) {
        if (!hasBoard(board)) {
            return null;
        }
        List<String> list = new ArrayList<>();
        for (String b : board.split(",")) {
            String t = b.trim();
            if (!t.isEmpty()) {
                requireBoard(t);
                list.add(t);
            }
        }
        return list.isEmpty() ? null : list;
    }

    private void requireBoard(String board) {
        if (board == null || !BOARDS.contains(board)) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "未知板块: " + board);
        }
    }

    /**
     * 反查目标行拿标题/封面快照。<b>novel 与 article 必须排除 LONGTEXT 列</b>（同各自列表口径），
     * 只 select 需要的三列。目标不存在回 NOT_FOUND——前端据此提示作品已删除并刷新列表。
     */
    private TargetSnap requireTarget(String board, Long targetId) {
        if (targetId == null || targetId <= 0) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "targetId 非法");
        }
        String title;
        String coverUrl;
        switch (board) {
            case "video" -> {
                LiveVideo v = videoMapper.selectOne(new LambdaQueryWrapper<LiveVideo>()
                        .select(LiveVideo::getId, LiveVideo::getTitle, LiveVideo::getCoverUrl)
                        .eq(LiveVideo::getId, targetId));
                if (v == null) throw targetNotFound();
                title = v.getTitle();
                coverUrl = v.getCoverUrl();
            }
            case "image" -> {
                LiveImage v = imageMapper.selectOne(new LambdaQueryWrapper<LiveImage>()
                        .select(LiveImage::getId, LiveImage::getTitle, LiveImage::getCoverUrl)
                        .eq(LiveImage::getId, targetId));
                if (v == null) throw targetNotFound();
                title = v.getTitle();
                coverUrl = v.getCoverUrl();
            }
            case "music" -> {
                LiveMusic v = musicMapper.selectOne(new LambdaQueryWrapper<LiveMusic>()
                        .select(LiveMusic::getId, LiveMusic::getTitle, LiveMusic::getCoverUrl)
                        .eq(LiveMusic::getId, targetId));
                if (v == null) throw targetNotFound();
                title = v.getTitle();
                coverUrl = v.getCoverUrl();
            }
            case "article" -> {
                Article v = articleMapper.selectOne(new LambdaQueryWrapper<Article>()
                        .select(Article::getId, Article::getTitle, Article::getCoverUrl)
                        .eq(Article::getId, targetId));
                if (v == null) throw targetNotFound();
                title = v.getTitle();
                coverUrl = v.getCoverUrl();
            }
            case "novel" -> {
                LiveNovel v = novelMapper.selectOne(new LambdaQueryWrapper<LiveNovel>()
                        .select(LiveNovel::getId, LiveNovel::getTitle, LiveNovel::getCoverUrl)
                        .eq(LiveNovel::getId, targetId));
                if (v == null) throw targetNotFound();
                title = v.getTitle();
                coverUrl = v.getCoverUrl();
            }
            case "novel_book" -> {
                LiveNovelBook v = novelBookMapper.selectById(targetId);
                if (v == null) throw targetNotFound();
                title = v.getTitle();
                coverUrl = v.getCoverUrl();
            }
            default -> throw targetNotFound();
        }
        return new TargetSnap(truncate(title, TITLE_MAX), coverUrl);
    }

    private BusinessException targetNotFound() {
        return new BusinessException(ResultCode.NOT_FOUND, "目标作品不存在或已删除");
    }

    /** 点赞数 ±1：原子 UPDATE 落目标表，减到负数由 GREATEST 兜底（理论上不可能，防脏数据） */
    private void bumpLikeCount(String board, Long targetId, boolean inc) {
        String sql = inc ? "like_count = like_count + 1" : "like_count = GREATEST(0, like_count - 1)";
        switch (board) {
            case "video" -> videoMapper.update(null, new LambdaUpdateWrapper<LiveVideo>()
                    .setSql(sql).eq(LiveVideo::getId, targetId));
            case "image" -> imageMapper.update(null, new LambdaUpdateWrapper<LiveImage>()
                    .setSql(sql).eq(LiveImage::getId, targetId));
            case "music" -> musicMapper.update(null, new LambdaUpdateWrapper<LiveMusic>()
                    .setSql(sql).eq(LiveMusic::getId, targetId));
            case "article" -> articleMapper.update(null, new LambdaUpdateWrapper<Article>()
                    .setSql(sql).eq(Article::getId, targetId));
            case "novel" -> novelMapper.update(null, new LambdaUpdateWrapper<LiveNovel>()
                    .setSql(sql).eq(LiveNovel::getId, targetId));
            case "novel_book" -> novelBookMapper.update(null, new LambdaUpdateWrapper<LiveNovelBook>()
                    .setSql(sql).eq(LiveNovelBook::getId, targetId));
            default -> throw targetNotFound();
        }
    }

    private Map<Long, UserBriefDTO> loadBriefs(Set<Long> userIds) {
        if (userIds == null || userIds.isEmpty()) {
            return Map.of();
        }
        Map<Long, UserBriefDTO> briefs = userQuerySpi.listByIds(userIds);
        return briefs == null ? Map.of() : briefs;
    }

    private WorkCommentVO toCommentVO(WorkComment c, Map<Long, UserBriefDTO> briefs, Long me) {
        WorkCommentVO vo = new WorkCommentVO();
        vo.setId(c.getId());
        vo.setParentId(c.getParentId());
        vo.setUserId(c.getUserId());
        UserBriefDTO brief = briefs.get(c.getUserId());
        vo.setNickname(brief == null ? "用户" : brief.getNickname());
        vo.setAvatar(brief == null ? null : brief.getAvatar());
        vo.setContent(c.getContent());
        vo.setReplyToUserId(c.getReplyToUserId());
        if (c.getReplyToUserId() != null && c.getReplyToUserId() > 0) {
            UserBriefDTO replyTo = briefs.get(c.getReplyToUserId());
            vo.setReplyToName(replyTo == null ? "用户" : replyTo.getNickname());
        }
        vo.setCreateTime(c.getCreateTime());
        vo.setMine(c.getUserId().equals(me));
        return vo;
    }

    private static String truncate(String text, int max) {
        if (text == null) {
            return "";
        }
        return text.length() <= max ? text : text.substring(0, max);
    }

    /** 目标行快照的临时载体 */
    private record TargetSnap(String title, String coverUrl) {
    }
}
