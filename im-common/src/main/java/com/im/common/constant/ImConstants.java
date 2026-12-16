package com.im.common.constant;

import java.util.List;
import java.util.Set;

/**
 * 全局通用常量。
 */
public final class ImConstants {

    private ImConstants() {
    }

    /** 接口统一前缀 */
    public static final String API_PREFIX = "/api";

    /** WebSocket 端点 */
    public static final String WS_ENDPOINT = "/ws";

    /** 远程控制端点：被控端 Agent（sa-token 登录 token 握手）与控制端（一次性 ticket 握手） */
    public static final String WS_REMOTE_AGENT_ENDPOINT = "/ws/remote/agent";
    public static final String WS_REMOTE_CONTROL_ENDPOINT = "/ws/remote/control";

    /**
     * 直播弹幕端点：观众与主播都连这一条，握手参数为 roomId + satoken。
     *
     * <p>刻意不复用聊天通道 {@link #WS_ENDPOINT}：弹幕是高频、可丢弃、不落库的
     * 临时消息，而聊天通道每条消息都要落库、发号、推离线；两者混在一个端点上，
     * 百人房间的弹幕会把聊天推送的处理线程占满。同理也不走群消息：
     * 走群消息就意味着每个观众都要成为群成员、直播间会出现在所有人的会话列表里。
     */
    public static final String WS_LIVE_ENDPOINT = "/ws/live";

    /** Sa-Token 登录体系标识 */
    public static final String LOGIN_TYPE = "login";

    /** 请求头中的链路追踪 ID */
    public static final String HEADER_TRACE_ID = "X-Trace-Id";

    /** MDC 中当前登录用户的键名 */
    public static final String MDC_USER_ID = "userId";

    /** 默认页码 */
    public static final long DEFAULT_PAGE_CURRENT = 1L;

    /** 默认每页条数 */
    public static final long DEFAULT_PAGE_SIZE = 20L;

    /** 每页最大条数，防止恶意大分页 */
    public static final long MAX_PAGE_SIZE = 100L;

    /** 文本消息最大长度 */
    public static final int MAX_TEXT_LENGTH = 5000;

    /** 消息撤回时限（秒） */
    public static final int RECALL_LIMIT_SECONDS = 120;

    /** 导出聊天记录：单会话一次导出的累积上限，防止超大会话把内存打爆（超出部分需分批/按时间范围导出） */
    public static final int MAX_EXPORT_MESSAGES = 20000;

    /** 导出聊天记录：游标翻页每批条数（服务端内部批量取数，不受 API {@link #MAX_PAGE_SIZE} 限制） */
    public static final int EXPORT_BATCH_SIZE = 500;

    /** 默认群最大人数 */
    public static final int DEFAULT_GROUP_MAX_MEMBER = 200;

    /** 系统通知消息的发送者 ID（虚拟系统账号） */
    public static final Long SYSTEM_USER_ID = 0L;

    /**
     * 系统保留账号：客服与文件传输助手。
     *
     * <p>与 {@link #SYSTEM_USER_ID}（0，纯虚拟发送者、库里无对应行）不同，这两个是 {@code im_user}
     * 里真实存在的固定 ID 行：可被加为好友、可收发单聊消息、可下发客服通知。用 1、2 这样的小固定 ID
     * 而不用雪花，是因为运行期用户 ID 是 ~10^18 量级，小整数段永远不会被真实账号占用。
     *
     * <p>它们的 {@code password} 写入 {@code User.NO_PASSWORD} 哨兵，无法用密码登录，只作为消息对端存在。
     */
    public static final Long SERVICE_USER_ID = 1L;
    public static final Long FILE_HELPER_USER_ID = 2L;
    /** 全部系统保留账号 ID：注册钩子自动加好友、搜索排除、注销/禁用护栏都以此为准 */
    public static final Set<Long> SYSTEM_CONTACT_IDS = Set.of(SERVICE_USER_ID, FILE_HELPER_USER_ID);

