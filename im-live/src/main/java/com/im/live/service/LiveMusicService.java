package com.im.live.service;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.im.live.dto.req.LiveMusicCreateRequest;
import com.im.live.dto.vo.WorkVO;

/**
 * 音乐板块（音频信息流）服务：形状同 {@link LiveImageService}，只是本体是一个音频文件。
 *
 * <p>只管用户侧，后台侧走 {@code WorkAdminSpiImpl}，分工理由见 {@link LiveImageService} 注释。
 */
public interface LiveMusicService {

    /** 信息流分页：仅正常状态，公开流另过滤已隐藏；参数口径同 {@link LiveImageService#page} */
    Page<WorkVO> page(long current, long size, String category, String keyword, String sort, boolean mine);

    /** 发布音乐，作者取当前登录用户 */
    WorkVO publish(LiveMusicCreateRequest request);

    /** 编辑（仅本人，整表单替换）；非本人 {@code FORBIDDEN}，记录不存在 {@code NOT_FOUND} */
    WorkVO edit(Long id, LiveMusicCreateRequest request);

    /** 删除（仅本人，逻辑删除）；记录不存在幂等返回 */
    void delete(Long id);

    /** 隐藏/取消隐藏（仅本人）：隐藏后公开流对非作者不可见，本人「我的」仍可见；状态未变幂等不写库 */
    void updateHidden(Long id, boolean hidden);

    /** 改分类（仅本人）：把音乐改挂到另一个启用分类下；category 须为启用字典项，分类未变幂等不写库 */
    void updateCategory(Long id, String category);

    /** 播放计数 +1（原子自增，非强一致） */
    void increasePlayCount(Long id);
}
