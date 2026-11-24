package com.zhangfuxing.profileservice.gateway.render;

import com.zhangfuxing.profileservice.gateway.model.ResponseDefinition;
import com.zhangfuxing.profileservice.gateway.request.GatewayRequestContext;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;

import java.io.IOException;

/**
 * 空响应：只返回状态码与响应头，默认 204。
 */
@Component
public class EmptyRenderer implements BodyRenderer {

    @Override
    public String type() {
        return "empty";
    }

    @Override
    public String defaultContentType() {
        return null;
    }

    @Override
    public boolean textual() {
        return false;
    }

    @Override
    public void render(ResponseDefinition definition,
                       GatewayRequestContext context,
                       HttpServletResponse response) throws IOException {
        // 不写响应体
    }
}