    /** 内置角色编码 */
    public static final String ROLE_ADMIN = "admin";
    public static final String ROLE_USER = "user";
    /** 审核员：只看板 + 举报处置，不给改用户也不给配角色（后台二期的最小权限示范角色） */
    public static final String ROLE_MODERATOR = "moderator";
    /** 运营：看板 + 用户管理 + 角色分配，但不碰举报处置 */
    public static final String ROLE_OPERATOR = "operator";

    /** 权限点 */
    public static final String PERM_USER_UPDATE = "user:profile:update";
    public static final String PERM_FRIEND_APPLY = "friend:apply";
    public static final String PERM_MESSAGE_SEND = "message:send";
    public static final String PERM_MESSAGE_RECALL_ANY = "message:recall:any";
    public static final String PERM_GROUP_CREATE = "group:create";
    public static final String PERM_FILE_UPLOAD = "file:upload";
    public static final String PERM_SYSTEM_MANAGE = "system:manage";
    /**
     * 后台细粒度权限点（二期）。
     *
     * <p>{@code system:manage} 仍作「全量伞权限」保留：向后兼容——老后台只认这一个串。
     * 二期把四个后台控制器从 {@code @SaCheckPermission(system:manage)} 改细到下面四个点，
     * 于是「审核员只能处置举报、运营只能管人」这类最小权限成为可能。
     * 代价是 admin 角色必须**同时被补齐这四个点**（见 {@code sql/im_data.sql} 种子），
     * 否则改了控制器的权限点、原有的全权管理员反而会被新权限点拦下。
     */
    public static final String PERM_SYSTEM_DASHBOARD = "system:dashboard";
    public static final String PERM_SYSTEM_USER_MANAGE = "system:user:manage";
    public static final String PERM_SYSTEM_REPORT_HANDLE = "system:report:handle";
    public static final String PERM_SYSTEM_ROLE_MANAGE = "system:role:manage";
    /**
     * 后台权限点（三期）：视频管理 / 直播管理 / 监控告警 / 日志管理。
     *
     * <p>与二期同一规矩：每个后台控制器只认自己的精确串，伞权限 {@code system:manage}
     * 不参与判定；admin 角色必须同步补齐这四个点（见 {@code sql/migration_admin_phase3.sql}），
     * 否则新控制器上线即把老管理员拦在门外。
     *
     * <p>{@code system:log} 单独设点而不并进 {@code system:monitor}：日志文件里可能含
     * 手机号、审核命中等敏感内容，能看指标的人不必能看日志原文。
     */
    public static final String PERM_SYSTEM_VIDEO_MANAGE = "system:video:manage";
    public static final String PERM_SYSTEM_LIVE_MANAGE = "system:live:manage";
    /**
     * 后台权限点：文章管理（Markdown 文章的检索、新建/编辑、审核通过/驳回、上下架与删除）。
     *
     * <p>与视频/直播各设一点同一口径：这一屏挂着「代写发布」与「审核放行」两种能对外可见的写动作，
     * 危险度与治理动作不同档，单独设点才能让「能下架视频」的人不必然「能发文章」。
     *
     * <p>同一规矩：伞权限 {@code system:manage} 不参与判定，admin 角色必须补上这一点
     * （见 {@code sql/im_data.sql} 种子），否则新控制器上线即把老管理员拦在门外。
     */
    public static final String PERM_SYSTEM_ARTICLE_MANAGE = "system:article:manage";
    public static final String PERM_SYSTEM_MONITOR = "system:monitor";
    public static final String PERM_SYSTEM_LOG = "system:log";
    /**
     * 后台权限点（四期）：系统配置。
     *
     * <p>来历是一个安全洞：全局敏感词开关原先挂在用户侧 {@code PUT /api/message/sensitive-filter}，
     * 类上只有 {@code @SaCheckLogin}，而全局拦截器（{@code SaTokenConfigure}）只做
     * {@code StpUtil.checkLogin()}、权限判定完全靠注解——于是任何一个登录用户一句 curl
     * 就能把<b>全服</b>的文本遮罩关掉，且立即生效不需重启。它从来就不是个人设置，
     * 现在它是后台的 {@code /api/admin/config/**}，聊天端「设置 › 高级设置」里的那一行已摘除。
     *
     * <p>与二三期同一规矩：伞权限 {@code system:manage} 不参与判定，admin 角色必须补上
     * 这一点（见 {@code sql/migration_admin_config.sql}），否则新控制器上线即把老管理员拦在门外。
     */
    public static final String PERM_SYSTEM_CONFIG = "system:config";
    /**
     * 后台权限点（四期第二批）：远程控制审计。
     *
     * <p>单独设点而不给已有的 {@code system:live:manage} 或看板顺带管走，理由和
     * {@code system:log} 是同一条：这一屏读的是 {@code im_remote_audit_log.detail}，
     * 里面是别人机器上的<b>文件路径与命令行原文</b>，属于最敏感的一类后台数据。
     *
     * <p>同一规矩：伞权限 {@code system:manage} 不参与判定，admin 角色必须补上这一点
     * （见 {@code sql/migration_admin_remote.sql}），否则新控制器上线即把老管理员拦在门外。
     */
    public static final String PERM_SYSTEM_REMOTE = "system:remote";
    /**
     * 后台权限点（四期第四批）：全服公告。
     *
     * <p>不并进已有的 {@code system:config}：那一点管的是「改一个全服旋钮」，改错了可以立刻
     * 改回来；而发公告是<b>对着所有在线连接喊话</b>，弹出去的通知收不回来（撤回只影响之后的
     * 拉取，已经显示在别人屏幕上的那一条动不了）。两者的可撤销性不是一个量级，
     * 所以分成两个点，让「能调开关」与「能发公告」可以是两个人。
     *
     * <p>同一规矩：伞权限 {@code system:manage} 不参与判定，admin 角色必须补上这一点
     * （见 {@code sql/migration_admin_system_config.sql}），否则新控制器上线即把老管理员拦在门外。
     */
    public static final String PERM_SYSTEM_ANNOUNCEMENT = "system:announcement";
    /**
     * 后台权限点（四期第五批）：钱包与礼物。
     *
     * <p>这一点是<b>本批唯一带钱的写权限</b>：{@code /api/admin/wallet/{userId}/adjust} 能给别人
     * 加积分，也能扣。不设点而借 {@code system:user:manage} 的理由不成立——管一个人
     * 的「能不能登录」和管他的「余额是多少」是两种风险：前者错了可以恢复，后者错了
     * 是凭空造出货币，而充值上限那条配置项（{@code im.wallet.recharge-max}）本来只约束用户自助充值，
     * 后台这条路绕过它，所以必须单独设点、单独审计。
     *
     * <p>礼物目录的上下架也归这一点：下架只是让礼簿里看不见，<b>不停止已下单笔送礼的历史对账</b>
     * （{@code im_gift_record} 冗余了礼物名与成交单价），所以它的危险度和改价不是一个量级。
     *
     * <p>同一规矩：伞权限 {@code system:manage} 不参与判定，admin 角色必须补上这一点
     * （见 {@code sql/migration_admin_wallet_interview_group_message.sql}），否则新控制器上线即把老管理员拦在门外。
     */
    public static final String PERM_SYSTEM_WALLET = "system:wallet";
    /**
     * 后台权限点（四期第五批）：AI 面试记录。
     *
     * <p>单独设点而不并进 {@code system:user:manage}：这一屏读的是 {@code im_interview_message.content}，
     * 那是<b>候选人的作答原文</b>，还可能被第三方招聘方看到；一个能禁号的人不必能看到应聘者的答案。
     * 切屏与粘贴计数同理——它们是「这个人考试时作弊了几次」的指控，指控要有出处。
     *
     * <p>同一规矩：伞权限不参与判定，admin 角色必须补上这一点（同那份 migration）。
     */
    public static final String PERM_SYSTEM_INTERVIEW = "system:interview";
    /**
     * 后台权限点（四期第五批）：群组管理。
     *
     * <p>本点下挂着两个不可逆或半可逆的动作：<b>强制解散</b>（群与成员关系立即失效，历史消息
     * 留在会话里但再也进不去）与全员禁言（可逆）。解散不借 {@code system:user:manage}：
     * 禁一个人的号与关掉一个百人群是两个影响面，后者会把没被举报的人一起挡在门外。
     *
     * <p>同一规矩：伞权限不参与判定，admin 角色必须补上这一点（同那份 migration）。
     */
    public static final String PERM_SYSTEM_GROUP_MANAGE = "system:group:manage";
    /**
     * 后台权限点（四期第五批）：消息管理。
     *
     * <p>整个后台最敏感的一点：这一屏能按关键词模糊搜 {@code im_message.content}，
     * 也就是<b>读任意一个会话的聊天正文</b>。它和 {@code system:log} 同一级对待——
     * 拿到它就等于拿到全站对话内容，所以即便已经给了某人 {@code system:group:manage}
     * 或 {@code system:report:handle}，也仍要单独授这一点才看得到这一屏。
     *
     * <p>与用户侧的 {@code message:recall:any}（能在撤回时限内撤别人的消息）不是一回事：
     * 后者是聊天端的功能权限，本点是后台的读 + 强制撤回，两套点各管各的门。
     *
     * <p>同一规矩：伞权限不参与判定，admin 角色必须补上这一点（同那份 migration）。
     */
    public static final String PERM_SYSTEM_MESSAGE_MANAGE = "system:message:manage";
    /**
     * 后台权限点（四期第六批）：AI 用量管控。
     *
     * <p>这一点下挂着本批唯一的写动作——<b>封禁/解封某人的 AI 功能</b>，以及读
     * 全员的模型调用台账（谁在烧钱、烧了多少）。不并进 {@code system:interview}：
     * 那一屏是只读的面试档案，本屏能停掉一个付费能力的入口，两种风险不同档。
     *
     * <p>同一规矩：伞权限不参与判定，admin 角色必须补上这一点
     * （见 {@code sql/migration_ai_guard.sql}），否则新控制器上线即把老管理员拦在门外。
     */
    public static final String PERM_SYSTEM_AI_GUARD = "system:ai:guard";
    /**
     * 后台权限点（合规批）：协议与同意留痕。
     *
     * <p>这一点下挂着两个性质不同的动作：<b>发布新版本的隐私政策 / 用户协议 / 服务条款</b>，
     * 以及<b>查某个用户在某一刻同意的是哪一版</b>。前者是对全服生效的对外承诺（发布即生效、
     * 不能像公告那样「弹出去收回来」，旧版本只是归档、文本仍永久可查），后者是举证材料——
     * 监管问「他同意过哪一版」时，只有这一屏能给出口径一致的答复。
     *
     * <p>不并进 {@code system:config}：那一点管的是可立刻改回的内部旋钮，本点改的是
     * 对用户的合同文本，可撤销性与影响面都不是一个量级；也不给 {@code system:announcement}，
     * 公告是「喊话」，协议是「立约」。
     *
     * <p>同一规矩：伞权限 {@code system:manage} 不参与判定，admin 角色必须补上这一点
     * （见 {@code sql/migration_agreement.sql}），否则新控制器上线即把老管理员拦在门外。
     * 补完之后<b>必须清一次 {@code im:auth:perm:*}</b>（权限缓存 TTL 30 分钟且登录不刷新）。
     */
    public static final String PERM_SYSTEM_AGREEMENT_MANAGE = "system:agreement:manage";

