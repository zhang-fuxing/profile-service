package com.zhangfuxing.profileservice.filetransfer.config;

import com.zhangfuxing.profileservice.filetransfer.enums.ChunkCrcMode;
import com.zhangfuxing.profileservice.filetransfer.enums.CompleteHashMode;
import com.zhangfuxing.profileservice.filetransfer.enums.OverwritePolicy;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.unit.DataSize;

import java.util.ArrayList;
import java.util.List;

/**
 * 本地存储相关配置。
 *
 * <p>{@link #safeRoots} 是唯一的可信根集合：客户端只能传 id 选择落点，
 * 相对路径一律由服务端拼接到根目录之下，并做越界校验。</p>
 */
@Data
@ConfigurationProperties(prefix = "file.storage")
public class FileStorageProperties {

    /** 临时区目录，建议与安全目录同分区，保证原子移动生效 */
    private String tempDir;

    /** 单文件大小上限（字节），服务端二次校验，不依赖容器配置 */
    private long maxFileSize = 2L * 1024 * 1024 * 1024;

    /** 单次批量上传的文件数上限 */
    private int maxFilesPerRequest = 500;

    /** 相对路径最大层级，防超深目录 */
    private int maxDepth = 10;

    /** 默认同名冲突策略 */
    private OverwritePolicy defaultOverwritePolicy = OverwritePolicy.RENAME;

    private Huge huge = new Huge();

    /**
     * 限速与配额按谁计量：{@code ip}、{@code api-key} 或 {@code ip-key}。
     *
     * <p>API Key 只是准入凭证，所有人共用一把时按 Key 计量等于给整个系统限速，
     * 所以默认按 IP。将来给每个调用方发独立 Key，改这一行就能切过去，账本不用动。</p>
     */
    private String subject = "ip";

    private Limit limit = new Limit();

    private Disk disk = new Disk();

    private Quota quota = new Quota();

    private Auth auth = new Auth();

    private Audit audit = new Audit();

    private Recycle recycle = new Recycle();

    private Console console = new Console();

    /** 安全目录白名单 */
    private List<SafeRoot> safeRoots = new ArrayList<>();

    @Data
    public static class SafeRoot {
        /** 客户端选择用的标识，全局唯一 */
        private String id;
        /** 展示名称 */
        private String name;
        /** 服务端绝对路径 */
        private String path;
        /** 允许的扩展名，空表示不限制；不带点，大小写不敏感 */
        private List<String> allowedExt = new ArrayList<>();
    }

    /**
     * 上传与分片。全系统只有一套上传协议：小文件走单片直传，大文件走分片，
     * 两者共用同一个落盘内核。
     *
     * <p>为什么不再有「单请求上传大文件」：几百 GB 的单文件断网即全废、要求双倍磁盘、
     * 请求时长顶不住代理超时；而 multipart 还会让容器把整个文件先落一遍临时盘。</p>
     */
    @Data
    public static class Huge {

        /** 默认分片大小，64MB 在局域网与公网都是比较稳的折中 */
        private int chunkSize = 64 * 1024 * 1024;

        /** 客户端可协商的最小分片 */
        private int minChunkSize = 1024 * 1024;

        /** 客户端可协商的最大分片，避免单个请求占满带宽或触发代理限制 */
        private int maxChunkSize = 256 * 1024 * 1024;

        /** 单文件上限，默认 1TB；0 表示不限制，仅受磁盘余量约束 */
        private long maxTotalSize = 1024L * 1024 * 1024 * 1024;

        /**
         * 空闲多久没收到分片才算废弃（小时）。
         *
         * <p>注意这里是「空闲」不是「总时长」：每个分片写入都会刷新会话的 update_time，
         * 只要还在传，传多少天都不会被回收。</p>
         */
        private int sessionIdleHours = 72;

        /** 初始化后一片都没传过的会话，用更短的窗口回收它已预分配的磁盘空间 */
        private int sessionEmptyHours = 2;

