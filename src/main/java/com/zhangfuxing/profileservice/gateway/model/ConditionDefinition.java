package com.zhangfuxing.profileservice.gateway.model;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 场景命中条件，多个条件之间是 AND 关系。
 */
public class ConditionDefinition {

    /** 取值来源：header | query | path | cookie | form | json | body，默认 header。 */
    private String source = "header";

    /** 来源中的 key；JSON 来源支持 a.b.c / /a/b/c。 */
    private String key;

    /** 精确匹配值。 */
    private String value;

    /** 正则匹配。 */
    private String matches;

    /** 是否存在（true/false），用于只判断「有这个头/参数」。 */
    private Boolean exists;

    /** 候选值集合，命中任意一个即可。 */
    private List<String> in = new ArrayList<>();

    /** 字符串比较是否忽略大小写。 */
    private boolean ignoreCase;

    private transient Pattern compiledPattern;

    public Pattern compiledPattern() {
        if (compiledPattern == null && matches != null && !matches.isBlank()) {
            compiledPattern = Pattern.compile(matches);
        }
        return compiledPattern;
    }

    public String getSource() {
        return source;
    }

    public void setSource(String source) {
        this.source = source;
    }

    public String getKey() {
        return key;
    }

    public void setKey(String key) {
        this.key = key;
    }

    public String getValue() {
        return value;
    }

    public void setValue(String value) {
        this.value = value;
    }

    public String getMatches() {
        return matches;
    }

    public void setMatches(String matches) {
        this.matches = matches;
    }

    public Boolean getExists() {
        return exists;
    }

    public void setExists(Boolean exists) {
        this.exists = exists;
    }

    public List<String> getIn() {
        return in;
    }

    public void setIn(List<String> in) {
        this.in = in == null ? new ArrayList<>() : in;
    }

    public boolean isIgnoreCase() {
        return ignoreCase;
    }

    public void setIgnoreCase(boolean ignoreCase) {
        this.ignoreCase = ignoreCase;
    }
}
