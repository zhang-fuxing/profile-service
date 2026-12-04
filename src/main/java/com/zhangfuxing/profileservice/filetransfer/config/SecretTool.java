package com.zhangfuxing.profileservice.filetransfer.config;

import java.io.BufferedReader;
import java.io.Console;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;

/**
 * 生成 / 校验配置密文的命令行工具。
 *
 * <p>不依赖 Spring，所以可以直接对编译产物运行，不需要整个应用上下文。
 * 日常用仓库里的薄封装即可（自动选择 {@code target/classes} 或打好的 jar）：</p>
 * <pre>
 * # 生成密文（主密码走环境变量，别写进命令行——会被 shell history 和进程列表看见）
 * export FT_SECRET_KEY='至少八位的主密码'
 * bin/ftsecret.sh encrypt 'test123!'          # Linux / macOS
 * bin\ftsecret.cmd encrypt 'test123!'      # Windows
 *
 * # 反向验证一段密文解出来是不是原来的值
 * bin/ftsecret.sh decrypt 'ENC(v1:...)'
 * </pre>
 *
 * <p>没有脚本时也可直接调主类：{@code java -cp target/classes com.zhangfuxing.profileservice.filetransfer.config.SecretTool encrypt 'test123!'}。</p>
 *
 * <p>主密码优先取环境变量 {@code FT_SECRET_KEY}；没有就交互输入（不回显）。
 * 明文也可以不给，改为交互输入，避免带参数的调用留在 shell 历史里。</p>
 */
public final class SecretTool {

    /** 环境变量名，与应用启动时读的是同一个 */
    private static final String MASTER_ENV = "FT_SECRET_KEY";

    /** keygen 生成的随机字节数：32 字节 = 256 位熵，base64url 后 43 个字符 */
    private static final int MASTER_BYTES = 32;

    private static final SecureRandom RANDOM = new SecureRandom();

    private SecretTool() {
    }

    /**
     * 入口。
     *
     * @param args {@code encrypt|decrypt [值]}；值省略则交互输入
     */
    public static void main(String[] args) {
        if (args.length == 0) {
            usage();
            System.exit(2);
            return;
        }
        String action = args[0];
        if ("keygen".equalsIgnoreCase(action)) {
            keygen();
            return;
        }
        String value = args.length > 1 ? String.join(" ", Arrays.copyOfRange(args, 1, args.length)) : null;

        char[] master = readMaster();
        try {
            if ("encrypt".equalsIgnoreCase(action)) {
                String plain = value != null ? value : readLine("明文（留空表示空字符串）: ", false);
                String wrapped = SecretCipher.encrypt(plain == null ? "" : plain, master);
                System.out.println();
                System.out.println(wrapped);
                System.out.println();
                System.out.println("把它贴到配置文件对应项（保留引号，YAML 里含括号的标量建议整体加单引号）：");
                System.out.println("  key: '" + wrapped + "'");
                System.out.println("启动时用同一个主密码：export " + MASTER_ENV + "='...'（或 -Dft.secret-key=...）");
            } else if ("decrypt".equalsIgnoreCase(action)) {
                String wrapped = value != null ? value : readLine("密文 ENC(...): ", false);
                System.out.println(SecretCipher.decrypt(wrapped.trim(), master));
            } else {
                usage();
                System.exit(2);
            }
        } catch (RuntimeException e) {
            System.err.println("失败：" + e.getMessage());
            System.exit(1);
        } finally {
            Arrays.fill(master, '\0');
        }
    }

    /**
     * 生成一个主密码。
     *
     * <p>用 {@link SecureRandom} 取 32 字节（256 位熵）再转 base64url 无填充，
     * 得到 43 个字符。选 base64url 是为了字符集只有 {@code A-Za-z0-9-_}：
     * 没有引号、反斜杠、空格，塞进环境变量、YAML、shell 都不用转义。</p>
     *
     * <p>不需要读现有主密码——这是「第一次开始用加密」时的那一步。</p>
     */
    private static void keygen() {
        byte[] raw = new byte[MASTER_BYTES];
        RANDOM.nextBytes(raw);
        String key = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        Arrays.fill(raw, (byte) 0);
        System.out.println();
        System.out.println(key);
        System.out.println();
        System.out.println("共 " + key.length() + " 个字符（256 位随机），三种存放方式任选一种：");
        System.out.println("  环境变量   export " + MASTER_ENV + "='" + key + "'");
        System.out.println("  密钥文件   printf '%s' '" + key + "' > config/master.key");
        System.out.println("             Windows: echo " + key + "> config\\master.key");
        System.out.println("  启动参数   java -Dft.secret-key='" + key + "' -jar app.jar（必须放在 -jar 之前）");
        System.out.println();
        System.out.println("注意：这个值丢了，所有 ENC(...) 密文都解不开；泄露了，等于所有密文都明文。");
        System.out.println("建议存进密码管理器，并确认 config/master.key 已被 .gitignore 忽略。");
    }

    /**
     * 读主密码：环境变量优先，其次交互输入。
     *
     * @return 主密码字符数组，调用方负责在用完后抹零
     */
    private static char[] readMaster() {
        String fromEnv = System.getenv(MASTER_ENV);
        if (fromEnv != null && !fromEnv.isBlank()) {
            return fromEnv.trim().toCharArray();
        }
        String typed = readLine("主密码（未设置 " + MASTER_ENV + "，此处输入不回显）: ", true);
        if (typed == null || typed.isEmpty()) {
            System.err.println("没有主密码，无法继续。请设置环境变量 " + MASTER_ENV + " 后重试。");
            System.exit(2);
        }
        return typed.toCharArray();
    }

    /**
     * 从控制台读一行。
     *
     * @param prompt 提示语
     * @param secret true 表示不回显（有 Console 时生效；管道输入时只能明文读）
     * @return 读到的内容，去掉了首尾空白；读到流末尾返回 null
     */
    private static String readLine(String prompt, boolean secret) {
        Console console = System.console();
        if (console != null) {
            if (secret) {
                char[] chars = console.readPassword("%s", prompt);
                return chars == null ? null : new String(chars).trim();
            }
            return console.readLine("%s", prompt);
        }
        // IDE / 管道场景没有 Console：退化为读标准输入，此时不回显做不到，提示一下
        System.out.print(prompt);
        System.out.flush();
        try {
            BufferedReader reader = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
            String line = reader.readLine();
            return line == null ? null : line.trim();
        } catch (IOException e) {
            return null;
        }
    }

    /** 打印用法 */
    private static void usage() {
        System.out.println("""
                用法：
                  bin\\ftsecret.cmd keygen              生成一个新的主密码
                  bin\\ftsecret.cmd encrypt [明文]      加密
                  bin\\ftsecret.cmd decrypt [密文]      解密，用来核对一段密文
                  bin/ftsecret.sh ...                   Linux / macOS 同理

                等价于：java -cp target/classes com.zhangfuxing.profileservice.filetransfer.config.SecretTool <keygen|encrypt|decrypt> [值]

                encrypt / decrypt 的主密码取环境变量 FT_SECRET_KEY（推荐，别写进命令行）；没有则交互输入。
                生成的密文形如 ENC(v1:...)，直接贴到 application.yml 对应项即可。
                """);
    }
}
