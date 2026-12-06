package com.im.message.service;

import com.im.common.util.TextUtil;
import com.im.message.entity.TextModerationLog;
import com.im.message.mapper.TextModerationLogMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 文字敏感词命中留痕的写侧服务。
 *
 * <p>存在理由：遮罩后的正文才是落库与投递的内容，「屏蔽前原文 + 命中词」只在遮罩那一刻随
 * {@code SensitiveWordFilter.MaskResult} 短暂存在，必须就地写进 {@code im_text_moderation_log}
 * 才能供后台「审核记录 · 文字」复现对照。这一屏是低频写（只有真被遮到词才落一行）。
 *
 * <p><b>全程 best-effort</b>：与 {@code ModerationServiceImpl.persist} 同一取向——留痕是附属功能，
 * 绝不能因为这张表写失败（表未建、库抖动、超长）就把用户的正常消息发送/编辑事务回滚掉。
 * 因此 {@link #record} 吞掉一切异常只记 WARN，且调用方一律放在事务提交后（{@code afterCommit}）执行，
 * 不回拖消息主链路。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TextModerationService {

    /** 发送场景：{@code TextContentHandler.normalize} 遮罩命中后，send 落库拿到 messageId 时写 */
    public static final String SCENE_CHAT_SEND = "chat_send";
    /** 编辑场景：{@code MessageServiceImpl.edit} 遮罩命中时写 */
    public static final String SCENE_CHAT_EDIT = "chat_edit";

    /** hit_words 入库上限（字符），与 DDL 的 VARCHAR(500) 对齐：留痕字段宁可截断也不能撑爆列报错 */
    private static final int HIT_WORDS_MAX = 500;

    private final TextModerationLogMapper textModerationLogMapper;

    /**
     * 记一条文字命中流水。best-effort：任何异常都被吞掉并记 WARN，不影响调用方。
     *
     * @param scene         {@link #SCENE_CHAT_SEND} / {@link #SCENE_CHAT_EDIT}
     * @param contentBefore 遮罩前原文（已 XSS 清洗但未遮词）
     * @param contentAfter  遮罩后正文（实际落库与投递内容）
     * @param hitWords      命中的敏感词片段（服务端已去重限长），空则不落
     */
    public void record(Long userId, String scene, String contentBefore, String contentAfter,
                       List<String> hitWords, Long conversationId, Long messageId) {
        try {
            TextModerationLog row = new TextModerationLog();
            row.setUserId(userId);
            row.setScene(scene);
            row.setContentBefore(contentBefore);
            row.setContentAfter(contentAfter);
            row.setHitWords(joinHitWords(hitWords));
            row.setConversationId(conversationId);
            row.setMessageId(messageId);
            row.setWarnCount(0);
            textModerationLogMapper.insert(row);
        } catch (Exception e) {
            // 表未建 / 库抖动 / 字段超长都在这里被兜住：留痕失败不该惊动正在发消息的用户
            log.warn("[文字审核] 命中流水落库失败（不重试、不影响消息收发）: userId={}, scene={}, err={}",
                    userId, scene, e.getMessage());
        }
    }

    /**
     * 命中词列表 → 逗号串入库（与 DDL 注释口径一致）：去空白、丢空项，累计超过 {@link #HIT_WORDS_MAX} 即停。
     */
    private String joinHitWords(List<String> hitWords) {
        if (hitWords == null || hitWords.isEmpty()) {
            return null;
        }
        StringBuilder builder = new StringBuilder();
        for (String word : hitWords) {
            if (TextUtil.isBlank(word)) {
                continue;
            }
            int next = builder.length() + word.length() + (builder.length() == 0 ? 0 : 1);
            if (next > HIT_WORDS_MAX) {
                break;
            }
            if (builder.length() > 0) {
                builder.append(',');
            }
            builder.append(word.trim());
        }
        return builder.length() == 0 ? null : builder.toString();
    }
}
