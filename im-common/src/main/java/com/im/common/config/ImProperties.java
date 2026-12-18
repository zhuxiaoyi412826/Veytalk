package com.im.common.config;

import com.im.common.enums.DeviceType;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.util.unit.DataSize;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 项目自定义配置，统一挂载在 {@code im.*} 前缀下。
 */
@Data
@Component
@ConfigurationProperties(prefix = "im")
public class ImProperties {

    private Jwt jwt = new Jwt();
    private Security security = new Security();
    private File file = new File();
    private Message message = new Message();
    private Websocket websocket = new Websocket();
    private Cors cors = new Cors();
    private Captcha captcha = new Captcha();
    private RateLimiting rateLimit = new RateLimiting();
    private Cache cache = new Cache();
    private Log log = new Log();
    private Moderation moderation = new Moderation();
    private Call call = new Call();
    private Intelligence intelligence = new Intelligence();
    private Wallet wallet = new Wallet();
    private LinkMic linkmic = new LinkMic();
    private Meeting meeting = new Meeting();
    private AiGuard aiGuard = new AiGuard();
    private Account account = new Account();

    @Data
    public static class Jwt {
        /** 短时票据签名密钥，与 sa-token.jwt-secret-key 独立 */
        private String secret = "im-default-jwt-secret-please-change-in-production-0123456789";
        /** WebSocket 连接票据有效期（秒） */
        private long ticketTtlSeconds = 60;
        /**
         * 文件临时访问票据有效期（秒）。
         *
         * <p>不能太短：浏览器渲染 {@code <img src>} 时无法携带登录头，只能靠 URL 上的票据，
         * 票据一过期图片就全碎；也不能太长，因为 URL 一旦转手就等于把文件交了出去。
         */
        private long fileTicketTtlSeconds = 1800;
    }

    @Data
    public static class Security {
        /** 密码加密算法：argon2 | bcrypt */
        private String passwordEncoder = "argon2";
    }

    @Data
    public static class File {
        /** 存储实现：local | minio */
        private String storage = "local";
        /** 受控下载地址前缀 */
        private String accessUrlPrefix = "/api/file/download";
        /** 是否对图片返回预签名直链 */
        private boolean usePresignedUrl = false;
        /**
         * 聊天附件大小上限，默认 20MB。
         *
         * <p>用 {@link DataSize} 而不是 {@code long}：配置文件里就能写 {@code 20MB}，
         * 与 {@code spring.servlet.multipart.max-file-size} 的写法一致。
         * 两个限制必须一起调——只改这一个的话，请求会先被 multipart 的上限拦下来，
         * 抛的是 {@code MaxUploadSizeExceededException}，而不是本项对应的 {@code UPLOAD_TOO_LARGE}，
         * 报错信息与真正起作用的那道限制对不上，排查时很容易被带偏。
         */
        private DataSize maxSize = DataSize.ofMegabytes(20);
        /**
         * 头像大小上限，默认 2MB。
         *
         * <p>头像会被会话列表、好友列表、群成员列表反复拉取，
         * 没必要允许传一张原图；而普通聊天图片仍然适用 {@link #maxSize}。
         */
        private DataSize maxAvatarSize = DataSize.ofMegabytes(2);
        private Local local = new Local();
        private Minio minio = new Minio();
        private Upload upload = new Upload();
        private Transcode transcode = new Transcode();

        @Data
        public static class Local {
            /** 本地存储根目录，默认用户主目录下的 im-files */
            private String baseDir = System.getProperty("user.home") + "/im-files";
        }

        @Data
        public static class Minio {
            private String endpoint = "http://127.0.0.1:9000";
            private String accessKey = "minioadmin";
            private String secretKey = "minioadmin";
            /**
             * 桶名，必须遵循 Amazon S3 命名规范：至少 3 个字符，只能含小写字母/数字/点/连字符。
             *
             * <p>不能图短用 {@code "im"}：MinIO SDK 的 {@code validateBucketName} 对少于 3 字符的桶名
             * 直接抛 {@code IllegalArgumentException}，会让 {@code MinioFileStorage} 构造失败、应用启动中断。
             */
            private String bucket = "im-files";
        }

        /**
         * 分片上传（断点续传）相关配置。
         *
         * <p>分片先落本地临时目录，合并后再写入真正的存储实现（local 或 minio），
         * 因此无论最终存哪里，临时目录都必须可读写。分片上传刻意不复用
         * {@link File#getMaxSize()}：单个分片只有几 MB，远低于 multipart 的硬上限，
         * 而整体文件可以很大（大视频），两道限制的职责本就不同。
         */
        @Data
        public static class Upload {
            /** 分片临时目录，合并成功后即清理；过期会话由定时任务回收 */
            private String tmpDir = System.getProperty("user.home") + "/im-upload-tmp";
            /** 服务端权威分片大小，默认 5MB；init 时下发给前端，前端必须按它切片 */
            private DataSize chunkSize = DataSize.ofMegabytes(5);
            /** 单个分片请求体的上限，默认 6MB，给 chunkSize 留出表单字段等开销余量 */
            private DataSize maxChunkSize = DataSize.ofMegabytes(6);
            /** 走分片通道的整体文件大小上限，默认 2GB */
            private DataSize maxSize = DataSize.ofGigabytes(2);
            /** 上传会话（临时分片）保留时长（秒），默认 24 小时，超时由清理任务回收 */
            private long sessionTtlSeconds = 24 * 60 * 60;
            /** 单文件最多分片数，防御性上限，避免 totalChunks 被算成天文数字撑爆磁盘 */
            private int maxChunks = 100_000;
        }

