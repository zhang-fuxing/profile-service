package com.zhangfuxing.profileservice.gateway.render;

import com.zhangfuxing.profileservice.gateway.model.ResponseDefinition;
import com.zhangfuxing.profileservice.gateway.request.GatewayRequestContext;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;

/**
 * 响应体渲染器扩展点。新增一种响应类型只需实现该接口并注册为 Spring Bean，
 * 配置中写 {@code type: <type()>} 即可生效。
 */
public interface BodyRenderer {

    /** 配置中的 type 值，小写。 */
    String type();

    /** 默认 Content-Type，可为 null（例如 echo 需要沿用请求的 Content-Type）。 */
    String defaultContentType();

    /** 是否为文本响应（决定是否追加 charset）。 */
    default boolean textual() {
        return true;
    }

    void render(ResponseDefinition definition,
                GatewayRequestContext context,
                HttpServletResponse response) throws IOException;
}
