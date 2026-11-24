package com.zhangfuxing.profileservice.gateway.model;

import java.util.ArrayList;
import java.util.List;

/**
 * 一个 YAML 接口描述文件的根结构。
 */
public class EndpointFile {

    /** 文件版本号，便于多人协作时标注契约版本，可为空。 */
    private String version;

    private List<EndpointDefinition> endpoints = new ArrayList<>();

    public String getVersion() {
        return version;
    }

    public void setVersion(String version) {
        this.version = version;
    }

    public List<EndpointDefinition> getEndpoints() {
        return endpoints;
    }

    public void setEndpoints(List<EndpointDefinition> endpoints) {
        this.endpoints = endpoints == null ? new ArrayList<>() : endpoints;
    }
}