        /**
         * 视频上传后的服务端转码（统一产出浏览器通用的 H.264+AAC faststart MP4）。
         *
         * <p>存在理由：手机拍摄默认 H.265/HEVC、电脑上传常见 .mkv/.avi/.wmv，这些容器或编码
         * 桌面浏览器不一能解（HEVC 普遍表现为「只有声音没画面」），而 {@code <video>} 只能播它
         * 原生支持的格式。上传后异步跑一次 ffmpeg 归一到 H.264+AAC+mp4，是最省心的根治口径
         * （与前端 Electron 端本机压缩互补：那条只在桌面客户端做，Web 端直传原片时就轮到本模块兜底）。
         *
         * <p>★ 依赖外部 {@code ffmpeg}/{@code ffprobe} 可执行文件：镜像未内置或本机未装时，
         * 探测会失败、任务直接放弃并保留原片（fail-safe），绝不报错阻断上传或启动。
         */
        @Data
        public static class Transcode {
            /** 总开关：关掉后既不触发新上传转码，也不跑存量回填（退回纯原片存储） */
            private boolean enabled = true;
            /** ffmpeg 可执行文件路径；留空则用系统 PATH 上的 ffmpeg */
            private String ffmpegPath = "";
            /** ffprobe 可执行文件路径；留空则用系统 PATH 上的 ffprobe */
            private String ffprobePath = "";
            /**
             * 并发转码线程数，默认 1。libx264 软编是 CPU 密集操作，一台机器同时开多路会把 CPU 打满
             * 进而拖慢接口响应，故保守取 1；只有明确知道服务器 CPU 富余才上调。
             */
            private int concurrency = 1;
            /** 单个 ffmpeg / ffprobe 进程的最长耗时（秒），超时强制杀进程并放弃转码、保留原片 */
            private long timeoutSeconds = 900;
            /** 输出最高分辨率（高度），超出按比例缩小；0 表示保持原始尺寸不缩放 */
            private int maxHeight = 1080;
            /** x264 质量因子（越小越清晰、体积越大），默认 23 是 ffmpeg 推荐折中 */
            private int crf = 23;
            /** x264 preset（越慢压缩率越高），默认 veryfast 兼顾服务器 CPU 与产出速度 */
            private String preset = "veryfast";
            /** 转码成功后是否保留原始对象：true 只换元数据指向、原片留作孤儿（安全）；false 尝试删除原对象 */
            private boolean keepOriginal = true;
            /** 转码临时目录（下载原片与写产物都用它），任务结束即清理 */
            private String tmpDir = System.getProperty("user.home") + "/im-transcode-tmp";
            /**
             * 启动时是否回填存量：把 {@code im_file} 里已存在的 video/moment_video 逐条重新探测、
             * 需要时补转（用来一次性修好上线前已经传坏的 HEVC 存量）。幂等：已是 H.264+mp4 的直接跳过。
             *
             * <p>★ 默认 {@code false}：回填会对每一条存量做一次「下载 + ffprobe 探测」（即使最终跳过重编码），
             * 库大时每轮重启都扫一遍不划算。正确用法是修存量那一次启动临时置 {@code true}（见 {@code IM_TRANSCODE_BACKFILL_ON_START}），
             * 修完回到 {@code false}；新上传的视频不受本项影响，始终会转。
             */
            private boolean backfillOnStart = false;
        }
    }

    @Data
    public static class Message {
        /** 撤回时限（秒），默认 2 分钟（120 秒）；编辑时限与撤回同源，复用本值 */
        private int recallLimitSeconds = 120;
        /** 历史消息默认每页条数 */
        private int historyPageSize = 20;
        /** 文本消息最大长度 */
        private int maxTextLength = 5000;
        /**
         * 敏感词过滤开关：命中后遮成 * 再落库投递（非拒发）。
         * 只在词库装载成功时生效，关掉可减少一条纯文本消息的扫描开销。
         */
        private boolean sensitiveFilterEnabled = true;
        /** 消息保留天数，超期由定时任务物理清理；0 表示永不清理（默认） */
        private int retentionDays = 0;
    }

    @Data
    public static class Websocket {
        /**
         * 建议客户端心跳间隔（秒），握手成功后随欢迎帧下发给前端。
         *
         * <p>这个值不驱动服务端任何行为，只是告诉客户端「你多久该发一次 ping」，
         * 前端不必自己硬编码，改这里就能统一调整全网的心跳频率。
         */
        private int heartbeatIntervalSeconds = 30;
        /** 心跳超时（秒），超过则服务端主动断开。必须是心跳间隔的 2~3 倍，留足网络抖动余量 */
        private int heartbeatTimeoutSeconds = 90;
        /** 空闲检查任务执行间隔（毫秒） */
        private long idleCheckIntervalMs = 30000;
        /**
         * 单条文本帧的字节上限，默认 64KB。
         *
         * <p>Tomcat 的默认值是 8KB，而 {@code im.message.max-text-length} 允许 5000 个字符，
         * 中文在 UTF-8 下每字 3 字节，一条长消息就有 15KB——不抬这个限制，
         * 长文本会直接被容器以 {@code TOO_BIG} 关闭连接，且服务端日志里看不到任何业务异常。
         */
        private int maxTextMessageBytes = 64 * 1024;
        /**
         * 单条报文的最长发送耗时（毫秒），交给 {@code ConcurrentWebSocketSessionDecorator}。
         *
         * <p>慢客户端（弱网、页面被挂起）会让 {@code sendMessage} 长时间阻塞，
         * 而推送发生在业务线程上，一个卡住的连接足以拖慢整个群发的循环。
         * 超过这个时间装饰器会直接判定该会话不可靠并关闭它，而不是让整个线程陪着等。
         */
        private int sendTimeLimitMs = 10_000;
        /**
         * 单个会话允许积压的发送缓冲区字节数，超过即关闭会话。
         *
         * <p>与 {@link #sendTimeLimitMs} 是一对互补的护栏：前者管「单次发送太慢」，
         * 这个管「一直发不出去越积越多」。不设上限的话，一个僵尸连接能吃掉等量堆内存。
         */
        private int sendBufferSizeBytes = 512 * 1024;
    }