        /**
         * 孤儿临时文件（没有任何会话认领的 {@code .uploading}）多久算废弃，小时。
         *
         * <p>0 表示沿用 {@link #sessionEmptyHours}。正常部署（单实例，或多实例共用一个库）里
         * 「库里有没有这条会话」就是权威判据，这个窗口只是防止删掉刚建、会话行还没落库的文件，
         * 两小时绰绰有余。</p>
         *
         * <p>只有一种例外：多个实例各连各的库、又共用同一个文件根目录（开发环境常见），
         * 此时对方库里的会话在本实例是查不到的，判断会失灵。这种情况下必须把它调到比
         * 最长断点间隔更长，或者干脆让每个实例用独立的文件根目录。</p>
         */
        private int orphanGraceHours = 0;

        /** 是否允许客户端要求整文件哈希校验（几百 GB 全量校验要读一遍盘，默认允许但可选） */
        private boolean allowSha256Verify = true;

        /**
         * 客户端<b>没传</b> {@code sha256} 时，complete 要不要补算整文件哈希。
         *
         * <p>{@code off} 不补（落盘最快，该文件永远不自动变可信）；{@code async} 落盘后后台补算，
         * complete 立刻返回；{@code sync} 返回前算完，记录当场可当秒传源。默认 {@code async}。</p>
         */
        private CompleteHashMode hashOnComplete = CompleteHashMode.ASYNC;

        /**
         * 补算哈希的体积上限，超过就跳过（0 表示不限）。
         *
         * <p>为什么要有上限：补算是整文件顺序读，TB 级文件要和上传抢磁盘带宽，
         * 而它换来的只是「以后能秒传」——超过这个体积的收益不值这份 IO。默认 1GB。</p>
         */
        private DataSize hashOnCompleteMaxSize = DataSize.ofGigabytes(1);

        /** 后台补算的并发线程数，默认 1：别和上传抢盘 */
        private int hashBackfillThreads = 1;

        /** 后台补算的排队上限，满了直接丢弃并告警（宁可这个文件不可信，也不让上传被拖垮） */
        private int hashBackfillQueue = 1000;

        /**
         * 管理端「重算校验」允许同步跑的体积上限，超过就转后台线程池。默认 256MB。
         *
         * <p>重算是整文件顺序读一遍：几 GB 的文件在机械盘上要几十秒，HTTP 请求必超时，
         * 页面一直卡在「正在校验」还以为服务挂了。所以超过这个体积不再硬算，
         * 交给 {@link #hashBackfillThreads} 那套后台线程池，接口立刻返回，记录稍后变成「已校验」。
         * 0 表示不限（不建议——那就回到了「点一下就超时」的老路上）。</p>
         */
        private DataSize verifyMaxSyncSize = DataSize.ofMegabytes(256);

        /**
         * 秒传时硬链接不可用（跨盘、文件系统不支持）的最大复制体积。
         * 超过这个体积就不再退化为复制——把 500GB 拷一份，秒传就失去意义了。
         */
        private long instantCopyMaxSize = 256L * 1024 * 1024;

        /**
         * 只接受「服务端亲自算过哈希」的记录当秒传源。
         *
         * <p>默认开启。关掉它就等于回到「客户端说内容是什么就是什么」：
         * 报一个别人文件的哈希，就能在任意路径上得到一个内容与路径不符的文件。
         * 升级前落库的记录一律视为未校验，可用管理端重算校验（AdminRecordService#verify）。</p>
         */
        private boolean requireVerifiedInstantSource = true;

        /** 分片 CRC 校验策略：off 不看头 / warn 有头就校验、不一致只告警 / enforce 缺头或不一致都拒绝 */
        private ChunkCrcMode chunkCrc = ChunkCrcMode.WARN;
    }

    /**
     * 磁盘水位保护。
     *
     * <p>写满磁盘的后果不是"写失败"这么简单：元数据库、日志、临时目录全在同一个卷上，
     * 写满之后服务会以各种诡异的方式假死。所以在写入前按水位拒绝，比事后救火便宜得多。</p>
     */
    @Data
    public static class Disk {

        private boolean enabled = true;

        /** 使用率超过它就只告警（健康检查降级），仍允许写入 */
        private double warnRatio = 0.85;

        /** 使用率超过它就拒绝写入 */
        private double rejectRatio = 0.95;