    /**
     * 后台权限点：客户端版本管理（安装包的上传 / 启用 / 停用 / 删除）。
     *
     * <p>不并进 {@code system:config} 的单独理由：这一屏启用的是<b>官网下载页面向全体匿名访客
     * 递出去的安装包</b>——传错一个包等于向公网分发可执行字节，影响面与发协议同级；
     * 而 config 改的是可以当场改回的内部旋钮。把「换公网安装包」与「调内部旋钮」
     * 发给同一张卡，等于把前者的入口递给任何一个能调参的人。
     *
     * <p>同一规矩：伞权限 {@code system:manage} 不参与判定，admin 角色必须补上这一点
     * （见 {@code sql/migration_client_release.sql}），否则新控制器上线即把老管理员拦在门外。
     * 补完之后<b>必须清一次 {@code im:auth:perm:*}</b>（权限缓存 TTL 30 分钟且登录不刷新）。
     */
    public static final String PERM_SYSTEM_RELEASE = "system:release";

    /**
     * 后台权限点：意见反馈管理（用户反馈的检索 / 查看 / 回复 / 删除）。
     *
     * <p>不并进 {@code system:report:handle} 的理由：举报工单是「处置违规」（带封禁、
     * 强制撤回等危险动作），反馈是「客服台账」（只有回复与删除），风险量级不同，
     * 应当可以授权给不同的人（客服岗只看反馈、不碰举报）。
     *
     * <p>用户提交端点 {@code POST /api/feedback} 不设权限点：登录即可提（全局拦截已盖住），
     * 靠按用户的 {@code @RateLimit} 防刷——给提交设门槛等于把最愿意说话的那批用户拦在外面。
     *
     * <p>同一规矩：伞权限 {@code system:manage} 不参与判定，admin 角色必须补上这一点
     * （见 {@code sql/migration_feedback.sql}），否则新控制器上线即把老管理员拦在门外。
     * 补完之后<b>必须清一次 {@code im:auth:perm:*}</b>（权限缓存 TTL 30 分钟且登录不刷新）。
     */
    public static final String PERM_SYSTEM_FEEDBACK = "system:feedback";