    @Data
    public static class Cors {
        /**
         * 允许的前端来源，按 origin pattern 匹配（见 {@code CorsConfig}）。
         *
         * <p>后两条是局域网真机联调用的：手机用电脑的局域网 IP 打开页面时，Origin 会变成
         * {@code http://192.168.x.x:5173} 这类地址。vite 代理的 {@code changeOrigin} 只改
         * Host 头不改 Origin 头，而后端判定 CORS 请求只看有没有 Origin 头，所以照样会走到
         * 这里的白名单校验。
         *
         * <p>写成 {@code *.*.*.*} 而不是 {@code *}：四段通配只匹配 IPv4 形式的 origin，
         * 域名一律拒绝，端口也锁死；单写 {@code *} 会把任意域名的 5173 端口一并放行。
         * 部署到公网前必须换成真实域名。
         */
        private List<String> allowedOrigins = List.of(
                "http://localhost:5173", "http://127.0.0.1:5173",
                "http://localhost:4173", "http://127.0.0.1:4173",
                "http://*.*.*.*:5173", "http://*.*.*.*:4173");
    }

    @Data
    public static class Captcha {
        /** 图形验证码有效期（秒） */
        private long imageTtlSeconds = 300;
        /** 短信验证码有效期（秒） */
        private long smsTtlSeconds = 300;
        /** 同一手机号短信发送最小间隔（秒） */
        private long smsIntervalSeconds = 60;
        /** 邮箱验证码有效期（秒） */
        private long emailTtlSeconds = 300;
        /** 同一邮箱验证码发送最小间隔（秒） */
        private long emailIntervalSeconds = 60;
        /** 是否在响应中回显短信验证码，仅开发环境使用 */
        private boolean exposeSmsCode = true;
        /** 是否在响应中回显邮箱验证码，仅开发环境使用 */
        private boolean exposeEmailCode = false;
        /** 发送短信验证码前是否强制先校验图形验证码（防短信轰炸的闸门） */
        private boolean imageRequired = true;
        /** 是否在响应中回显图形验证码答案，仅开发环境联调使用 */
        private boolean exposeImageCode = false;
        /**
         * SMTP 未配置（缺 {@code MAIL_USERNAME} / {@code MAIL_PASSWORD}）时，
         * 邮件验证码是否降级为「只写日志 + 按 expose-email-code 回显」而不报 MAIL_NOT_CONFIGURED。
         *
         * <p>存在的意义：邮箱登录与邮箱找回密码都依赖真实 SMTP，开发机上没有 QQ 授权码时
         * 这两条链路根本无法联调。打开后验证码仍然正常写入 Redis 并参与校验，只是不真发信。
         * 生产环境必须为 false：否则任何人都能靠回显拿到验证码，邮箱这道身份校验直接失效。
         */
        private boolean mockMailWhenUnconfigured = false;
    }

    /**
     * 接口限流。端点级配额由 {@code @RateLimit} 注解声明，
     * 这里只配总开关、全局按 IP 兜底与 WebSocket 发消息频率。
     */
    @Data
    public static class RateLimiting {
        /** 总开关：关掉后注解配额与全局兜底全部失效，仅供排障时临时使用 */
        private boolean enabled = true;
        /**
         * 全局兜底：单 IP 在一个窗口内允许的最大请求数，覆盖所有未标注解的接口。
         *
         * <p>默认 300 次/10 秒（约 30 QPS/IP）：正常前端会话列表+历史分页+媒体拉取
         * 的峰值远低于这个值，而脚本刷接口会在几秒内撞上它。
         * 内网多人共用出口 IP 部署时需按人数上调。
         */
        private int globalCount = 300;
        private int globalSeconds = 10;
        /** WebSocket 通道单用户发消息频率：超限回 error 帧（code=1010），不断连接 */
        private int wsChatCount = 60;
        private int wsChatSeconds = 60;
        /**
         * WebSocket 通道单用户群通话信令频率：60 秒 600 帧。
         *
         * <p>为什么看着这么大：trickle-ICE 把一个连接的全部候选拆成一条一帧，
         * mesh 下每人又要建 N-1 路，一次 4 人通话的 ice 帧就能到几十上百。这个闸门防的是
         * 脚本无限刷 Redis 读，不是防正常通话；正常通话即使按峰值算也远触不到 600。
         */
        private int wsGroupCallCount = 600;
        private int wsGroupCallSeconds = 60;
        /**
         * WebSocket 通道单用户多人会议信令频率：9 人 mesh 的 trickle-ICE 帧量比群通话还高一档
         * （每人 8 路 PeerConnection），闸门比照群通话略放宽，同样只防脚本无限刷 Redis。
         */
        private int wsMeetingCount = 900;
        private int wsMeetingSeconds = 60;
    }

    /**
     * 后端三级缓存（L1 Caffeine 本地 → L2 Redis 分布式 → L3 MySQL）。
     *
     * <p>读写约定见 {@code com.im.common.cache.ThreeLevelCache}：读路径逐层回源、
     * 命中后逐层回填；写路径由业务在更新后主动 evict（失效 L1+L2）。
     * CDN 层本期不实现：静态资源缓存由部署层 Nginx 的 Cache-Control 承担。
     *
     * <p>多节点部署时 evict 只失效本节点的 L1，其他节点靠 {@link #l1TtlSeconds}
     * 的短 TTL 兜底收敛，因此 L1 的 TTL 是「脏读窗口上限」，不要调得过大。
     */
    @Data
    public static class Cache {
        /** 总开关：关掉后所有 get 直接回源，排查缓存一致性问题时可临时使用 */
        private boolean enabled = true;
        /** L1 最多缓存多少个 key（按条目数淘汰，防堆内存膨胀） */
        private long l1MaxSize = 10_000;
        /** L1 写入后过期秒数，也是多节点间脏数据的最大收敛窗口 */
        private long l1TtlSeconds = 120;
        /** L2（Redis）默认过期秒数，单个调用点可用 get 的重载覆盖 */
        private long l2TtlSeconds = 1800;
        /** 空值哨兵在 L2 的过期秒数：防缓存穿透，又不至于让新建数据长期隐身 */
        private long nullTtlSeconds = 60;
    }

