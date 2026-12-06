package com.im.message.service.impl;

import cn.dev33.satoken.stp.StpUtil;
import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.im.common.api.PageResult;
import com.im.common.api.ResultCode;
import com.im.common.config.ImProperties;
import com.im.common.constant.ImConstants;
import com.im.common.constant.RedisKeys;
import com.im.common.domain.ChainItem;
import com.im.common.domain.ConversationBriefDTO;
import com.im.common.domain.MemberPositionDTO;
import com.im.common.domain.MessageDTO;
import com.im.common.domain.MessageEvent;
import com.im.common.domain.MessageExtra;
import com.im.common.domain.MessageSendCmd;
import com.im.common.domain.PageQuery;
import com.im.common.domain.QuotePreview;
import com.im.common.domain.UserBriefDTO;
import com.im.common.domain.WsPacket;
import com.im.common.enums.ConvType;
import com.im.common.enums.GroupRole;
import com.im.common.enums.MessageStatus;
import com.im.common.enums.MsgType;
import com.im.common.enums.WsMessageType;
import com.im.common.exception.BusinessException;
import com.im.common.sensitive.SensitiveWordFilter;
import com.im.common.spi.ConversationSpi;
import com.im.common.spi.FileStorageSpi;
import com.im.common.spi.FriendRelationSpi;
import com.im.common.spi.GroupSpi;
import com.im.common.spi.IntimacySpi;
import com.im.common.spi.PushSpi;
import com.im.common.spi.SpeechToTextSpi;
import com.im.common.spi.TranslationSpi;
import com.im.common.spi.UserQuerySpi;
import com.im.common.util.RedisUtil;
import com.im.common.util.TextUtil;
import com.im.message.convert.MessageConvert;
import com.im.message.dto.po.ConversationMaxSeq;
import com.im.message.dto.req.ForwardMessageRequest;
import com.im.message.dto.req.MessageSearchQuery;
import com.im.message.dto.req.SendMessageRequest;
import com.im.message.dto.vo.MessageVO;
import com.im.message.dto.vo.ReactionItemVO;
import com.im.message.dto.vo.VoteOptionVO;
import com.im.message.dto.vo.VoteViewVO;
import com.im.message.entity.Message;
import com.im.message.entity.MessageDelete;
import com.im.message.entity.MessageRead;
import com.im.message.entity.MessageReaction;
import com.im.message.entity.MessageVote;
import com.im.message.entity.MessageEssence;
import com.im.message.entity.MessageFavorite;
import com.im.message.handler.MessageContentHandler;
import com.im.message.mapper.MessageDeleteMapper;
import com.im.message.mapper.MessageMapper;
import com.im.message.mapper.MessageReadMapper;
import com.im.message.mapper.MessageReactionMapper;
import com.im.message.mapper.MessageVoteMapper;
import com.im.message.mapper.MessageEssenceMapper;
import com.im.message.mapper.MessageFavoriteMapper;
import com.im.message.service.MessageSequenceService;
import com.im.message.service.MessageService;
import com.im.message.service.TextModerationService;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * 消息服务实现。
 *
 * <p>三条设计约束贯穿全部方法：
 * <ol>
 *   <li><b>REST 与 WebSocket 共用一份逻辑</b>：{@code MessageController} 与 {@code MessageSpiImpl}
 *       最终都调到这里，不存在「HTTP 能发、WS 不能发」的行为漂移。</li>
 *   <li><b>推送一律在事务提交之后</b>：事务里推出去的消息可能随回滚消失，客户端收到推送后回查
 *       会拿到「消息不存在」，比收不到推送更糟。</li>
 *   <li><b>幂等有两道防线</b>：Redis 标记拦掉绝大多数重试（快、无 DB 压力），
 *       数据库唯一键 {@code uk_from_client} 兜住 Redis 失效或标记过期的漏网之鱼。</li>
 * </ol>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MessageServiceImpl implements MessageService {

    /** 单次离线拉取上限，超出部分由客户端下次重连继续拉 */
    private static final int OFFLINE_BATCH_LIMIT = 500;

    /** 幂等标记存活时间，覆盖客户端重试窗口即可，不必长期占用内存 */
    private static final Duration IDEMPOTENT_TTL = Duration.ofMinutes(5);

    /** 清空会话聊天记录时批量写删除记录的单批行数，避免一条超大 INSERT 撑爆 SQL 长度 */
    private static final int CLEAR_BATCH = 500;

    /**
     * 管理侧强制撤回时的文案主语：会话里要能看出这条是被平台撤的，不是发送者自己撤的。
     * 只借 {@link MessageConvert#recallSummary} 的 who 位，不另起一句新说法，免得出现两种措辞。
     */
    private static final String ADMIN_RECALL_NICKNAME = "平台管理员";

    /**
     * 收藏标记批量回填的行数上限。
     *
     * <p>导出聊天记录时一次可能累积两万条，那种场景下「我自己收没收过」既不写进导出件、也不值得
     * 为它拼一个两万元素的 IN 子句。超过上限就干脆不标，历史翻页 / 离线拉取这类正常页面远远碰不到。
     */
    private static final int FAVORITE_ATTACH_LIMIT = 500;

    /**
     * 接龙条目上限：接龙正文存在 {@code extra} 的 JSON 列里，一条超长接龙会拖大每次读取与推送的体积。
     * 200 条足够报名 / 点单一类场景，到顶就拒绝新条目（而非静默丢尾，那比报错更坑）。
     */
    private static final int MAX_CHAIN_ITEMS = 200;

    /** 接龙单条正文限长（字符合并计数，去毒后截断） */
    private static final int MAX_CHAIN_ENTRY_LENGTH = 200;

    /**
     * 接龙追加锁前缀：与 {@code im:gcall:lock:} / {@code im:call:} 同一惯例（只有一处读写、
     * 不值得提到 {@code RedisKeys}），按接龙消息 ID 串行化 read-modify-write，防并发追加互相覆盖。
     */
    private static final String CHAIN_LOCK_PREFIX = "im:msg:chain:lock:";

    /** 接龙锁存活时间：足够覆盖一次选行重写，崩溃不释放也自行过期，不会死锁 */
    private static final Duration CHAIN_LOCK_TTL = Duration.ofSeconds(5);

    private final MessageMapper messageMapper;
    private final MessageReadMapper messageReadMapper;
    private final MessageDeleteMapper messageDeleteMapper;
    private final MessageReactionMapper messageReactionMapper;
    private final MessageVoteMapper messageVoteMapper;
    private final MessageEssenceMapper messageEssenceMapper;
    private final MessageFavoriteMapper messageFavoriteMapper;
    private final MessageSequenceService sequenceService;
    private final TextModerationService textModerationService;
    private final UserQuerySpi userQuerySpi;
    private final ConversationSpi conversationSpi;
    private final RedisUtil redisUtil;
    private final ImProperties imProperties;
    private final SensitiveWordFilter sensitiveWordFilter;
    private final List<MessageContentHandler> contentHandlers;

    /**
     * 群组、好友、推送三个模块对消息而言是「有则更好」：
     * 单聊在群组模块缺席时仍要能发，未装配 WebSocket 时消息也必须能落库。
     * 用 {@link ObjectProvider} 延迟取值，缺失时降级而不是启动失败。
     */
    private final ObjectProvider<GroupSpi> groupSpiProvider;
    private final ObjectProvider<FriendRelationSpi> friendSpiProvider;
    private final ObjectProvider<PushSpi> pushSpiProvider;
    /** 闪照销毁原图用；im-file 未装配时只标记已查看、不拦下载（单模块启动的开发形态） */
    private final ObjectProvider<FileStorageSpi> fileStorageSpiProvider;
    /** 语音转文字 / 翻译：依赖外部厂商，未接入时无 bean，getIfAvailable() 回 null 即降级 */
    private final ObjectProvider<SpeechToTextSpi> speechToTextSpiProvider;
    private final ObjectProvider<TranslationSpi> translationSpiProvider;
    /** 交友侧的亲密度计数：im-friend 未装配时单聊照发，只是不再累计火花 */
    private final ObjectProvider<IntimacySpi> intimacySpiProvider;

    /** 消息类型到内容处理器的路由表，启动时一次性摊平 */
    private final Map<MsgType, MessageContentHandler> handlerRegistry = new EnumMap<>(MsgType.class);

    /**
     * 建立类型路由表。
     *
     * <p>同一类型被两个处理器认领时直接启动失败：这种冲突在运行期只会表现为
     * 「消息校验规则随机生效一半」，排查成本远高于启动时抛一个异常。
     */
    @PostConstruct
    void initHandlerRegistry() {
        for (MessageContentHandler handler : contentHandlers) {
            for (MsgType type : handler.supportedTypes()) {
                MessageContentHandler previous = handlerRegistry.put(type, handler);
                if (previous != null) {
                    throw new IllegalStateException("消息类型 " + type + " 存在多个内容处理器: "
                            + previous.getClass().getName() + " / " + handler.getClass().getName());
                }
            }
        }
        log.info("[消息] 内容处理器注册完成: {}", handlerRegistry.keySet());
    }

    /* ==================== 发送 ==================== */

    @Override
    @Transactional(rollbackFor = Exception.class)
    public MessageDTO send(MessageSendCmd cmd) {
        BusinessException.throwIf(cmd == null || cmd.getFromUserId() == null,
                ResultCode.BAD_REQUEST, "发送者不能为空");
        MsgType type = MsgType.of(cmd.getMsgType());
        boolean internal = Boolean.TRUE.equals(cmd.getInternal());
        // 系统通知、机器人消息、转账与红包都只能由服务端内部产生：客户端若能伪造 msgType=5/11/12/13，
        // 就能冒充系统推送文案、凭空造出没有真实账号的「机器人」身份，或发出一条根本没扣过钱的「已到账转账」
        BusinessException.throwIf(!internal && (type == MsgType.SYSTEM || type == MsgType.ROBOT || type.isMoneyBearing()),
                ResultCode.MESSAGE_SEND_FORBIDDEN);

        Long conversationId = resolveConversation(cmd);
        Integer conversationType = conversationSpi.getType(conversationId);
        BusinessException.throwIf(conversationType == null, ResultCode.CONVERSATION_NOT_FOUND);
        validateSendRight(cmd, conversationId, conversationType, internal);

        String clientMsgId = resolveClientMsgId(cmd, internal);
        String idempotentKey = RedisKeys.msgIdempotent(cmd.getFromUserId(), clientMsgId);
        if (!acquireIdempotentMark(idempotentKey)) {
            return loadDuplicate(cmd.getFromUserId(), clientMsgId);
        }
        try {
            handlerOf(type).normalize(cmd);
            // 必须在 normalize 之后：文本处理器会清空 extra，先合并 @ 信息会被一起清掉
            MessageExtra extra = mergeMention(cmd, conversationType);
            // 引用校验也在 normalize 之后：转发时 cmd.quoteMsgId 为空，不会触发
            validateQuote(cmd.getQuoteMsgId(), conversationId);
            LocalDateTime now = LocalDateTime.now();

            Message message = new Message();
            message.setId(IdWorker.getId());
            message.setClientMsgId(clientMsgId);
            message.setConversationId(conversationId);
            message.setFromUserId(cmd.getFromUserId());
            message.setMsgType(type.getCode());
            message.setContent(cmd.getContent());
            message.setExtra(extra);
            message.setSeq(sequenceService.nextSeq(conversationId));
            message.setQuoteMsgId(cmd.getQuoteMsgId());
            message.setRecalled(0);
            message.setSendTime(now);
            message.setCreateTime(now);

            try {
                messageMapper.insert(message);
            } catch (DuplicateKeyException e) {
                // Redis 标记过期或不可用时的兜底，唯一键已经拦住了重复落库
                Message existing = messageMapper.selectByClientMsgId(cmd.getFromUserId(), clientMsgId);
                BusinessException.throwIf(existing == null, ResultCode.MESSAGE_DUPLICATE);
                log.warn("[消息发送] 命中唯一键幂等: fromUserId={}, clientMsgId={}", cmd.getFromUserId(), clientMsgId);
                return MessageConvert.toDTO(existing, senderOf(existing), conversationType, MessageStatus.SENT,
                        loadQuotePreview(existing.getQuoteMsgId()));
            }

            // 会话摘要与未读数必须和消息同生共死，放在事务内；
            // ConversationSpiImpl 的事务传播是 REQUIRED，会直接加入当前事务
            conversationSpi.onNewMessage(buildEvent(message, conversationType, extra, cmd));

            // 文字审核留痕（chat_send）：仅当本条 TEXT 在 normalize 阶段真被敏感词遮罩过时才记。
            // 遮罩前原文与命中词只在 cmd 的瞬态字段里带出（不落 im_message），落库拿到 messageId 后
            // 于提交后 best-effort 写 im_text_moderation_log——与亲密度同一「提交后不回拖消息事务」模式
            if (type == MsgType.TEXT && cmd.getSensitiveOriginal() != null) {
                Long hitUserId = cmd.getFromUserId();
                String contentBefore = cmd.getSensitiveOriginal();
                String contentAfter = message.getContent();
                List<String> hitWords = cmd.getSensitiveHitWords();
                Long msgId = message.getId();
                Long convId = conversationId;
                afterCommit(() -> textModerationService.record(hitUserId,
                        TextModerationService.SCENE_CHAT_SEND, contentBefore, contentAfter, hitWords, convId, msgId));
            }

            // 亲密度挂在事务提交之后：它写的是一张独立的计数表，既不该参与消息回滚，
            // 也不能在回滚了的消息上留下「你们今天聊过」的痕迹
            if (ConvType.SINGLE.getCode() == conversationType && countsAsIntimacy(type)) {
                Long peerId = conversationSpi.getTargetId(conversationId, cmd.getFromUserId());
                Long fromUserId = cmd.getFromUserId();
                afterCommit(() -> accumulateIntimacy(fromUserId, peerId));
            }

            MessageDTO dto = MessageConvert.toDTO(message, senderOf(message), conversationType, MessageStatus.SENT,
                    loadQuotePreview(message.getQuoteMsgId()));
            if (!Boolean.FALSE.equals(cmd.getPush())) {
                afterCommit(() -> pushNewMessage(dto, conversationId, cmd.getFromUserId()));
            }
            return dto;
        } catch (RuntimeException e) {
            // 校验失败或落库异常都要释放标记，否则客户端修正内容后重发会被误判为重复
            releaseIdempotentMark(idempotentKey);
            throw e;
        }
    }

    @Override
    public MessageVO sendForView(Long userId, SendMessageRequest request) {
        MessageSendCmd cmd = MessageSendCmd.builder()
                .clientMsgId(request.getClientMsgId())
                .conversationId(request.getConversationId())
                .fromUserId(userId)
                .toUserId(request.getToUserId())
                .toGroupId(request.getToGroupId())
                .msgType(request.getMsgType())
                .content(request.getContent())
                .extra(request.getExtra())
                .atUserIds(request.getAtUserIds())
                .atAll(request.getAtAll())
                .quoteMsgId(request.getQuoteMsgId())
                .build();
        return MessageConvert.toVO(send(cmd), userId);
    }

    @Override
    public MessageDTO sendSystemNotice(Long conversationId, String content) {
        BusinessException.throwIf(conversationId == null, ResultCode.BAD_REQUEST, "会话 ID 不能为空");
        return send(MessageSendCmd.builder()
                .conversationId(conversationId)
                .fromUserId(ImConstants.SYSTEM_USER_ID)
                .msgType(MsgType.SYSTEM.getCode())
                .content(content)
                .internal(Boolean.TRUE)
                .build());
    }

    /**
     * 定位会话，优先级 {@code conversationId} &gt; {@code toUserId} &gt; {@code toGroupId}。
     *
     * <p>后两者走的是「获取或创建」，幂等：客户端从好友列表点「发消息」时手里只有对方 ID，
     * 让它先调一次会话创建接口只会多一次往返和一个可能的竞态。
     */
    private Long resolveConversation(MessageSendCmd cmd) {
        if (cmd.getConversationId() != null) {
            return cmd.getConversationId();
        }
        if (cmd.getToUserId() != null) {
            BusinessException.throwIf(cmd.getToUserId().equals(cmd.getFromUserId()),
                    ResultCode.BAD_REQUEST, "不能给自己发送消息");
            return conversationSpi.getOrCreateSingle(cmd.getFromUserId(), cmd.getToUserId());
        }
        if (cmd.getToGroupId() != null) {
            return conversationSpi.getOrCreateGroup(cmd.getToGroupId(), requireGroupSpi().getMemberIds(cmd.getToGroupId()));
        }
        throw new BusinessException(ResultCode.BAD_REQUEST, "conversationId / toUserId / toGroupId 至少填写一个");
    }

    /**
     * 发送权限校验。
     *
     * <p>会话成员校验是第一道闸：会话 ID 是雪花值猜不到，但一旦被泄露，
     * 没有这道校验就等于任何人都能往别人的会话里塞消息。
     */
    private void validateSendRight(MessageSendCmd cmd, Long conversationId, Integer conversationType, boolean internal) {
        if (internal) {
            return;
        }
        Long fromUserId = cmd.getFromUserId();
        BusinessException.throwUnless(conversationSpi.isMember(conversationId, fromUserId),
                ResultCode.CONVERSATION_NO_PERMISSION);
        if (ConvType.GROUP.getCode() == conversationType) {
            GroupSpi groupSpi = requireGroupSpi();
            Long groupId = conversationSpi.getTargetId(conversationId, fromUserId);
            BusinessException.throwIf(groupId == null, ResultCode.GROUP_NOT_FOUND);
            BusinessException.throwUnless(groupSpi.isMember(groupId, fromUserId), ResultCode.GROUP_NOT_MEMBER);
            BusinessException.throwIf(groupSpi.isMuted(groupId, fromUserId), ResultCode.GROUP_MUTED);
            return;
        }
        FriendRelationSpi friendSpi = friendSpiProvider.getIfAvailable();
        if (friendSpi == null) {
            return;
        }
        Long targetId = conversationSpi.getTargetId(conversationId, fromUserId);
        if (targetId == null) {
            return;
        }
        // 单向阻断：只拦 B→A 的入站消息，被对方拉黑时直接报错、不落库不投递；
        // 而我拉黑了对方时仍放行——主动发消息即代表想恢复联系，发送成功顺带自动解除拉黑
        BusinessException.throwIf(friendSpi.isBlockedBy(targetId, fromUserId), ResultCode.FRIEND_BLOCKED);
        friendSpi.unblockSilently(fromUserId, targetId);
    }

    /**
     * 系统通知没有客户端重试语义，允许省略 clientMsgId，由服务端补一个满足唯一键的值。
     */
    private String resolveClientMsgId(MessageSendCmd cmd, boolean internal) {
        if (TextUtil.isNotBlank(cmd.getClientMsgId())) {
            String clientMsgId = cmd.getClientMsgId().trim();
            cmd.setClientMsgId(clientMsgId);
            return clientMsgId;
        }
        BusinessException.throwUnless(internal, ResultCode.BAD_REQUEST, "clientMsgId 不能为空");
        String generated = "sys-" + UUID.randomUUID();
        cmd.setClientMsgId(generated);
        return generated;
    }

    /**
     * 抢占幂等标记。
     *
     * @return {@code true} 表示可以继续落库；{@code false} 表示已有相同请求在处理或已完成
     */
    private boolean acquireIdempotentMark(String key) {
        try {
            return redisUtil.setIfAbsent(key, "1", IDEMPOTENT_TTL);
        } catch (Exception e) {
            // Redis 不可用时不能连消息都发不出去，退化为只靠唯一键兜底，代价是重复请求会走到 INSERT 才失败
            log.warn("[消息幂等] Redis 不可用，降级为仅依赖唯一键判重: {}", e.getMessage());
            return true;
        }
    }

    private void releaseIdempotentMark(String key) {
        try {
            redisUtil.delete(key);
        } catch (Exception e) {
            // 释放失败最多让客户端在 TTL 内重试被拒，不影响数据正确性
            log.warn("[消息幂等] 释放标记失败: key={}, {}", key, e.getMessage());
        }
    }

    /**
     * 命中幂等标记时回查首次结果。
     *
     * <p>查不到消息说明上一次请求在校验阶段就失败了却没能清理标记，
     * 此时明确报「重复提交」让客户端换 clientMsgId，好过伪造一个成功响应。
     */
    private MessageDTO loadDuplicate(Long fromUserId, String clientMsgId) {
        Message existing = messageMapper.selectByClientMsgId(fromUserId, clientMsgId);
        if (existing == null) {
            log.warn("[消息幂等] 标记存在但消息未落库: fromUserId={}, clientMsgId={}", fromUserId, clientMsgId);
            throw new BusinessException(ResultCode.MESSAGE_DUPLICATE);
        }
        Integer conversationType = conversationSpi.getType(existing.getConversationId());
        return MessageConvert.toDTO(existing, senderOf(existing), conversationType, MessageStatus.SENT,
                loadQuotePreview(existing.getQuoteMsgId()));
    }

    /**
     * 合并群聊 @ 提醒信息。
     *
     * <p>单聊强制清空：@ 在单聊里没有意义，留着会让前端渲染出多余的提醒样式。
     * 群聊则要剔除发送者自己并去重，@ 自己不该产生一条提醒。
     */
    private MessageExtra mergeMention(MessageSendCmd cmd, Integer conversationType) {
        MessageExtra extra = cmd.getExtra();
        if (ConvType.GROUP.getCode() != conversationType) {
            if (extra != null) {
                extra.setAtUserIds(null);
                extra.setAtAll(null);
            }
            return extra;
        }
        boolean atAll = Boolean.TRUE.equals(cmd.getAtAll());
        List<Long> atUserIds = cmd.getAtUserIds() == null ? List.of() : cmd.getAtUserIds().stream()
                .filter(Objects::nonNull)
                .filter(id -> !id.equals(cmd.getFromUserId()))
                .distinct()
                .toList();
        if (!atAll && atUserIds.isEmpty()) {
            return extra;
        }
        if (extra == null) {
            extra = new MessageExtra();
            cmd.setExtra(extra);
        }
        extra.setAtAll(atAll ? Boolean.TRUE : null);
        extra.setAtUserIds(atUserIds.isEmpty() ? null : atUserIds);
        return extra;
    }

    private MessageEvent buildEvent(Message message, Integer conversationType, MessageExtra extra, MessageSendCmd cmd) {
        return MessageEvent.builder()
                .conversationId(message.getConversationId())
                .conversationType(conversationType)
                .messageId(message.getId())
                .seq(message.getSeq())
                .fromUserId(message.getFromUserId())
                .msgType(message.getMsgType())
                // 新消息必然未撤回，摘要不会走到需要昵称的分支，这里省掉一次用户查询
                .summary(MessageConvert.summaryOf(message, null))
                .sendTime(message.getSendTime())
                .receiverIds(receiverIds(message.getConversationId(), message.getFromUserId()))
                .atUserIds(extra == null ? null : extra.getAtUserIds())
                .atAll(extra == null ? null : extra.getAtAll())
                .build();
    }

    /**
     * 双通道推送：接收方收 {@code message}，发送方收 {@code ack}。
     *
     * <p>ack 里带完整消息体并原样回传 clientMsgId，前端一套逻辑就能覆盖两种情形：
     * 本地存在该 clientMsgId 说明是自己刚发的，把「发送中」升级为已发送并回填服务端 ID；
     * 本地不存在说明来自自己的另一台设备，当作新消息追加，多端同步不需要额外协议。
     */
    private void pushNewMessage(MessageDTO dto, Long conversationId, Long fromUserId) {
        PushSpi pushSpi = pushSpiProvider.getIfAvailable();
        if (pushSpi == null) {
            return;
        }
        List<Long> receivers = receiverIds(conversationId, fromUserId);
        if (!receivers.isEmpty()) {
            pushSpi.pushToUsers(receivers, fromUserId, WsPacket.of(WsMessageType.MESSAGE, dto));
        }
        pushSpi.pushToUser(fromUserId, WsPacket.of(WsMessageType.ACK, dto.getClientMsgId(), dto));
    }

    /* ==================== 查询 ==================== */

    @Override
    public MessageDTO findDto(Long messageId) {
        Message message = messageMapper.selectById(messageId);
        if (message == null) {
            return null;
        }
        return MessageConvert.toDTO(message, senderOf(message),
                conversationSpi.getType(message.getConversationId()), MessageStatus.SENT,
                loadQuotePreview(message.getQuoteMsgId()));
    }

    @Override
    public boolean fileVisibleTo(Long fileId, Long uploaderId, Long viewerId) {
        if (fileId == null || uploaderId == null || viewerId == null) {
            return false;
        }
        // 上传者看自己的文件不需要查消息表：他可能刚上传完还没把文件发出去，
        // 此时一条引用消息都不存在，但头像预览、重传重试这些场景已经必须能读到它
        if (uploaderId.equals(viewerId)) {
            return true;
        }
        return messageMapper.existsVisibleFileMessage(String.valueOf(fileId), uploaderId, viewerId);
    }

    @Override
    public List<MessageVO> history(Long userId, Long conversationId, Long beforeSeq, int size) {
        BusinessException.throwUnless(conversationSpi.isMember(conversationId, userId),
                ResultCode.CONVERSATION_NO_PERMISSION);
        List<Message> records = new ArrayList<>(messageMapper.selectHistory(conversationId, beforeSeq, normalizePageSize(size)));
        if (records.isEmpty()) {
            return List.of();
        }
        // 倒序取出的是「游标之前最新的 N 条」，反转回时间正序前端才能直接按顺序渲染
        Collections.reverse(records);
        return toViewList(records, userId);
    }

    @Override
    public List<MessageVO> exportConversation(Long userId, Long conversationId) {
        BusinessException.throwUnless(conversationSpi.isMember(conversationId, userId),
                ResultCode.CONVERSATION_NO_PERMISSION);
        List<Message> all = new ArrayList<>();
        Long cursor = null;
        // 游标向更早翻页：selectHistory 按 seq 倒序返回一批，取本批最小 seq 作下批游标，直到取空或触顶
        while (all.size() < ImConstants.MAX_EXPORT_MESSAGES) {
            List<Message> batch = messageMapper.selectHistory(conversationId, cursor, ImConstants.EXPORT_BATCH_SIZE);
            if (batch.isEmpty()) {
                break;
            }
            all.addAll(batch);
            cursor = batch.get(batch.size() - 1).getSeq();
            if (batch.size() < ImConstants.EXPORT_BATCH_SIZE) {
                break;
            }
        }
        if (all.isEmpty()) {
            return List.of();
        }
        // 累积顺序是 seq 从新到旧，导出前反转回时间正序，与在线聊天阅读顺序一致
        Collections.reverse(all);
        return toViewList(all, userId);
    }

    @Override
    public String toText(Long userId, Long messageId) {
        Message message = messageMapper.selectById(messageId);
        BusinessException.throwIf(message == null || message.isRecalledNow(), ResultCode.MESSAGE_NOT_FOUND);
        BusinessException.throwUnless(conversationSpi.isMember(message.getConversationId(), userId),
                ResultCode.CONVERSATION_NO_PERMISSION);
        BusinessException.throwIf(MsgType.of(message.getMsgType()) != MsgType.VOICE,
                ResultCode.MESSAGE_TO_TEXT_UNSUPPORTED);
        SpeechToTextSpi spi = imProperties.getIntelligence().isEnabled() ? speechToTextSpiProvider.getIfAvailable() : null;
        if (spi == null || !spi.available()) {
            throw new BusinessException(ResultCode.MESSAGE_TO_TEXT_UNAVAILABLE);
        }
        MessageExtra extra = message.getExtra();
        // 优先按 fileId 识别：实现方能直接走 FileStorageSpi 读字节，不必拿受控地址再发一次
        // 带登录态的 http 回环请求（预签名地址还有时效，取到可能已过期）
        String text = spi.toText(extra == null ? null : extra.getFileId(),
                extra == null ? null : extra.getFileUrl(),
                extra == null ? null : extra.getDuration());
        if (TextUtil.isBlank(text)) {
            // 识别为空是「没听清/静音」，与「服务未配置」分开：前者提示重说，后者才提示配置
            throw new BusinessException(ResultCode.MESSAGE_TO_TEXT_EMPTY);
        }
        return text;
    }

    @Override
    public String translate(Long userId, Long messageId, String targetLang) {
        Message message = messageMapper.selectById(messageId);
        BusinessException.throwIf(message == null || message.isRecalledNow(), ResultCode.MESSAGE_NOT_FOUND);
        BusinessException.throwUnless(conversationSpi.isMember(message.getConversationId(), userId),
                ResultCode.CONVERSATION_NO_PERMISSION);
        BusinessException.throwIf(MsgType.of(message.getMsgType()) != MsgType.TEXT,
                ResultCode.MESSAGE_TRANSLATE_UNSUPPORTED);
        TranslationSpi spi = imProperties.getIntelligence().isEnabled() ? translationSpiProvider.getIfAvailable() : null;
        if (spi == null || !spi.available()) {
            throw new BusinessException(ResultCode.MESSAGE_TRANSLATE_UNAVAILABLE);
        }
        String lang = TextUtil.isBlank(targetLang)
                ? imProperties.getIntelligence().getDefaultTargetLang() : targetLang;
        String text = spi.translate(message.getContent(), lang);
        if (TextUtil.isBlank(text)) {
            throw new BusinessException(ResultCode.MESSAGE_TRANSLATE_UNAVAILABLE);
        }
        return text;
    }

    @Override
    public PageResult<MessageVO> search(Long userId, MessageSearchQuery query) {
        String keyword = TextUtil.sanitize(query.getKeyword());
        if (TextUtil.isBlank(keyword)) {
            return PageResult.empty(query.safeCurrent(), query.safeSize());
        }
        Long conversationId = query.getConversationId();
        Page<Message> page;
        if (conversationId != null) {
            // 会话内检索：先校验成员身份，再把扫描收敛到单个会话
            BusinessException.throwUnless(conversationSpi.isMember(conversationId, userId),
                    ResultCode.CONVERSATION_NO_PERMISSION);
            page = messageMapper.searchByKeyword(query.toPage(), conversationId, keyword);
        } else {
            // 全局检索：把 LIKE 的扫描范围收敛到「我参与的会话」集合，避免全表模糊查询；
            // 一个会话都没有时直接返回空页，不去打数据库
            List<Long> conversationIds = conversationSpi.listByUser(userId).stream()
                    .map(ConversationBriefDTO::getConversationId)
                    .filter(Objects::nonNull)
                    .toList();
            if (conversationIds.isEmpty()) {
                return PageResult.empty(query.safeCurrent(), query.safeSize());
            }
            page = messageMapper.searchByKeywordInConversations(query.toPage(), conversationIds, keyword);
        }
        // toViewList 会按查看者过滤掉单端删除（im_message_delete）的行，
        // 因此用户清除过的消息不会出现在检索结果里
        List<MessageVO> records = page.getRecords().isEmpty()
                ? List.of()
                : toViewList(new ArrayList<>(page.getRecords()), userId);
        return PageResult.of(records, page.getTotal(), page.getCurrent(), page.getSize());
    }

    @Override
    public PageResult<MessageVO> pageConversationMedia(Long userId, Long conversationId, Integer msgType, PageQuery query) {
        validateGroupViewable(conversationId, userId);
        // 只允许图片 / 文件两类沉淀为群相册 / 群文件（文本正文不是文件名，语音不作为相册/文件面板展示）
        BusinessException.throwIf(msgType == null
                        || (msgType != MsgType.IMAGE.getCode() && msgType != MsgType.FILE.getCode()),
                ResultCode.MESSAGE_TYPE_UNSUPPORTED);
        Page<Message> page = messageMapper.pageMediaByConversation(query.toPage(), conversationId, msgType);
        List<MessageVO> records = page.getRecords().isEmpty()
                ? List.of()
                : toViewList(new ArrayList<>(page.getRecords()), userId);
        return PageResult.of(records, page.getTotal(), page.getCurrent(), page.getSize());
    }

    @Override
    public PageResult<MessageVO> pageEssence(Long userId, Long conversationId, PageQuery query) {
        validateGroupViewable(conversationId, userId);
        IPage<MessageEssence> ep = messageEssenceMapper.pageByConversation(
                query.safeCurrent(), query.safeSize(), conversationId);
        List<MessageEssence> rows = ep.getRecords();
        if (rows.isEmpty()) {
            return PageResult.of(List.of(), ep.getTotal(), ep.getCurrent(), ep.getSize());
        }
        List<Long> messageIds = rows.stream().map(MessageEssence::getMessageId).toList();
        // selectByIdIn 按会话 + seq 升序返回；toViewList 会剔除查看者单端删除的行，保留行统一标回 essence
        List<Message> messages = messageMapper.selectByIdIn(messageIds);
        List<MessageVO> records = toViewList(new ArrayList<>(messages), userId);
        records.forEach(vo -> vo.setEssence(Boolean.TRUE));
        return PageResult.of(records, ep.getTotal(), ep.getCurrent(), ep.getSize());
    }

    @Override
    public MessageVO markEssence(Long userId, Long messageId, boolean essence) {
        Message message = messageMapper.selectById(messageId);
        BusinessException.throwIf(message == null || message.isRecalledNow(), ResultCode.MESSAGE_NOT_FOUND);
        Long conversationId = message.getConversationId();
        // 精华是群维度能力：单聊会话不能设精华
        Integer conversationType = conversationSpi.getType(conversationId);
        BusinessException.throwIf(conversationType == null || ConvType.GROUP.getCode() != conversationType,
                ResultCode.CONVERSATION_NO_PERMISSION);
        // 仅群主 / 管理员可标记
        requireGroupManager(conversationId, userId);
        if (essence) {
            // 幂等：已是精华则不重复插入
            if (!messageEssenceMapper.existsByMessage(messageId)) {
                MessageEssence row = new MessageEssence();
                row.setConversationId(conversationId);
                row.setMessageId(messageId);
                row.setMarkUserId(userId);
                messageEssenceMapper.insert(row);
            }
        } else {
            messageEssenceMapper.deleteByMessageId(messageId);
        }
        afterCommit(() -> pushEssence(conversationId, messageId, essence));
        UserBriefDTO sender = userQuerySpi.getById(message.getFromUserId());
        MessageVO vo = MessageConvert.toVO(message, sender, userId, MessageStatus.SENT, 0);
        vo.setEssence(essence);
        return vo;
    }

    @Override
    public PageResult<MessageVO> pageFavorites(Long userId, Long conversationId, PageQuery query) {
        IPage<MessageFavorite> fp = messageFavoriteMapper.pageByUser(
                query.safeCurrent(), query.safeSize(), userId, conversationId);
        List<MessageFavorite> rows = fp.getRecords();
        if (rows.isEmpty()) {
            return PageResult.of(List.of(), fp.getTotal(), fp.getCurrent(), fp.getSize());
        }
        List<Long> messageIds = rows.stream().map(MessageFavorite::getMessageId).toList();
        // selectByIdIn 是按会话 + seq 升序回来的，而收藏要的是「收藏时间倒序」，且跨会话时 seq 彼此无关，
        // 所以取回视图后按收藏时刻重排一次（页内最多几十行，内存排序）
        Map<Long, LocalDateTime> favoritedAt = rows.stream().collect(Collectors.toMap(
                MessageFavorite::getMessageId, MessageFavorite::getCreateTime, (older, newer) -> newer));
        List<Message> messages = messageMapper.selectByIdIn(messageIds);
        List<MessageVO> records = new ArrayList<>(toViewList(new ArrayList<>(messages), userId));
        records.forEach(vo -> {
            vo.setFavorite(Boolean.TRUE);
            vo.setFavoritedAt(favoritedAt.get(vo.getMessageId()));
        });
        records.sort(Comparator.comparing(
                (MessageVO vo) -> favoritedAt.getOrDefault(vo.getMessageId(), LocalDateTime.MIN)
        ).reversed());
        return PageResult.of(records, fp.getTotal(), fp.getCurrent(), fp.getSize());
    }

    @Override
    public MessageVO markFavorite(Long userId, Long messageId, boolean favorite) {
        Message message = messageMapper.selectById(messageId);
        BusinessException.throwIf(message == null || message.isRecalledNow(), ResultCode.MESSAGE_NOT_FOUND);
        // 只能收藏自己看得见的消息：不验成员关系的话，枚举 messageId 就能把别人私聊的消息归到自己名下展示
        BusinessException.throwUnless(conversationSpi.isMember(message.getConversationId(), userId),
                ResultCode.CONVERSATION_NO_PERMISSION);
        if (favorite) {
            // 幂等：已收藏则不重复插入；真并发下唯一键 uk_user_message 是最后一道闸门
            if (!messageFavoriteMapper.existsByMessage(userId, messageId)) {
                MessageFavorite row = new MessageFavorite();
                row.setUserId(userId);
                row.setConversationId(message.getConversationId());
                row.setMessageId(messageId);
                try {
                    messageFavoriteMapper.insert(row);
                } catch (DuplicateKeyException e) {
                    log.info("[消息收藏] 并发重复收藏，忽略: userId={}, messageId={}", userId, messageId);
                }
            }
        } else {
            messageFavoriteMapper.deleteByMessageId(userId, messageId);
        }
        // 只推本人：收藏是私人标记，不应当像 essence-notify 那样去打扰全群
        afterCommit(() -> pushFavorite(userId, message.getConversationId(), messageId, favorite));
        UserBriefDTO sender = userQuerySpi.getById(message.getFromUserId());
        MessageVO vo = MessageConvert.toVO(message, sender, userId, MessageStatus.SENT, 0);
        vo.setFavorite(favorite);
        return vo;
    }

    /**
     * 校验当前查看者可以浏览该群会话的内容（成员身份 + 会话为群聊）；群文件 / 群相册 / 精华面板公用。
     */
    private void validateGroupViewable(Long conversationId, Long userId) {
        BusinessException.throwUnless(conversationSpi.isMember(conversationId, userId),
                ResultCode.CONVERSATION_NO_PERMISSION);
        Integer type = conversationSpi.getType(conversationId);
        BusinessException.throwIf(type == null || ConvType.GROUP.getCode() != type,
                ResultCode.CONVERSATION_NO_PERMISSION);
    }

    /**
     * 校验操作者为该群会话的群主或管理员（精华标记权限），否则拒。
     */
    private void requireGroupManager(Long conversationId, Long userId) {
        GroupSpi groupSpi = groupSpiProvider.getIfAvailable();
        BusinessException.throwIf(groupSpi == null, ResultCode.CONVERSATION_NO_PERMISSION);
        Long groupId = conversationSpi.getTargetId(conversationId, userId);
        Integer role = groupId == null ? null : groupSpi.getRole(groupId, userId);
        BusinessException.throwIf(role == null || !GroupRole.of(role).isManager(),
                ResultCode.CONVERSATION_NO_PERMISSION);
    }

    @Override
    public List<MessageVO> offlineView(Long userId) {
        List<Message> records = loadOffline(userId);
        return records.isEmpty() ? List.of() : toViewList(records, userId);
    }

    @Override
    public List<MessageDTO> offlineDto(Long userId) {
        List<Message> records = loadOffline(userId);
        if (records.isEmpty()) {
            return List.of();
        }
        Map<Long, UserBriefDTO> senders = sendersOf(records);
        Map<Long, Integer> conversationTypes = conversationTypesOf(records);
        Map<Long, QuotePreview> quotes = loadQuotePreviews(records);
        return records.stream()
                .map(message -> MessageConvert.toDTO(message, senders.get(message.getFromUserId()),
                        conversationTypes.get(message.getConversationId()), MessageStatus.SENT,
                        message.getQuoteMsgId() == null ? null : quotes.get(message.getQuoteMsgId())))
                .toList();
    }

    /**
     * 拉取离线消息并推进接收位点。
     *
     * <p>位点取自会话模块的 {@code last_ack_seq}，它只在客户端确认收到后前进，与未读数是两回事：
     * 用户可能已经收到了消息却还没点开看，未读红点必须留着，只有 {@link #markRead} 才清它。
     *
     * <p>位点推进用的是「本次查出的全部消息」的最大 seq，包含被单端删除的那些——
     * 它们同样已经确认过了，下次不该再推一遍。
     */
    private List<Message> loadOffline(Long userId) {
        Map<Long, Long> positions = conversationSpi.getAckPositions(userId);
        if (positions == null || positions.isEmpty()) {
            return List.of();
        }
        // 位点为空的会话不参与查询，SQL 里的比较需要确定的数值
        Map<Long, Long> safePositions = new LinkedHashMap<>();
        positions.forEach((conversationId, ackSeq) -> {
            if (conversationId != null) {
                safePositions.put(conversationId, ackSeq == null ? 0L : ackSeq);
            }
        });
        if (safePositions.isEmpty()) {
            return List.of();
        }
        List<Long> ids = messageMapper.selectOfflineIds(safePositions, OFFLINE_BATCH_LIMIT);
        if (ids.isEmpty()) {
            return List.of();
        }
        List<Message> fetched = new ArrayList<>(messageMapper.selectByIdIn(ids));
        Map<Long, Long> maxSeqByConversation = new HashMap<>();
        for (Message message : fetched) {
            maxSeqByConversation.merge(message.getConversationId(), message.getSeq(), Math::max);
        }
        Set<Long> deletedIds = messageDeleteMapper.selectDeletedIds(userId, ids);
        if (!deletedIds.isEmpty()) {
            fetched.removeIf(message -> deletedIds.contains(message.getId()));
        }
        maxSeqByConversation.forEach((conversationId, maxSeq) ->
                conversationSpi.advanceAck(userId, conversationId, maxSeq));
        return fetched;
    }

    /**
     * 批量组装视图对象。
     *
     * <p>用户资料与回执各查一次：逐条消息查会产生 2N 次数据库往返，
     * 一屏 20 条消息就是 40 次，历史翻页时这个开销会直接体现在响应时间上。
     * 引用预览同样批量加载，避免每条带引用的消息都单独回表。
     */
    private List<MessageVO> toViewList(List<Message> records, Long viewerId) {
        Set<Long> messageIds = records.stream().map(Message::getId).collect(Collectors.toSet());
        Set<Long> deletedIds = messageDeleteMapper.selectDeletedIds(viewerId, messageIds);
        List<Message> visible = deletedIds.isEmpty()
                ? records
                : records.stream().filter(message -> !deletedIds.contains(message.getId())).toList();
        if (visible.isEmpty()) {
            return List.of();
        }
        Map<Long, UserBriefDTO> senders = sendersOf(visible);
        // 回执只对「我发出的消息」有意义，别人的消息在我这边一律显示为已收到，不必查
        Set<Long> selfMessageIds = visible.stream()
                .filter(message -> viewerId.equals(message.getFromUserId()))
                .map(Message::getId)
                .collect(Collectors.toSet());
        // 单聊：逐条回执只有 0/1 行，直接聚合；群聊改由位点推算，im_message_read 里根本没有它们的行
        Map<Long, Receipt> receipts = loadReceipts(selfMessageIds);
        Map<Long, Integer> convTypes = conversationTypesOf(visible);
        // 同一页消息几乎都在同一会话，位点按会话缓存，整页只取一次成员行
        Map<Long, List<MemberPositionDTO>> groupPositions = new HashMap<>();
        // 批量加载引用预览：收集所有 quoteMsgId，一次查出原消息与发送者
        Map<Long, QuotePreview> quotes = loadQuotePreviews(visible);

        List<MessageVO> vos = visible.stream().map(message -> {
            boolean self = viewerId.equals(message.getFromUserId());
            Receipt receipt = Receipt.EMPTY;
            if (self) {
                if (isGroupConv(convTypes.get(message.getConversationId()))) {
                    receipt = groupReceipt(message, groupPositions);
                } else {
                    receipt = receipts.getOrDefault(message.getId(), Receipt.EMPTY);
                }
            }
            MessageStatus status = MessageConvert.resolveStatus(message, self, receipt.delivered(), receipt.read());
            QuotePreview quote = message.getQuoteMsgId() == null ? null : quotes.get(message.getQuoteMsgId());
            return MessageConvert.toVO(message, senders.get(message.getFromUserId()), viewerId, status, receipt.read(), quote);
        }).toList();
        // 表情回应批量聚合：整页一次取回应行、内存分组，避免逐条回表；已撤回的消息不挂
        attachReactions(vos, viewerId);
        attachVotes(vos, viewerId);
        attachEssence(vos);
        // 收藏是查看者维度的标记（与精华不同，人人各自一份），所以必须带 viewerId 取自自己的行
        attachFavorites(vos, viewerId);
        return vos;
    }

    /**
     * 群聊消息的送达/已读人数：数成员位点，不数回执行。
     *
     * <p>delivered = 接收位点 ≥ 本条 seq 的成员数，read = 已读位点 ≥ 本条 seq 的成员数，
     * 两者都已排除发送者本人。位点集合每个会话只取一次，页内多条消息复用。
     */
    private Receipt groupReceipt(Message message, Map<Long, List<MemberPositionDTO>> cache) {
        List<MemberPositionDTO> positions = cache.computeIfAbsent(message.getConversationId(),
                conversationId -> conversationSpi.memberPositions(conversationId, message.getFromUserId()));
        long seq = message.getSeq() == null ? Long.MAX_VALUE : message.getSeq();
        int delivered = 0;
        int read = 0;
        for (MemberPositionDTO position : positions) {
            if (position.getAckSeq() != null && position.getAckSeq() >= seq) {
                delivered++;
            }
            if (position.getReadSeq() != null && position.getReadSeq() >= seq) {
                read++;
            }
        }
        return new Receipt(delivered, read);
    }

    /**
     * 按消息 ID 聚合送达数与已读数。
     */
    private Map<Long, Receipt> loadReceipts(Set<Long> messageIds) {
        if (messageIds.isEmpty()) {
            return Map.of();
        }
        Map<Long, int[]> counters = new HashMap<>();
        for (MessageRead row : messageReadMapper.selectByMessageIds(messageIds)) {
            int[] counts = counters.computeIfAbsent(row.getMessageId(), key -> new int[2]);
            if (row.getDeliveredTime() != null) {
                counts[0]++;
            }
            if (row.getReadTime() != null) {
                counts[1]++;
            }
        }
        Map<Long, Receipt> receipts = new HashMap<>(counters.size());
        counters.forEach((messageId, counts) -> receipts.put(messageId, new Receipt(counts[0], counts[1])));
        return receipts;
    }

    /**
     * 批量补齐发送者资料，系统通知的发送者 ID 为 0，查不到也不需要查。
     */
    private Map<Long, UserBriefDTO> sendersOf(List<Message> records) {
        Set<Long> senderIds = records.stream()
                .map(Message::getFromUserId)
                .filter(Objects::nonNull)
                .filter(id -> !ImConstants.SYSTEM_USER_ID.equals(id))
                .collect(Collectors.toSet());
        return senderIds.isEmpty() ? Map.of() : userQuerySpi.listByIds(senderIds);
    }

    private Map<Long, Integer> conversationTypesOf(List<Message> records) {
        Set<Long> conversationIds = records.stream()
                .map(Message::getConversationId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Map<Long, Integer> types = new HashMap<>(conversationIds.size());
        conversationIds.forEach(conversationId -> types.put(conversationId, conversationSpi.getType(conversationId)));
        return types;
    }

    private UserBriefDTO senderOf(Message message) {
        Long fromUserId = message.getFromUserId();
        if (fromUserId == null || ImConstants.SYSTEM_USER_ID.equals(fromUserId)) {
            return null;
        }
        return userQuerySpi.getById(fromUserId);
    }

    private List<Long> receiverIds(Long conversationId, Long excludeUserId) {
        List<Long> memberIds = conversationSpi.getMemberIds(conversationId);
        if (memberIds == null || memberIds.isEmpty()) {
            return List.of();
        }
        return memberIds.stream()
                .filter(Objects::nonNull)
                .filter(id -> !id.equals(excludeUserId))
                .toList();
    }

    /* ==================== 状态变更 ==================== */

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void recall(Long messageId, Long operatorId) {
        recallInternal(messageId, operatorId, false);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void adminRecall(Long messageId, Long adminId) {
        recallInternal(messageId, adminId, true);
    }

    /**
     * 撤回主体。{@code force} 只放开「时限」与「权限」两道闸，其余判断一条不少。
     *
     * <p>为什么不直接复用 {@link #validateRecallRight} 里的全局权限分支：那一支只认
     * 当前 Sa-Token 登录者持有的 {@code PERM_MESSAGE_RECALL_ANY}，而举报处置带进来的
     * {@code operatorId} 属于后台那一侧的会话，两边不在同一个登录上下文里，
     * 硬套只会得到一句误导性的「无权限」。
     *
     * <p>两道即使 {@code force} 也保留的拒绝：资金类（转账已到账、红包有人已领，
     * 撤回只把凭证抹掉）与系统通知（好友关系、群成员变更的落地依据）。
     */
    private void recallInternal(Long messageId, Long operatorId, boolean force) {
        Message message = messageMapper.selectById(messageId);
        BusinessException.throwIf(message == null, ResultCode.MESSAGE_NOT_FOUND);
        if (message.isRecalledNow()) {
            // 重复撤回当成功处理：多端同时点撤回或网络重试都会走到这里，报错对客户端毫无意义
            return;
        }
        // 资金类消息不做撤回：转账已经到账，撤回只是把收款人的收款凭证抹掉；
        // 红包撤回则会让「已经领到的人」与「没来得及点的人」看到两种完全不同的结局
        BusinessException.throwIf(MsgType.of(message.getMsgType()).isMoneyBearing(),
                ResultCode.MONEY_MESSAGE_FORBIDDEN);
        if (force) {
            BusinessException.throwIf(message.isSystem(), ResultCode.MESSAGE_RECALL_FORBIDDEN);
        } else {
            int limitSeconds = imProperties.getMessage().getRecallLimitSeconds();
            LocalDateTime deadline = message.getSendTime().plusSeconds(limitSeconds);
            BusinessException.throwIf(LocalDateTime.now().isAfter(deadline),
                    ResultCode.MESSAGE_RECALL_TIMEOUT);
            validateRecallRight(message, operatorId);
        }

        if (messageMapper.markRecalled(messageId, LocalDateTime.now()) == 0) {
            // 并发撤回：另一个请求已经把它标记掉了，本次同样视作成功
            log.info("[消息撤回] 已被并发撤回: messageId={}", messageId);
            return;
        }
        if (force) {
            // 与 markRecalled 同事务：不允许出现「已经是撤回态，却没有后台痕迹」的半成品行。
            // 这一笔是后台消息管理屏「今日强制撤回」的唯一数据源，也是向被撤者交代「谁撤的」的凭证。
            messageMapper.markRecalledByAdmin(messageId);
            log.info("[消息强制撤回] messageId={}, admin={}, conversation={}",
                    messageId, operatorId, message.getConversationId());
        }
        String summary = MessageConvert.recallSummary(
                force ? ADMIN_RECALL_NICKNAME : nicknameOf(message.getFromUserId()));
        conversationSpi.onMessageRecalled(message.getConversationId(), messageId, summary);
        afterCommit(() -> pushRecall(message.getConversationId(), messageId, operatorId, summary));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public MessageVO edit(Long userId, Long messageId, String content) {
        Message message = messageMapper.selectById(messageId);
        BusinessException.throwIf(message == null, ResultCode.MESSAGE_NOT_FOUND);
        // 只有发送者本人能改，且只能改未撤回的文本消息：附件类改了会与实际字节不一致，系统通知是业务凭证不可动
        boolean text = MsgType.of(message.getMsgType()) == MsgType.TEXT;
        BusinessException.throwIf(!userId.equals(message.getFromUserId())
                || message.isRecalledNow()
                || !text,
                ResultCode.MESSAGE_EDIT_FORBIDDEN);
        // 编辑时限：与撤回同源，复用 im.message.recall-limit-seconds
        int limitSeconds = imProperties.getMessage().getRecallLimitSeconds();
        LocalDateTime deadline = message.getSendTime().plusSeconds(limitSeconds);
        BusinessException.throwIf(LocalDateTime.now().isAfter(deadline), ResultCode.MESSAGE_EDIT_TIMEOUT);
        // 与发送同口径：XSS 清洗 + 长度校验 + 敏感词遮蔽，防止绕过发送链路填入脏内容
        int maxLength = imProperties.getMessage().getMaxTextLength();
        String cleaned = TextUtil.sanitize(content);
        BusinessException.throwIf(TextUtil.isBlank(cleaned) || cleaned.length() > maxLength,
                ResultCode.MESSAGE_CONTENT_ILLEGAL);
        // 用 maskDetailed 而非 mask：编辑同样可能把敏感词填回来，命中时要带出遮罩前原文与命中词留痕
        SensitiveWordFilter.MaskResult maskResult = sensitiveWordFilter.maskDetailed(cleaned);
        String masked = maskResult.getMasked();
        if (masked.equals(message.getContent())) {
            // 内容未变：不写库也不广播，直接回当前视图
            return MessageConvert.toVO(message, senderOf(message), userId, MessageStatus.SENT, 0);
        }
        // 文本消息发送时 extra 被清空，新建一份只带编辑标记；已有则就地追加
        MessageExtra extra = message.getExtra() == null
                ? MessageExtra.builder().build() : message.getExtra();
        LocalDateTime editTime = LocalDateTime.now();
        extra.setEdited(true);
        extra.setEditTime(editTime);
        // 只补写 content + extra 两列：新建空实体带上 id + 两列，updateById 生成的 SET 子句不碰其他列
        Message patch = new Message();
        patch.setId(message.getId());
        patch.setContent(masked);
        patch.setExtra(extra);
        messageMapper.updateById(patch);
        // 回填内存实体，返回值与广播都用最新值
        message.setContent(masked);
        message.setExtra(extra);
        log.info("[消息编辑] messageId={}, operator={}", messageId, userId);
        // 文字审核留痕（chat_edit）：编辑后被遮到了词才记，与发送同一 best-effort 提交后模式
        if (maskResult.isChanged()) {
            Long editUserId = userId;
            String contentBefore = cleaned;
            String contentAfter = masked;
            List<String> hitWords = maskResult.getHitWords();
            Long msgId = message.getId();
            Long convId = message.getConversationId();
            afterCommit(() -> textModerationService.record(editUserId,
                    TextModerationService.SCENE_CHAT_EDIT, contentBefore, contentAfter, hitWords, convId, msgId));
        }
        afterCommit(() -> pushEdit(message, editTime));
        return MessageConvert.toVO(message, senderOf(message), userId, MessageStatus.SENT, 0);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public MessageVO react(Long userId, Long messageId, String emoji, boolean remove) {
        Message message = messageMapper.selectById(messageId);
        BusinessException.throwIf(message == null, ResultCode.MESSAGE_NOT_FOUND);
        // 已撤回的消息不再接受回应（与列表不挂 reactions 的口径一致）
        BusinessException.throwIf(message.isRecalledNow(), ResultCode.MESSAGE_NOT_FOUND);
        BusinessException.throwUnless(conversationSpi.isMember(message.getConversationId(), userId),
                ResultCode.CONVERSATION_NO_PERMISSION);
        String trimmed = emoji == null ? "" : emoji.trim();
        BusinessException.throwIf(trimmed.isEmpty() || trimmed.length() > 32,
                ResultCode.BAD_REQUEST, "表情不合法");
        List<String> replaced = List.of();
        if (remove) {
            // 删 0 行不报错：并发取消或重复取消都视作成功
            messageReactionMapper.deleteOne(messageId, userId, trimmed);
        } else if (!messageReactionMapper.exists(messageId, userId, trimmed)) {
            // ★ 一人对一条消息只保留最后一个表情：换表情 = 先清掉自己在这条上的旧表情再插新的。
            // 不改唯一键（那要动 DDL 且存量数据得洗），语义收在本层。
            // 旧表情列表要带进通知：否则其他端的聚合栏只会减掉一个，剩下的 chip 成为幽灵。
            replaced = ownReactionEmojis(messageId, userId, trimmed);
            if (!replaced.isEmpty()) {
                messageReactionMapper.deleteOthersByUser(messageId, userId, trimmed);
            }
            MessageReaction row = new MessageReaction();
            row.setMessageId(messageId);
            row.setUserId(userId);
            row.setEmoji(trimmed);
            // id 由雪花、create_time 由自动填充
            messageReactionMapper.insert(row);
        }
        // 推增量：告知「谁对哪条消息加了/删了哪个表情」以及「顶掉了哪几个」，各端本地聚合自行加减；不推服务端权威快照（self 因人而异）
        final List<String> dropped = replaced;
        afterCommit(() -> pushReaction(message.getConversationId(), messageId, userId, trimmed, remove, dropped));
        UserBriefDTO sender = userQuerySpi.getById(message.getFromUserId());
        MessageVO vo = MessageConvert.toVO(message, sender, userId, MessageStatus.SENT, 0);
        attachReactions(List.of(vo), userId);
        return vo;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public MessageVO vote(Long userId, Long messageId, List<Integer> options, boolean close) {
        Message message = messageMapper.selectById(messageId);
        BusinessException.throwIf(message == null, ResultCode.MESSAGE_NOT_FOUND);
        BusinessException.throwIf(message.isRecalledNow(), ResultCode.MESSAGE_NOT_FOUND);
        BusinessException.throwIf(message.getMsgType() == null || message.getMsgType() != MsgType.VOTE.getCode(),
                ResultCode.MESSAGE_TYPE_UNSUPPORTED);
        BusinessException.throwUnless(conversationSpi.isMember(message.getConversationId(), userId),
                ResultCode.CONVERSATION_NO_PERMISSION);
        MessageExtra extra = message.getExtra();
        BusinessException.throwIf(extra == null || extra.getVoteOptions() == null || extra.getVoteOptions().isEmpty(),
                ResultCode.MESSAGE_CONTENT_ILLEGAL);
        int optionCount = extra.getVoteOptions().size();

        if (close) {
            // 仅发起人可截止
            BusinessException.throwIf(!userId.equals(message.getFromUserId()), ResultCode.CONVERSATION_NO_PERMISSION);
            if (!Boolean.TRUE.equals(extra.getVoteClosed())) {
                extra.setVoteClosed(true);
                message.setExtra(extra);
                messageMapper.updateById(message);
            }
            afterCommit(() -> pushVote(message.getConversationId(), messageId, optionCount, true));
            return singleVoteView(message, userId);
        }

        BusinessException.throwIf(Boolean.TRUE.equals(extra.getVoteClosed()), ResultCode.BAD_REQUEST, "投票已截止");

        Set<Integer> chosen = new HashSet<>();
        if (options != null) {
            for (Integer idx : options) {
                if (idx == null) {
                    continue;
                }
                BusinessException.throwIf(idx < 0 || idx >= optionCount, ResultCode.BAD_REQUEST, "选项下标越界");
                chosen.add(idx);
            }
        }
        boolean multiple = Boolean.TRUE.equals(extra.getVoteMultiple());
        if (!multiple) {
            // 单选：至多一个（chosen 为空视为撤回本人本次投票）；多选不限个数
            BusinessException.throwIf(chosen.size() > 1, ResultCode.BAD_REQUEST, "单选投票只能选一个选项");
        }
        // 先清后写：以本次选择整体替换该用户旧票
        messageVoteMapper.deleteByUser(messageId, userId);
        for (Integer idx : chosen) {
            MessageVote row = new MessageVote();
            row.setMessageId(messageId);
            row.setUserId(userId);
            row.setOptionIndex(idx);
            messageVoteMapper.insert(row);
        }
        afterCommit(() -> pushVote(message.getConversationId(), messageId, optionCount, false));
        return singleVoteView(message, userId);
    }

    /** 单条投票消息重新聚合票数后的视图（供 vote 接口回带）。 */
    private MessageVO singleVoteView(Message message, Long viewerId) {
        UserBriefDTO sender = userQuerySpi.getById(message.getFromUserId());
        MessageVO vo = MessageConvert.toVO(message, sender, viewerId, MessageStatus.SENT, 0);
        attachVotes(List.of(vo), viewerId);
        return vo;
    }

    /**
     * 接龙：向一条接龙消息追加一个条目，或由发起人截止。
     *
     * <p>故意<b>不加 {@code @Transactional}</b>：接龙的写是「读整份 extra → 改 → 整体写回」，
     * 靠 Redis 短锁串行化。若把它包进事务，{@code updateById} 要到提交才可见，而锁在方法返回（提交前）就释放了，
     * 等锁的下一条会读到旧 extra 并覆盖掉刚追加的那条——正是本锁要防的丢失更新。单条 updateById 自提交即可，
     * 不需要跨语句原子性，所以让「写入可见 → 释放锁」严格同序。
     */
    @Override
    public MessageVO chain(Long userId, Long messageId, String text, boolean close) {
        Message message = messageMapper.selectById(messageId);
        BusinessException.throwIf(message == null || message.isRecalledNow(), ResultCode.MESSAGE_NOT_FOUND);
        BusinessException.throwIf(message.getMsgType() == null || message.getMsgType() != MsgType.CHAIN.getCode(),
                ResultCode.MESSAGE_TYPE_UNSUPPORTED);
        BusinessException.throwUnless(conversationSpi.isMember(message.getConversationId(), userId),
                ResultCode.CONVERSATION_NO_PERMISSION);
        if (close) {
            // 只有发起人能截止（与投票同口径）
            BusinessException.throwIf(!userId.equals(message.getFromUserId()), ResultCode.CONVERSATION_NO_PERMISSION);
        }

        String lockKey = CHAIN_LOCK_PREFIX + messageId;
        boolean locked = acquireChainLock(lockKey);
        // 锁内重取最新行：extra 是整体重写，预检那一份可能已被并发的接龙更新过
        Message fresh = messageMapper.selectById(messageId);
        BusinessException.throwIf(fresh == null || fresh.isRecalledNow(), ResultCode.MESSAGE_NOT_FOUND);
        MessageExtra extra = fresh.getExtra() == null ? new MessageExtra() : fresh.getExtra();
        boolean changed = false;
        try {
            boolean alreadyClosed = Boolean.TRUE.equals(extra.getChainClosed());
            if (close) {
                if (!alreadyClosed) {
                    extra.setChainClosed(true);
                    changed = true;
                }
            } else {
                BusinessException.throwIf(alreadyClosed, ResultCode.BAD_REQUEST, "接龙已截止");
                // 截止态检查不依赖锁；只有真要写新条目时才要求拿到锁（Redis 异常时 acquireChainLock 已退化为 true）
                BusinessException.throwIf(!locked, ResultCode.BAD_REQUEST, "接龙更新中，请稍后重试");
                List<ChainItem> items = extra.getChainItems() == null
                        ? new ArrayList<>() : new ArrayList<>(extra.getChainItems());
                BusinessException.throwIf(items.size() >= MAX_CHAIN_ITEMS,
                        ResultCode.BAD_REQUEST, "接龙条目已达上限（" + MAX_CHAIN_ITEMS + " 条）");
                UserBriefDTO u = userQuerySpi.getById(userId);
                String nickname = u == null ? ""
                        : (TextUtil.isNotBlank(u.getNickname()) ? u.getNickname() : u.getUsername());
                String cleaned = TextUtil.sanitize(text == null ? "" : text).trim();
                if (cleaned.length() > MAX_CHAIN_ENTRY_LENGTH) {
                    cleaned = cleaned.substring(0, MAX_CHAIN_ENTRY_LENGTH);
                }
                cleaned = sensitiveWordFilter.mask(cleaned);
                if (cleaned.isEmpty()) {
                    cleaned = nickname.isEmpty() ? "参与接龙" : nickname;
                }
                items.add(ChainItem.builder()
                        .userId(userId)
                        .nickname(nickname)
                        .text(cleaned)
                        .time(LocalDateTime.now())
                        .build());
                extra.setChainItems(items);
                changed = true;
            }
            if (changed) {
                // 只补写 extra 一列：新建空实体带上 id + extra，updateById 的 SET 子句不碰其他列（与闪照同法）
                Message patch = new Message();
                patch.setId(messageId);
                patch.setExtra(extra);
                messageMapper.updateById(patch);
                fresh.setExtra(extra);
            }
        } finally {
            if (locked) {
                releaseChainLock(lockKey);
            }
        }
        if (changed) {
            pushChain(fresh.getConversationId(), messageId, extra);
        }
        UserBriefDTO sender = userQuerySpi.getById(fresh.getFromUserId());
        return MessageConvert.toVO(fresh, sender, userId, MessageStatus.SENT, 0);
    }

    /**
     * 抢占接龙写锁：短自旋重试几次即可，接龙不是高频写，抢不到说明有人正在改同一条，让调用方稍后重试。
     *
     * <p>Redis 抛异常时返回 {@code true}（退化无锁写）：一次网络抖动不该让整个群接不了龙，
     * 代价是极小概率覆盖一条，用户重接即可，比停摆划算。
     */
    private boolean acquireChainLock(String key) {
        for (int i = 0; i < 3; i++) {
            try {
                if (redisUtil.setIfAbsent(key, "1", CHAIN_LOCK_TTL)) {
                    return true;
                }
            } catch (Exception e) {
                log.warn("[接龙] Redis 锁不可用，降级为无锁写: {}", e.getMessage());
                return true;
            }
            try {
                Thread.sleep(60L);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        return false;
    }

    private void releaseChainLock(String key) {
        try {
            redisUtil.delete(key);
        } catch (Exception e) {
            // 释放失败最多多占用到 TTL 过期，不影响数据正确性
            log.warn("[接龙] 释放锁失败: key={}, {}", key, e.getMessage());
        }
    }

    @Override
    public MessageVO flashView(Long userId, Long messageId) {
        Message message = messageMapper.selectById(messageId);
        BusinessException.throwIf(message == null, ResultCode.MESSAGE_NOT_FOUND);
        BusinessException.throwIf(message.isRecalledNow(), ResultCode.MESSAGE_NOT_FOUND);
        BusinessException.throwUnless(conversationSpi.isMember(message.getConversationId(), userId),
                ResultCode.CONVERSATION_NO_PERMISSION);
        MessageExtra extra = message.getExtra();
        BusinessException.throwIf(extra == null || !Boolean.TRUE.equals(extra.getFlash()),
                ResultCode.BAD_REQUEST, "该消息不是闪照");
        List<Long> viewedBy = extra.getFlashViewedBy() == null
                ? new ArrayList<>() : new ArrayList<>(extra.getFlashViewedBy());
        // 每人各有一次查看机会：本人已消费过就幂等返回，不重复写入也不重复广播
        if (!viewedBy.contains(userId)) {
            viewedBy.add(userId);
            extra.setFlashViewedBy(viewedBy);
            // 只有会话全员都看过才物理销毁原图：单人销毁不影响其他人「各看一次」的语义
            List<Long> memberIds = conversationSpi.getMemberIds(message.getConversationId());
            boolean allViewed = !memberIds.isEmpty() && viewedBy.containsAll(memberIds);
            if (allViewed) {
                FileStorageSpi fileSpi = fileStorageSpiProvider.getIfAvailable();
                if (fileSpi != null && extra.getFileId() != null) {
                    // 销毁原图记录：此后所有人的下载请求都变成「文件不存在」，直链 URL 也拿不到字节
                    fileSpi.destroyById(extra.getFileId());
                }
            }
            // 只补写 extra 一列：新建空实体带上 id + extra，updateById 生成的 SET 子句不会碰其他列
            Message patch = new Message();
            patch.setId(message.getId());
            patch.setExtra(extra);
            messageMapper.updateById(patch);
            log.info("[闪照] 查看消费: messageId={}, viewer={}, 全员已阅={}", messageId, userId, allViewed);
            // 只通知「谁看了」：前端据此只把查看者本人的其他设备标销毁，其他成员仍能各看一次不受影响
            afterCommit(() -> pushFlashViewed(message.getConversationId(), messageId, userId));
        }
        UserBriefDTO sender = userQuerySpi.getById(message.getFromUserId());
        return MessageConvert.toVO(message, sender, userId, MessageStatus.SENT, 0);
    }

    /**
     * 撤回权限：本人 &gt; 群主 / 管理员 &gt; 持有全局撤回权限者。
     *
     * <p>系统通知不允许撤回：它是各业务流程留下的结果凭证，撤回会让好友关系、群成员变更失去依据。
     */
    private void validateRecallRight(Message message, Long operatorId) {
        if (message.getFromUserId().equals(operatorId)) {
            return;
        }
        BusinessException.throwIf(message.isSystem(), ResultCode.MESSAGE_RECALL_FORBIDDEN);
        Integer conversationType = conversationSpi.getType(message.getConversationId());
        if (conversationType != null && ConvType.GROUP.getCode() == conversationType) {
            GroupSpi groupSpi = groupSpiProvider.getIfAvailable();
            if (groupSpi != null) {
                Long groupId = conversationSpi.getTargetId(message.getConversationId(), operatorId);
                Integer role = groupId == null ? null : groupSpi.getRole(groupId, operatorId);
                if (role != null && GroupRole.of(role).isManager()) {
                    return;
                }
            }
        }
        BusinessException.throwUnless(hasRecallAnyPermission(operatorId), ResultCode.MESSAGE_RECALL_FORBIDDEN);
    }

    /**
     * 是否持有「撤回任意消息」权限，运营后台场景使用。
     *
     * <p>只在当前登录者就是操作者本人时才查 Sa-Token：SPI 入口可能带着别人的 operatorId 进来，
     * 此时上下文里的权限属于当前线程的登录用户，拿它判定 operatorId 的权限是错的。
     */
    private boolean hasRecallAnyPermission(Long operatorId) {
        try {
            Object loginId = StpUtil.getLoginIdDefaultNull();
            if (loginId == null || !String.valueOf(loginId).equals(String.valueOf(operatorId))) {
                return false;
            }
            return StpUtil.hasPermission(ImConstants.PERM_MESSAGE_RECALL_ANY);
        } catch (Exception e) {
            return false;
        }
    }

    private void pushRecall(Long conversationId, Long messageId, Long operatorId, String summary) {
        PushSpi pushSpi = pushSpiProvider.getIfAvailable();
        if (pushSpi == null) {
            return;
        }
        List<Long> memberIds = conversationSpi.getMemberIds(conversationId);
        if (memberIds.isEmpty()) {
            return;
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("messageId", messageId);
        data.put("conversationId", conversationId);
        data.put("operatorId", operatorId);
        data.put("summary", summary);
        // 撤回要对全体成员生效，包括操作者自己的其他设备，因此不排除任何人
        pushSpi.pushToUsers(memberIds, null, WsPacket.of(WsMessageType.RECALL_NOTIFY, data));
    }

    /**
     * 编辑通知：推给会话全体成员（含操作者自己的其他设备），各端气泡立即把正文换成新内容并标「已编辑」。
     */
    private void pushEdit(Message message, LocalDateTime editTime) {
        PushSpi pushSpi = pushSpiProvider.getIfAvailable();
        if (pushSpi == null) {
            return;
        }
        List<Long> memberIds = conversationSpi.getMemberIds(message.getConversationId());
        if (memberIds.isEmpty()) {
            return;
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("messageId", message.getId());
        data.put("conversationId", message.getConversationId());
        data.put("content", message.getContent());
        data.put("editTime", editTime);
        pushSpi.pushToUsers(memberIds, null, WsPacket.of(WsMessageType.EDIT_NOTIFY, data));
    }

    /**
     * 表情回应变更通知：把增量（谁、哪条、哪个表情、加还是删、顶掉了哪几个）推给会话全员（含操作者其他设备），
     * 各端在本地聚合列表上做加减，不需要重拉整页。
     *
     * <p>{@code replaced} 只在非空时下发：一个用户换表情时被顶掉的那些旧表情。各端拿到后先逐个减、
     * 再处理本条新表情，否则会留下服务端已经没有的幽灵 chip。
     */
    private void pushReaction(Long conversationId, Long messageId, Long userId, String emoji, boolean remove,
                              List<String> replaced) {
        PushSpi pushSpi = pushSpiProvider.getIfAvailable();
        if (pushSpi == null) {
            return;
        }
        List<Long> memberIds = conversationSpi.getMemberIds(conversationId);
        if (memberIds.isEmpty()) {
            return;
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("messageId", messageId);
        data.put("conversationId", conversationId);
        data.put("userId", userId);
        data.put("emoji", emoji);
        data.put("remove", remove);
        if (replaced != null && !replaced.isEmpty()) {
            data.put("replaced", replaced);
        }
        pushSpi.pushToUsers(memberIds, null, WsPacket.of(WsMessageType.REACTION_NOTIFY, data));
    }

    /**
     * 取该用户在这条消息上已有的全部表情（排除正要贴的这个），供「只留最后一个」清理与通知。
     *
     * <p>正常只有一行；返回多个只可能是本轮改造前的存量数据（当时允许一人多表情），
     * 那些旧行会在本次一并清掉。
     */
    private List<String> ownReactionEmojis(Long messageId, Long userId, String keepEmoji) {
        return messageReactionMapper.selectByMessageAndUser(messageId, userId).stream()
                .map(MessageReaction::getEmoji)
                .filter(e -> !e.equals(keepEmoji))
                .collect(Collectors.toList());
    }

    /**
     * 把一批消息的表情回应一次性取回并按 messageId + emoji 聚合，写进各 VO 的 reactions。
     *
     * <p>{@code self} 按当前查看者判定（同一表情谁贴了才高亮）；count 是全局人数。已撤回的消息不挂。
     */
    private void attachReactions(List<MessageVO> vos, Long viewerId) {
        if (vos.isEmpty()) {
            return;
        }
        Set<Long> ids = vos.stream()
                .filter(vo -> !Boolean.TRUE.equals(vo.getRecalled()))
                .map(MessageVO::getMessageId)
                .collect(Collectors.toSet());
        if (ids.isEmpty()) {
            return;
        }
        List<MessageReaction> rows = messageReactionMapper.selectByMessageIds(ids);
        if (rows.isEmpty()) {
            return;
        }
        // ★ 一人只算最后一个：同一人在这条消息上若还留着多行（本轮改造前的存量数据），
        // 只取时间最后那行。查询已按 create_time 正序，所以同一个键后来者自然覆盖。
        // 不先洗数据而是在展示层收口，代价是零 DDL、零运维，且新写的行本来就只能是一行。
        Map<String, MessageReaction> latest = new HashMap<>();
        for (MessageReaction row : rows) {
            latest.put(row.getMessageId() + ":" + row.getUserId(), row);
        }
        // messageId -> (emoji -> 聚合项)，LinkedHashMap 保留表情首次出现顺序
        Map<Long, Map<String, ReactionItemVO>> grouped = new HashMap<>();
        for (MessageReaction row : rows) {
            // 仍按 rows 的正序扫描（而不是取 latest.values()）：chip 的显示顺序跟反应时间走
            if (latest.get(row.getMessageId() + ":" + row.getUserId()) != row) {
                continue;
            }
            Map<String, ReactionItemVO> byEmoji = grouped.computeIfAbsent(row.getMessageId(), k -> new LinkedHashMap<>());
            ReactionItemVO item = byEmoji.get(row.getEmoji());
            boolean mine = viewerId.equals(row.getUserId());
            if (item == null) {
                byEmoji.put(row.getEmoji(),
                        ReactionItemVO.builder().emoji(row.getEmoji()).count(1).self(mine).build());
            } else {
                item.setCount(item.getCount() + 1);
                if (mine) {
                    item.setSelf(true);
                }
            }
        }
        for (MessageVO vo : vos) {
            Map<String, ReactionItemVO> byEmoji = grouped.get(vo.getMessageId());
            if (byEmoji != null) {
                vo.setReactions(new ArrayList<>(byEmoji.values()));
            }
        }
    }

    /**
     * 把一批投票消息的选项行一次性取回并按 messageId 聚合票数 / 总人数 / 本人选择，写进各 VO.vote。
     *
     * <p>定义（标题/选项/多选/匿名/截止）来自 extra，票数来自 {@code im_message_vote}。已撤回与非投票消息不挂。
     */
    private void attachVotes(List<MessageVO> vos, Long viewerId) {
        if (vos.isEmpty()) {
            return;
        }
        Set<Long> voteIds = vos.stream()
                .filter(vo -> !Boolean.TRUE.equals(vo.getRecalled()))
                .filter(vo -> vo.getMsgType() != null && vo.getMsgType() == MsgType.VOTE.getCode())
                .map(MessageVO::getMessageId)
                .collect(Collectors.toSet());
        if (voteIds.isEmpty()) {
            return;
        }
        List<MessageVote> rows = messageVoteMapper.selectByMessageIds(voteIds);
        Map<Long, Map<Integer, Integer>> countsBy = new HashMap<>();
        Map<Long, Set<Long>> votersBy = new HashMap<>();
        Map<Long, Set<Integer>> mineBy = new HashMap<>();
        for (MessageVote row : rows) {
            Long mid = row.getMessageId();
            Integer oi = row.getOptionIndex();
            if (oi != null) {
                countsBy.computeIfAbsent(mid, k -> new HashMap<>()).merge(oi, 1, Integer::sum);
                if (viewerId != null && viewerId.equals(row.getUserId())) {
                    mineBy.computeIfAbsent(mid, k -> new HashSet<>()).add(oi);
                }
            }
            votersBy.computeIfAbsent(mid, k -> new HashSet<>()).add(row.getUserId());
        }
        for (MessageVO vo : vos) {
            if (vo.getMsgType() == null || vo.getMsgType() != MsgType.VOTE.getCode()) {
                continue;
            }
            MessageExtra ex = vo.getExtra();
            if (ex == null || ex.getVoteOptions() == null) {
                continue;
            }
            Long mid = vo.getMessageId();
            Map<Integer, Integer> counts = countsBy.getOrDefault(mid, Map.of());
            Set<Integer> mine = mineBy.getOrDefault(mid, Set.of());
            List<String> texts = ex.getVoteOptions();
            List<VoteOptionVO> opts = new ArrayList<>(texts.size());
            for (int i = 0; i < texts.size(); i++) {
                opts.add(VoteOptionVO.builder()
                        .index(i)
                        .text(texts.get(i))
                        .count(counts.getOrDefault(i, 0))
                        .selfVoted(mine.contains(i))
                        .build());
            }
            vo.setVote(VoteViewVO.builder()
                    .title(ex.getVoteTitle())
                    .multiple(Boolean.TRUE.equals(ex.getVoteMultiple()))
                    .anonymous(Boolean.TRUE.equals(ex.getVoteAnonymous()))
                    .closed(Boolean.TRUE.equals(ex.getVoteClosed()))
                    .totalVoters(votersBy.getOrDefault(mid, Set.of()).size())
                    .options(opts)
                    .build());
        }
    }

    /**
     * 把一批消息中哪些是群精华一次性取回，命中的 VO 置 {@code essence=true}。整页一次取行，避免逐条回表。
     */
    private void attachEssence(List<MessageVO> vos) {
        if (vos.isEmpty()) {
            return;
        }
        Set<Long> ids = vos.stream()
                .map(MessageVO::getMessageId)
                .collect(Collectors.toSet());
        if (ids.isEmpty()) {
            return;
        }
        List<MessageEssence> rows = messageEssenceMapper.selectByMessageIds(ids);
        if (rows.isEmpty()) {
            return;
        }
        Set<Long> essenceIds = rows.stream().map(MessageEssence::getMessageId).collect(Collectors.toSet());
        for (MessageVO vo : vos) {
            if (essenceIds.contains(vo.getMessageId())) {
                vo.setEssence(Boolean.TRUE);
            }
        }
    }

    /**
     * 把一批消息中「当前查看者收藏过哪几条」一次性取回，命中的 VO 置 {@code favorite=true}。
     *
     * <p>与 {@link #attachEssence} 同一套做法（整页一次取行、内存比对），区别在条件多了
     * {@code user_id}：收藏是个人标记，不能把别人收过什么也标上去。超过
     * {@link #FAVORITE_ATTACH_LIMIT} 行直接不标（见那个常量的注释）。
     */
    private void attachFavorites(List<MessageVO> vos, Long viewerId) {
        if (vos.isEmpty() || viewerId == null || vos.size() > FAVORITE_ATTACH_LIMIT) {
            return;
        }
        Set<Long> ids = vos.stream()
                .map(MessageVO::getMessageId)
                .collect(Collectors.toSet());
        List<MessageFavorite> rows = messageFavoriteMapper.selectByMessageIds(viewerId, ids);
        if (rows.isEmpty()) {
            return;
        }
        Set<Long> favoriteIds = rows.stream().map(MessageFavorite::getMessageId).collect(Collectors.toSet());
        for (MessageVO vo : vos) {
            if (favoriteIds.contains(vo.getMessageId())) {
                vo.setFavorite(Boolean.TRUE);
            }
        }
    }

    /**
     * 精华变更通知：把「哪条消息、是设为还是取消」推给群成员（含操作者其他设备），各端气泡的精华标签实时增减。
     */
    private void pushEssence(Long conversationId, Long messageId, boolean essence) {
        PushSpi pushSpi = pushSpiProvider.getIfAvailable();
        if (pushSpi == null) {
            return;
        }
        List<Long> memberIds = conversationSpi.getMemberIds(conversationId);
        if (memberIds.isEmpty()) {
            return;
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("messageId", messageId);
        data.put("conversationId", conversationId);
        data.put("essence", essence);
        pushSpi.pushToUsers(memberIds, null, WsPacket.of(WsMessageType.ESSENCE_NOTIFY, data));
    }

    /**
     * 收藏变更通知：只推给<b>操作者自己的其他设备</b>（与精华推全群不同），
     * 各端气泡的「已收藏」标记与自己那份收藏列表据此刷新。
     */
    private void pushFavorite(Long userId, Long conversationId, Long messageId, boolean favorite) {
        PushSpi pushSpi = pushSpiProvider.getIfAvailable();
        if (pushSpi == null) {
            return;
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("messageId", messageId);
        data.put("conversationId", conversationId);
        data.put("favorite", favorite);
        pushSpi.pushToUsers(List.of(userId), null, WsPacket.of(WsMessageType.FAVORITE_NOTIFY, data));
    }

    /**
     * 投票变更通知：把服务端重算的权威票数（逐选项计数 + 总人数 + 是否截止）推给会话全员。
     *
     * <p>不携带投票人身份（避免泄露匿名投票），各端据此直接刷新选项条；本人选择由发送端 HTTP 回包就地更新。
     */
    private void pushVote(Long conversationId, Long messageId, int optionCount, boolean closed) {
        PushSpi pushSpi = pushSpiProvider.getIfAvailable();
        if (pushSpi == null) {
            return;
        }
        List<Long> memberIds = conversationSpi.getMemberIds(conversationId);
        if (memberIds.isEmpty()) {
            return;
        }
        List<MessageVote> rows = messageVoteMapper.selectByMessageIds(List.of(messageId));
        int[] counts = new int[optionCount];
        Set<Long> voters = new HashSet<>();
        for (MessageVote row : rows) {
            Integer oi = row.getOptionIndex();
            if (oi != null && oi >= 0 && oi < optionCount) {
                counts[oi]++;
            }
            voters.add(row.getUserId());
        }
        List<Integer> optionCounts = new ArrayList<>(optionCount);
        for (int c : counts) {
            optionCounts.add(c);
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("messageId", messageId);
        data.put("conversationId", conversationId);
        data.put("optionCounts", optionCounts);
        data.put("totalVoters", voters.size());
        data.put("closed", closed);
        pushSpi.pushToUsers(memberIds, null, WsPacket.of(WsMessageType.VOTE_NOTIFY, data));
    }

    /**
     * 闪照销毁通知：推给会话全体成员（含查看者自己的其他设备），
     * 让所有端的气泡实时切换到「已销毁」占位，不再展示原图。
     */
    private void pushFlashViewed(Long conversationId, Long messageId, Long viewerId) {
        PushSpi pushSpi = pushSpiProvider.getIfAvailable();
        if (pushSpi == null) {
            return;
        }
        List<Long> memberIds = conversationSpi.getMemberIds(conversationId);
        if (memberIds.isEmpty()) {
            return;
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("messageId", messageId);
        data.put("conversationId", conversationId);
        data.put("viewerId", viewerId);
        pushSpi.pushToUsers(memberIds, null, WsPacket.of(WsMessageType.FLASH_NOTIFY, data));
    }

    /**
     * 接龙变更通知：把服务端权威的<b>全量条目快照</b>推给会话全员（含操作者自己的其他设备）。
     *
     * <p>不推增量而推整份：接龙条目自带正文且要按序展示，整份替换 {@code extra.chainItems} 最不易错，
     * 也天然幂等（重收一次只是把同一名单再写一遍）。
     */
    private void pushChain(Long conversationId, Long messageId, MessageExtra extra) {
        PushSpi pushSpi = pushSpiProvider.getIfAvailable();
        if (pushSpi == null) {
            return;
        }
        List<Long> memberIds = conversationSpi.getMemberIds(conversationId);
        if (memberIds.isEmpty()) {
            return;
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("messageId", messageId);
        data.put("conversationId", conversationId);
        data.put("chainItems", extra.getChainItems());
        data.put("chainClosed", Boolean.TRUE.equals(extra.getChainClosed()));
        pushSpi.pushToUsers(memberIds, null, WsPacket.of(WsMessageType.CHAIN_NOTIFY, data));
    }

    @Override
    public void deleteForUser(Long userId, Long messageId) {
        Message message = messageMapper.selectById(messageId);
        BusinessException.throwIf(message == null, ResultCode.MESSAGE_NOT_FOUND);
        // 只能删自己会话里的消息，否则任意 messageId 都能往删除表灌数据
        BusinessException.throwUnless(conversationSpi.isMember(message.getConversationId(), userId),
                ResultCode.CONVERSATION_NO_PERMISSION);
        if (messageDeleteMapper.exists(userId, messageId)) {
            return;
        }
        MessageDelete record = new MessageDelete();
        record.setId(IdWorker.getId());
        record.setMessageId(messageId);
        record.setUserId(userId);
        record.setCreateTime(LocalDateTime.now());
        try {
            messageDeleteMapper.insert(record);
        } catch (DuplicateKeyException e) {
            log.info("[消息删除] 并发重复删除，忽略: userId={}, messageId={}", userId, messageId);
        }
        // 收藏跟着一并撤掉：消息对自己已经不可见了，留着收藏行只会是一个点不开的幽灵项（还会把列表总数抬高）
        messageFavoriteMapper.deleteByMessageId(userId, messageId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void clearConversationForUser(Long userId, Long conversationId) {
        BusinessException.throwUnless(conversationSpi.isMember(conversationId, userId),
                ResultCode.CONVERSATION_NO_PERMISSION);
        List<Long> messageIds = messageMapper.selectIdsByConversation(conversationId);
        if (messageIds.isEmpty()) {
            return;
        }
        // 跳过早先已单端删除过的消息，避免撞唯一键 uk_msg_user
        Set<Long> alreadyDeleted = messageDeleteMapper.selectDeletedIds(userId, messageIds);
        LocalDateTime now = LocalDateTime.now();
        List<MessageDelete> batch = new ArrayList<>(CLEAR_BATCH);
        for (Long messageId : messageIds) {
            if (alreadyDeleted.contains(messageId)) {
                continue;
            }
            MessageDelete record = new MessageDelete();
            record.setId(IdWorker.getId());
            record.setMessageId(messageId);
            record.setUserId(userId);
            record.setCreateTime(now);
            batch.add(record);
            if (batch.size() >= CLEAR_BATCH) {
                messageDeleteMapper.insertBatch(batch);
                batch.clear();
            }
        }
        if (!batch.isEmpty()) {
            messageDeleteMapper.insertBatch(batch);
        }
        // 同理：清空聊天记录后这些消息对本人都不可见了，本级联清掉本会话里的收藏行
        messageFavoriteMapper.deleteByConversation(userId, conversationId);
        log.info("[消息删除] 清空会话聊天记录: userId={}, conversationId={}, 消息数={}",
                userId, conversationId, messageIds.size());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void markDelivered(Long userId, Collection<Long> messageIds) {
        if (messageIds == null || messageIds.isEmpty()) {
            return;
        }
        List<Message> targets = messageMapper.selectByIdIn(new LinkedHashSet<>(messageIds)).stream()
                // 自己发的消息不存在「送达自己」，客户端整屏上报时会混进来
                .filter(message -> !userId.equals(message.getFromUserId()))
                .filter(message -> !message.isRecalledNow())
                .toList();
        if (targets.isEmpty()) {
            return;
        }
        Set<Long> targetIds = targets.stream().map(Message::getId).collect(Collectors.toSet());
        Set<Long> delivered = messageReadMapper.selectByUserAndMessageIds(userId, targetIds).stream()
                .filter(row -> row.getDeliveredTime() != null)
                .map(MessageRead::getMessageId)
                .collect(Collectors.toSet());
        LocalDateTime now = LocalDateTime.now();
        Map<Long, Integer> types = conversationTypesOf(targets);
        List<Message> pending = targets.stream()
                .filter(message -> !delivered.contains(message.getId()))
                .toList();
        if (pending.isEmpty()) {
            return;
        }
        // 群聊不写逐条回执行：送达人数由成员接收位点推算，写表正是规范警告的表爆炸模式；
        // 推送照旧，发送方正实时看到的气泡靠通知升级状态，重复通知被前端幂等吸收
        List<Message> rows = pending.stream()
                .filter(message -> !isGroupConv(types.get(message.getConversationId())))
                .toList();
        if (!rows.isEmpty()) {
            messageReadMapper.upsertBatch(rows.stream()
                    .map(message -> receiptRow(message.getId(), userId, now, null))
                    .toList());
        }
        afterCommit(() -> pushReceipt(pending, WsMessageType.DELIVERED_NOTIFY, userId));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void markRead(Long userId, Long conversationId, Long maxSeq) {
        BusinessException.throwUnless(conversationSpi.isMember(conversationId, userId),
                ResultCode.CONVERSATION_NO_PERMISSION);
        // 不指定位点就按会话当前的最大 seq 全量已读，避免把 null 一路传下去让位点停在原地
        Long ackSeq = maxSeq != null ? maxSeq : messageMapper.selectMaxSeq(conversationId);
        // 未读清零与位点推进是「用户打开了会话」的必然结果，即便回执早已存在也要执行，
        // 否则一次已读上报失败就会让未读红点永久卡住
        if (isGroupConv(conversationSpi.getType(conversationId))) {
            // 群聊：先读旧已读位点再清未读（clearUnread 会把两个位点一起推到 ackSeq），
            // 新变为已读的集合 = 区间 (prevRead, ackSeq]，不写 im_message_read 逐条行
            long prevRead = conversationSpi.readPosition(userId, conversationId);
            conversationSpi.clearUnread(userId, conversationId, ackSeq);
            if (ackSeq <= prevRead) {
                return;
            }
            List<Message> newlyRead = messageMapper.selectReadRange(
                    conversationId, userId, prevRead, ackSeq, MessageMapper.READ_BATCH_LIMIT);
            if (!newlyRead.isEmpty()) {
                afterCommit(() -> pushReceipt(newlyRead, WsMessageType.READ_NOTIFY, userId));
            }
            return;
        }
        // 单聊：每消息最多一行接收记录，不会爆炸，保留逐条回执供发送方查详情
        conversationSpi.clearUnread(userId, conversationId, ackSeq);

        List<Message> pending = messageMapper.selectPendingRead(
                conversationId, userId, ackSeq, MessageMapper.READ_BATCH_LIMIT);
        if (pending.isEmpty()) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        // 已读隐含已送达，两个时间点一起写；COALESCE 保证不会覆盖更早的真实送达时间
        messageReadMapper.upsertBatch(pending.stream()
                .map(message -> receiptRow(message.getId(), userId, now, now))
                .toList());
        afterCommit(() -> pushReceipt(pending, WsMessageType.READ_NOTIFY, userId));
    }

    /**
     * 会话类型是否为群聊，{@code null}（会话已删或查不到）一律按非群聊处理。
     */
    private static boolean isGroupConv(Integer type) {
        return type != null && ConvType.GROUP.getCode() == type;
    }

    @Override
    public void clearOffline(Long userId) {
        Map<Long, Long> positions = conversationSpi.getAckPositions(userId);
        if (positions == null || positions.isEmpty()) {
            return;
        }
        List<ConversationMaxSeq> rows = messageMapper.selectMaxSeqBatch(positions.keySet());
        for (ConversationMaxSeq row : rows) {
            Long ack = positions.get(row.getConversationId());
            long ackSeq = ack == null ? 0L : ack;
            if (row.getMaxSeq() != null && row.getMaxSeq() > ackSeq) {
                conversationSpi.advanceAck(userId, row.getConversationId(), row.getMaxSeq());
            }
        }
    }

    /**
     * 按发送者分组推送回执：发送方一次收到「哪几条消息被谁读了」，而不是每条一个报文。
     */
    private void pushReceipt(List<Message> messages, WsMessageType type, Long readerId) {
        PushSpi pushSpi = pushSpiProvider.getIfAvailable();
        if (pushSpi == null) {
            return;
        }
        Map<Long, List<Long>> grouped = messages.stream()
                .collect(Collectors.groupingBy(Message::getFromUserId,
                        Collectors.mapping(Message::getId, Collectors.toList())));
        grouped.forEach((senderId, ids) -> {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("messageIds", ids);
            data.put("userId", readerId);
            data.put("timestamp", System.currentTimeMillis());
            pushSpi.pushToUser(senderId, WsPacket.of(type, data));
        });
    }

    /**
     * 构造回执行。
     *
     * <p>主键与 create_time 必须手工赋值：{@code im_message_read.id} 不是自增列，
     * 而 MyBatis-Plus 的自动填充只对它自己生成的 insert 语句生效，自定义 SQL 拿不到。
     */
    private MessageRead receiptRow(Long messageId, Long userId, LocalDateTime deliveredTime, LocalDateTime readTime) {
        MessageRead row = new MessageRead();
        row.setId(IdWorker.getId());
        row.setMessageId(messageId);
        row.setUserId(userId);
        row.setDeliveredTime(deliveredTime);
        row.setReadTime(readTime);
        row.setCreateTime(LocalDateTime.now());
        return row;
    }

    /* ==================== 引用与转发 ==================== */

    /**
     * 校验引用的原消息。
     *
     * <p>三条规则：原消息必须存在、未撤回、且与新消息属于同一会话。
     * 跨会话引用没有意义（对方看不到原消息），已撤回的消息继续引用等于绕过撤回。
     */
    private void validateQuote(Long quoteMsgId, Long conversationId) {
        if (quoteMsgId == null) {
            return;
        }
        Message quoted = messageMapper.selectById(quoteMsgId);
        BusinessException.throwIf(quoted == null, ResultCode.MESSAGE_QUOTE_INVALID);
        BusinessException.throwIf(quoted.isRecalledNow(), ResultCode.MESSAGE_QUOTE_INVALID);
        BusinessException.throwIf(!quoted.getConversationId().equals(conversationId), ResultCode.MESSAGE_QUOTE_INVALID);
    }

    /**
     * 加载单条引用预览，发送路径与单条查询用。
     */
    private QuotePreview loadQuotePreview(Long quoteMsgId) {
        if (quoteMsgId == null) {
            return null;
        }
        Message quoted = messageMapper.selectById(quoteMsgId);
        if (quoted == null) {
            return null;
        }
        return MessageConvert.toQuotePreview(quoted, senderOf(quoted));
    }

    /**
     * 批量加载引用预览，历史分页与离线拉取用。
     *
     * <p>收集所有非空的 quoteMsgId，一次查出原消息，再批量补齐发送者资料，
     * 避免每条带引用的消息都单独回表。
     */
    private Map<Long, QuotePreview> loadQuotePreviews(List<Message> messages) {
        Set<Long> quoteIds = messages.stream()
                .map(Message::getQuoteMsgId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        if (quoteIds.isEmpty()) {
            return Map.of();
        }
        List<Message> quotedMessages = new ArrayList<>(messageMapper.selectByIdIn(quoteIds));
        if (quotedMessages.isEmpty()) {
            return Map.of();
        }
        Map<Long, UserBriefDTO> quotedSenders = sendersOf(quotedMessages);
        Map<Long, QuotePreview> result = new HashMap<>(quotedMessages.size());
        for (Message quoted : quotedMessages) {
            result.put(quoted.getId(),
                    MessageConvert.toQuotePreview(quoted, quotedSenders.get(quoted.getFromUserId())));
        }
        return result;
    }

    @Override
    public MessageDTO forwardDto(Long userId, ForwardMessageRequest request) {
        Message origin = messageMapper.selectById(request.getMessageId());
        BusinessException.throwIf(origin == null, ResultCode.MESSAGE_NOT_FOUND);
        BusinessException.throwIf(origin.isRecalledNow(), ResultCode.MESSAGE_NOT_FOUND);
        // 转发者必须是原会话成员，否则任何人都能通过猜 messageId 把别人会话里的文件广播出去
        BusinessException.throwUnless(conversationSpi.isMember(origin.getConversationId(), userId),
                ResultCode.MESSAGE_FORWARD_FORBIDDEN);
        // 闪照不可转发：原图可能已销毁，转发只会收到指向空气的消息；
        // 即使未销毁，转发也会绕开「首次查看即销毁」的一次性语义
        BusinessException.throwIf(origin.getExtra() != null
                        && Boolean.TRUE.equals(origin.getExtra().getFlash()),
                ResultCode.BAD_REQUEST, "闪照不支持转发");
        // 转账/红包不可转发：转发等于把「谁能领这个红包」扩大到原会话之外的人，
        // 而资金是按原会话结算的，转出去的那条气泡指向的是别人已经动过的钱
        BusinessException.throwIf(MsgType.of(origin.getMsgType()).isMoneyBearing(),
                ResultCode.MONEY_MESSAGE_FORBIDDEN);

        String clientMsgId = TextUtil.isNotBlank(request.getClientMsgId())
                ? request.getClientMsgId().trim()
                : "fwd-" + UUID.randomUUID();

        MessageSendCmd cmd = MessageSendCmd.builder()
                .clientMsgId(clientMsgId)
                .conversationId(request.getConversationId())
                .fromUserId(userId)
                .toUserId(request.getToUserId())
                .toGroupId(request.getToGroupId())
                .msgType(origin.getMsgType())
                .content(origin.getContent())
                .extra(origin.getExtra())
                // 转发不携带引用，收到的消息就是一条普通的新消息
                .quoteMsgId(null)
                .forward(Boolean.TRUE)
                .build();
        return send(cmd);
    }

    @Override
    public MessageVO forward(Long userId, ForwardMessageRequest request) {
        return MessageConvert.toVO(forwardDto(userId, request), userId);
    }

    /* ==================== 公共辅助 ==================== */

    private MessageContentHandler handlerOf(MsgType type) {
        MessageContentHandler handler = handlerRegistry.get(type);
        // 缺处理器说明新增了消息类型却忘了实现规范化逻辑，宁可报错也不能让未校验的内容落库
        BusinessException.throwIf(handler == null, ResultCode.MESSAGE_TYPE_UNSUPPORTED);
        return handler;
    }

    private GroupSpi requireGroupSpi() {
        GroupSpi groupSpi = groupSpiProvider.getIfAvailable();
        if (groupSpi == null) {
            log.error("[消息] 群组模块未装配，无法处理群聊消息");
            throw new BusinessException(ResultCode.SYSTEM_ERROR);
        }
        return groupSpi;
    }

    /**
     * 撤回文案需要的发送者昵称，查不到时返回 {@code null}，
     * {@link MessageConvert#recallSummary} 会用「对方」兜底。
     */
    private String nicknameOf(Long userId) {
        if (userId == null || ImConstants.SYSTEM_USER_ID.equals(userId)) {
            return null;
        }
        UserBriefDTO sender = userQuerySpi.getById(userId);
        if (sender == null) {
            return null;
        }
        return TextUtil.isNotBlank(sender.getNickname()) ? sender.getNickname() : sender.getUsername();
    }

    private int normalizePageSize(int size) {
        if (size <= 0) {
            return imProperties.getMessage().getHistoryPageSize();
        }
        return (int) Math.min(size, ImConstants.MAX_PAGE_SIZE);
    }

    /**
     * 事务提交后执行副作用，没有活动事务时立即执行。
     *
     * <p>副作用只涉及推送这类「失败了也能靠离线拉取补回来」的动作，
     * 因此异常一律吞掉并记日志，绝不能让推送失败把已经落库的消息回滚掉。
     */
    private void afterCommit(Runnable action) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    runQuietly(action);
                }
            });
            return;
        }
        runQuietly(action);
    }

    /**
     * 这一类消息算不算「你们说过话」。
     *
     * <p>只看类型，<b>不看 {@code internal}</b>：转账与红包也是 internal（金额只能由服务端产生），
     * 但它们确实是这两个人之间发生的一次来往；真正该排除的是系统通知与机器人消息——
     * 那两样的发送方根本不是这段关系里的人，把它们算进去等于让每条平台公告都给火花续一天。
     */
    private static boolean countsAsIntimacy(MsgType type) {
        return type != MsgType.SYSTEM && type != MsgType.ROBOT;
    }

    /**
     * 递一次单聊事实给 im-friend 累计亲密度。
     *
     * <p>加多少分、火花怎么算全在那一侧，本方法只负责「不该算的情形不算」：
     * 模块未装配、对端取不到、自己发给自己（文件传输助手一类的单人会话）都直接跳过。
     */
    private void accumulateIntimacy(Long fromUserId, Long toUserId) {
        IntimacySpi intimacySpi = intimacySpiProvider.getIfAvailable();
        if (intimacySpi == null || fromUserId == null || toUserId == null || fromUserId.equals(toUserId)) {
            return;
        }
        intimacySpi.onChatMessage(fromUserId, toUserId);
    }

    private void runQuietly(Runnable action) {
        try {
            action.run();
        } catch (Exception e) {
            log.warn("[消息推送] 推送失败: {}", e.getMessage());
        }
    }

    /**
     * 一条消息对当前查看者的回执统计，只有「我发出的消息」才会被计算。
     */
    private record Receipt(int delivered, int read) {

        private static final Receipt EMPTY = new Receipt(0, 0);
    }
}
