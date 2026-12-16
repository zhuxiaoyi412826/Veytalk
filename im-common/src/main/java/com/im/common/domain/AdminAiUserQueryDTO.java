package com.im.common.domain;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * AI 用量按人聚合的查询条件（im-admin 组装、im-ai 执行）。
 *
 * <p>排序固定在实现方：累计耗时（{@code totalMs}）倒序——这一屏要回答的第一个问题
 * 就是「谁烧得最多」，把消耗最多的人排最前（按 token 口径可切 sortBy=tokens）。
 * 找人支持 {@code userName} 按账号/昵称模糊筛：实现方先经 {@code UserQuerySpi.searchUserIds}
 * 把名字变成 ID 集合再拼 IN（聚合发生在 {@code im_ai_usage} 上，昵称在 im-user 的表里，
 * 跨模块 LIKE 只能走契约反查），给了名字却无命中直接空页；{@code userId} 精确过滤保留，两者取交集。
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class AdminAiUserQueryDTO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 精确限定某个用户，null 看全员 */
    private Long userId;

    /** 按账号/昵称模糊筛（实现方先反查 ID 集合再拼 IN），空白不过滤，与 userId 取交集 */
    private String userName;

    /** 只看已被封禁 AI 功能的账号 */
    private Boolean bannedOnly;

    /** 时间区间下界（含，按 create_time），null 不限（V1.0.14） */
    private LocalDateTime startTime;

    /** 时间区间上界（含，按 create_time），null 不限（V1.0.14） */
    private LocalDateTime endTime;

    /** 倒序口径（V1.0.14）："tokens" 按总 token 倒序，其余/ null 按累计耗时倒序 */
    private String sortBy;

    /** 页码，从 1 开始 */
    private long current;

    /** 每页条数，实现方自己夹上限 */
    private long size;
}
