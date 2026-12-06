package com.im.message.spi;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.im.common.api.PageResult;
import com.im.common.api.ResultCode;
import com.im.common.domain.AdminTextModerationDTO;
import com.im.common.domain.AdminTextModerationQueryDTO;
import com.im.common.domain.UserBriefDTO;
import com.im.common.exception.BusinessException;
import com.im.common.spi.AdminTextModerationSpi;
import com.im.common.spi.UserQuerySpi;
import com.im.common.util.TextUtil;
import com.im.message.entity.TextModerationLog;
import com.im.message.mapper.TextModerationLogMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 后台文字审核记录契约的实现（{@link AdminTextModerationSpi}）。
 *
 * <p>取数形状与图片侧 {@code ModerationAdminSpiImpl} 同构：流水表低频（命中才有行）、条件全是等值
 * + 时间区间、排序固定主键倒序（雪花 ID 即时间序），没有任何「必须带范围」的硬约束，也不需要
 * 雪花边界换算——这张表的量级（一年到不了几万行）不值得为它设计那套。
 *
 * <p>与图片侧不同的一点：这一屏吐的是<b>遮罩前的聊天正文</b>，权限口径被 im-admin 抬到
 * {@code system:message:manage}（读任意聊天正文那一档）。分页时正文按 {@value #CONTENT_MAX} 字截断
 * 并置 {@code contentTruncated}，全文走 {@link #detail}（那个动作会在 im-admin 侧留一行只读审计）。
 *
 * <p>昵称回填一页一次 {@code listByIds}；查不到（含已注销被匿名化）落「已注销用户」占位——
 * 注销恰恰是最要追溯的场景，占位比空白强。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TextModerationAdminSpiImpl implements AdminTextModerationSpi {

    /** 单页上限：一行带前后两段正文，比纯数字列贵，与图片侧、消息检索同档收到 50 */
    private static final long MAX_PAGE_SIZE = 50;
    /** 按用户名筛时反查用户 ID 的上限：命中太多会放大 IN 子句，实现方内部还会再夹一层 */
    private static final int USER_NAME_MAX = 50;
    /** 分页列表里前后正文的截断长度；detail 回全文不截 */
    private static final int CONTENT_MAX = 200;
    /** warn_content 回写上限，与 DDL 的 VARCHAR(500) 对齐 */
    private static final int WARN_CONTENT_MAX = 500;
    private static final String DELETED_NICKNAME = "已注销用户";

    private final TextModerationLogMapper textModerationLogMapper;
    private final UserQuerySpi userQuerySpi;

    @Override
    public PageResult<AdminTextModerationDTO> pageLogs(AdminTextModerationQueryDTO query) {
        AdminTextModerationQueryDTO safe = query == null ? new AdminTextModerationQueryDTO() : query;
        long current = Math.max(1, safe.getCurrent());
        long size = Math.min(Math.max(1, safe.getSize()), MAX_PAGE_SIZE);

        // 按用户名筛（管理员只有名字没有 ID）：先把昵称 / 账号模糊反查成用户 ID 集。
        // 给了名字却一个都没搜到就直接空页——不能让它退化成对全表扫。
        String userName = trim(safe.getUserName());
        List<Long> nameUserIds = TextUtil.isBlank(userName) ? List.of()
                : userQuerySpi.searchUserIds(userName, USER_NAME_MAX);
        if (TextUtil.isNotBlank(userName) && nameUserIds.isEmpty()) {
            return PageResult.empty(current, size);
        }

        LambdaQueryWrapper<TextModerationLog> wrapper = Wrappers.<TextModerationLog>lambdaQuery()
                .eq(safe.getUserId() != null, TextModerationLog::getUserId, safe.getUserId())
                .in(!nameUserIds.isEmpty(), TextModerationLog::getUserId, nameUserIds)
                .eq(TextUtil.isNotBlank(safe.getScene()), TextModerationLog::getScene, trim(safe.getScene()))
                .ge(safe.getStartTime() != null, TextModerationLog::getCreateTime, safe.getStartTime())
                .le(safe.getEndTime() != null, TextModerationLog::getCreateTime, safe.getEndTime())
                .orderByDesc(TextModerationLog::getId);

        Page<TextModerationLog> page = textModerationLogMapper.selectPage(Page.of(current, size), wrapper);
        List<AdminTextModerationDTO> records = toRows(page.getRecords(), false);
        return new PageResult<>(records, page.getTotal(), current, size, page.getPages());
    }

    @Override
    public AdminTextModerationDTO detail(Long id) {
        BusinessException.throwIf(id == null, ResultCode.BAD_REQUEST, "缺少文字审核记录 ID");
        TextModerationLog row = textModerationLogMapper.selectById(id);
        // 记录不存在要说是「不存在」而不是回 null：否则拿一个猜的主键就能枚举「哪些 ID 有记录」
        BusinessException.throwIf(row == null, ResultCode.NOT_FOUND, "文字审核记录不存在");
        return toRows(List.of(row), true).get(0);
    }

    @Override
    public AdminTextModerationDTO markWarned(Long id, String warnContent, Long operatorId, LocalDateTime when) {
        BusinessException.throwIf(id == null, ResultCode.BAD_REQUEST, "缺少文字审核记录 ID");
        TextModerationLog existing = textModerationLogMapper.selectById(id);
        BusinessException.throwIf(existing == null, ResultCode.NOT_FOUND, "文字审核记录不存在");
        // 只补写 warn_* 四列：新建空实体带 id + 这几列，updateById 的 SET 子句不碰正文与判定列
        int prevCount = existing.getWarnCount() == null ? 0 : existing.getWarnCount();
        TextModerationLog patch = new TextModerationLog();
        patch.setId(id);
        patch.setWarnCount(prevCount + 1);
        patch.setWarnTime(when == null ? LocalDateTime.now() : when);
        patch.setWarnContent(trimTo(warnContent, WARN_CONTENT_MAX));
        patch.setWarnBy(operatorId);
        textModerationLogMapper.updateById(patch);

        // 回读整行（含未改的正文）组装返回，供前端就地刷新这一行的警告态
        existing.setWarnCount(patch.getWarnCount());
        existing.setWarnTime(patch.getWarnTime());
        existing.setWarnContent(patch.getWarnContent());
        existing.setWarnBy(patch.getWarnBy());
        return toRows(List.of(existing), false).get(0);
    }

    /* ==================== 内部 ==================== */

    /**
     * 实体行 → 后台视图，一页一次批量回填昵称。
     *
     * @param full {@code false} 时前后正文按 {@value #CONTENT_MAX} 字截断并置 {@code contentTruncated}
     */
    private List<AdminTextModerationDTO> toRows(List<TextModerationLog> rows, boolean full) {
        if (rows.isEmpty()) {
            return List.of();
        }
        Set<Long> userIds = new HashSet<>();
        for (TextModerationLog row : rows) {
            userIds.add(row.getUserId());
        }
        Map<Long, UserBriefDTO> users = userQuerySpi.listByIds(userIds);

        List<AdminTextModerationDTO> result = new ArrayList<>(rows.size());
        for (TextModerationLog row : rows) {
            UserBriefDTO user = users.get(row.getUserId());
            String before = row.getContentBefore();
            String after = row.getContentAfter();
            boolean truncated = !full && (overMax(before) || overMax(after));
            result.add(AdminTextModerationDTO.builder()
                    .id(row.getId())
                    .userId(row.getUserId())
                    .nickname(user == null || TextUtil.isBlank(user.getNickname())
                            ? DELETED_NICKNAME : user.getNickname())
                    .scene(row.getScene())
                    .contentBefore(full || !overMax(before) ? before : before.substring(0, CONTENT_MAX))
                    .contentAfter(full || !overMax(after) ? after : after.substring(0, CONTENT_MAX))
                    .hitWords(splitHitWords(row.getHitWords()))
                    .conversationId(row.getConversationId())
                    .messageId(row.getMessageId())
                    .contentTruncated(truncated)
                    .warnCount(row.getWarnCount() == null ? 0 : row.getWarnCount())
                    .warnTime(row.getWarnTime())
                    .warnContent(row.getWarnContent())
                    .warnBy(row.getWarnBy())
                    .createTime(row.getCreateTime())
                    .build());
        }
        return result;
    }

    private boolean overMax(String value) {
        return value != null && value.length() > CONTENT_MAX;
    }

    /** 逗号串还原命中词列表；空串给空列表而不是 null，前端可无脑遍历渲染标签 */
    private List<String> splitHitWords(String raw) {
        if (TextUtil.isBlank(raw)) {
            return List.of();
        }
        List<String> words = new ArrayList<>();
        for (String word : Arrays.asList(raw.split(","))) {
            if (TextUtil.isNotBlank(word)) {
                words.add(word.trim());
            }
        }
        return words;
    }

    private String trim(String value) {
        return value == null ? null : value.trim();
    }

    private String trimTo(String value, int max) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.length() > max ? trimmed.substring(0, max) : trimmed;
    }
}