    /**
     * 图片内容审核（鉴黄）策略。
     *
     * <p>推理跑在发送端浏览器里，两个模型两套运行时：色情用 nsfwjs + TensorFlow.js
     * （模型权重内置在 npm 包里，随前端构建产物离线分发）；血腥 / 暴力用独立的一份 ONNX
     * 加 onnxruntime-web（见下）。服务端只做三件事：把阈值下发给客户端、接收命中上报
     * 并落审计通道与流水表、接收被拦下图片的<b>隔离区副本</b>（见 quarantineEnabled）。
     * 之所以不在服务端跑模型：内网部署无外网出口，模型文件与推理运行时
     * 都得随包落地，而同一份 MobileNetV2 权重在前端 WebGL 上单张只要几十毫秒，
     * 没有把它搬到服务端的收益。
     *
     * <p>代价必须知道：客户端的判定它可以绕过（改前端代码或直接调上传接口），
     * 这套闸门拦的是「正常使用路径下的违规内容」，不是对抗性防御。
     * 要升级成真防线，得在服务端补一条同样的推理链路（阈值与上报口径可以原样复用）。
     */
    @Data
    public static class Moderation {
        /** 总开关：关掉后策略接口回 enabled=false，前端整个识别环节直接跳过 */
        private boolean enabled = true;
        /** 命中后是否让客户端上报审计；关掉只拦不记，审计通道不再写条目 */
        private boolean auditEnabled = true;
        /**
         * 判违规的类别与阈值：类别名 → 概率（0~1），任一类别命中即拒发。
         *
         * <p>key 与前端模型的输出同名，本服务只原样下发、不校类别名：
         * nsfwjs 输出 Drawing / Hentai / Neutral / Porn / Sexy，
         * 血腥 / 暴力那个 ONNX 模型只输出 NonViolent / Violent。
         * 匹配在 im-ui/src/utils/nsfw.js 里做（忽略大小写），
         * 没写进这个 Map 的类别一律不参与判定——默认不放 Sexy 是因为它在泳装、健身照上
         * 误报严重，把它加进来会拦掉大量正常图片。
         *
         * <p>Drawing（二次元色情插画）与 Hentai 是模型独立输出的一类，
         * 只写实照片的人可以只保留 Porn。
         *
         * <p>加一行 {@code Violent: 0.75} 就会激活血腥 / 暴力检测（推理运行时随前端构建产物
         * 发出，不必单独配），但那个模型本体约 83MB 不入库，得运维先把它投放到
         * im-ui/public/models/violence/model.onnx；没投放时前端首次加载 404 会直接停用该检测器
         * （色情检测不受影响）。投放步骤与阈值起点理由见 md/图片内容审核接入指南.md。
         */
        private Map<String, Double> thresholds = new LinkedHashMap<>(Map.of("Porn", 0.80, "Hentai", 0.80));
        /** 上报里允许携带的评分条目数，防御性上限：超出的部分直接丢弃不入库 */
        private int maxScoreEntries = 16;
        /** 上报里文件名与场景等字符串字段的最大长度 */
        private int maxTextLength = 120;
        /**
         * 隔离区开关：命中后除了拒发，再让发送端把<b>原图复制一份</b>上传到隔离区
         * （{@code im_file} 里 {@code biz_type=moderation_quarantine} 的一行），后台
         * 「审核记录」那一屏因此能直接看到图本体。
         *
         * <p>★ 这是一次隐私口径的变更，不只是一个开关：以前审计日志那句「被拦下的图片
         * 从未离开本机」是字面成立的，开着它就不成立了。关掉立刻退回旧行为（只记判定结果、
         * 不留图），已有的隔离区图片不受影响。为什么默认开着：没有图的命中记录只能证明
         * 「有过一次判定」，判不了「判得对不对」，误拦申诉与阈值回校都无从下手。
         *
         * <p>它不改变「拦」这个动作本身：拦仍在发送端当场生效，图是被拒之后才作为证据
         * 另传一次的，不会因为它多传一张本来能发出去的图。
         */
        private boolean quarantineEnabled = true;
        /**
         * 隔离区图片的字节上限（默认 10MB）：超了就直接不传副本，判定与审计照旧。
         *
         * <p>单独一道上限而不是复用 {@code im.file.max-size}：这张图永远不会出现在任何
         * 聊天界面里，只给一个人看一眼，为它传 100MB 的原片既拖慢发送路径又白占存储。
         */
        private DataSize quarantineMaxSize = DataSize.ofMegabytes(10);
    }

