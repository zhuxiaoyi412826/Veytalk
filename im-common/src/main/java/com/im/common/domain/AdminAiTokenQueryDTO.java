package com.im.common.domain;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 大模型 token 消耗的查询条件（V1.0.14 · im-admin 组装、im-ai 执行）。
 *
 * <p>回答后台「大模型消耗」那一屏的三问：总共用了多少 token、哪个用户用得最多、
 * 分场景各用了多少。全部条件可空——不传就是全历史汇总。时间区间按 {@code create_time} 收敛。
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class AdminAiTokenQueryDTO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 时间区间下界（含，按 create_time），null 不限 */
    private LocalDateTime startTime;

    /** 时间区间上界（含，按 create_time），null 不限 */
    private LocalDateTime endTime;

    /** 场景精确过滤（interview_chat / interview_asr / interview_tts / message_to_text 等），空白不过滤 */
    private String scene;

    /** 限定某个用户（从按人榜点进来时带），null 看全员 */
    private Long userId;

    /** 按账号/昵称模糊筛（实现方先反查 ID 集合再拼 IN），空白不过滤，与 userId 取交集 */
    private String userName;
}
