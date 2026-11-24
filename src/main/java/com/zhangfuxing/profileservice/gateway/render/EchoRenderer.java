package com.zhangfuxing.profileservice.gateway.render;

import com.zhangfuxing.profileservice.gateway.model.ResponseDefinition;
import com.zhangfuxing.profileservice.gateway.request.GatewayRequestContext;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;

import java.io.IOException;

/**
 * 回显请求体，用于联调「上游会把我的报文原样返回」这类场景。
 * Content-Type 默认沿用请求的 Content-Type。
 */
@Component
public class EchoRenderer implements BodyRenderer {

    @Override
    public String type() {
        return "echo";
    }

    @Override
    public String defaultContentType() {
        return null;
    }

    @Override
    public void render(ResponseDefinition definition,
                       GatewayRequestContext context,
                       HttpServletResponse response) throws IOException {
        if (response.getContentType() == null) {
            String requestContentType = context.request().getContentType();
            response.setContentType(requestContentType == null ? "application/octet-stream" : requestContentType);
        }
        byte[] body = context.rawBody();
        if (body != null && body.length > 0) {
            response.setContentLength(body.length);
            response.getOutputStream().write(body);
        }
    }
}
