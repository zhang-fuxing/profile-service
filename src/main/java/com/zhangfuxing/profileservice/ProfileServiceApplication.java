package com.zhangfuxing.profileservice;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * profile-service 启动类。
 *
 * <p>本服务是一个「配置驱动」的 HTTP 服务：接口路径、请求方法、入参、请求头、响应体全部由
 * {@code gateway.endpoint-files} 指向的 YAML 描述，运行时动态注册路由，无需为每个接口编写 Controller。</p>
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class ProfileServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(ProfileServiceApplication.class, args);
    }
}
