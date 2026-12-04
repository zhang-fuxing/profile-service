package com.zhangfuxing.profileservice.filetransfer.storage;

import com.zhangfuxing.profileservice.filetransfer.common.BizException;
import com.zhangfuxing.profileservice.filetransfer.config.FileStorageProperties;
import com.zhangfuxing.profileservice.filetransfer.config.SessionPolicy;
import com.zhangfuxing.profileservice.filetransfer.dto.ApiKeyCreateRequest;
import com.zhangfuxing.profileservice.filetransfer.dto.ApiKeyCreatedView;
import com.zhangfuxing.profileservice.filetransfer.dto.ApiKeyView;
import com.zhangfuxing.profileservice.filetransfer.dto.PageView;
import com.zhangfuxing.profileservice.filetransfer.entity.ApiKeyRecord;
import com.zhangfuxing.profileservice.filetransfer.enums.SessionType;
import com.zhangfuxing.profileservice.filetransfer.repository.ApiKeyRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import jakarta.persistence.criteria.Predicate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * API Key 的统一入口：配置文件里的（部署期）与数据库里的（运行期签发）在这里合并成一个主体。
 *
 * <p>为什么要合并：审计、配额、限速、会话票据认的都是「主体名」。
 * 只要两边的 name 不冲突，上层完全不需要知道这把 Key 是哪来的。</p>
 *
 * <p><b>停用（{@link #revoke}，接口仍是 DELETE /{keyId}）为什么不做缓存</b>：每次认证多一次唯一索引等值查询（百微秒级），
 * 换来的是「停用立即生效、多实例天然一致」。加缓存就得处理失效窗口与跨实例广播，
 * 而分片上传每秒也就几次请求，这点查询远不是瓶颈。</p>
 *
 * <p>术语：界面上叫「停用」，因为它可恢复；代码与审计里仍沿用 {@code revoke} /
 * {@code API_KEY_REVOKE}——改名会打断已发布的 SDK 契约与历史审计数据。</p>
 *
 * @author kingshine
 */
@Slf4j
@Service
public class ApiKeyService {

    /** 配置来源 */
    public static final String SOURCE_CONFIG = "CONFIG";

    /** 数据库来源 */
    public static final String SOURCE_DB = "DB";

    /** 数据库来源 Key 的认证方式标记，审计里据此区分「谁发的临时 Key 在用」 */
    public static final String MODE_DB_KEY = "KEY_DB";

    /** 正常可用 */
    public static final int STATUS_ACTIVE = 0;

    /** 已停用：不能认证，但保留哈希，可恢复 */
    public static final int STATUS_REVOKED = 1;

    /** 已彻底删除：哈希已擦除，不可恢复，只留一行痕迹 */
    public static final int STATUS_DELETED = 2;

    /** 仓库里写死的默认密钥，出现在配置里就说明没改过 */
    private static final Set<String> DEFAULT_KEYS = Set.of("dev-key-please-change");

    /** 主体名：字母数字下划线点中划线 @，允许中文，最长 64 */
    private static final Pattern NAME_PATTERN = Pattern.compile("^[\\p{L}\\p{N}._@-]{1,64}$");

    /** 明文前缀长度：ft_ + 8 位，够人眼区分，又不泄露有效位 */
    private static final int PREFIX_LENGTH = 11;

    /** 随机部分 32 字节，base64url 后 43 字符，256 位熵，不可能被枚举 */
    private static final int KEY_BYTES = 32;

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    /** 最后使用时间的写库节流：同一把 Key 一分钟最多写一次 */
    private static final long TOUCH_INTERVAL_MS = 60_000L;

    private static final SecureRandom RANDOM = new SecureRandom();

    private final FileStorageProperties properties;

    private final ApiKeyRepository repository;

    /** 档位 → 时长的唯一换算点，界面展示与票据签发共用 */
    private final SessionPolicy sessionPolicy;

    /** 配置里的明文 → 主体名，认证时 O(1) 命中 */
    private final Map<String, String> configKeyToName = new HashMap<>();

    /** 配置里的主体名 → 配置项 */
    private final Map<String, FileStorageProperties.Auth.ApiKey> configByName = new HashMap<>();

    /** 用了默认密钥的主体名，收到请求时提示一次 */
    private final String devKeyName;

    /** 库 Key 的最后使用时间节流 */
    private final Map<String, Long> lastTouch = new ConcurrentHashMap<>();

    public ApiKeyService(FileStorageProperties properties, ApiKeyRepository repository, SessionPolicy sessionPolicy) {
        this.properties = properties;
        this.repository = repository;
        this.sessionPolicy = sessionPolicy;
        FileStorageProperties.Auth auth = properties.getAuth();
        for (FileStorageProperties.Auth.ApiKey apiKey : auth.getKeys()) {
            if (!StringUtils.hasText(apiKey.getKey()) || !StringUtils.hasText(apiKey.getName())) {
                throw new IllegalStateException("file.storage.auth.keys 中的 name 与 key 都不能为空");
            }
            if (apiKey.getName().indexOf('\n') >= 0 || apiKey.getName().indexOf('\r') >= 0) {
                throw new IllegalStateException("密钥 name 不能包含换行符：" + apiKey.getName());
            }
            // 配置里的档位写错必须启动就发现：等到换票时才报错，问题会拖到用户登录那一刻
            requireConfigSessionType(apiKey);
            if (configKeyToName.put(apiKey.getKey(), apiKey.getName()) != null) {
                throw new IllegalStateException("file.storage.auth.keys 存在重复密钥：" + apiKey.getName());
            }
            if (configByName.put(apiKey.getName(), apiKey) != null) {
                throw new IllegalStateException("file.storage.auth.keys 存在重复 name：" + apiKey.getName());
            }
        }
        this.devKeyName = auth.getKeys().stream()
                .filter(k -> k.getKey() != null && DEFAULT_KEYS.contains(k.getKey()))
                .map(FileStorageProperties.Auth.ApiKey::getName)
                .findFirst()
                .orElse(null);
        if (auth.isEnabled() && configByName.isEmpty() && !auth.getDynamicKey().isEnabled()) {
            throw new IllegalStateException("file.storage.auth.enabled=true 但既没有配置密钥也没启用数据库密钥，服务无法对外提供接口");
        }
        if (devKeyName != null && auth.isRejectDefaultKey()) {
            throw new IllegalStateException("检测到内置默认密钥（" + devKeyName
                    + "），生产环境必须替换 file.storage.auth.keys[].key（或用 FILE_API_KEY 环境变量覆盖）；"
                    + "本地演示可设置 file.storage.auth.reject-default-key=false");
        }
        log.info("鉴权就绪：配置密钥 {} 把，数据库密钥 {}",
                configByName.size(), auth.getDynamicKey().isEnabled() ? "已启用" : "未启用");
    }

    /**
     * 用明文 Key 换身份。先查配置（内存），未命中再查库（唯一索引）。
     *
     * @param rawKey 请求头里的明文
     * @return 命中且可用的身份
     */
    public Optional<Identity> resolve(String rawKey) {
        if (!StringUtils.hasText(rawKey)) {
            return Optional.empty();
        }
        String configName = configKeyToName.get(rawKey);
        if (configName != null) {
            FileStorageProperties.Auth.ApiKey apiKey = configByName.get(configName);
            if (configName.equals(devKeyName)) {
                log.warn("收到使用默认开发密钥的请求，请在生产环境替换 file.storage.auth.keys");
            }
            return Optional.of(new Identity(configName, apiKey.isAdmin(), SOURCE_CONFIG,
                    SessionType.parse(apiKey.getSessionType())));
        }
        if (!properties.getAuth().getDynamicKey().isEnabled()) {
            return Optional.empty();
        }
        Optional<ApiKeyRecord> found = repository.findByKeyHash(sha256Hex(rawKey));
        return found.filter(this::usable).map(record -> {
            touch(record);
            return new Identity(record.getName(), isAdmin(record), SOURCE_DB, sessionTypeOf(record));
        });
    }

    /**
     * 按主体名取身份，供会话票据校验。
     *
     * <p>票据里只有 name，验票时必须回查「这个主体现在还存不存在、还有没有效」，
     * 否则停用一把 Key 之后，它换出去的票据还能用到过期为止（默认 30 分钟）。</p>
     *
     * @param name 主体名
     * @return 配置或库中仍然有效的主体
     */
    public Optional<Identity> byName(String name) {
        if (!StringUtils.hasText(name)) {
            return Optional.empty();
        }
        FileStorageProperties.Auth.ApiKey configured = configByName.get(name);
        if (configured != null) {
            return Optional.of(new Identity(configured.getName(), configured.isAdmin(), SOURCE_CONFIG,
                    SessionType.parse(configured.getSessionType())));
        }
        if (!properties.getAuth().getDynamicKey().isEnabled()) {
            return Optional.empty();
        }
        return repository.findByName(name)
                .filter(this::usable)
                .map(record -> new Identity(record.getName(), isAdmin(record), SOURCE_DB, sessionTypeOf(record)));
    }

    /**
     * 签发一把新 Key。
     *
     * @param request  请求体
     * @param operator 操作人主体名，写进 created_by 与审计
     * @return 含明文的一次性视图
     */
    @Transactional
    public ApiKeyCreatedView create(ApiKeyCreateRequest request, String operator) {
        FileStorageProperties.Auth.DynamicKey cfg = properties.getAuth().getDynamicKey();
        requireEnabled(cfg);
        ApiKeyCreateRequest req = request == null
                ? new ApiKeyCreateRequest(null, null, null, null, null) : request;
        String name = normalizeName(req.name());
        if (configByName.containsKey(name)) {
            throw new BizException(40910, "主体名与配置文件中的密钥重名: " + name);
        }
        if (repository.existsByName(name)) {
            throw new BizException(40910, "主体名已被占用（停用或删除后也不复用，换一个名字）: " + name);
        }
        boolean admin = Boolean.TRUE.equals(req.admin());
        if (admin && !cfg.isAllowAdminGrant()) {
            throw new BizException(40031, "当前配置不允许签发管理员 Key（file.storage.auth.dynamic-key.allow-admin-grant=false）");
        }
        // 不传就是短会话：安全方向上的默认值，想要长会话必须显式要求
        SessionType sessionType = SessionType.parse(req.sessionType());
        requireLongEnabled(sessionType);
        checkTotalLimit(cfg);
        LocalDateTime expiresAt = resolveExpiry(cfg, req.expiresInDays());

        ApiKeyRecord record = new ApiKeyRecord();
        record.setKeyId(UUID.randomUUID().toString().replace("-", ""));
        record.setName(name);
        record.setAdmin(admin ? 1 : 0);
        record.setSessionType(sessionType.name());
        record.setStatus(0);
        record.setExpiresAt(expiresAt);
        record.setCreatedBy(operator);
        record.setCreateTime(LocalDateTime.now());
        record.setRemark(trimToNull(req.remark()));
        String raw = generateKey();
        record.setKeyHash(sha256Hex(raw));
        record.setKeyPrefix(raw.substring(0, PREFIX_LENGTH));

        try {
            repository.save(record);
        } catch (DataIntegrityViolationException e) {
            // 并发下两个请求抢同一个 name，唯一索引兜底
            throw new BizException(40910, "主体名已被占用: " + name);
        }
        log.info("签发动态 API Key：name={} admin={} session={} expiresAt={} by={}",
                name, admin, sessionType, expiresAt, operator);
        return created(record, raw);
    }

    /**
     * 轮换：同一个主体换一把新明文，旧明文立即失效。
     *
     * <p>为什么要轮换而不是「删了再建」：name 决定配额账本与审计归属，
     * 换名字等于把历史用量劈成两半。</p>
     *
     * <p>不传 {@code expiresInDays} 时沿用当前到期时间——轮换只是换明文，
     * 不该顺手把「30 天」变成「永久」，那是一次静默的放宽。
     * {@code sessionType} 同理：不传就保持原档位。</p>
     *
     * @param keyId         目标
     * @param expiresInDays 新的有效期天数，null 表示沿用原有效期
     * @param sessionType   新的会话档位，null 表示沿用原档位
     * @param operator      操作人
     * @return 含明文的一次性视图
     */
    @Transactional
    public ApiKeyCreatedView rotate(String keyId, Integer expiresInDays, String sessionType, String operator) {
        FileStorageProperties.Auth.DynamicKey cfg = properties.getAuth().getDynamicKey();
        requireEnabled(cfg);
        ApiKeyRecord record = repository.findByKeyId(keyId)
                .orElseThrow(() -> new BizException(40420, "密钥不存在: " + keyId));
        int status = statusOf(record);
        if (status == STATUS_DELETED) {
            throw new BizException(40916, "密钥已彻底删除，不能轮换: " + record.getName());
        }
        if (status == STATUS_REVOKED) {
            throw new BizException(40912, "密钥已停用，先恢复再轮换: " + record.getName());
        }
        LocalDateTime expiresAt = expiresInDays == null ? record.getExpiresAt() : resolveExpiry(cfg, expiresInDays);
        if (sessionType != null) {
            SessionType target = SessionType.parse(sessionType);
            requireLongEnabled(target);
            record.setSessionType(target.name());
        }
        String raw = generateKey();
        record.setKeyHash(sha256Hex(raw));
        record.setKeyPrefix(raw.substring(0, PREFIX_LENGTH));
        record.setExpiresAt(expiresAt);
        record.setCreateTime(LocalDateTime.now());
        record.setLastUsedTime(null);
        record.setRevokeTime(null);
        lastTouch.remove(keyId);
        repository.save(record);
        log.info("轮换动态 API Key：name={} 新前缀={} by={}", record.getName(), record.getKeyPrefix(), operator);
        return created(record, raw);
    }

    /**
     * 只改会话档位：不动明文，也不动有效期。
     *
     * <p>为什么需要这个：把某把 Key 从短会话调成长会话是运维的常规动作。
     * 如果只能靠「轮换」顺带改，调用方手里的明文会被作废、得重新下发一遍——
     * 档位和凭证本身无关，没理由付这个代价。</p>
     *
     * <p>改完立即生效：已签出的旧票据在下一次请求时会被重签成新档位
     * （{@link com.zhangfuxing.profileservice.filetransfer.web.AuthFilter} 比对票据 ttl 与当前档位），
     * 不用等它自然过期。</p>
     *
     * @param keyId       目标
     * @param sessionType 新档位，必填
     * @param operator    操作人
     * @return 改完的视图
     */
    @Transactional
    public ApiKeyView changeSessionType(String keyId, String sessionType, String operator) {
        ApiKeyRecord record = repository.findByKeyId(keyId)
                .orElseThrow(() -> new BizException(40420, "密钥不存在: " + keyId));
        int status = statusOf(record);
        if (status == STATUS_DELETED) {
            throw new BizException(40916, "密钥已彻底删除，不能改会话档位: " + record.getName());
        }
        if (status == STATUS_REVOKED) {
            throw new BizException(40912, "密钥已停用，先恢复再改会话档位: " + record.getName());
        }
        SessionType target = SessionType.parse(sessionType);
        requireLongEnabled(target);
        if (target == sessionTypeOf(record)) {
            return toView(record);
        }
        record.setSessionType(target.name());
        repository.save(record);
        log.info("调整动态 API Key 会话档位：name={} session={} by={}", record.getName(), target, operator);
        return toView(record);
    }

    /**
     * 停用（接口沿用 {@code DELETE /{keyId}}，代码里叫 revoke）：不能认证，但保留明文哈希，可以恢复。
     *
     * <p>为什么可恢复：临时的「先停一下」和「永久作废」是两件事。
     * 真要作废用 {@link #purge}，那一步会把哈希擦掉，旧明文永远匹配不上。</p>
     *
     * @param keyId    目标
     * @param operator 操作人主体名；不允许停用自己正在用的那把，防止把管理员锁在门外
     * @return 停用后的视图
     */
    @Transactional
    public ApiKeyView revoke(String keyId, String operator) {
        ApiKeyRecord record = repository.findByKeyId(keyId)
                .orElseThrow(() -> new BizException(40420, "密钥不存在: " + keyId));
        if (record.getName().equals(operator)) {
            throw new BizException(40911, "不能停用当前请求正在使用的密钥，请换一把管理员 Key 操作");
        }
        int status = statusOf(record);
        if (status == STATUS_DELETED) {
            throw new BizException(40916, "密钥已彻底删除，不能再停用: " + record.getName());
        }
        if (status == STATUS_REVOKED) {
            return toView(record);
        }
        record.setStatus(STATUS_REVOKED);
        record.setRevokeTime(LocalDateTime.now());
        repository.save(record);
        lastTouch.remove(keyId);
        log.info("停用动态 API Key：name={} by={}", record.getName(), operator);
        return toView(record);
    }

    /**
     * 从停用状态恢复。
     *
     * <p>恢复只把状态改回正常，不复活有效期：如果停用期间已经过期，恢复后依旧是过期的，
     * 页面上会显示「已过期」并给「轮换」入口——那才是重新发一把新明文的正确动作。</p>
     *
     * @param keyId    目标
     * @param operator 操作人
     * @return 恢复后的视图
     */
    @Transactional
    public ApiKeyView restore(String keyId, String operator) {
        ApiKeyRecord record = repository.findByKeyId(keyId)
                .orElseThrow(() -> new BizException(40420, "密钥不存在: " + keyId));
        int status = statusOf(record);
        if (status == STATUS_DELETED) {
            throw new BizException(40916, "密钥已彻底删除，无法恢复: " + record.getName());
        }
        if (status == STATUS_ACTIVE) {
            return toView(record);
        }
        record.setStatus(STATUS_ACTIVE);
        record.setRevokeTime(null);
        repository.save(record);
        lastTouch.remove(keyId);
        log.info("恢复动态 API Key：name={} by={}", record.getName(), operator);
        return toView(record);
    }

    /**
     * 彻底删除：把明文哈希擦成不可逆的占位值，从此任何明文都匹配不到这一行。
     *
     * <p>保留行是为了审计留痕（谁签发、谁删除、什么时候）；名字也不释放，
     * 免得日后同名 Key 让历史审计对不上号。所以「删除」之后既不能恢复，也不能用同名重发。</p>
     *
     * @param keyId    目标
     * @param operator 操作人
     * @return 删除后的视图
     */
    @Transactional
    public ApiKeyView purge(String keyId, String operator) {
        ApiKeyRecord record = repository.findByKeyId(keyId)
                .orElseThrow(() -> new BizException(40420, "密钥不存在: " + keyId));
        int status = statusOf(record);
        if (status == STATUS_DELETED) {
            return toView(record);
        }
        if (status == STATUS_ACTIVE) {
            throw new BizException(40914, "请先停用再彻底删除，避免误删正在使用的密钥: " + record.getName());
        }
        record.setStatus(STATUS_DELETED);
        record.setDeleteTime(LocalDateTime.now());
        // 擦掉哈希：恢复接口没有了，旧明文也就永远匹配不上
        record.setKeyHash(sha256Hex("purged:" + keyId));
        repository.save(record);
        lastTouch.remove(keyId);
        log.info("彻底删除动态 API Key：name={} by={}", record.getName(), operator);
        return toView(record);
    }

    /**
     * 库里的 Key 分页列表。
     *
     * @param keyword 名称或前缀模糊匹配
     * @param status  0 正常 / 1 已停用 / 2 已删除，null 表示「不含已删除」的正常与停用
     * @param page    页码，从 0 开始
     * @param size    每页条数，1–100
     * @return 分页视图
     */
    public PageView<ApiKeyView> list(String keyword, Integer status, int page, int size) {
        FileStorageProperties.Auth.DynamicKey cfg = properties.getAuth().getDynamicKey();
        String kw = trimToNull(keyword);
        Specification<ApiKeyRecord> spec = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (status != null) {
                predicates.add(cb.equal(root.get("status"), status));
            } else {
                // 默认列表不掺已删除的：它们只是审计留痕，混进来会把正常密钥挤下去
                predicates.add(root.get("status").in(STATUS_ACTIVE, STATUS_REVOKED));
            }
            if (kw != null) {
                String like = "%" + kw.toLowerCase() + "%";
                predicates.add(cb.or(
                        cb.like(cb.lower(root.get("name")), like),
                        cb.like(cb.lower(root.get("keyPrefix")), like)));
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };
        PageRequest pageable = PageRequest.of(Math.max(0, page),
                Math.min(Math.max(1, size), 100),
                Sort.by(Sort.Direction.DESC, "id"));
        PageView<ApiKeyView> view = PageView.of(repository.findAll(spec, pageable), this::toView);
        log.debug("列出动态密钥：keyword={} 共 {} 条", kw, view.total());
        return view;
    }

    /**
     * 配置文件里的密钥，前端只读展示。
     *
     * @return 视图列表
     */
    public List<ApiKeyView> configKeys() {
        return configByName.values().stream()
                .sorted(Comparator.comparing(FileStorageProperties.Auth.ApiKey::getName))
                .map(apiKey -> {
                    ApiKeyView view = new ApiKeyView();
                    view.setName(apiKey.getName());
                    view.setAdmin(apiKey.isAdmin());
                    fillSession(view, SessionType.parse(apiKey.getSessionType()));
                    view.setStatus(0);
                    view.setSource(SOURCE_CONFIG);
                    view.setRevocable(false);
                    view.setKeyPrefix("（配置项）");
                    view.setCreatedBy("配置文件");
                    view.setRemark("随进程启动加载，停用请改 file.storage.auth.keys 并重启");
                    return view;
                })
                .toList();
    }

    /** 库里正常且未过期的数量，运维页展示用 */
    public long activeCount() {
        return repository.countByStatus(0);
    }

    private boolean usable(ApiKeyRecord record) {
        if (statusOf(record) != STATUS_ACTIVE) {
            return false;
        }
        LocalDateTime expiresAt = record.getExpiresAt();
        return expiresAt == null || expiresAt.isAfter(LocalDateTime.now());
    }

    /** 老行可能没有 status（历史数据），一律按正常处理 */
    private int statusOf(ApiKeyRecord record) {
        return record.getStatus() == null ? STATUS_ACTIVE : record.getStatus();
    }

    /**
     * 库里的档位：脏数据一律当短会话。
     *
     * <p>这里不能抛异常——认证链路上任何一次抛错都是 500，
     * 不能让一行写坏的 session_type 把所有请求打挂。</p>
     */
    private SessionType sessionTypeOf(ApiKeyRecord record) {
        return SessionType.orShort(record.getSessionType());
    }

    /**
     * 校验配置里的档位拼写。写错必须启动就失败，否则要等到用户登录那一刻才发现。
     */
    private void requireConfigSessionType(FileStorageProperties.Auth.ApiKey apiKey) {
        SessionType type;
        try {
            type = SessionType.parse(apiKey.getSessionType());
        } catch (BizException e) {
            throw new IllegalStateException("密钥 " + apiKey.getName() + " 的 session-type 不合法："
                    + apiKey.getSessionType() + "（只能是 SHORT 或 LONG）");
        }
        if (type == SessionType.LONG && !sessionPolicy.longEnabled()) {
            // 配置项是部署方写的，提示但不拦：Key 照常可用，只是按短会话走
            log.warn("密钥 {} 标了长会话，但当前未启用长会话（long-ttl-minutes 不大于 ttl-minutes），按短会话处理",
                    apiKey.getName());
        }
    }

    /**
     * 签发/改档位时要求长会话真的可用。
     *
     * <p>不拦的话，管理员选了「长会话」却拿到 30 分钟，会以为是 bug。</p>
     */
    private void requireLongEnabled(SessionType type) {
        if (type == SessionType.LONG && !sessionPolicy.longEnabled()) {
            throw new BizException(40036, "当前部署未启用长会话："
                    + "file.storage.auth.session.long-ttl-minutes 需要大于 ttl-minutes");
        }
    }

    /** 视图里的档位与对应分钟数一起填，避免前端自己换算 */
    private void fillSession(ApiKeyView view, SessionType type) {
        view.setSessionType(type.name());
        view.setSessionTtlMinutes(sessionPolicy.ttlMinutesOf(type));
    }

    private boolean isAdmin(ApiKeyRecord record) {
        return record.getAdmin() != null && record.getAdmin() == 1;
    }

    /**
     * 更新最后使用时间。分片上传每个片都认证一次，直接写库会把这张表写成热点，
     * 所以按 Key 做一分钟节流；写失败只降级为日志，不影响请求本身。
     *
     * <p>用定向 UPDATE 而不是整实体 save：整行回写会把并发停用刚写下的 status 覆盖回去。</p>
     */
    private void touch(ApiKeyRecord record) {
        long now = System.currentTimeMillis();
        Long last = lastTouch.get(record.getKeyId());
        if (last != null && now - last < TOUCH_INTERVAL_MS) {
            return;
        }
        lastTouch.put(record.getKeyId(), now);
        try {
            repository.touch(record.getId(), LocalDateTime.now());
        } catch (Exception e) {
            log.debug("更新密钥最后使用时间失败: {}", e.getMessage());
        }
    }

    private void requireEnabled(FileStorageProperties.Auth.DynamicKey cfg) {
        if (!properties.getAuth().isEnabled()) {
            throw new BizException(40033, "鉴权已关闭（file.storage.auth.enabled=false），不需要签发密钥");
        }
        if (!cfg.isEnabled()) {
            throw new BizException(40034, "数据库密钥未启用（file.storage.auth.dynamic-key.enabled=false）");
        }
    }

    private void checkTotalLimit(FileStorageProperties.Auth.DynamicKey cfg) {
        if (cfg.getMaxTotal() > 0 && repository.countByStatus(0) >= cfg.getMaxTotal()) {
            throw new BizException(40913, "动态密钥数量已达上限 " + cfg.getMaxTotal() + "，先停用不用的再签");
        }
    }

    /**
     * 有效期换算。null 表示长期；
     * 上限 {@code max-expires-days} 大于 0 时生效，0 表示不限制。
     */
    private LocalDateTime resolveExpiry(FileStorageProperties.Auth.DynamicKey cfg, Integer expiresInDays) {
        if (expiresInDays == null) {
            return null;
        }
        if (expiresInDays < 1) {
            throw new BizException(40032, "有效期天数必须大于 0，长期有效请不传该字段");
        }
        if (cfg.getMaxExpiresDays() > 0 && expiresInDays > cfg.getMaxExpiresDays()) {
            throw new BizException(40032, "有效期超过上限 " + cfg.getMaxExpiresDays() + " 天");
        }
        return LocalDateTime.now().plusDays(expiresInDays);
    }

    private String normalizeName(String name) {
        String trimmed = trimToNull(name);
        if (trimmed == null) {
            throw new BizException(40030, "主体名不能为空");
        }
        if (!NAME_PATTERN.matcher(trimmed).matches()) {
            throw new BizException(40030, "主体名只能包含字母、数字、中文、点、下划线、中划线和 @，最长 64 字符");
        }
        return trimmed;
    }

    private ApiKeyCreatedView created(ApiKeyRecord record, String raw) {
        ApiKeyCreatedView view = new ApiKeyCreatedView();
        view.setKeyId(record.getKeyId());
        view.setName(record.getName());
        view.setKey(raw);
        view.setKeyPrefix(record.getKeyPrefix());
        view.setAdmin(isAdmin(record));
        SessionType type = sessionTypeOf(record);
        view.setSessionType(type.name());
        view.setSessionTtlMinutes(sessionPolicy.ttlMinutesOf(type));
        view.setExpiresAt(record.getExpiresAt() == null ? null : record.getExpiresAt().format(TS));
        view.setNotice("明文只显示这一次，关掉就取不回来了；用不上时记得停用或删除");
        return view;
    }

    private ApiKeyView toView(ApiKeyRecord record) {
        ApiKeyView view = new ApiKeyView();
        view.setKeyId(record.getKeyId());
        view.setName(record.getName());
        view.setKeyPrefix(record.getKeyPrefix());
        view.setAdmin(isAdmin(record));
        fillSession(view, sessionTypeOf(record));
        int status = statusOf(record);
        view.setStatus(status);
        view.setDeleted(status == STATUS_DELETED);
        view.setExpired(isExpired(record));
        view.setSource(SOURCE_DB);
        view.setRevocable(true);
        view.setExpiresAt(record.getExpiresAt() == null ? null : record.getExpiresAt().format(TS));
        view.setCreatedBy(record.getCreatedBy());
        view.setCreateTime(record.getCreateTime() == null ? null : record.getCreateTime().format(TS));
        view.setLastUsedTime(record.getLastUsedTime() == null ? null : record.getLastUsedTime().format(TS));
        view.setDeleteTime(record.getDeleteTime() == null ? null : record.getDeleteTime().format(TS));
        view.setRemark(record.getRemark());
        return view;
    }

    private boolean isExpired(ApiKeyRecord record) {
        return record.getExpiresAt() != null && !record.getExpiresAt().isAfter(LocalDateTime.now());
    }

    private String generateKey() {
        byte[] bytes = new byte[KEY_BYTES];
        RANDOM.nextBytes(bytes);
        return "ft_" + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /**
     * SHA-256 十六进制。
     *
     * <p>这里不用 bcrypt/argon2：Key 是 256 位随机串，不存在字典攻击；
     * 慢哈希只会给每个认证请求平白加几毫秒，属于把成本加在自己身上。</p>
     *
     * @param raw 明文
     * @return 64 位十六进制
     */
    public static String sha256Hex(String raw) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(raw.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            // 标准库一定有 SHA-256，走到这里说明 JRE 被裁过
            throw new IllegalStateException("当前 JRE 不支持 SHA-256", e);
        }
    }

    private String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /**
     * 认证结果。source 决定审计里的 authMode：配置 Key 记 KEY，库 Key 记 KEY_DB。
     *
     * @param name        主体名
     * @param admin       是否管理员
     * @param source      CONFIG / DB
     * @param sessionType 会话档位，换票时据此决定票据寿命
     */
    public record Identity(String name, boolean admin, String source, SessionType sessionType) {

        /** 审计用的认证方式标记 */
        public String authMode() {
            return SOURCE_DB.equals(source) ? MODE_DB_KEY : "KEY";
        }
    }
}
