package com.im.common.domain;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serial;
import java.io.Serializable;
import java.util.List;

/**
 * 大模型 token 消耗统计结果（V1.0.14 · im-ai 聚合返回）。
 *
 * <p>一次查询回三块：总量（{@code total*}）、分场景（{@code byScene}）、按人倒序（{@code byUser}）。
 * 全部从 {@code im_ai_usage} 的 token 三列 {@code SUM} 出来；厂商未回 usage 的行 token 记 0，
 * 不影响调用次数（{@code calls}）口径。排序固定：byScene / byUser 均按 totalTokens 倒序。
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class AdminAiTokenStatsDTO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 命中区间的调用总次数（含失败） */
    private Long totalCalls;

    /** 命中区间的输入 token 合计 */
    private Long totalPromptTokens;

    /** 命中区间的输出 token 合计 */
    private Long totalCompletionTokens;

    /** 命中区间的总 token 合计 */
    private Long totalTokens;

    /** 用过 AI 的去重人数（token 口径的「多少人」） */
    private Long activeUsers;

    /** 分场景 token 消耗（按 totalTokens 倒序） */
    private List<SceneToken> byScene;

    /** 按人 token 消耗（按 totalTokens 倒序，取前若干名） */
    private List<UserToken> byUser;

    /** 分场景一行 */
    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SceneToken implements Serializable {

        @Serial
        private static final long serialVersionUID = 1L;

        private String scene;
        private Long calls;
        private Long promptTokens;
        private Long completionTokens;
        private Long totalTokens;
    }

    /** 按人一行 */
    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    public static class UserToken implements Serializable {

        @Serial
        private static final long serialVersionUID = 1L;

        private Long userId;
        /** 展示名（昵称优先，兜底账号名；注销显示「已注销用户」） */
        private String userName;
        private Long calls;
        private Long promptTokens;
        private Long completionTokens;
        private Long totalTokens;
    }
}