    /**
     * 后台权限点（台账 1.0.5）：SQL 版本管理。
     *
     * <p>全后台最高危的一点：拿到它就能应用/回滚 {@code sql/versions} 下的脚本，等于直接改库结构。
     * 所以种子只授 admin 角色，moderator/operator 一律不给；页面上的回滚按 LIFO 只允许最近一个
     * 已应用版本，且执行人昵称逐条落进 {@code im_schema_migration_log} 流水便于事后对账。
     *
     * <p>同一规矩：伞权限 {@code system:manage} 不参与判定，种子在
     * {@code sql/migration_schema_version.sql}，跑完必须清 {@code im:auth:perm:*} 权限缓存。
     */
    public static final String PERM_SYSTEM_SCHEMA_MANAGE = "system:schema:manage";

    /**
     * 后台权限点（台账 1.0.6）：直播页「图片 / 音乐 / 小说」三个内容板块各一点。
     *
     * <p>为什么不并进 {@code system:video:manage}：后台是三个独立菜单页（图集 / 音频 / 长篇正文），
     * 与视频同一口径——一屏一点，能管图集的人不必然能管小说连载。接口层是一套按 type 分发
     * 的通用 Controller（{@code /api/admin/work/{type}/**}），但每个请求首行仍按 type 映射到
     * 这三个串之一做精确校验，所以「一套代码」没有换来「一个权限点管三屏」。
     *
     * <p>同一规矩：伞权限 {@code system:manage} 不参与判定；种子在 {@code sql/versions/V1.0.6__live_image_music_novel.sql}
     * （全新库走 {@code sql/im_data.sql}），绑定 admin 角色的 6029~6031，跑完必须清
     * {@code im:auth:perm:*} 与 {@code im:auth:role:*}（只 DEL、禁 FLUSHDB），否则三个新页对 admin 也是 1003。
     */
    public static final String PERM_SYSTEM_IMAGE_MANAGE = "system:image:manage";
    public static final String PERM_SYSTEM_MUSIC_MANAGE = "system:music:manage";
    public static final String PERM_SYSTEM_NOVEL_MANAGE = "system:novel:manage";

