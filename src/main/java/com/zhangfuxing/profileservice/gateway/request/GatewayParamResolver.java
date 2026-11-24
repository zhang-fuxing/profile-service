package com.zhangfuxing.profileservice.gateway.request;

import com.zhangfuxing.profileservice.gateway.model.EndpointDefinition;
import com.zhangfuxing.profileservice.gateway.model.ParamDefinition;
import com.zhangfuxing.profileservice.gateway.support.GatewayException;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 入参解析与校验：取值 → 默认值 → 必填 → 正则/长度/范围 → 类型转换。
 *
 * <p>校验失败按参数声明的 status/message 返回，便于把「缺少租户头」映射成 401 这类业务语义。</p>
 */
@Component
public class GatewayParamResolver {

    private final ObjectMapper objectMapper;

    public GatewayParamResolver(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public void resolve(GatewayRequestContext context) {
        EndpointDefinition endpoint = context.endpoint();

        for (String header : endpoint.getRequest().getRequiredHeaders()) {
            if (header == null || header.isBlank()) {
                continue;
            }
            String value = context.headers().get(header.trim());
            if (value == null || value.isBlank()) {
                throw new GatewayException(400, "HEADER_REQUIRED",
                        "缺少必填请求头 " + header);
            }
            context.params().putIfAbsent(header.trim(), value);
        }

        for (ParamDefinition param : endpoint.getRequest().getParams()) {
            if (param == null || param.getName() == null || param.getName().isBlank()) {
                continue;
            }
            String raw = context.stringValue(param.getIn(), param.getName());
            if (raw != null && param.isTrim()) {
                raw = raw.trim();
            }
            if ((raw == null || raw.isEmpty()) && param.getDefaultValue() != null) {
                raw = param.getDefaultValue();
                if (param.isTrim()) {
                    raw = raw.trim();
                }
            }
            if (raw == null || raw.isEmpty()) {
                if (param.isRequired()) {
                    throw violation(param, "PARAM_REQUIRED", "缺少必填参数 " + describe(param));
                }
                continue;
            }

            checkPattern(param, raw);
            checkLength(param, raw);
            Object converted = convert(param, raw);
            checkRange(param, converted);
            context.params().put(param.getName(), converted);
        }
    }

    private void checkPattern(ParamDefinition param, String raw) {
        Pattern pattern = param.compiledPattern();
        if (pattern == null) {
            return;
        }
        Matcher matcher = pattern.matcher(raw);
        if (!matcher.matches()) {
            throw violation(param, "PARAM_PATTERN",
                    "参数 " + describe(param) + " 格式不正确，需匹配 " + param.getPattern());
        }
    }

    private void checkLength(ParamDefinition param, String raw) {
        if (param.getMinLength() != null && raw.length() < param.getMinLength()) {
            throw violation(param, "PARAM_LENGTH",
                    "参数 " + describe(param) + " 长度不能小于 " + param.getMinLength());
        }
        if (param.getMaxLength() != null && raw.length() > param.getMaxLength()) {
            throw violation(param, "PARAM_LENGTH",
                    "参数 " + describe(param) + " 长度不能大于 " + param.getMaxLength());
        }
    }

    private void checkRange(ParamDefinition param, Object value) {
        if (param.getMin() == null && param.getMax() == null) {
            return;
        }
        if (!(value instanceof Number number)) {
            return;
        }
        double actual = number.doubleValue();
        if (param.getMin() != null && actual < param.getMin()) {
            throw violation(param, "PARAM_RANGE",
                    "参数 " + describe(param) + " 不能小于 " + param.getMin());
        }
        if (param.getMax() != null && actual > param.getMax()) {
            throw violation(param, "PARAM_RANGE",
                    "参数 " + describe(param) + " 不能大于 " + param.getMax());
        }
    }

    private Object convert(ParamDefinition param, String raw) {
        try {
            return switch (param.getType() == null ? com.zhangfuxing.profileservice.gateway.model.ParamType.STRING : param.getType()) {
                case STRING -> raw;
                case INT -> Integer.valueOf(raw);
                case LONG -> Long.valueOf(raw);
                case DOUBLE -> Double.valueOf(raw);
                case BOOLEAN -> parseBoolean(raw);
                case DATE -> parseDate(param, raw);
                case DATETIME -> parseDateTime(param, raw);
                case JSON -> objectMapper.convertValue(objectMapper.readTree(raw), Object.class);
            };
        } catch (GatewayException ex) {
            throw ex;
        } catch (Exception ex) {
            throw violation(param, "PARAM_TYPE",
                    "参数 " + describe(param) + " 无法转换为 " + param.getType() + ": " + raw);
        }
    }

    private Boolean parseBoolean(String raw) {
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "true", "1", "yes", "on" -> Boolean.TRUE;
            case "false", "0", "no", "off" -> Boolean.FALSE;
            default -> throw new IllegalArgumentException("不是合法的布尔值");
        };
    }

    private LocalDate parseDate(ParamDefinition param, String raw) {
        DateTimeFormatter formatter = param.getFormat() == null || param.getFormat().isBlank()
                ? DateTimeFormatter.ISO_LOCAL_DATE
                : DateTimeFormatter.ofPattern(param.getFormat());
        return LocalDate.parse(raw, formatter);
    }

    private LocalDateTime parseDateTime(ParamDefinition param, String raw) {
        DateTimeFormatter formatter = param.getFormat() == null || param.getFormat().isBlank()
                ? DateTimeFormatter.ISO_LOCAL_DATE_TIME
                : DateTimeFormatter.ofPattern(param.getFormat());
        return LocalDateTime.parse(raw, formatter);
    }

    private GatewayException violation(ParamDefinition param, String code, String defaultMessage) {
        int status = param.getStatus() == null ? 400 : param.getStatus();
        String message = param.getMessage() == null || param.getMessage().isBlank()
                ? defaultMessage : param.getMessage();
        return new GatewayException(status, code, message);
    }

    private String describe(ParamDefinition param) {
        String location = param.getIn() == null
                ? "query" : param.getIn().name().toLowerCase(Locale.ROOT);
        return "\"" + param.getName() + "\"(" + location + ")";
    }
}