    /**
     * 音视频通话（一对一 WebRTC，以及人数受限的群通话 mesh）。
     *
     * <p>媒体面走浏览器 / Electron 原生 WebRTC，服务端不参与媒体转发，只下发 ICE 服务器清单与
     * 转发信令（信令复用已认证的 WebSocket 长连接，见 im-websocket 的 CallSignalingService 与
     * GroupCallSignalingService，后者只是把「一方对一方」换成「一方对房间里其他每个人」，ICE 清单直接复用）。
     *
     * <p>内网部署下 {@link #stunUrls} 留空即可：两端同处一个局域网时，ICE 的 host 候选地址直接
     * 命中，媒体流点对点走局域网，既不经过服务器也不消耗服务器出口带宽。只有需要跨 NAT / 公网
     * 互通时才配自建 STUN，对称 NAT 还得配 {@link Turn}（coturn）。群通话下这句话的分量更大：
     * 一旦两端打不通需要中继，TURN 要扛的是 {@code N(N-1)/2} 路媒体而不是 1 路。
     */
    @Data
    public static class Call {
        /** 总开关：关掉后 /api/call/config 回 enabled=false，前端通话入口整体禁用 */
        private boolean enabled = true;
        /**
         * STUN 服务器清单（形如 {@code stun:ip:3478}）；留空表示只做局域网直连，不探测公网映射地址。
         * 默认空列表是刻意的：本项目定位内网 / 离线，不能默认指向任何外部公网 STUN。
         */
        private List<String> stunUrls = List.of();
        /** TURN 中继：跨公网且对称 NAT 打不通时的兜底，默认关闭 */
        private Turn turn = new Turn();
        /** 振铃超时（秒）：被叫在此时长内未接听，服务端主动下发 timeout 并结束 */
        private int ringTimeoutSeconds = 45;
        /** 单通话最大时长（秒），防御性上限，超时由服务端下发 hangup 兜底；群通话沿用同一个上限 */
        private int maxDurationSeconds = 3600;
        /**
         * 群通话子开关，仅在 {@link #enabled} 为真时生效（总开关一关，群通话不可能单独活着）。
         * 分开而不合用一个开关的理由：1:1 通话是好友功能，群通话会拉到整个群的带宽与信令量，
         * 出问题时运维需要一个「只关多人、不关单聊」的旋钮。
         */
        private boolean groupEnabled = true;
        /**
         * 群通话同时在场人数上限（含发起人），默认 4，服务端夹到 {@code [2, 6]}。
         *
         * <p>为什么卡这么小：群通话是 <b>mesh</b>（每两人一路 RTCPeerConnection，不经服务器转发媒体），
         * N 人时每人上行 {@code N-1} 路。语音下 6 人还能打（单路上行约 40 kbps），
         * 视频则每人上行 5 路、手机和家用宽带的上行先扛不住。要更大规模得换 SFU（单独立项）。
         */
        private int groupMaxSlots = 4;
        /**
         * 通话录制产物上传的大小上限，默认 200MB。
         * 桌面端读回本地录像文件时按此裁剪，超限即拒传（{@code CALL_RECORD_TOO_LARGE}），
         * 避免一场超长通话的录像把渲染进程整块读进内存。
         */
        private DataSize recordMaxSize = DataSize.ofMegabytes(200);
        /**
         * 腾讯云 TRTC（实时音视频）配置，<b>仅微信小程序通话链路使用</b>。
         *
         * <p>Web / 桌面 / Android 仍走自建 WebRTC，与本项无关，两条链路并存、互不替代。
         * 服务端只用它给用户现签 {@code userSig}（见 {@code im-websocket} 的 {@code TLSSigAPIv2}），
         * 媒体流不经过本服务。
         */
        private Trtc trtc = new Trtc();

        @Data
        public static class Turn {
            private boolean enabled = false;
            /** TURN 服务器清单（形如 {@code turn:host:3478?transport=udp}） */
            private List<String> urls = List.of();
            /**
             * coturn REST 长效凭据密钥（realm 需与此 secret 配套）。
             * 服务端按 {@code 过期时间戳:userId} 生成 username、用本密钥做 HMAC-SHA1 生成临时 credential，
             * 与 coturn 的 {@code use-auth-secret} 一致。为空则不下发 TURN。
             */
            private String secret = "";
            /** 临时凭据有效期（秒），默认 24 小时 */
            private long ttlSeconds = 86400;
            /**
             * 静态凭据 username（与 {@link #staticCredential} 配套，两者皆非空时优先于 REST 现签）。
             *
             * <p>存在理由：dev/测试环境拿不到自建 coturn 的 static-auth-secret（部署时随机生成、
             * 只存在服务器），但生产后端签发的临时凭据本身就是 coturn 认可的 REST 凭据（有效期
             * ttl-seconds）——从生产站 F12 的 {@code /api/call/config} 响应里抄一组 turn 条目的
             * username/credential 注入本两项，dev 即可复用生产中继打通跨 NAT，无需碰服务器。
             */
            private String staticUsername = "";
            /** 静态凭据 credential（原样下发，不做任何再签名） */
            private String staticCredential = "";
        }

        /**
         * TRTC 签名参数。缺省即「未配置」（{@code sdkAppId=0}）：{@code /api/call/trtc-user-sig}
         * 照常返回空签名、小程序禁用通话入口，不抛异常。
         */
        @Data
        public static class Trtc {
            /** 腾讯云 TRTC 的 SDKAppID；0 表示未配置 */
            private long sdkAppId = 0;
            /** 密钥，只在服务端参与签名，绝不下发前端；生产经环境变量 IM_TRTC_SECRET_KEY 注入 */
            private String secretKey = "";
            /** UserSig 有效期（秒），默认 7 天，覆盖一次通话绰绰有余；不要为省一次请求而拉满 */
            private long userSigExpireSeconds = 604800;
        }
    }

