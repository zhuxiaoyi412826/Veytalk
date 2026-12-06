package com.im.common.spi;

import com.im.common.api.PageResult;
import com.im.common.domain.AdminTextModerationDTO;
import com.im.common.domain.AdminTextModerationQueryDTO;

import java.time.LocalDateTime;

/**
 * 后台文字审核记录契约，由 im-message 实现（{@code TextModerationAdminSpiImpl}）。
 *
 * <p>存在理由：聊天文本在发送链路里被敏感词遮罩时，遮罩前的原文与命中词只在那一刻可得
 * （落库的 {@code im_message.content} 已是遮罩后的），要留「屏蔽前后对照」必须在遮罩点就近写进
 * {@code im_text_moderation_log}。写侧与读侧都归 im-message（数据本就产自它的发送链路），
 * im-admin 经本契约取数与回写警告态——与 {@link AdminModerationSpi}（图片侧）同一套星型约束，
 * 只是分属两张表、两套检索条件，故不并入同一接口。
 *
 * <p>权限口径由调用方（im-admin 的控制器）把关，统一到 {@code system:message:manage}
 * 而非图片侧的 {@code system:log}：这一屏吐的是遮罩前的聊天正文，与「读任意两人聊天记录」同级。
 */
public interface AdminTextModerationSpi {

    /**
     * 文字命中流水翻页：主键倒序，昵称批量回填，正文按阈值截断并置 {@code contentTruncated}。
     */
    PageResult<AdminTextModerationDTO> pageLogs(AdminTextModerationQueryDTO query);

    /**
     * 某条记录的全文（遮罩前后正文都不截断）。
     *
     * @throws com.im.common.exception.BusinessException 记录不存在时抛 {@code NOT_FOUND}
     */
    AdminTextModerationDTO detail(Long id);

    /**
     * 记一次警告下发：累加 {@code warn_count} 并覆盖 {@code warn_time/warn_content/warn_by}。
     *
     * <p>仅在 im-admin 已成功经客服发出消息后调用（发送失败不到这一步），所以这里的写入
     * 与「用户确实收到了警告」保持一致。返回回写后的那一行，供前端就地刷新。
     *
     * @param when 警告时刻，由调用方传入（保持与消息发送同一时间基准）
     * @throws com.im.common.exception.BusinessException 记录不存在时抛 {@code NOT_FOUND}
     */
    AdminTextModerationDTO markWarned(Long id, String warnContent, Long operatorId, LocalDateTime when);
}
