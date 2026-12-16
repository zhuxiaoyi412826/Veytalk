package com.im.live.service;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.im.live.dto.req.LiveVideoCreateRequest;
import com.im.live.dto.vo.LiveVideoVO;

/**
 * 直播页「视频」板块服务：短视频信息流的分页、发布、删除与播放计数。
 *
 * <p>与 {@code LiveRoomService} 同属控制面，但更薄——不涉及推流、心跳与签名，只是
 * 「一条文件记录 + 一份展示元数据」的增删查。视频与封面本体的上传走通用 {@code im-file}，
 * 本服务只在 {@code im_live_video} 里落一条信息流记录。
 */
public interface LiveVideoService {

    /**
     * 信息流分页：仅 {@code status=1} 的正常视频，公开流另过滤 {@code hidden=1}，批量补全上传者昵称/头像。
     *
     * @param category 二级分类精确过滤，空则不限分类
     * @param keyword  标题模糊搜索，空则不过滤
     * @param sort     {@code hot}=按播放量倒序（最热），其余按发布时间倒序（最新）
     * @param mine     {@code true}=只看当前登录用户上传的视频（左侧「我的」频道，含已隐藏）；
     *                 {@code false}=公开信息流，过滤掉作者自助隐藏（hidden=1）的视频
     */
    Page<LiveVideoVO> page(long current, long size, String category, String keyword, String sort, boolean mine);

    /**
     * 发布：据前端上传返回的 fileId/coverFileId 建一行信息流记录，服务端拼受控访问地址。
     */
    LiveVideoVO create(LiveVideoCreateRequest request);

    /**
     * 删除（逻辑删除）：仅上传者本人可删，否则 {@code FORBIDDEN}；记录不存在幂等返回。
     */
    void delete(Long id);

    /**
     * 修改分类（仅上传者本人）：把自己的一条视频改挂到另一个<b>启用</b>分类下，
     * 否则 {@code FORBIDDEN}；分类不在启用字典内回 {@code BAD_REQUEST}。目标分类与当前一致时幂等不写库。
     */
    void updateCategory(Long id, String category);

    /**
     * 隐藏/取消隐藏（仅上传者本人）：隐藏后公开信息流与详情对非作者不可见，
     * 本人「我的」频道仍可见；状态未变时幂等不写库。
     */
    void updateHidden(Long id, boolean hidden);

    /**
     * 播放计数 +1。记录不存在时静默返回——播放是展示侧的锦上添花，不该因并发删除而报错。
     */
    void increasePlayCount(Long id);
}
