package com.zhangfuxing.profileservice.gateway.model;

import java.util.ArrayList;
import java.util.List;

/**
 * 一个由配置声明的 HTTP 接口。
 */
public class EndpointDefinition {

    /** 唯一标识，出现在日志、管理端与 OpenAPI 中，必填。 */
    private String id;

    /** 路径，支持 {@code {var}} 与 {@code *}，如 {@code /api/v1/profiles/{id}}，必填。 */
    private String path;

    /** 支持的 HTTP 方法；为空表示不限方法。 */
    private List<String> methods = new ArrayList<>();

    /** 是否启用，默认 true。 */
    private boolean enabled = true;

    /** 接口说明。 */
    private String description;

    /** 分组标签，用于管理端/OpenAPI 归类。 */
    private List<String> tags = new ArrayList<>();

    /** 可接受的请求 Content-Type；为空表示不限。 */
    private List<String> consumes = new ArrayList<>();

    /** 可返回的响应 Content-Type；用于内容协商与 OpenAPI 契约，为空表示不限。 */
    private List<String> produces = new ArrayList<>();

    /** 响应前的人为延迟（毫秒），用于模拟慢接口。 */
    private long delayMs;

    /** 端点级访问控制；为空表示不校验。 */
    private AccessDefinition access;

    /** 回放/校验时使用的响应断言；为空表示不断言。 */
    private AssertionDefinition assertions;

    private RequestDefinition request = new RequestDefinition();

    private ResponseDefinition response = new ResponseDefinition();

    /** 场景剧本，按顺序匹配。 */
    private List<ScenarioDefinition> scenarios = new ArrayList<>();

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getPath() {
        return path;
    }

    public void setPath(String path) {
        this.path = path;
    }

    public List<String> getMethods() {
        return methods;
    }

    public void setMethods(List<String> methods) {
        this.methods = methods == null ? new ArrayList<>() : methods;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public List<String> getTags() {
        return tags;
    }

    public void setTags(List<String> tags) {
        this.tags = tags == null ? new ArrayList<>() : tags;
    }

    public List<String> getConsumes() {
        return consumes;
    }

    public void setConsumes(List<String> consumes) {
        this.consumes = consumes == null ? new ArrayList<>() : consumes;
    }

    public List<String> getProduces() {
        return produces;
    }

    public void setProduces(List<String> produces) {
        this.produces = produces == null ? new ArrayList<>() : produces;
    }

    public long getDelayMs() {
        return delayMs;
    }

    public void setDelayMs(long delayMs) {
        this.delayMs = delayMs;
    }

    public AccessDefinition getAccess() {
        return access;
    }

    public void setAccess(AccessDefinition access) {
        this.access = access;
    }

    public AssertionDefinition getAssertions() {
        return assertions;
    }

    public void setAssertions(AssertionDefinition assertions) {
        this.assertions = assertions;
    }

    public RequestDefinition getRequest() {
        return request == null ? new RequestDefinition() : request;
    }

    public void setRequest(RequestDefinition request) {
        this.request = request;
    }

    public ResponseDefinition getResponse() {
        return response == null ? new ResponseDefinition() : response;
    }

    public void setResponse(ResponseDefinition response) {
        this.response = response;
    }

    public List<ScenarioDefinition> getScenarios() {
        return scenarios;
    }

    public void setScenarios(List<ScenarioDefinition> scenarios) {
        this.scenarios = scenarios == null ? new ArrayList<>() : scenarios;
    }
}
