package com.zhangfuxing.profileservice.gateway.model;

import java.util.ArrayList;
import java.util.List;

/**
 * 场景（mock 剧本）：条件命中时用本场景的响应与延迟替代默认响应。
 * 多个场景按配置顺序匹配，先命中先生效。
 */
public class ScenarioDefinition {

    /** 场景名，仅用于可读性与 OpenAPI 说明。 */
    private String name;

    private String description;

    /** 本场景延迟（毫秒）；不填则沿用接口级 delay-ms。 */
    private Long delayMs;

    /** 命中条件，全部满足才命中。 */
    private List<ConditionDefinition> when = new ArrayList<>();

    /** 命中后的响应；为空表示只改延迟、响应仍用接口默认。 */
    private ResponseDefinition response;

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public Long getDelayMs() {
        return delayMs;
    }

    public void setDelayMs(Long delayMs) {
        this.delayMs = delayMs;
    }

    public List<ConditionDefinition> getWhen() {
        return when;
    }

    public void setWhen(List<ConditionDefinition> when) {
        this.when = when == null ? new ArrayList<>() : when;
    }

    public ResponseDefinition getResponse() {
        return response;
    }

    public void setResponse(ResponseDefinition response) {
        this.response = response;
    }
}
