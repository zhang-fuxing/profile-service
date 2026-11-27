package com.zhangfuxing.profileservice.gateway.model;

import java.util.ArrayList;
import java.util.List;

/**
 * 回放时对实际响应做轻量断言：状态码、Content-Type、body 包含/不包含、耗时上限。
 */
public class AssertionDefinition {

    /** 期望状态码；为空不校验。 */
    private Integer status;

    /** 期望 Content-Type（忽略大小写，比较时忽略 charset 等参数）；为空不校验。 */
    private String contentType;

    /** 响应体必须包含的文本，全部命中才通过。 */
    private List<String> bodyContains = new ArrayList<>();

    /** 响应体不能包含的文本，任一命中即失败。 */
    private List<String> bodyNotContains = new ArrayList<>();

    /** 最大允许耗时（毫秒）；为空不校验。 */
    private Long maxDurationMs;

    public boolean isConfigured() {
        return status != null
                || (contentType != null && !contentType.isBlank())
                || !bodyContains().isEmpty()
                || !bodyNotContains().isEmpty()
                || maxDurationMs != null;
    }

    public Integer getStatus() {
        return status;
    }

    public void setStatus(Integer status) {
        this.status = status;
    }

    public String getContentType() {
        return contentType;
    }

    public void setContentType(String contentType) {
        this.contentType = contentType;
    }

    public List<String> bodyContains() {
        return bodyContains == null ? List.of() : bodyContains;
    }

    public List<String> getBodyContains() {
        return bodyContains;
    }

    public void setBodyContains(List<String> bodyContains) {
        this.bodyContains = bodyContains == null ? new ArrayList<>() : bodyContains;
    }

    public List<String> bodyNotContains() {
        return bodyNotContains == null ? List.of() : bodyNotContains;
    }

    public List<String> getBodyNotContains() {
        return bodyNotContains;
    }

    public void setBodyNotContains(List<String> bodyNotContains) {
        this.bodyNotContains = bodyNotContains == null ? new ArrayList<>() : bodyNotContains;
    }

    public Long getMaxDurationMs() {
        return maxDurationMs;
    }

    public void setMaxDurationMs(Long maxDurationMs) {
        this.maxDurationMs = maxDurationMs;
    }
}