    /**
     * 后台权限点（台账 1.0.7）：交友这批功能的三个维护屏各一点。
     *
     * <p>为什么是三点而不是并入已有的 {@code system:user:manage} / {@code system:moment:manage}
     * 之类：后台是三个独立菜单页——交友资料与照片审核、动态与评论、标签与破冰字典。
     * 照片驳回与资料降权是「看得到一个人」，动态删除是不可逆的高危动作，标签字典只影响文案，
     * 三者的风险等级与值班人完全不同，并成一点就等于让内容审核员也能删用户的动态。
     *
     * <p>标签点（{@code system:tag:manage}）同时盖住 {@code im_tag} 与 {@code im_icebreaker} 两张表：
     * 它们在前台本来就是同一屏（破冰文案里有一档要绑标签），拆成两个权限点只会让运营申请两次。
     *
     * <p>同一规矩：伞权限 {@code system:manage} 不参与判定（Sa-Token 是字符串精确匹配，
     * {@code system:manage} 通配不到 {@code system:dating:manage}）；种子在
     * {@code sql/versions/V1.0.7__dating_core.sql} 第 15 段（全新库走 {@code sql/im_data.sql}），
     * 权限 ID 132~134、绑定 admin 角色的 6032~6034。<b>跑完必须清 {@code im:auth:perm:*}
     * 与 {@code im:auth:role:*}</b>（只 DEL、禁 FLUSHDB），否则三个新页对 admin 也是 1003，
     * 而 1003 的页面表现与「脚本没跑」一模一样，极易误判。
     */
    public static final String PERM_SYSTEM_DATING_MANAGE = "system:dating:manage";
    public static final String PERM_SYSTEM_MOMENT_MANAGE = "system:moment:manage";
    public static final String PERM_SYSTEM_TAG_MANAGE = "system:tag:manage";

