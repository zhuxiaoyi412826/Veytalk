package com.im.common.spi;

import com.im.common.api.PageResult;
import com.im.common.domain.AdminWorkCommentDTO;
import com.im.common.domain.AdminWorkCommentQueryDTO;

/**
 * 后台「全板块作品评论」（{@code im_work_comment}）治理契约，由 im-live 实现（{@code WorkCommentAdminSpiImpl}）。
 *
 * <p>星型架构老问题（与 {@link AdminWorkSpi}、{@link AdminMomentSpi} 同源）：im-admin 不能 import
 * {@code WorkCommentMapper}，但「翻页、屏蔽/取消屏蔽、以管理员身份删除」这三件事只有持有该表的 im-live 能做。
 *
 * <p>评论 ID 是全局雪花，天然跨板块唯一，故方法只收 {@code id}，不再带 board——屏蔽/删除一条评论
 * 不需要先知道它挂在哪个板块（板块只是列表上的过滤维度）。
 *
 * <p>权限仍是「一屏一个点」：本契约的调用方在 im-admin 侧统一校 {@code ImConstants.PERM_SYSTEM_COMMENT_MANAGE}
 * （见 {@code AdminWorkCommentController}），校验不在本接口里。
 *
 * <p>实现方注意：im-admin 侧用 {@code ObjectProvider} 消费，没装直播模块时后台显示「模块未装配」而不是 500。
 */
public interface AdminWorkCommentSpi {

    /**
     * 翻页查跨作品的评论队列，<b>含已屏蔽</b>（status=2）；排序写死创建时间倒序，分页上限由实现方自己夹。
     * 每行补齐评论者昵称、被回复人昵称与目标作品标题（目标已删给占位）。
     */
    PageResult<AdminWorkCommentDTO> page(AdminWorkCommentQueryDTO query);

    /**
     * 屏蔽 / 取消屏蔽（改 {@code status}：1 正常 2 已屏蔽）。屏蔽后用户端评论区即刻不可见。
     *
     * <p>对一级评论（parentId=0）操作时<b>连带处置它下面的全部回复</b>：只藏父行会留下一批
     * 找不到父的回复，评论区就永久残缺。恢复时同样连带（父放出来，子才有意义）。幂等：目标态一致时静默返回。
     *
     * @param blocked {@code true} 置为已屏蔽（status=2），{@code false} 恢复正常（status=1）
     * @param reason  事由，只进服务端审计日志，可为空
     */
    AdminWorkCommentDTO setStatus(Long id, boolean blocked, Long operatorId, String reason);

    /**
     * 以管理员身份删除（逻辑删除 {@code deleted=1}，与作者自删同一落点）。
     *
     * <p>删一级评论连带逻辑删其下全部回复。幂等：记录不存在时静默返回。
     */
    void delete(Long id, Long operatorId);
}
