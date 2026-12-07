package com.zhangfuxing.profileservice;

import com.zhangfuxing.profileservice.filetransfer.config.SecretConfigListener;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurationExcludeFilter;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.context.TypeExcludeFilter;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;

/**
 * profile-service 启动类。
 *
 * <p>本服务是一个「配置驱动」的 HTTP 服务：接口路径、请求方法、入参、请求头、响应体全部由
 * {@code gateway.endpoint-files} 指向的 YAML 描述，运行时动态注册路由，无需为每个接口编写 Controller。</p>
 *
 * <p>文件传输模块（{@code modules.transfer.enabled=true}）复用同一个进程与端口，挂在
 * {@code /transfer} 前缀下；关闭时它的装配类不生效，行为与纯网关服务完全一致。</p>
 *
 * <p><b>为什么这里不写 {@code @SpringBootApplication}：</b>包名统一之后，传输引擎
 * （{@code com.zhangfuxing.profileservice.filetransfer}）落进了本类的默认扫描根，
 * 而 {@code @SpringBootApplication} 没有「排除某个子包」的开关。沿用它的等价三件套
 * （{@code @SpringBootConfiguration} + {@code @EnableAutoConfiguration} + 显式 {@code @ComponentScan}）
 * 才能在扫描时把引擎整包排除掉。排除是必须的：引擎的 {@code AuthFilter}、{@code *Controller}、
 * {@code *Service} 都是组件扫描发现的，一旦被主扫描装进容器，关掉开关也会建表、注册
 * {@code /transfer/api/**} 路由，更糟的是认证过滤器本身靠 {@code FilterRegistrationBean} 才挂上，
 * 会出现「路由在、认证不在」的组合。</p>
 *
 * <p>引擎包只由 {@link com.zhangfuxing.profileservice.transfermodule.TransferModuleConfiguration} 的
 * {@code @ComponentScan} 引入，那条路径带 {@code @ConditionalOnProperty(modules.transfer.enabled)}。</p>
 */
@SpringBootConfiguration
@EnableAutoConfiguration
@ComponentScan(
        basePackages = "com.zhangfuxing.profileservice",
        excludeFilters = {
                // 这两个是 @SpringBootApplication 自带的过滤器，手写扫描时一并带上：
                // TypeExcludeFilter 供测试切片使用，AutoConfigurationExcludeFilter 防止自动配置类被当普通组件扫。
                @ComponentScan.Filter(type = FilterType.CUSTOM, classes = TypeExcludeFilter.class),
                @ComponentScan.Filter(type = FilterType.CUSTOM, classes = AutoConfigurationExcludeFilter.class),
                // 传输引擎整包交给 TransferModuleConfiguration 按开关装配，见类注释。
                @ComponentScan.Filter(type = FilterType.REGEX,
                        pattern = "com\\.zhangfuxing\\.profileservice\\.filetransfer\\..*")
        })
// 只扫网关自己的配置属性；transfer 与 filetransfer 的分别由两个装配类 @EnableConfigurationProperties 显式启用，
// 这样关闭传输模块时不会顺带绑定 file.storage.*。
@ConfigurationPropertiesScan(basePackages = "com.zhangfuxing.profileservice.gateway")
public class ProfileServiceApplication {

    public static void main(String[] args) {
        SpringApplication application = new SpringApplication(ProfileServiceApplication.class);
        // 传输模块支持配置里的 ENC(...) 密文；显式注册，不依赖 spring.factories 的隐式发现。
        // 没有密文时这个监听器只做一次属性源扫描，直接返回，不影响启动耗时。
        application.addListeners(new SecretConfigListener());
        application.run(args);
    }
}
