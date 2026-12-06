package com.im.admin.service;

import com.im.admin.audit.AdminReadAuditRecorder;
import com.im.common.api.PageResult;
import com.im.common.api.ResultCode;
import com.im.common.constant.ImConstants;
import com.im.common.domain.AdminTextModerationDTO;
import com.im.common.domain.AdminTextModerationQueryDTO;
import com.im.common.domain.MessageSendCmd;
import com.im.common.enums.MsgType;
import com.im.common.exception.BusinessException;
import com.im.common.spi.AdminTextModerationSpi;
import com.im.common.spi.ConversationSpi;
import com.im.common.spi.MessageSpi;
import com.im.common.util.TextUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;

/**
 * 后台文字审核记录：查询翻页、查看全文、经客服好友下发内容警告。
 *
 * <p>薄封装，本类不读 {@code im_text_moderation_log}，取数与警告态回写一切经
 * {@link AdminTextModerationSpi} 交给 im-message——与 {@code AdminModerationService} 同一套星型约束。
 *
 * <p>权限口径由 {@code AdminTextModerationController} 类级把关，统一到 {@code system:message:manage}：
 * 这一屏吐的是遮罩前的聊天正文，与「读任意两人聊天」同级，比图片记录的 {@code system:log} 高一档。
 *
 * <p>{@link #sendWarning} 是本类唯一会往会话里写消息的方法，口径与举报处置、强制撤回一致——
 * 以官方客服（{@link ImConstants#SERVICE_USER_ID}）身份经 {@code internal=true} 发送，跳过好友/禁言校验：
 * 即使用户已删除客服，警告也照常送达（注册钩子建的单聊会话仍在）。<b>发送失败即抛错、绝不置警告态</b>，
 * 保证「标记已警告」与「用户确实收到」严格同向。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AdminTextModerationService {

    /** 警告文案入库与发送上限，与 DDL 的 warn_content VARCHAR(500) 对齐（存与发同一串，避免对不上账） */
    private static final int WARN_CONTENT_MAX = 500;

    /**
     * 默认警告模板：前端弹框预填的也是这一句（各存一份，前端可改）。管理员清空正文直接提交时，
     * 后端用它兜底，避免发出一条空警告。
     */
    public static final String DEFAULT_WARNING_TEMPLATE =
            "【安全提醒】您发送的消息包含违规内容，已被系统屏蔽。请遵守社区规范、文明交流，"
                    + "如再次发布违规内容，平台将视情节对您的账号作出处理。";

    private final ObjectProvider<AdminTextModerationSpi> textModerationSpiProvider;
    private final ObjectProvider<MessageSpi> messageSpiProvider;
    private final ObjectProvider<ConversationSpi> conversationSpiProvider;
    /** 查看全文正文 = 触碰隐私聊天正文，补一行只读留痕（与看审核证据图同性质，fail-open） */
    private final AdminReadAuditRecorder readAuditor;

    public PageResult<AdminTextModerationDTO> page(AdminTextModerationQueryDTO query) {
        return requireSpi().pageLogs(query);
    }

    /** 某条记录的全文（遮罩前后正文不截断）；取到正文即补一行只读审计。 */
    public AdminTextModerationDTO detail(Long id) {
        AdminTextModerationDTO detail = requireSpi().detail(id);
        readAuditor.record("message", "查看文字审核详情", "text-moderation:" + id, id);
        return detail;
    }

    /**
     * 经客服好友向该记录的用户下发一条内容警告，成功后累加警告态。
     *
     * @param content    警告文案；空白时退回 {@link #DEFAULT_WARNING_TEMPLATE}
     * @param operatorId 后台操作人 ID（落 warn_by）
     * @return 回写警告态后的那一行，供前端就地刷新
     */
    public AdminTextModerationDTO sendWarning(Long id, String content, Long operatorId) {
        AdminTextModerationSpi spi = requireSpi();
        AdminTextModerationDTO record = spi.detail(id);
        Long targetUserId = record.getUserId();
        // 拒绝发给官方账号自身：客服 / 文件助手不是「可被警告的用户」，发给它们只会污染官方会话
        BusinessException.throwIf(ImConstants.SYSTEM_CONTACT_IDS.contains(targetUserId),
                ResultCode.BAD_REQUEST, "不能向官方账号发送警告");

        String warnText = TextUtil.isBlank(content) ? DEFAULT_WARNING_TEMPLATE : content.trim();
        BusinessException.throwIf(warnText.length() > WARN_CONTENT_MAX,
                ResultCode.BAD_REQUEST, "警告文案过长（上限 " + WARN_CONTENT_MAX + " 字）");

        MessageSpi messageSpi = messageSpiProvider.getIfAvailable();
        ConversationSpi conversationSpi = conversationSpiProvider.getIfAvailable();
        BusinessException.throwIf(messageSpi == null || conversationSpi == null,
                ResultCode.BUSINESS_ERROR, "消息模块未装配，无法发送警告");

        // 客服单聊会话：getOrCreateSingle 幂等，注册钩子通常已建好，缺了也能补出
        Long conversationId = conversationSpi.getOrCreateSingle(ImConstants.SERVICE_USER_ID, targetUserId);
        // clientMsgId 留空：internal=true 时服务端生成 UUID，重复点「发送警告」不会被幂等吞掉
        messageSpi.send(MessageSendCmd.builder()
                .conversationId(conversationId)
                .fromUserId(ImConstants.SERVICE_USER_ID)
                .msgType(MsgType.TEXT.getCode())
                .content(warnText)
                .internal(Boolean.TRUE)
                .push(Boolean.TRUE)
                .build());

        // 发送成功后才回写警告态（发送若抛错到不了这里，警告态与「用户是否收到」严格同向）
        AdminTextModerationDTO updated = spi.markWarned(id, warnText, operatorId, LocalDateTime.now());
        log.info("[后台文字审核] 已发送内容警告: logId={}, targetUser={}, admin={}, warnCount={}",
                id, targetUserId, operatorId, updated.getWarnCount());
        return updated;
    }

    private AdminTextModerationSpi requireSpi() {
        AdminTextModerationSpi spi = textModerationSpiProvider.getIfAvailable();
        BusinessException.throwIf(spi == null, ResultCode.BUSINESS_ERROR,
                "文字审核记录服务不可用（im-message 模块未装载）");
        return spi;
    }
}
