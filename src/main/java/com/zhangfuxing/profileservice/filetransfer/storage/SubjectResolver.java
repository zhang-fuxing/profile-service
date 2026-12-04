package com.zhangfuxing.profileservice.filetransfer.storage;

import com.zhangfuxing.profileservice.filetransfer.web.AuthContext;
import com.zhangfuxing.profileservice.filetransfer.config.FileStorageProperties;
import com.zhangfuxing.profileservice.filetransfer.web.ClientIpResolver;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Component;

/**
 * 解析「资源归属主体」。
 *
 * <p>限速和配额都要回答「这是谁在用」，而鉴权回答的是「能不能进」。两者不是一回事：
 * 配置文件里所有人共用一把 API Key 时，按 Key 计量等于给整个系统限速，没有意义。
 * 所以把主体抽出来，默认按 IP，将来给每个调用方发独立 Key 时改配置即可。</p>
 *
 * <p>IP 从 {@link ClientIpResolver} 取，那里是地址的唯一入口，也是换获取策略时唯一要改的地方。</p>
 */
@Component
public class SubjectResolver {

    private final FileStorageProperties properties;

    private final ClientIpResolver clientIps;

    public SubjectResolver(FileStorageProperties properties, ClientIpResolver clientIps) {
        this.properties = properties;
        this.clientIps = clientIps;
    }

    /** 主体键，用于限速与配额的账本 */
    public String resolve(HttpServletRequest request) {
        return subjectOf(clientIps.resolve(request), AuthContext.of(request).name());
    }

    /** 拆开提供，便于非 Web 线程（定时任务、异步）复用同一套规则 */
    public String subjectOf(String ip, String principal) {
        String mode = properties.getSubject() == null ? "ip" : properties.getSubject().trim().toLowerCase();
        return switch (mode) {
            case "api-key" -> "key:" + principal;
            case "ip-key" -> ip + "|" + principal;
            default -> ip;
        };
    }
}