    /**
     * 日志落地配置。
     *
     * <p>注意读取路径不经过这个类：logback 初始化早于 Spring 容器，它只能按属性名
     * 用 {@code <springProperty>} 从 Environment 里取（见 im-common 的 logback-spring.xml）。
     * 这里定义一份是把 key 和默认值写进类型系统，同时给 {@code SlowSqlInterceptor}
     * 提供阈值；两边默认值必须一致，改一处就得改两处。
     *
     * <p>体积类字段用 {@code String} 而不是像 {@link DataSize} 那样转成类型：这些字符串要直接交给
     * logback 解析（它认 {@code 50MB} / {@code 5GB} 这种写法），中间转一道单位对象只会多出一种表达形式。
     */
    @Data
    public static class Log {
        /**
         * 日志根目录。子目录结构（DEBUG.log / info-yyyy-MM-dd.N.log / SQL/）由 logback 定，
         * 这里只能改根。写相对路径也行，但生产机器上的工作目录不可控，绝对路径更保险。
         */
        private String home = "D:/rizi1/IM";
        /** 单条语句超过这个耗时才记为慢 SQL（毫秒）；<=0 表示关掉拦截器 */
        private long slowSqlMillis = 100;
        /** 单个日志文件的体积上限，到了就滚下一个序号，防单日日志过大占满磁盘 */
        private String maxFileSize = "50MB";
        /** 普通档保留天数 */
        private int maxHistory = 30;
        /** 单个 appender 的归档总体积上限，天数没到期但体积超了也会删最旧的 */
        private String totalSizeCap = "5GB";
        /** 错误档单独留更久：出事时最想翻的就是历史错误，而它的量级最小 */
        private int errorMaxHistory = 60;
        /**
         * JSON 采集通道旋钮。
         *
         * <p>★ 这个 bean 只把 key 与默认值写进类型系统（给配置元数据/文档用），<b>不驱动实际行为</b>：
         * logback 初始化早于 Spring 容器，它只按 profile 决定是否挂 LOGSTASH_FILE appender——
         * 真正启用 JSON 通道靠激活 {@code json} profile（{@code SPRING_PROFILES_ACTIVE=prod,json}），
         * 而非这里的布尔值。二者默认都是关（无 json profile = 不双写、零额外磁盘）。
         */
        private Json json = new Json();

        @Data
        public static class Json {
            /** JSON 通道期望态（仅作声明/文档口径；实际以 {@code json} profile 是否激活为准） */
            private boolean enabled = false;
        }
    }

    /**
     * 外部智能能力（语音转文字 ASR / 消息翻译）。
     *
     * <p>这两项能力本质依赖外部服务（云厂商 ASR/翻译 API），本期内网/离线部署不接入任何真实厂商：
     * 接口与调用链路以 SPI 形式留好扩展点（{@code im-common} 的 {@code SpeechToTextSpi}/{@code TranslationSpi}），
     * 未接入时降级回 {@code MESSAGE_TO_TEXT_UNAVAILABLE}/{@code MESSAGE_TRANSLATE_UNAVAILABLE}。
     *
     * <p>{@code mockWhenUnconfigured} 对应 {@code captcha.mockMailWhenUnconfigured} 的同构开发开关：
     * 打开后内置桩实现返回一段标注清晰的占位文本，用于联调时跑通“UI→接口→SPI→结果展示”全链路；
     * 生产环境必须为 false（否则会把假转写结果当成真内容展示）。接真实厂商时提供一个 {@code @Primary}
     * 的 SPI 实现即可自动覆盖桩。
     */
    @Data
    public static class Intelligence {
        /** 能力总开关：关掉后前端菜单直接隐藏转文字/翻译入口 */
        private boolean enabled = true;
        /** 未接入真实厂商时是否用内置桩返回演示占位文本（仅开发联调，生产必须 false） */
        private boolean mockWhenUnconfigured = false;
        /** 翻译默认目标语言（Bilibili 风格 ISO 代码，如 zh-CN/en-US），前端未传时用它兑底 */
        private String defaultTargetLang = "en-US";
    }

    /**
     * 虚拟积分/币钱包与礼物体系。
     *
     * <p>不涉真实货币：充值依赖外部支付厂商，本期内网/离线部署不接入，用
     * {@link #mockWhenUnconfigured} 对应的模拟桩（{@code MockPaymentSpi}）直接按请求额到账跑通链路，
     * 取向与 {@code im.intelligence.mock-when-unconfigured}、{@code captcha.mockMailWhenUnconfigured} 完全一致；
     * 接真实支付时提供一个 {@code @Primary} 的 {@code PaymentSpi} 实现即覆盖桩，业务代码不变，届时本开关必须为 false。
     */
    @Data
    public static class Wallet {
        /** 钱包总开关：关掉后送礼/充值/签到与转账/红包入口整体拒绝（{@code WALLET_DISABLED}），前端礼簿隐藏 */
        private boolean enabled = true;
        /** 未接入真实支付时是否注册模拟支付桩（仅开发联调，生产必须 false，否则等于无限白送积分） */
        private boolean mockWhenUnconfigured = false;
        /** 每日签到赠送的积分 */
        private long checkinBonus = 20;
        /** 单次送礼数量上限，夹住前端传入的 count 防刷 */
        private int maxGiftCount = 99;
        /** 单笔充值积分下界 */
        private long rechargeMin = 1;
        /** 单笔充值积分上界 */
        private long rechargeMax = 100_000;

        /**
         * 用户之间转积分（转账与红包）总开关。
         *
         * <p>单独一个旋钮而不跟送礼共用 {@link #enabled}：送礼是「向平台买服务」，转账与红包是
         * 「用户之间倒腾积分」，可能被用来对倒刷量、变相赌博，风险面不同。线上想收紧时
         * 可以只关这一项而保留送礼与充值。
         */
        private boolean transferEnabled = true;
        /** 单笔转账与单个红包共同的积分下界 */
        private long transferMin = 1;
        /** 单笔转账积分上界 */
        private long transferMax = 10_000;
        /** 单个红包总额上界（份数另由 {@link #packetMaxCount} 夹，且总额必须 ≥ 份数，保证每份至少 1 积分） */
        private long packetMax = 10_000;
        /** 单个红包份数上限（群聊拼手气），夹住前端传入的 count 防刷 */
        private int packetMaxCount = 20;
        /**
         * 红包无人领取时的保留时长（小时），到期由 {@code RedPacketRefundTask} 把余额退回发送人。
         *
         * <p>这个值同时是退款扫描的判定口径（按流水的 {@code create_time} 倒推），改动会让
         * 存量在飞红包的到期时间跟着变；它是运维旋钮而不是业务约定，不要拿它做对账依据。
         */
        private int packetExpireHours = 24;

