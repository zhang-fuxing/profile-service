package com.zhangfuxing.profileservice.filetransfer.config;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.PropertySource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 启动时把配置里形如 {@code ENC(...)} 的值解密成明文。
 *
 * <p><b>为什么在 Environment 阶段做</b>：所有 YAML / 命令行 / 环境变量在
 * {@code ConfigDataEnvironmentPostProcessor} 阶段就已经合并进 Environment，而
 * {@code @ConfigurationProperties} 绑定、DataSource 初始化都在那之后。把替换放在这里，
 * 业务代码完全感知不到加密：它读到的仍然是普通字符串。</p>
 *
 * <p><b>为什么不是「全量加密」</b>：只有以 {@code ENC(} 开头的值才会被处理，其余原样保留。
 * 这样可以从最敏感的一两项开始逐项迁移，也不影响「仓库拉下来 h2 直接能跑」的体验；
 * 反过来，如果强制全部解密，任何一处漏配都会让应用起不来。</p>
 *
 * <p><b>主密码不收在配置文件里</b>：那是把钥匙和锁放在同一个盒子。只认环境变量、
 * {@code -D} 参数和独立的密钥文件，见 {@link #resolveMaster()}。</p>
 */
public class SecretEnvironmentPostProcessor implements EnvironmentPostProcessor, Ordered {

    private static final Log LOGGER = LogFactory.getLog(SecretEnvironmentPostProcessor.class);

    /** 直接给主密码的系统属性（-D 参数） */
    static final String PROP_KEY = "ft.secret-key";

    /** 主密码所在文件的系统属性 */
    static final String PROP_KEY_FILE = "ft.secret-key-file";

    /** 直接给主密码的环境变量 */
    static final String ENV_KEY = "FT_SECRET_KEY";

    /** 主密码文件路径的环境变量 */
    static final String ENV_KEY_FILE = "FT_SECRET_KEY_FILE";

    /** 默认密钥文件，相对当前工作目录；已加进 .gitignore */
    static final String DEFAULT_KEY_FILE = "config/master.key";

    /**
     * 扫描 Environment 并就地解密。
     *
     * @param environment 当前环境（此时所有配置源都已加载）
     * @param application 启动对象，本处理器用不到
     * @throws IllegalStateException 有密文但没配主密码，或有密文解不开——两种情况都必须让启动失败
     */
    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        List<EncryptedEntry> entries = scan(environment);
        if (entries.isEmpty()) {
            return;
        }
        char[] master = resolveMaster();
        if (master == null) {
            throw new IllegalStateException(missingMasterMessage(entries));
        }
        try {
            // 先全部解密再替换：中间任何一项解不开就整体失败，不会出现「一半明文一半密文」的状态
            Map<String, Map<String, Object>> plainBySource = new LinkedHashMap<>();
            for (EncryptedEntry entry : entries) {
                String plain;
                try {
                    plain = SecretCipher.decrypt(entry.raw(), master);
                } catch (RuntimeException e) {
                    // 带上配置项名字：几百行 YAML 里不指名道姓，运维只能一个个试
                    throw new IllegalStateException("配置项 " + entry.name() + " 解密失败：" + e.getMessage(), e);
                }
                plainBySource.computeIfAbsent(entry.sourceName(), key -> new LinkedHashMap<>())
                        .putIfAbsent(entry.name(), plain);
            }
            for (Map.Entry<String, Map<String, Object>> item : plainBySource.entrySet()) {
                replaceSource(environment, item.getKey(), item.getValue());
            }
            LOGGER.info("配置解密完成：共 " + entries.size() + " 项（" + namesOf(entries) + "）");
        } finally {
            // 主密码用完即抹，别在堆里躺到进程结束
            Arrays.fill(master, '\0');
        }
    }

    /**
     * 用「明文副本」整体替换掉原配置源，保持它在属性源列表里的位置。
     *
     * <p><b>为什么不就地改 map</b>：YAML 加载出来的是 {@code OriginTrackedMapPropertySource}，
     * 内部是 {@code Collections.unmodifiableMap}，put 直接抛
     * {@code UnsupportedOperationException}。</p>
     *
     * <p><b>为什么不用 addFirst 挂一个新的高优先级源</b>：那样 {@code name}、{@code admin}
     * 这些**没加密的同级属性**还留在原源里，{@code @ConfigurationProperties} 绑定 list 时
     * 两个源各拿一半，实测会绑出「key 为空」的 Key 对象，启动直接失败。整体替换保持
     * 结构与优先级完全不变，绑定行为和明文配置一模一样。</p>
     *
     * @param environment 当前环境
     * @param sourceName  原配置源名
     * @param overrides   该源里要替换成明文的项
     */
    private void replaceSource(ConfigurableEnvironment environment, String sourceName,
                               Map<String, Object> overrides) {
        PropertySource<?> origin = environment.getPropertySources().get(sourceName);
        if (!(origin instanceof EnumerablePropertySource<?> enumerable)) {
            return;
        }
        Map<String, Object> copy = new LinkedHashMap<>();
        for (String name : enumerable.getPropertyNames()) {
            // 走 getProperty 而不是 getSource()：后者拿到的是 OriginTrackedValue 包装
            copy.put(name, enumerable.getProperty(name));
        }
        copy.putAll(overrides);
        environment.getPropertySources().replace(sourceName, new MapPropertySource(sourceName, copy));
    }

    /**
     * 找出所有待解密的配置项。
     *
     * <p><b>读值必须走 {@code getProperty(name)}，不能直接遍历 source map</b>：YAML 加载出来的是
     * {@code OriginTrackedMapPropertySource}，它的 source 里存的是 {@code OriginTrackedValue}
     * 包装对象（记录这个值来自哪个文件的哪一行），直接 {@code getSource()} 拿到的不是 String，
     * 解密会一个都扫不到——而 {@code getProperty()} 会先拆包。</p>
     *
     * <p>只处理 {@link MapPropertySource}（YAML、properties、命令行参数都是它的子类），
     * 因为解密后要写回它的 source；{@code RandomValuePropertySource} 之类本来就不该出现密文。</p>
     *
     * @param environment 当前环境
     * @return 待解密项，保持配置源原有顺序
     */
    private List<EncryptedEntry> scan(ConfigurableEnvironment environment) {
        List<EncryptedEntry> found = new ArrayList<>();
        for (PropertySource<?> propertySource : environment.getPropertySources()) {
            if (!(propertySource instanceof EnumerablePropertySource<?> enumerable)) {
                continue;
            }
            for (String name : enumerable.getPropertyNames()) {
                Object value = enumerable.getProperty(name);
                if (!(value instanceof String text)) {
                    continue;
                }
                String trimmed = text.trim();
                if (!SecretCipher.isEncrypted(trimmed) || isMasterKey(name)) {
                    continue;
                }
                found.add(new EncryptedEntry(propertySource.getName(), name, trimmed));
            }
        }
        return found;
    }

    /**
     * 主密码自己不能被当成密文去解（否则会套娃）。
     *
     * @param name 配置项名
     * @return true 表示这是主密码相关项，跳过
     */
    private boolean isMasterKey(String name) {
        return PROP_KEY.equals(name) || PROP_KEY_FILE.equals(name);
    }

    /**
     * 按优先级取主密码：{@code -D} 参数 → 环境变量 → 密钥文件。
     *
     * <p>刻意<b>不</b>读配置文件的 {@code ft.secret-key}：能写进 application.yml 的密码，
     * 和密文是同一份泄露面，加密就白做了。</p>
     *
     * @return 主密码字符数组，未配置返回 null；调用方负责抹零
     */
    private char[] resolveMaster() {
        String direct = firstNonBlank(System.getProperty(PROP_KEY), System.getenv(ENV_KEY));
        if (direct != null) {
            return direct.toCharArray();
        }
        String explicitFile = firstNonBlank(System.getProperty(PROP_KEY_FILE), System.getenv(ENV_KEY_FILE));
        Path keyFile = explicitFile == null ? Path.of(DEFAULT_KEY_FILE) : Path.of(explicitFile);
        if (!Files.isReadable(keyFile)) {
            return null;
        }
        try {
            String content = Files.readString(keyFile, StandardCharsets.UTF_8).trim();
            if (content.isEmpty()) {
                LOGGER.warn("密钥文件是空的：" + keyFile.toAbsolutePath());
                return null;
            }
            LOGGER.info("主密码来自密钥文件：" + keyFile.toAbsolutePath());
            return content.toCharArray();
        } catch (IOException e) {
            LOGGER.warn("读取密钥文件失败：" + keyFile.toAbsolutePath() + " - " + e.getMessage());
            return null;
        }
    }

    /**
     * 拼「缺主密码」的报错信息。
     *
     * <p>这条信息是运维唯一能看到的线索，所以要写清：哪几项是密文、三种给主密码的方式、
     * 以及最容易被忽略的那条——主密码不能写进配置文件。</p>
     *
     * @param entries 待解密项
     * @return 异常信息
     */
    private String missingMasterMessage(List<EncryptedEntry> entries) {
        return "配置文件中有 " + entries.size() + " 项 ENC(...) 密文，但没有提供主密码："
                + namesOf(entries) + System.lineSeparator()
                + "  任选一种方式提供：" + System.lineSeparator()
                + "    1) 环境变量     export " + ENV_KEY + "='你的主密码'" + System.lineSeparator()
                + "    2) 启动参数     java -jar app.jar -D" + PROP_KEY + "='你的主密码'（注意放在 -jar 之前）"
                + System.lineSeparator()
                + "    3) 密钥文件     把主密码单独写进 " + DEFAULT_KEY_FILE
                + "（或 -D" + PROP_KEY_FILE + "=/path/to/key）" + System.lineSeparator()
                + "  注意：主密码不能写进 application.yml——那和密文放在同一个文件里，等于没加密。";
    }

    /**
     * 取第一个非空白字符串。
     *
     * @param values 候选值
     * @return 第一个非空白的值（已 trim），全为空返回 null
     */
    private String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value.trim();
            }
        }
        return null;
    }

    /**
     * 把待解密项的配置项名列成一行，便于日志与报错定位。
     *
     * <p>只给名字不给值：报错信息会进日志、被截图、被贴到群里，
     * 密文本身也没必要扩散。</p>
     *
     * @param entries 待解密项
     * @return 形如 {@code a, b, c 等 3 项} 的文本
     */
    private String namesOf(List<EncryptedEntry> entries) {
        int limit = 5;
        String joined = entries.stream().limit(limit).map(EncryptedEntry::name).reduce((a, b) -> a + ", " + b).orElse("");
        return entries.size() > limit ? joined + " 等 " + entries.size() + " 项" : joined;
    }

    /**
     * 越靠后越好：必须等 ConfigData 把所有 YAML / profile 合并完再解。
     *
     * @return 排序值
     */
    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }

    /**
     * 一条待解密的配置。
     *
     * @param sourceName 该值所在的配置源名（解密后整源替换）
     * @param name       配置项名，如 {@code file.storage.auth.keys[0].key}
     * @param raw        原始密文
     */
    private record EncryptedEntry(String sourceName, String name, String raw) {
    }
}
