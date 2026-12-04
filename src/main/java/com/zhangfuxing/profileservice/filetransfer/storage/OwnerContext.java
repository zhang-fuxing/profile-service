package com.zhangfuxing.profileservice.filetransfer.storage;

import com.zhangfuxing.profileservice.filetransfer.web.AuthContext;
import com.zhangfuxing.profileservice.filetransfer.web.ClientIpResolver;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * 当前请求的「资源归属」：谁（主体）从哪个地址上传的。
 *
 * <p>配额账本要按主体累计，审计和运维要看来源地址，两者都要在写文件那一刻确定下来。
 * 这些信息在 Controller 里拿得到，但一路透传到存储层会污染一半的方法签名，
 * 所以从 {@link RequestContextHolder} 里取——同一个线程内必然可用，定时任务等非 Web 线程回落到 {@code system}。</p>
 */
@Component
public class OwnerContext {

    /**
     * 一次写入的归属。
     *
     * @param ip     客户端地址，非 Web 线程为 {@code null}
     * @param subject 计量主体（ip / api-key / ip-key 由配置决定）
     */
    public record Owner(String ip, String subject) {

        public static final Owner SYSTEM = new Owner(null, "system");
    }

    private final SubjectResolver subjects;

    private final ClientIpResolver clientIps;

    public OwnerContext(SubjectResolver subjects, ClientIpResolver clientIps) {
        this.subjects = subjects;
        this.clientIps = clientIps;
    }

    /** 当前请求的归属，取不到上下文时返回 {@link Owner#SYSTEM} */
    public Owner current() {
        RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
        if (!(attributes instanceof ServletRequestAttributes servletAttributes)) {
            return Owner.SYSTEM;
        }
        HttpServletRequest request = servletAttributes.getRequest();
        String ip = clientIps.resolve(request);
        return new Owner(ip, subjects.subjectOf(ip, AuthContext.of(request).name()));
    }
}