        /**
         * 钱包内部自洽对账（流水↔余额）定时任务总开关（V1.0.23）。
         *
         * <p>默认关：对账是只读扫描 + 写差异表，本身不碰余额，但全表 GROUP BY 在钱包量大时有
         * 成本，且这是一项「运维动作」而非业务约定，交给后台按需开（{@code wallet.reconcile-enabled}）。
         * 关掉后定时任务空转返回，后台「立即对账」手动按钮不受本开关限制。
         */
        private boolean reconcileEnabled = false;
    }

    /**
     * 大模型用量护栏（四期第六批）：约束一切按调用量计费的 AI 能力
     * （面试对话 / 按住说话 ASR / 电话面试 TTS / 聊天语音转文字）。
     *
     * <p>计费用量以「模型调用实际耗时（毫秒）」为口径：token 数只有厂商知道
     * （响应里的 usage 字段在流式下经常缺失），而耗时与账单同向且服务端自己量得出来，
     * 不信任任何客户端上报。预算只扣成功调用：失败多半不扣费或只扣零头，
     * 拿系统故障惩罚用户会把「体验限制」变成「投诉入口」。
     *
     * <p>admin 角色不受预算与封禁限制（内部开发与演示要用真链路），
     * 判定走 {@code SecurityUtil.isAdmin()}，每次现取不缓存：角色变更要立刻反映到护栏上。
     *
     * <p>两个字段都是「每次调用现取」的写法（护栏服务直接读本单例），
     * 所以进了 {@code AdminConfigKey} 白名单，后台改完即生效不需重启。
     */
    @Data
    public static class AiGuard {
        /** 护栏总开关：关掉后所有账号不限预算也不查封禁（只剩限流兜底），仅供运维应急放行 */
        private boolean enabled = true;
        /**
         * 仅聊天语音转文字（message_to_text）的累计模型调用预算（秒），默认 180。
         * 面试额度已拆成下面的文字条数池与实时时长池，不再从这份预算扣；
         * 是累计口径而不是每日重置。调成 0 即对所有非 admin 停用聊天转文字。
         */
        private long trialSeconds = 180;
        /**
         * 非 admin 面试文字发送累计条数上限（键盘发送 + 按住说话转文字后发送），默认 10 条。
         * 花完即拒（10009）；admin 不受限。调成 0 = 对所有非 admin 停用面试文字发送。
         */
        private int trialTextMessages = 10;
        /**
         * 非 admin 面试电话 + 视频共用的累计实时体验时长（秒），默认 180 即「3 分钟」。
         * 按通话墙上时长累计（服务端 start/stop 结算），花完即拒（10007）；admin 不受限。
         */
        private long trialRealtimeSeconds = 180;
        /**
         * 纯积分制下面试文字每条扣的积分，默认 10。（V1.0.14）
         * 面试 AI 已从「免费体验额度」改为「一律扣钱包积分」，本字段是文字场景单价；
         * 上面的 trialTextMessages / trialRealtimeSeconds 保留字段仅为旧配置不报错，不再用于额度门控。
         */
        private long textPoints = 10;
        /** 纯积分制下电话面试每分钟扣的积分（按通话墙上分钟向上取整），默认 100。 */
        private long voicePointsPerMinute = 100;
        /** 纯积分制下视频面试每分钟扣的积分（按通话墙上分钟向上取整），默认 500。 */
        private long videoPointsPerMinute = 500;
    }

    /**
     * 直播连麦（观众 ↔ 主播 1:1 WebRTC）。
     *
     * <p>媒体面与音视频通话同构：走浏览器 / Electron 原生 WebRTC，服务端不转发媒体，只搬运信令并下发 ICE
     * （信令复用已认证的 {@code /ws} 长连接，见 im-websocket 的 {@code LiveLinkSignalingService}；ICE 直接复用
     * {@code CallSignalingService.buildIceServers}，连麦与通话共用同一套 STUN/TURN 配置）。
     *
     * <p>配置刻意落在 {@code im.*}（im-common）而非 {@code im.live.*}（im-live）：连麦信令服务位于 im-websocket，
     * 而 im-websocket 只依赖 im-common，读不到 im-live 的 {@code LiveProperties}。
     */
    @Data
    public static class LinkMic {
        /** 总开关：关掉后连麦入口整体禁用，REST 回 enabled=false，WS 信令静默丢弃 */
        private boolean enabled = true;
        /** 单房间同时在麦嘉宾上限（主播之外的连麦路数），防御性上限，超限回 LIVE_LINK_FULL */
        private int maxSlots = 4;
        /** 上麦申请超时（秒）：主播在此时长内未应答，服务端主动下发 timeout 并作废该次申请 */
        private int requestTimeoutSeconds = 60;
        /** 单次连麦最长时长（秒），超时由服务端下发 leave 兜底 */
        private int maxDurationSeconds = 3600;
    }

