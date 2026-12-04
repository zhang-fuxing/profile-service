package com.zhangfuxing.profileservice.gateway.model;

import java.util.ArrayList;
import java.util.List;

/**
 * 一个 YAML 接口描述文件的根结构。
 */
public class EndpointFile {

    /** 文件版本号，便于多人协作时标注契约版本，可为空。 */
    private String version;

    /** 本文件声明、供端点引用的数据源；同名数据源在多个文件间冲突会报配置错误。 */
    private List<DatasourceDefinition> datasources = new ArrayList<>();

    private List<EndpointDefinition> endpoints = new ArrayList<>();

    public String getVersion() {
        return version;
    }

    public void setVersion(String version) {
        this.version = version;
    }

    public List<DatasourceDefinition> getDatasources() {
        return datasources;
    }

    public void setDatasources(List<DatasourceDefinition> datasources) {
        this.datasources = datasources == null ? new ArrayList<>() : datasources;
    }

    public List<EndpointDefinition> getEndpoints() {
        return endpoints;
    }

    public void setEndpoints(List<EndpointDefinition> endpoints) {
        this.endpoints = endpoints == null ? new ArrayList<>() : endpoints;
    }
}