    /**
     * 后台操作审计（V1.0.12，权限点 135）：审计日志的检索、详情与哈希链验真。
     *
     * <p>单点即可：审计页只有读端点（page / detail / verify），不存在需要再拆的写动作——
     * 审计表本身无任何更新/删除入口，「谁能删审计」这个题被设计消灭了。
     * 也不并入伞权限 {@code system:manage}：Sa-Token 字符串精确匹配，伞权限通配不到本点；
     * 且审计是对管理员本人的追责面，默认只绑 admin 角色（绑定 6035），moderator/operator 想看得单独配。
     *
     * <p>种子在 {@code sql/versions/V1.0.12__admin_operation_audit.sql}（全新库走 {@code sql/im_data.sql}），
     * <b>跑完必须点名 DEL {@code im:auth:perm:*} 与 {@code im:auth:role:*}</b>（禁 FLUSHDB），
     * 否则菜单最长 30 分钟不显示，页面表现与「脚本没跑」一模一样。
     */
    public static final String PERM_SYSTEM_AUDIT = "system:audit";

    /**
     * 后台评论管理（V1.0.22，权限点 136）：全板块作品评论（{@code im_work_comment}）的检索、
     * 屏蔽/取消屏蔽与删除。
     *
     * <p>单点即可：评论跨 video/image/music/article/novel/novel_book 六板块同表同屏，是一件事的
     * 六个过滤维度，拆六点只会让运营申请六次。不并入 {@code system:work:manage} 那三个板块点：
     * 那三管的是「作品上下架」，这一管的是「挂在作品下的UGC」，风险面与值班人不同。
     *
     * <p>同一规矩：伞权限 {@code system:manage} 通配不到本点（Sa-Token 字符串精确匹配）；种子在
     * {@code sql/versions/V1.0.22__admin_work_comment.sql}（全新库走 {@code sql/im_data.sql}），
     * 绑定 admin 角色的 6036。<b>跑完必须点名 DEL {@code im:auth:perm:*} 与 {@code im:auth:role:*}</b>
     * （只 DEL、禁 FLUSHDB），否则新页对 admin 也是 1003，页面表现与「脚本没跑」一模一样。
     */
    public static final String PERM_SYSTEM_COMMENT_MANAGE = "system:comment:manage";

