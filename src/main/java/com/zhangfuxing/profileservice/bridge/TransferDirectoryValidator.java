package com.zhangfuxing.profileservice.bridge;

import com.zhangfuxing.profileservice.gateway.core.GatewayRegistry;
import com.zhangfuxing.profileservice.gateway.model.DirectoryDefinition;
import com.zhangfuxing.profileservice.gateway.model.EndpointDefinition;
import com.zhangfuxing.profileservice.gateway.model.ResponseDefinition;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * 启动后校验目录端点里的 {@code directory.transfer} 段。
 *
 * <p>放在 Runner 而不是 {@code ConfigValidator}：{@code root-id} 是否存在、是否与安全目录
 * 指向同一路径，需要访问传输模块的运行时对象；{@code ConfigValidator} 是纯静态校验，
 * 拿不到这些 Bean。</p>
 *
 * <p>热加载的配置不会经过这里，但每次请求的 {@code validateResolvedRoot} 会兜住；
 * 启动期校验的价值是让「配置写错」在部署时立刻暴露，而不是等第一个访客点下载。</p>
 */
@Component
@ConditionalOnProperty(prefix = "modules.transfer", name = "enabled", havingValue = "true")
public class TransferDirectoryValidator implements ApplicationRunner {

    private final GatewayRegistry registry;

    private final TransferDirectoryBridge bridge;

    public TransferDirectoryValidator(GatewayRegistry registry, TransferDirectoryBridge bridge) {
        this.registry = registry;
        this.bridge = bridge;
    }

    @Override
    public void run(ApplicationArguments args) {
        for (EndpointDefinition endpoint : registry.snapshot().endpoints()) {
            ResponseDefinition response = endpoint.getResponse();
            DirectoryDefinition directory = response == null ? null : response.getDirectory();
            if (directory != null && directory.isTransferConfigured()) {
                bridge.validate(directory);
            }
        }
    }
}
