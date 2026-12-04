package com.zhangfuxing.profileservice;

import com.kingshine.filetransfer.config.SecretConfigListener;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * profile-service 启动类。
 *
 * <p>本服务是一个「配置驱动」的 HTTP 服务：接口路径、请求方法、入参、请求头、响应体全部由
 * {@code gateway.endpoint-files} 指向的 YAML 描述，运行时动态注册路由，无需为每个接口编写 Controller。</p>
 *
 * <p>文件传输模块（{@code modules.transfer.enabled=true}）复用同一个进程与端口，挂在
 * {@code /transfer} 前缀下；关闭时它的装配类不生效，行为与纯网关服务完全一致。</p>
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class ProfileServiceApplication {

    public static void main(String[] args) {
        SpringApplication application = new SpringApplication(ProfileServiceApplication.class);
        // 传输模块支持配置里的 ENC(...) 密文；显式注册，不依赖 spring.factories 的隐式发现。
        // 没有密文时这个监听器只做一次属性源扫描，直接返回，不影响启动耗时。
        application.addListeners(new SecretConfigListener());
        application.run(args);
    }
}