        /** 无论比例如何，可用空间低于它就拒绝写入；0 表示不看这一条 */
        private DataSize minFreeBytes = DataSize.ofGigabytes(5);

        /** 文件系统用量查询结果的缓存秒数，避免每个分片都打一次系统调用 */
        private int cacheSeconds = 5;
    }

    /**
     * 容量配额，三层叠加、取最严的：磁盘（{@link Disk}）/ 全局 / 按主体。
     *
     * <p>账本不用内存计数器，而是「库里已有文件之和 + 在途上传会话之和」，
     * 这样重启、多实例都不会算错；缓存只用来挡住高频查询。</p>
     */
    @Data
    public static class Quota {

        private boolean enabled = true;

        /** 所有文件的总量上限，0 表示不限 */
        private DataSize totalLimit = DataSize.ofBytes(0);

        /** 单主体默认额度，0 表示不限 */
        private DataSize defaultSubjectLimit = DataSize.ofBytes(0);

        /** 聚合查询缓存秒数 */
        private int cacheSeconds = 10;

        /** 例外规则：命中最具体的那条，没写的字段回落到默认额度 */
        private List<QuotaRule> rules = new ArrayList<>();
    }

    /** 单条配额例外，ip 支持精确地址或 CIDR */
    @Data
    public static class QuotaRule {

        private String ip;

        /** 该主体的额度，0 表示不限 */
        private DataSize limit;
    }

    /**
     * 限速。两个维度同时生效、取更严的那个：单任务（一个分片会话 / 一次上传请求）和单主体（默认是 IP）。
     *
     * <p>限速是「阻塞」不是「拒绝」——它不会让请求失败，只会让数据流变慢。
     * 代价是占住请求线程，慢速场景下要高并发需要调大 Tomcat 线程数。</p>
     */
    @Data
    public static class Limit {

        private boolean enabled = true;

        /** 单任务上传限速，0 表示不限 */
        private DataSize defaultUploadSpeed = DataSize.ofBytes(0);

        /** 单主体上传总带宽，0 表示不限 */
        private DataSize defaultSubjectUploadSpeed = DataSize.ofBytes(0);

        /** 单主体下载总带宽，0 表示不启用 */
        private DataSize defaultSubjectDownloadSpeed = DataSize.ofBytes(0);

        /** 单主体同时进行的上传数上限，0 表示不限；超了返回 42900 */
        private int maxActiveUploadsPerSubject = 0;

        /** 令牌桶空闲多久后回收，避免长期运行堆积无用的桶 */
        private int idleEvictMinutes = 10;

        /** 按 IP / CIDR 的例外，最具体优先（精确 IP > 最长前缀） */
        private List<LimitRule> rules = new ArrayList<>();
    }

    /** 单条限速例外规则 */
    @Data
    public static class LimitRule {
        /** 单个 IP 或 CIDR，如 10.20.0.0/16 */
        private String ip;
        private DataSize uploadSpeed;
        private DataSize downloadSpeed;
        private Integer maxActiveUploads;
    }

    /**
     * 接口鉴权。默认开启——没有鉴权的文件服务等于把磁盘挂到公网上。
     */
    @Data
    public static class Auth {

        private boolean enabled = true;

        /** 允许的密钥列表，name 会写进审计日志 */
        private List<ApiKey> keys = new ArrayList<>();

        private Signature signature = new Signature();

        /**
         * 启动时拒绝内置默认密钥。
         *
         * <p>默认密钥写在仓库里，等于把服务公开挂网上；本地演示 profile（h2）会关掉这一条。</p>
         */
        private boolean rejectDefaultKey = true;

        /** 浏览器会话票据：把长期 API Key 换成短期 HttpOnly Cookie，页面 JS 拿不到 */
        private Session session = new Session();

        /**
         * 数据库里的动态密钥（t_api_key）。
         *
         * <p>和 {@link #keys} 并存：配置项是部署期就存在的，库里的是运行期签发的。
         * 两者都归一到同一个主体名，所以审计、配额、票据都不用区分来源。</p>
         */
        private DynamicKey dynamicKey = new DynamicKey();

