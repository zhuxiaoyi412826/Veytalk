package com.im.live.service;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.im.live.dto.req.CommentAddRequest;
import com.im.live.dto.req.HistoryRecordRequest;
import com.im.live.dto.vo.WorkCommentVO;
import com.im.live.dto.vo.WorkInteractItemVO;
import com.im.live.dto.vo.WorkInteractStatusVO;

import java.util.List;
import java.util.Map;

/**
 * 全板块互动服务（V1.0.21）：收藏 / 点赞 / 评论 / 浏览历史，board 区分板块
 * （video / image / music / article / novel / novel_book）。
 *
 * <p>一个服务吃五个板块：四张互动表都以 board + target_id 定位目标，各板块的差异收敛在
 * 目标行反查（快照标题/封面、点赞数 ±1 落哪张表）这一个 switch 里，新增板块只加 case。
 */
public interface WorkInteractionService {

    /** 收藏/取消收藏（toggle）：返回操作后是否已收藏；收藏行带目标标题/封面快照 */
    boolean toggleFavorite(String board, Long targetId);

    /** 点赞/取消点赞（toggle）：同事务内对目标表 like_count 原子 ±1；返回操作后是否已赞 */
    boolean toggleLike(String board, Long targetId);

    /** 批量查当前用户对一页目标的互动态与点赞数（信息流卡片渲染后补一次） */
    Map<Long, WorkInteractStatusVO> statusBatch(String board, List<Long> targetIds);

    /** 发表评论/回复（仅一层楼中楼），返回带昵称头像的完整行 */
    WorkCommentVO addComment(String board, Long targetId, CommentAddRequest request);

    /** 评论区时间序分页（升序，一级与楼中楼一起返回，前端按 parentId 分组） */
    Page<WorkCommentVO> pageComments(String board, Long targetId, long current, long size);

    /** 删除自己的评论（逻辑删）；他人评论回 FORBIDDEN，不存在幂等返回 */
    void deleteComment(Long id);

    /** 浏览历史上报（upsert）：重复浏览顶新最近时间；小说带 bookId/progress 兼作跨设备续读 */
    void recordHistory(HistoryRecordRequest request);

    /** 我的收藏分页（board 空则全板块），按收藏时间倒序 */
    Page<WorkInteractItemVO> pageFavorites(String board, long current, long size);

    /** 我的历史分页（board 空则全板块），按最近浏览时间倒序 */
    Page<WorkInteractItemVO> pageHistory(String board, long current, long size);

    /** 清空历史（board 空则全板块清） */
    void clearHistory(String board);

    /** 小说按书取续读进度（最近一次浏览的章节与章内百分比）；没读过回 null */
    WorkInteractItemVO getNovelProgress(Long bookId);

    /**
     * 现查目标行的打开所需字段（收藏/历史快照不含这些）：image 回 imageUrls、music/video 回
     * fileUrl+duration、其余回标题封面；目标已删回 NOT_FOUND，由前端提示并刷新列表。
     */
    Map<String, Object> getTarget(String board, Long targetId);
}
