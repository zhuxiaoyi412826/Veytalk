package com.im.live.spi;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.im.common.api.PageResult;
import com.im.common.api.ResultCode;
import com.im.common.domain.AdminWorkCommentDTO;
import com.im.common.domain.AdminWorkCommentQueryDTO;
import com.im.common.domain.UserBriefDTO;
import com.im.common.exception.BusinessException;
import com.im.common.spi.AdminWorkCommentSpi;
import com.im.common.spi.UserQuerySpi;
import com.im.common.util.TextUtil;
import com.im.live.entity.Article;
import com.im.live.entity.LiveImage;
import com.im.live.entity.LiveMusic;
import com.im.live.entity.LiveNovel;
import com.im.live.entity.LiveNovelBook;
import com.im.live.entity.LiveVideo;
import com.im.live.entity.WorkComment;
import com.im.live.mapper.ArticleMapper;
import com.im.live.mapper.LiveImageMapper;
import com.im.live.mapper.LiveMusicMapper;
import com.im.live.mapper.LiveNovelBookMapper;
import com.im.live.mapper.LiveNovelMapper;
import com.im.live.mapper.LiveVideoMapper;
import com.im.live.mapper.WorkCommentMapper;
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
 * 后台「全板块作品评论」治理契约的实现（{@link AdminWorkCommentSpi}）。
 *
 * <p>为什么实现落在 im-live：{@code im_work_comment} 表随互动功能一起建在直播内容侧（V1.0.21），
 * 只有本模块持有 {@link WorkCommentMapper}。星型架构下 im-admin 不能 import 业务 Mapper，
 * 于是「翻页、屏蔽/取消屏蔽、删除」这三件事必须由 im-live 通过 SPI 交出（同 {@link WorkAdminSpiImpl} 口径）。
 *
 * <p>不复用用户端 {@code WorkInteractionServiceImpl} 的评论读路径：那一侧只取 status=1、按时间升序、
 * 组一层楼中楼，而后台治理队列要含已屏蔽行、按时间倒序、平铺不组树。两者的过滤与排序口径本就是反的，
 * 强行复用只会给对外的用户端接口埋一个「跳过状态过滤」的旁路。这里只共享最纯粹的：批量取昵称（{@link UserQuerySpi}）
 * 与按 board 现查目标标题。
 *
 * <p>目标标题是「现查目标行」而非快照：评论表没有存 targetTitle，脱离作品语境一条辱骂没法定性。
 * 目标已被作者删除时（逻辑删，selectList 自动排除）给占位「作品已删除」，不留 null。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WorkCommentAdminSpiImpl implements AdminWorkCommentSpi {

    /** 单页上限：后台一屏最多 100 行，与 {@link WorkAdminSpiImpl} 同一口径 */
    private static final long MAX_PAGE_SIZE = 100;
    /** 关键词长度上限，防止一条 10KB 的 like 拖死全表扫 */
    private static final int KEYWORD_MAX = 50;
    /** 一级评论的 parentId 约定值 */
    private static final long ROOT_PARENT = 0L;

    /** board 白名单 + 中文名：板外值一律拒，避免治理队列混进无人认领的 board */
    private static final Map<String, String> BOARD_NAMES = Map.of(
            "video", "视频",
            "image", "图片",
            "music", "音乐",
            "article", "文章",
            "novel", "小说",
            "novel_book", "书籍");

    private final WorkCommentMapper commentMapper;
    private final LiveVideoMapper videoMapper;
    private final LiveImageMapper imageMapper;
    private final LiveMusicMapper musicMapper;
    private final ArticleMapper articleMapper;
    private final LiveNovelMapper novelMapper;
    private final LiveNovelBookMapper novelBookMapper;
    private final UserQuerySpi userQuerySpi;

    @Override
    public PageResult<AdminWorkCommentDTO> page(AdminWorkCommentQueryDTO query) {
        long current = Math.max(1, query.getCurrent());
        long size = Math.min(Math.max(1, query.getSize()), MAX_PAGE_SIZE);
        String board = normalizeBoard(query.getBoard());
        String keyword = normalizeKeyword(query.getKeyword());

        LambdaQueryWrapper<WorkComment> wrapper = new LambdaQueryWrapper<WorkComment>()
                .eq(board != null, WorkComment::getBoard, board)
                .eq(query.getTargetId() != null, WorkComment::getTargetId, query.getTargetId())
                .eq(query.getUserId() != null, WorkComment::getUserId, query.getUserId())
                .eq(query.getStatus() != null, WorkComment::getStatus, query.getStatus());
        applyKeyword(wrapper, keyword);
        wrapper.orderByDesc(WorkComment::getCreateTime);

        Page<WorkComment> result = commentMapper.selectPage(new Page<>(current, size), wrapper);
        if (result.getRecords().isEmpty()) {
            return PageResult.empty(current, size);
        }
        Map<Long, UserBriefDTO> briefs = briefsOf(result.getRecords());
        Map<String, String> titles = resolveTitles(result.getRecords());
        List<AdminWorkCommentDTO> dtos = new ArrayList<>(result.getRecords().size());
        for (WorkComment row : result.getRecords()) {
            dtos.add(toDTO(row, briefs, titles));
        }
        return PageResult.of(dtos, result.getTotal(), result.getCurrent(), result.getSize());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public AdminWorkCommentDTO setStatus(Long id, boolean blocked, Long operatorId, String reason) {
        WorkComment row = commentMapper.selectById(id);
        if (row == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "评论不存在或已被删除");
        }
        int target = blocked ? WorkComment.STATUS_BLOCKED : WorkComment.STATUS_NORMAL;
        // 幂等：目标态一致时不写库，只回读——重复点「屏蔽」不该刷新一串 update_time
        if (!Integer.valueOf(target).equals(row.getStatus())) {
            WorkComment patch = new WorkComment();
            patch.setId(row.getId());
            patch.setStatus(target);
            commentMapper.updateById(patch);
            // 一级评论连带处置其下全部回复：只藏父行会留下一批找不到父的回复，评论区永久残缺。
            // 楼中楼只有一层（parentId 恒为顶层评论 ID），一条 eq(parentId) 就够，不必递归。
            if (isRoot(row)) {
                commentMapper.update(null, new LambdaUpdateWrapper<WorkComment>()
                        .set(WorkComment::getStatus, target)
                        .eq(WorkComment::getParentId, id));
            }
            row.setStatus(target);
        }
        log.info("[后台评论管理] operator={} {}评论 {}: board={}, targetId={}, userId={}, reason={}",
                operatorId, blocked ? "屏蔽" : "取消屏蔽", id, row.getBoard(), row.getTargetId(),
                row.getUserId(), TextUtil.isBlank(reason) ? "—" : reason);
        return toDTO(row, briefsOf(List.of(row)), resolveTitles(List.of(row)));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void delete(Long id, Long operatorId) {
        WorkComment row = commentMapper.selectById(id);
        if (row == null) {
            // 幂等：不存在（或已被删过）时静默返回，只把真删掉的那次记进日志
            return;
        }
        commentMapper.deleteById(id);
        if (isRoot(row)) {
            // @TableLogic 下 delete(wrapper) 即逻辑删除，连带清掉挂在这条一级评论下的回复
            commentMapper.delete(new LambdaQueryWrapper<WorkComment>().eq(WorkComment::getParentId, id));
        }
        log.info("[后台评论管理] operator={} 删除评论 {}: board={}, targetId={}, userId={}",
                operatorId, id, row.getBoard(), row.getTargetId(), row.getUserId());
    }

    /* ==================== 组装 ==================== */

    private AdminWorkCommentDTO toDTO(WorkComment row, Map<Long, UserBriefDTO> briefs, Map<String, String> titles) {
        Long replyTo = row.getReplyToUserId();
        boolean hasReply = replyTo != null && replyTo > 0;
        return AdminWorkCommentDTO.builder()
                .id(row.getId())
                .board(row.getBoard())
                .boardName(BOARD_NAMES.getOrDefault(row.getBoard(), row.getBoard()))
                .targetId(row.getTargetId())
                .targetTitle(titles.getOrDefault(titleKey(row.getBoard(), row.getTargetId()), "作品已删除"))
                .userId(row.getUserId())
                .userNickname(nickOf(briefs.get(row.getUserId())))
                .content(row.getContent())
                .parentId(row.getParentId())
                .replyToUserId(replyTo)
                .replyUserNickname(hasReply ? nickOf(briefs.get(replyTo)) : null)
                .status(row.getStatus())
                .createTime(row.getCreateTime())
                .build();
    }

    private static boolean isRoot(WorkComment row) {
        return row.getParentId() == null || row.getParentId() == ROOT_PARENT;
    }

    private static String titleKey(String board, Long targetId) {
        return board + "#" + targetId;
    }

    /* ==================== 昵称 / 目标标题批量 ==================== */

    /** 批量取评论者与被回复人昵称，一次查完避免逐行 N+1；replyToUserId=0（一级）不进集合 */
    private Map<Long, UserBriefDTO> briefsOf(List<WorkComment> rows) {
        Set<Long> ids = new HashSet<>();
        for (WorkComment row : rows) {
            if (row.getUserId() != null) {
                ids.add(row.getUserId());
            }
            if (row.getReplyToUserId() != null && row.getReplyToUserId() > 0) {
                ids.add(row.getReplyToUserId());
            }
        }
        return ids.isEmpty() ? Map.of() : userQuerySpi.listByIds(ids);
    }

    /** 昵称兜底：查不到给「已注销用户」，昵称空退账号名——表格里空白一格会被当成渲染 bug */
    private String nickOf(UserBriefDTO brief) {
        if (brief == null) {
            return "已注销用户";
        }
        return TextUtil.isNotBlank(brief.getNickname()) ? brief.getNickname() : brief.getUsername();
    }

    /**
     * 按 board 分组现查目标标题（只 select id + title，天然不带 LONGTEXT 正文）。
     * 目标已删的行不会出现在结果里，交由 {@link #toDTO} 兜占位。
     *
     * @return key 为 {@code board#targetId}
     */
    private Map<String, String> resolveTitles(List<WorkComment> rows) {
        Map<String, Set<Long>> byBoard = new HashMap<>();
        for (WorkComment row : rows) {
            if (row.getTargetId() != null && row.getTargetId() > 0 && BOARD_NAMES.containsKey(row.getBoard())) {
                byBoard.computeIfAbsent(row.getBoard(), k -> new HashSet<>()).add(row.getTargetId());
            }
        }
        Map<String, String> out = new HashMap<>();
        byBoard.forEach((board, ids) -> collectTitles(board, ids, out));
        return out;
    }

    private void collectTitles(String board, Set<Long> ids, Map<String, String> out) {
        switch (board) {
            case "video" -> {
                for (LiveVideo v : videoMapper.selectList(new LambdaQueryWrapper<LiveVideo>()
                        .select(LiveVideo::getId, LiveVideo::getTitle).in(LiveVideo::getId, ids))) {
                    out.put(titleKey(board, v.getId()), v.getTitle());
                }
            }
            case "image" -> {
                for (LiveImage v : imageMapper.selectList(new LambdaQueryWrapper<LiveImage>()
                        .select(LiveImage::getId, LiveImage::getTitle).in(LiveImage::getId, ids))) {
                    out.put(titleKey(board, v.getId()), v.getTitle());
                }
            }
            case "music" -> {
                for (LiveMusic v : musicMapper.selectList(new LambdaQueryWrapper<LiveMusic>()
                        .select(LiveMusic::getId, LiveMusic::getTitle).in(LiveMusic::getId, ids))) {
                    out.put(titleKey(board, v.getId()), v.getTitle());
                }
            }
            case "article" -> {
                for (Article v : articleMapper.selectList(new LambdaQueryWrapper<Article>()
                        .select(Article::getId, Article::getTitle).in(Article::getId, ids))) {
                    out.put(titleKey(board, v.getId()), v.getTitle());
                }
            }
            case "novel" -> {
                for (LiveNovel v : novelMapper.selectList(new LambdaQueryWrapper<LiveNovel>()
                        .select(LiveNovel::getId, LiveNovel::getTitle).in(LiveNovel::getId, ids))) {
                    out.put(titleKey(board, v.getId()), v.getTitle());
                }
            }
            case "novel_book" -> {
                for (LiveNovelBook v : novelBookMapper.selectList(new LambdaQueryWrapper<LiveNovelBook>()
                        .select(LiveNovelBook::getId, LiveNovelBook::getTitle).in(LiveNovelBook::getId, ids))) {
                    out.put(titleKey(board, v.getId()), v.getTitle());
                }
            }
            default -> {
                // board 白名单已在 page/查询里把关，这里不会到
            }
        }
    }

    /* ==================== 小工具 ==================== */

    /** board 留空=不限（全站待处理队列）；给了非空值必须落在白名单，脏值直接拒 */
    private String normalizeBoard(String raw) {
        if (TextUtil.isBlank(raw)) {
            return null;
        }
        String board = raw.trim();
        if (!BOARD_NAMES.containsKey(board)) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "未知板块: " + board);
        }
        return board;
    }

    /**
     * 关键词过滤：内容模糊匹配；纯数字（≤18 位防 long 溢出）时额外认「评论 ID 精确命中」。
     * 与作品队列的关键词不同——评论没有标题可搜，能拿到的标识就是内容片段和工单里贴的评论 ID。
     */
    private void applyKeyword(LambdaQueryWrapper<WorkComment> wrapper, String keyword) {
        if (keyword == null) {
            return;
        }
        boolean numeric = keyword.length() <= 18 && keyword.chars().allMatch(Character::isDigit);
        wrapper.and(w -> {
            w.like(WorkComment::getContent, keyword);
            if (numeric) {
                w.or().eq(WorkComment::getId, Long.parseLong(keyword));
            }
        });
    }

    private String normalizeKeyword(String raw) {
        if (TextUtil.isBlank(raw)) {
            return null;
        }
        String keyword = raw.trim();
        return keyword.length() > KEYWORD_MAX ? keyword.substring(0, KEYWORD_MAX) : keyword;
    }
}
