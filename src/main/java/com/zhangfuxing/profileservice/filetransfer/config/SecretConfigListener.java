package com.zhangfuxing.profileservice.filetransfer.config;

import org.springframework.boot.context.event.ApplicationEnvironmentPreparedEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.core.Ordered;

/**
 * 在 Environment 准备好的时候把配置密文解开。
 *
 * <p><b>为什么不用 spring.factories 注册 EnvironmentPostProcessor</b>：Spring Boot 打可执行 jar 时
 * 会把项目里的 {@code META-INF/} 挪到 jar 根目录，而 SpringFactoriesLoader 只在类路径
 * （{@code BOOT-INF/classes}）里找 {@code META-INF/spring.factories}——注册项在小规模测试里看着正常，
 * 打成 fat jar 后静默失效，现象是「配置里明明是密文，服务却拿密文当 API Key 用，一律 401」。
 * 直接在 {@code main} 里显式注册 listener，不依赖任何隐式发现机制。</p>
 *
 * <p><b>时机</b>：{@link EnvironmentPostProcessorApplicationListener} 的 order 是
 * {@code HIGHEST_PRECEDENCE + 10}，它负责跑完全部 EPP（含 ConfigData 的 YAML 加载）；
 * 本类取 {@code LOWEST_PRECEDENCE}，排在它后面，看到的就是合并完 profile 的最终配置，
 * 而 {@code @ConfigurationProperties} 绑定与 DataSource 初始化都在更晚的 bean 阶段。</p>
 */
public class SecretConfigListener implements ApplicationListener<ApplicationEnvironmentPreparedEvent>, Ordered {

    /** 实际加解密逻辑复用 EPP，避免两套实现走样 */
    private final SecretEnvironmentPostProcessor delegate = new SecretEnvironmentPostProcessor();

    @Override
    public void onApplicationEvent(ApplicationEnvironmentPreparedEvent event) {
        delegate.postProcessEnvironment(event.getEnvironment(), event.getSpringApplication());
    }

    @Override
    public int getOrder() {
        // 必须晚于 EnvironmentPostProcessorApplicationListener，否则配置还没加载完
        return Ordered.LOWEST_PRECEDENCE;
    }
}