    /**
     * 多人会议（直播板块：9 人全 mesh + floor 控场 + 可选推直播广播）。
     *
     * <p>拓扑是 mesh（类群通话，人人两两直连，不经服务器转发媒体），但不同于群通话：
     * 会议房间独立于群，凭 meetingId/会议码加入；且默认所有人<b>只传音频</b>，仅当前
     * 发言人（floor）与屏幕共享者开视频轨——否则 9 人 mesh 的手机上行必然崩。
     * 服务端把 {@link #maxSlots} 硬夹到 {@code [2, 9]}（见 MeetingSignalingService）。
     *
     * <p>与 {@link LinkMic} 同理，配置落在 {@code im.*}（im-common）而非 im-live：信令服务在
     * im-websocket，它只依赖 im-common；ICE 同样复用 {@code CallSignalingService.buildIceServers}。
     * 会议实时态全部在 Redis（不落库、零 DDL），进程重启靠 TTL 收敛。
     */
    @Data
    public static class Meeting {
        /** 总开关：关掉后入口整体禁用，REST 回 enabled=false，WS 信令拒接（MEETING_DISABLED） */
        private boolean enabled = true;
        /** 会议同时在场人数上限（<b>含主持人</b>），默认 9，服务端夹 [2, 9]，超限回 MEETING_FULL */
        private int maxSlots = 9;
        /** 邀请应答超时（秒）：被邀者在此时长内未处理，服务端作废该次邀请 */
        private int requestTimeoutSeconds = 60;
        /** 单场会议最长时长（秒），到期由服务端下发 end 兜底散会 */
        private int maxDurationSeconds = 3600;
    }

    /**
     * 账号与多端登录策略。
     *
     * <h2>为什么顶号是「同端互斥」而不是「全账号只留一台」</h2>
     *
     * <p>QQ 的口径就是浏览器 / 手机 / 桌面端各占一个位互不影响，只有同一类设备超出台数才顶。本表
     * 的键就是 {@code DeviceType} 的码，值是那一个类型同时允许几台。<b>互斥只在带实例 ID 的设备位上执行</b>，
     * 老客户端（只传类型码）一律并存，理由见 {@code DeviceIds} 的类注释。
     *
     * <h2>每一类都默认 1 台</h2>
     *
     * <p>数的不是标签页而是「几个浏览器 / 几台机器」：一个浏览器实例的多个标签页（含刷新）
     * 共用同一个设备位，所以设成 1 也不会把同一 Chrome 的十个页签互相踢掉；而「Chrome 换 Edge」、
     * 「这台电脑换那台电脑」在需求上就是不允许并存（用户口径），所以新实例必须顶掉旧实例。
     * 想放回多浏览器共存把这里的 web 调大即可（后台可在线改）。
     *
     * <p>{@code deviceLimit} 的每个键都进了 {@code AdminConfigKey} 白名单（每次登录现取，改完即生效），
     * 所以这里的默认值只在后台没覆盖时起作用。
     */
    @Data
    public static class Account {
        /**
         * 同端顶号总开关。关掉就是改造前的行为：同一账号的所有设备位全部并存，永不互踢。
         * 保留它不是因为这是个合理配置，而是因为它是一道<b>应急旋钮</b>：顶号逻辑一旦在某些
         * 真实设备上误踢了正常用户，需要能在不重新发版的情况下一刀停掉。
         */
        private boolean exclusiveLogin = true;
        /** 每类设备允许同时在线的台数，键为 {@code DeviceType} 码；不在表里的类型按 {@link #defaultDeviceLimit} */
        private Map<String, Integer> deviceLimit = defaultLimits();
        /** 表里没写到某类设备时的兜底台数 */
        private int defaultDeviceLimit = 1;
        /** 登录流水保留天数，由定时任务物理删除（0 = 永不清理） */
        private int loginLogKeepDays = 180;
        /** 设备列表里最多列几条已登记设备（防一个养号脚本把上千行塞进用户屏幕） */
        private int deviceListMax = 50;

        /**
         * 取某类设备的台数上限。
         *
         * <p>查找时不区分大小写：配置里的键和 {@code DeviceType} 码理论上总是小写，
         * 但这是运维手填的东西，写成 {@code ANDROID} 就静默回落到兜底值 1 是最难查的一类坑。
         */
        public int limitOf(String deviceType) {
            if (deviceType == null || deviceLimit == null || deviceLimit.isEmpty()) {
                return Math.max(1, defaultDeviceLimit);
            }
            Integer exact = deviceLimit.get(deviceType);
            if (exact == null) {
                for (Map.Entry<String, Integer> entry : deviceLimit.entrySet()) {
                    if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(deviceType)) {
                        exact = entry.getValue();
                        break;
                    }
                }
            }
            // 上限 20：填 0 或负数会让「谁都无法登录」，填上千则等于关掉了顶号，都不如直接收敛
            return exact == null ? Math.max(1, defaultDeviceLimit) : Math.min(20, Math.max(1, exact));
        }

        /**
         * 改某一类设备的台数上限，供后台「系统配置」页在线下发用（改了立刻生效，不必重启）。
         *
         * <p>键统一收敛成 {@code DeviceType} 的小写码再存：写进去一个 {@code ANDROID}，
         * {@link #limitOf} 虽然也能靠忽略大小写命中，但表里就会同时存在 {@code android} 和
         * {@code ANDROID} 两行，改哪行全凭运气。范围同样夹在 [1, 20]，理由见 {@link #limitOf}。
         */
        public void setLimit(String deviceType, int value) {
            if (deviceType == null || deviceType.isBlank()) {
                return;
            }
            if (deviceLimit == null) {
                deviceLimit = new LinkedHashMap<>(8);
            }
            deviceLimit.put(DeviceType.codeOf(deviceType), Math.min(20, Math.max(1, value)));
        }

        private static Map<String, Integer> defaultLimits() {
            Map<String, Integer> map = new LinkedHashMap<>(8);
            map.put("web", 1);
            map.put("pc", 1);
            map.put("android", 1);
            map.put("ios", 1);
            map.put("mini", 1);
            return map;
        }
    }
}