    /**
     * 三级缓存 key 前缀：拼业务主键，如 {@code user:brief:123}。
     *
     * <p>读方（UserQuerySpiImpl / GroupSpiImpl）与失效方（UserServiceImpl /
     * GroupServiceImpl）分布在不同类里，key 格式必须收口在这里引用，
     * 任何一处手打错前缀都会表现为「改了资料但缓存永远不失效」。
     */
    public static final String CACHE_USER_BRIEF_PREFIX = "user:brief:";
    public static final String CACHE_GROUP_BRIEF_PREFIX = "group:brief:";

    /**
     * 钱包账本流水类型：写进 {@code im_wallet_transaction.type}。
     *
     * <p>充值/送礼/签到/后台调整四类，扣款侧与入账侧分布在不同模块（im-live 送礼、im-user 充值签到），
     * 类型串必须收口在这里统一引用——任何一处手打错，账本里就会出现一条归类错乱的流水。
     *
     * <p>{@code transfer}/{@code packet}/{@code refund} 是用户之间转移积分的三个面：
     * 转账与发红包各产生一条负额行（付款人），收款/领取产生正额行；{@code refund} 只用于
     * 过期红包把没人领的余额退给发送人。注意后三类的 {@code ref_id} 语义不是房间/送礼记录 ID：
     * {@code transfer} 存「对方用户 ID」，{@code packet}/{@code refund} 存「红包 ID」——
     * 后者是「过期退款可从账本倒推」的依据（同一个 packetId 下的行求和即为未退余额）。
     */
    public static final String WALLET_TX_RECHARGE = "recharge";
    public static final String WALLET_TX_GIFT = "gift";
    public static final String WALLET_TX_CHECKIN = "checkin";
    public static final String WALLET_TX_ADJUST = "adjust";
    public static final String WALLET_TX_TRANSFER = "transfer";
    public static final String WALLET_TX_PACKET = "packet";
    public static final String WALLET_TX_PACKET_REFUND = "refund";
    /**
     * 付费直播入场费：{@code live_pay}。只产生一条负额行（扣观众），ref_id 存 roomId。
     * 与 {@code gift} 同口径——模拟积分、<b>不</b>给主播入账、不可提现，仅作为「为看这场而花出去的积分」
     * 记在观众自己的流水里。新增一个类型串无需改表（type 是自由 varchar）。
     */
    public static final String WALLET_TX_LIVE_PAY = "live_pay";

    /**
     * 面试 AI 纯积分制（V1.0.14）的三个扣费类型：一次文字 {@code ai_text}、
     * 一次语音通话结算 {@code ai_voice}、一次视频通话结算 {@code ai_video}。均为负额行（扣用户），
     * ref_id 不填（无单一业务实体）。新取值只靠 varchar(16) 容纳，不改表。
     */
    public static final String WALLET_TX_AI_TEXT = "ai_text";
    public static final String WALLET_TX_AI_VOICE = "ai_voice";
    public static final String WALLET_TX_AI_VIDEO = "ai_video";

    /**
     * 敏感字段名关键词：字段名转小写后包含任一关键词，其值就不允许明文进日志。
     *
     * <p>用子串匹配而不是精确匹配，是为了覆盖 oldPassword / newPassword / accessToken
     * 这类变体，新增字段时也不用记得来改这里。
     *
     * <p>放在这里而不是留在某个切面里：目前有两处要打码——{@code WebLogAspect} 打的是
     * 请求/响应体的字段名，{@code SlowSqlInterceptor} 打的是 SQL 的占位符属性名，
     * 两边都得认得同一批凭证。各留一份迟早会漂移，而漂移的后果是密码明文落进日志文件。
     */
    public static final List<String> SENSITIVE_KEY_WORDS = List.of(
            "password", "passwd", "token", "secret", "captcha", "smscode",
            "verifycode", "credential", "ticket", "debugcode");
}
