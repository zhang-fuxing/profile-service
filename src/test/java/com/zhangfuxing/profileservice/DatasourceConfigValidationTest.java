package com.zhangfuxing.profileservice;

import com.zhangfuxing.profileservice.gateway.config.GatewayProperties;
import com.zhangfuxing.profileservice.gateway.model.DatasourceDefinition;
import com.zhangfuxing.profileservice.gateway.model.EndpointDefinition;
import com.zhangfuxing.profileservice.gateway.model.ParamDefinition;
import com.zhangfuxing.profileservice.gateway.model.ParamLocation;
import com.zhangfuxing.profileservice.gateway.model.ResponseDefinition;
import com.zhangfuxing.profileservice.gateway.support.ConfigValidator;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 数据源相关配置校验：引用不存在的数据源、SQL 可写、绑定参数未声明、模板引擎写错都要在启动期报出来。
 */
class DatasourceConfigValidationTest {

    private final ConfigValidator validator = new ConfigValidator(new GatewayProperties());

    @Test
    void validDatasourceEndpointProducesNoErrors() {
        List<String> errors = validator.validate(List.of(endpoint("select username from userinfo")),
                List.of(datasource("SQLITE_DB")));

        assertTrue(errors.isEmpty(), () -> "预期无错误，实际: " + errors);
    }

    @Test
    void unknownDatasourceIsRejected() {
        List<String> errors = validator.validate(List.of(endpoint("select 1")),
                List.of(datasource("OTHER_DB")));

        assertTrue(errors.stream().anyMatch(error -> error.contains("未声明的数据源 SQLITE_DB")),
                () -> "预期报未声明数据源，实际: " + errors);
    }

    @Test
    void writeSqlIsRejected() {
        List<String> errors = validator.validate(List.of(endpoint("delete from userinfo")),
                List.of(datasource("SQLITE_DB")));

        assertTrue(errors.stream().anyMatch(error -> error.contains("只允许只读查询")),
                () -> "预期报只读限制，实际: " + errors);
    }

    @Test
    void undeclaredBindParameterIsRejected() {
        List<String> errors = validator.validate(
                List.of(endpoint("select * from userinfo where username = #{missing}")),
                List.of(datasource("SQLITE_DB")));

        assertTrue(errors.stream().anyMatch(error -> error.contains("绑定参数 #{missing}")),
                () -> "预期报绑定参数未声明，实际: " + errors);
    }

    @Test
    void datasourceWithoutSqlIsRejected() {
        EndpointDefinition endpoint = endpoint(null);
        endpoint.setDatasource("SQLITE_DB");
        List<String> errors = validator.validate(List.of(endpoint), List.of(datasource("SQLITE_DB")));

        assertTrue(errors.stream().anyMatch(error -> error.contains("必须同时配置")),
                () -> "预期报 datasource/sql 成对要求，实际: " + errors);
    }

    @Test
    void freemarkerTemplateIsSyntaxChecked() {
        EndpointDefinition endpoint = endpoint("select 1");
        endpoint.getResponse().setTemplate("freemarker");
        // 缺 </#list>：语法错误必须在保存配置时就报出来，而不是等第一个请求 500
        endpoint.getResponse().setBody("{\"data\": [<#list rows as r>${r.username}]}");

        List<String> errors = validator.validate(List.of(endpoint), List.of(datasource("SQLITE_DB")));

        assertFalse(errors.isEmpty());
        assertTrue(errors.stream().anyMatch(error -> error.contains("FreeMarker") || error.contains("语法")),
                () -> "预期报模板问题，实际: " + errors);
    }

    @Test
    void unknownTemplateEngineIsRejected() {
        EndpointDefinition endpoint = endpoint(null);
        endpoint.getResponse().setTemplate("velocity");
        endpoint.getResponse().setBody("whatever");

        List<String> errors = validator.validate(List.of(endpoint), List.of(datasource("SQLITE_DB")));

        assertTrue(errors.stream().anyMatch(error -> error.contains("不支持的模板引擎")),
                () -> "预期报模板引擎非法，实际: " + errors);
    }

    /** 构造一个最小可用端点，SQL 为 null 时只验证响应。 */
    private EndpointDefinition endpoint(String sql) {
        EndpointDefinition endpoint = new EndpointDefinition();
        endpoint.setId("demo");
        endpoint.setPath("/demo");
        endpoint.setMethods(new ArrayList<>(List.of("GET")));
        if (sql != null) {
            endpoint.setDatasource("SQLITE_DB");
            endpoint.setSql(sql);
        }
        ParamDefinition param = new ParamDefinition();
        param.setName("name");
        param.setIn(ParamLocation.QUERY);
        endpoint.getRequest().setParams(new ArrayList<>(List.of(param)));
        ResponseDefinition response = new ResponseDefinition();
        response.setType("json");
        response.setJson(new java.util.LinkedHashMap<>(java.util.Map.of("ok", true)));
        endpoint.setResponse(response);
        return endpoint;
    }

    private DatasourceDefinition datasource(String name) {
        DatasourceDefinition definition = new DatasourceDefinition();
        definition.setName(name);
        definition.setUrl("jdbc:sqlite:target/test-db/config-check.db");
        definition.setDriverClassName("org.sqlite.JDBC");
        return definition;
    }
}