        /** 无需鉴权的路径（静态页、健康检查） */
        private List<String> anonymousPaths = new ArrayList<>(
                List.of("/", "/index.html", "/favicon.ico", "/actuator/health", "/error"));

        @Data
        public static class ApiKey {
            /** 审计里展示的调用方名称 */
            private String name;
            private String key;
            /** 是否允许访问 /api/v1/admin/** */
            private boolean admin = false;
            /**
             * 会话档位：SHORT（默认）/ LONG。
             *
             * <p>只影响这把 Key 换出的浏览器票据寿命，不影响直接带 Key 调接口。</p>
             */
            private String sessionType = "SHORT";
        }

        @Data
        public static class Session {
            /** 短会话的票据有效期（分钟）。够一次运维操作，又不至于泄漏后长期可用 */
            private int ttlMinutes = 30;
            /**
             * 长会话的票据有效期（分钟）。
             *
             * <p>只有被标成 {@link ApiKey#getSessionType()} {@code = LONG} 的 Key 用得上。
             * 小于等于 {@link #ttlMinutes} 视为「关掉长会话」，此时 LONG 档按短会话处理。</p>
             *
             * <p>默认 8 小时：覆盖一个工作日，又不至于把「泄漏后多久失效」拉到以天计。</p>
             */
            private int longTtlMinutes = 480;
            /** Cookie 名 */
            private String cookieName = "ft_session";
            /**
             * 独立签名密钥；留空则由 {@link Signature#getSecret()} 派生，再没有就每次启动随机生成。
             */
            private String secret;
            /**
             * 强制给 Cookie 加 Secure。默认 false 由请求协议决定（https 才加），
             * 反向代理终结 TLS 时可打开它，避免回源是 http 时漏掉 Secure。
             */
            private boolean cookieSecure = false;
        }

        /**
         * 运行期签发的密钥（t_api_key）。
         *
         * <p>默认开启：能力本身不构成风险，真正的门槛在「谁能签发」——
         * 只有管理员主体（配置的 admin Key 或库里 admin Key）能调签发接口。
         * 不想让界面出现这页，把它关掉即可，配置里的密钥照常工作。</p>
         */
        @Data
        public static class DynamicKey {
            /** 是否允许数据库里的密钥参与认证与签发 */
            private boolean enabled = true;
            /**
             * 是否允许签发管理员 Key。
             *
             * <p>默认允许，但创建接口的 {@code admin} 字段默认 false，必须显式要求；
             * 这里置 false 就彻底关掉这条通道，动态 Key 只能是普通主体。</p>
             */
            private boolean allowAdminGrant = true;
            /** 有效 Key 数量上限，0 表示不限 */
            private int maxTotal = 200;
            /** 有效期天数上限，0 表示不限 */
            private int maxExpiresDays = 3650;
        }

        @Data
        public static class Signature {
            /** HMAC 密钥，必须替换 */
            private String secret = "dev-sign-secret-please-change";
            /** 不指定有效期时的默认值 */
            private long defaultExpireSeconds = 3600;
            /** 单个链接允许的最长有效期，防止签发永久链接 */
            private long maxExpireSeconds = 86400;
        }
    }

    /** 操作审计 */
    @Data
    public static class Audit {
        private boolean enabled = true;
        /** 分片请求量太大，默认不逐片记录，只记 init / complete */
        private boolean skipChunkRequests = true;
        /** 审计日志保留天数 */
        private int retentionDays = 180;
    }

    /** 回收站 */
    @Data
    public static class Recycle {
        /** 逻辑删除后保留天数，超期物理删除 */
        private int retentionDays = 7;
    }

    /**
     * Web 控制台（浏览器页面）。
     *
     * <p>页面是 {@code web/} 构建出来的静态产物，放在 {@code classpath:/static/} 里随 jar 发布；
     * 后端不再渲染模板。关掉之后本实例只剩服务：{@code /api/**} 与 {@code /actuator/**} 正常，
     * 页面入口与静态资源一律 404。适合「只给调用方用、不对外暴露界面」的部署。</p>
     */
    @Data
    public static class Console {
        /** 是否启用控制台页面；false 时 /、/index.html、/assets/** 全部不可用 */
        private boolean enabled = true;
    }
}
