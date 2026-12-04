package com.zhangfuxing.profileservice.gateway.request;

import org.springframework.util.StringUtils;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;
import org.xml.sax.helpers.DefaultHandler;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * XML 请求体解析：DOM → Map/List 树，供 {@code in: XML} 的参数按路径取值。
 *
 * <p>转换规则（与 {@code XmlWriter} 对称）：</p>
 * <ul>
 *     <li>元素名是键，同名兄弟元素合并为列表</li>
 *     <li>叶子元素取文本（含 CDATA）并去首尾空白</li>
 *     <li>属性以 {@code @名字} 作为键；{@code xmlns*} 声明不进树</li>
 *     <li>命名空间按 localName 匹配，忽略前缀与 URI —— mock 场景不需要 URI 精确区分</li>
 * </ul>
 *
 * <p>SOAP 信封（{@code Envelope/Body/业务元素}）会自动下钻到 Body 下的唯一业务元素，
 * 所以参数可以直接写 {@code InterfaceCode}，不必写成 {@code Body.CallInterface.InterfaceCode}。</p>
 *
 * <p>安全：禁用 DOCTYPE 与外部实体，避免 XXE 读取本机文件。</p>
 */
public final class XmlBodyParser {

    private XmlBodyParser() {
    }

    /**
     * 解析请求体，返回参数根节点（SOAP 场景是 Body 下的业务元素）。
     *
     * @return 空体返回 {@code null}；非法 XML 抛 {@link IllegalArgumentException}
     */
    public static Map<String, Object> parse(byte[] body) {
        if (body == null || body.length == 0) {
            return null;
        }
        Element root = readDocument(body).getDocumentElement();
        if (root == null) {
            return null;
        }
        Object tree = elementValue(root);
        if (!(tree instanceof Map<?, ?> rootMap)) {
            return null;
        }
        Map<String, Object> normalized = stringKeyed(rootMap);
        if (!"Envelope".equalsIgnoreCase(localName(root.getTagName()))) {
            return normalized;
        }
        Object soapBody = normalized.get("Body");
        if (!(soapBody instanceof Map<?, ?> bodyMap)) {
            return normalized;
        }
        Map<String, Object> bodyChildren = stringKeyed(bodyMap);
        if (bodyChildren.size() == 1) {
            Object only = bodyChildren.values().iterator().next();
            return only instanceof Map<?, ?> onlyMap ? stringKeyed(onlyMap) : bodyChildren;
        }
        return bodyChildren;
    }

    private static Document readDocument(byte[] body) {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            // XXE 防护：禁止 DOCTYPE、外部实体与外部 schema
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            DocumentBuilder builder = factory.newDocumentBuilder();
            // 默认 ErrorHandler 会往 stderr 打 [Fatal Error]，这里静默处理但仍让解析失败
            builder.setErrorHandler(new DefaultHandler() {
                @Override
                public void error(SAXParseException ex) throws SAXException {
                    throw ex;
                }

                @Override
                public void fatalError(SAXParseException ex) throws SAXException {
                    throw ex;
                }
            });
            return builder.parse(new ByteArrayInputStream(body));
        } catch (Exception ex) {
            throw new IllegalArgumentException(ex.getMessage(), ex);
        }
    }

    private static Object elementValue(Element element) {
        Map<String, Object> attributes = new LinkedHashMap<>();
        NamedNodeMap nodes = element.getAttributes();
        for (int i = 0; i < nodes.getLength(); i++) {
            Node attribute = nodes.item(i);
            if (attribute == null) {
                continue;
            }
            String name = attribute.getNodeName();
            if (!StringUtils.hasText(name) || name.toLowerCase(Locale.ROOT).startsWith("xmlns")) {
                continue;
            }
            attributes.put("@" + name, attribute.getNodeValue());
        }

        Map<String, Object> children = new LinkedHashMap<>();
        StringBuilder text = new StringBuilder();
        NodeList childNodes = element.getChildNodes();
        for (int i = 0; i < childNodes.getLength(); i++) {
            Node child = childNodes.item(i);
            if (child.getNodeType() == Node.ELEMENT_NODE) {
                Element childElement = (Element) child;
                merge(children, localName(childElement.getTagName()), elementValue(childElement));
            } else if (child.getNodeType() == Node.TEXT_NODE
                    || child.getNodeType() == Node.CDATA_SECTION_NODE) {
                text.append(child.getNodeValue());
            }
        }

        if (children.isEmpty()) {
            String value = text.toString().trim();
            if (attributes.isEmpty()) {
                return value;
            }
            if (!value.isEmpty()) {
                attributes.put("#text", value);
            }
            return attributes;
        }

        attributes.forEach(children::putIfAbsent);
        return children;
    }

    @SuppressWarnings("unchecked")
    private static void merge(Map<String, Object> children, String name, Object value) {
        if (!children.containsKey(name)) {
            children.put(name, value);
            return;
        }
        Object existing = children.get(name);
        List<Object> values;
        if (existing instanceof List<?> list) {
            values = (List<Object>) list;
        } else {
            values = new ArrayList<>();
            values.add(existing);
            children.put(name, values);
        }
        values.add(value);
    }

    private static Map<String, Object> stringKeyed(Map<?, ?> source) {
        Map<String, Object> result = new LinkedHashMap<>();
        source.forEach((key, value) -> result.put(String.valueOf(key), value));
        return result;
    }

    private static String localName(String name) {
        if (name == null) {
            return "";
        }
        int colon = name.indexOf(':');
        return colon >= 0 ? name.substring(colon + 1) : name;
    }
}
