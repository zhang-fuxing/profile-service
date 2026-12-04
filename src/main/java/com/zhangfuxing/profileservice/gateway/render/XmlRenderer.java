package com.zhangfuxing.profileservice.gateway.render;

import com.zhangfuxing.profileservice.gateway.model.ResponseDefinition;
import com.zhangfuxing.profileservice.gateway.request.GatewayRequestContext;
import com.zhangfuxing.profileservice.gateway.request.PlaceholderResolver;
import com.zhangfuxing.profileservice.gateway.support.GatewayException;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;

import java.io.IOException;

/**
 * XML 响应：结构化 xml 节点优先，其次 body 模板。
 */
@Component
public class XmlRenderer implements BodyRenderer {

    private final PlaceholderResolver placeholderResolver;

    private final TemplateRenderer templateRenderer;

    public XmlRenderer(PlaceholderResolver placeholderResolver, TemplateRenderer templateRenderer) {
        this.placeholderResolver = placeholderResolver;
        this.templateRenderer = templateRenderer;
    }

    @Override
    public String type() {
        return "xml";
    }

    @Override
    public String defaultContentType() {
        return "application/xml";
    }

    @Override
    public void render(ResponseDefinition definition,
                       GatewayRequestContext context,
                       HttpServletResponse response) throws IOException {
        String text;
        if (definition.getXml() != null) {
            Object tree = TreeRenderer.render(definition.getXml(), placeholderResolver, context);
            try {
                text = XmlWriter.write(tree, definition.getXmlItemName());
            } catch (IllegalArgumentException ex) {
                throw new GatewayException(500, "INVALID_XML_RESPONSE", ex.getMessage(), ex);
            }
        } else {
            text = templateRenderer.render(definition, context);
        }
        if (text == null) {
            text = "";
        }
        response.getWriter().write(text);
    }
}
