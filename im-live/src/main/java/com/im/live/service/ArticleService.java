package com.im.live.service;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.im.live.dto.req.ArticleSaveRequest;
import com.im.live.dto.vo.ArticleVO;

/**
 * 直播页「文章」板块服务（作者侧）：广场分页、我的分页、详情、新建、编辑、删除与提交审核。
 *
 * <p>与后台的 {@code AdminArticleSpi} 各管各的口径：本服务面向登录用户，广场只吐 status=2、
 * 「我的」吐本人全部状态、编辑严格限本人且限草稿/驳回态；后台那套看全状态、能代写与越权改删。
 * 两者不复用方法语义，避免把「仅本人可编辑」的校验绕进共用路径。
 */
public interface ArticleService {

    /**
     * 广场分页：仅 {@code status=2} 的已发布文章且未隐藏（{@code hidden=0}），按创建时间倒序；批量补全作者昵称/头像，不含正文。
     *
     * @param category 二级分类精确过滤，{@code null}/空/「全部」不限
     */
    Page<ArticleVO> pagePublic(long current, long size, String category);

    /**
     * 我的文章：当前登录用户所写，含全部状态（草稿/待审/驳回/已发布/已下架）与已隐藏，按创建时间倒序，不含正文。
     */
    Page<ArticleVO> pageMine(long current, long size);

    /**
     * 详情：含正文。已发布且未隐藏对任何人可见；作者已隐藏（非作者/非管理员）回 {@code NOT_FOUND}；未发布仅本人与管理员可见，否则 {@code FORBIDDEN}。
     * 命中对外可见（已发布且未隐藏）文章时对 {@code view_count} 原子自增。
     */
    ArticleVO detail(Long id);

    /**
     * 新建：作者=登录用户，{@code action=submit} 落待审(1) 否则落草稿(0)；服务端拼封面受控地址。
     */
    ArticleVO create(ArticleSaveRequest request);

    /**
     * 编辑：仅本人且状态为草稿(0)/驳回(3) 可改；{@code action=submit} 改完重新送审(1)，否则维持草稿(0)。
     */
    ArticleVO update(Long id, ArticleSaveRequest request);

    /**
     * 提交审核：把本人草稿(0)/驳回(3) 的文章置为待审(1)。非法状态或越权报错。
     */
    ArticleVO submit(Long id);

    /**
     * 删除（逻辑删除）：仅作者本人可删，否则 {@code FORBIDDEN}；记录不存在幂等返回。
     */
    void delete(Long id);

    /**
     * 隐藏/取消隐藏（仅作者本人）：隐藏后广场与详情对非作者/非管理员不可见，本人「我的」仍可见；
     * 只对已发布文章有实际可见性意义（草稿/待审/驳回本就仅本人可见）；状态未变幂等不写库。
     */
    void updateHidden(Long id, boolean hidden);

    /**
     * 改分类（仅作者本人）：把文章改挂到另一个启用的文章分类下；category 须为启用字典项，分类未变幂等不写库。
     * 与编辑不同：不改状态机（草稿/待审/已发布均可改分类，不会因改分类重新送审）。
     */
    void updateCategory(Long id, String category);
}
