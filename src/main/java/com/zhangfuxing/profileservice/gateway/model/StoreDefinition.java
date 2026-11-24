package com.zhangfuxing.profileservice.gateway.model;

/**
 * 有状态 CRUD 配置：把请求落到指定内存集合，响应模板可用 ${store.item} / ${store.items} / ${store.count}。
 */
public class StoreDefinition {

    /** 集合名，如 profiles。 */
    private String name;

    /** list | get | create | update | delete。 */
    private String operation = "list";

    /** 读取/删除时用于定位记录的参数名（PATH/QUERY/HEADER 均可）。 */
    private String key = "id";

    /** 创建时写入的 id 字段名，缺省 id。 */
    private String idField = "id";

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getOperation() {
        return operation;
    }

    public void setOperation(String operation) {
        this.operation = operation;
    }

    public String getKey() {
        return key;
    }

    public void setKey(String key) {
        this.key = key;
    }

    public String getIdField() {
        return idField;
    }

    public void setIdField(String idField) {
        this.idField = idField;
    }
}
