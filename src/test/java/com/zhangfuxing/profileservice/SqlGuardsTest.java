package com.zhangfuxing.profileservice;

import com.zhangfuxing.profileservice.gateway.db.SqlGuards;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SQL 护栏单元测试：可写语句、多语句、字符串拼接必须被拒绝，{@code #{}} 必须转成 JDBC 占位符。
 */
class SqlGuardsTest {

    @Test
    void acceptsPlainSelectAndCte() {
        assertNull(SqlGuards.check("select username, age from userinfo"));
        assertNull(SqlGuards.check("select 1"));
        assertNull(SqlGuards.check("WITH recent AS (select * from userinfo) select * from recent"));
        assertNull(SqlGuards.check("select * from userinfo where name = #{name};"));
    }

    @Test
    void rejectsWriteStatements() {
        assertNotNull(SqlGuards.check("delete from userinfo"));
        assertNotNull(SqlGuards.check("update userinfo set age = 1"));
        assertNotNull(SqlGuards.check("drop table userinfo"));
        assertNotNull(SqlGuards.check("insert into userinfo values ('x', 1)"));
    }

    @Test
    void rejectsMultipleStatements() {
        assertNotNull(SqlGuards.check("select 1; drop table userinfo"));
        assertNotNull(SqlGuards.check("select 1; select 2"));
    }

    @Test
    void rejectsStringConcatenation() {
        String error = SqlGuards.check("select * from userinfo where name = '${name}'");
        assertNotNull(error);
        assertTrue(error.contains("#{"), "错误提示要引导改用 #{} 绑定");
    }

    @Test
    void preparesJdbcPlaceholdersInOrder() {
        SqlGuards.ParsedSql parsed = SqlGuards.prepare(
                "select * from userinfo where username = #{name} or age > #{minAge}");
        assertEquals("select * from userinfo where username = ? or age > ?", parsed.sql());
        assertEquals(List.of("name", "minAge"), parsed.binds());
    }

    @Test
    void stripsCommentsButKeepsQuotedDashes() {
        // 行注释被去掉，字符串字面量里的 -- 原样保留
        String stripped = SqlGuards.stripComments(
                "select '--not-a-comment' from t -- 这里才是注释\nwhere a = 1");
        assertTrue(stripped.contains("'--not-a-comment'"));
        assertTrue(stripped.contains("where a = 1"));
        assertTrue(stripped.indexOf("这里才是注释") < 0);
    }
}
