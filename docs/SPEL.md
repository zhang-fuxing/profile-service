# SpEL 表达式使用说明

本文说明 `${spel: ...}` 的语法、可用变量、常见用法和边界。适用于需要在接口响应里做条件判断、数值计算或字符串处理的场景。

## 1. 基本语法

```yaml
response:
  json:
    level: "${spel: #params['age'] >= 18 ? 'adult' : 'minor'}"
```

规则：

- 以 `${spel:` 开头、以 `}` 结束，中间是标准 SpEL 表达式。
- 整个字段只有一个占位符时，返回类型会保留：数字仍是数字，布尔仍是布尔，列表/Map 仍是结构。
- 占位符混在普通文本里时，结果统一转成字符串。
- 每个表达式每次出现独立求值，`#uuid`、`#now` 等不会自动复用上一次结果。

## 2. 可用变量

SpEL 不读取 `${params.x}` 这种占位符语法，而是通过 `#变量` 访问。

| 变量 | 类型 | 内容 |
| --- | --- | --- |
| `#params` | `Map<String,Object>` | 所有已声明入参的生效值，包含默认值与类型转换 |
| `#query` | `Map<String,Object>` | 查询参数；已声明参数会覆盖为带默认值/类型转换的生效值 |
| `#queryValues` | `Map<String,List<String>>` | 同名查询参数的完整原始值列表 |
| `#path` | `Map<String,Object>` | 路径变量；已声明参数使用生效值 |
| `#header` / `#headers` | `Map<String,Object>` | 请求头；已声明参数使用生效值 |
| `#cookie` / `#cookies` | `Map<String,Object>` | Cookie |
| `#form` | `Map<String,Object>` | 表单字段 |
| `#json` | `Map` / `List` / 标量 | JSON 请求体，已转换为普通 Java 结构 |
| `#body` | `String` | 原始请求体文本 |
| `#store` | `Map<String,Object>` | 当前 store 操作结果：`item`、`items`、`count` |
| `#traceId` | `String` | 当前请求链路 ID |
| `#uuid` | `String` | 每次求值新生成的 UUID |
| `#timestamp` | `Long` | 当前毫秒时间戳 |
| `#now` | `LocalDateTime` | 当前日期时间 |
| `#today` | `LocalDate` | 当前日期 |
| `#request` | `Map<String,Object>` | `method`、`uri`、`queryString`、`remoteAddr` |
| `#endpoint` | `Map<String,Object>` | 当前接口的 `id`、`path` |

取 Map 中的值统一用中括号，键名含 `-`、`.` 或中文时也一样：

```yaml
json:
  tenant: "${spel: #header['X-Tenant']}"
  level: "${spel: #params['X-User-Level']}"
```

变量由 `SpelEvaluator.evaluate()` 在每次请求求值时注入；新增变量的开发步骤见第 16 节。

## 3. 条件与逻辑

三元表达式：

```yaml
json:
  level: "${spel: #params['age'] >= 18 ? 'adult' : 'minor'}"
  status: "${spel: #params['score'] >= 90 ? 'A' : (#params['score'] >= 60 ? 'B' : 'C')}"
```

Elvis 运算符，左侧为空时取右侧：

```yaml
json:
  name: "${spel: #query['name'] ?: '匿名'}"
```

逻辑运算：

```yaml
json:
  vip: "${spel: #header['X-Level'] == 'VIP' && #params['amount'] > 1000}"
  notBlank: "${spel: #query['name'] != null && !#query['name'].trim().isEmpty()}"
```

支持的安全导航写法，左侧为 null 时返回 null：

```yaml
json:
  upper: "${spel: #query['name']?.trim()?.toUpperCase()}"
```

## 4. 数值运算

```yaml
json:
  total: "${spel: #params['price'] * #params['count']}"
  nextAge: "${spel: #params['age'] + 1}"
  average: "${spel: (#params['a'] + #params['b']) / 2}"
  maxValue: "${spel: T(java.lang.Math).max(#params['a'], #params['b'])}"
```

参与运算的参数建议声明为 `INT`、`LONG`、`DOUBLE`，否则字符串和数字比较、相加可能出错：

```yaml
request:
  params:
    - name: price
      in: QUERY
      type: DOUBLE
      default-value: "99.5"
    - name: count
      in: QUERY
      type: INT
      default-value: "2"
```

## 5. 字符串处理

```yaml
json:
  upper: "${spel: #params['name'].toUpperCase()}"
  trimmed: "${spel: #params['name'].trim()}"
  shortName: "${spel: #params['name'].substring(0, 3)}"
  containsVip: "${spel: #params['name'].toUpperCase().contains('VIP')}"
```

字符串字面量建议使用单引号，避免和 YAML 外层的双引号冲突。

## 6. 读取请求体

`#json` 是转换后的 Map/List，可以直接按层级访问：

```yaml
path: /test/order
methods: [POST]
response:
  json:
    userName: "${spel: #json['user']['name']}"
    firstSku: "${spel: #json['items'][0]['sku']}"
    itemCount: "${spel: #json['items'].size()}"
    isVip: "${spel: #json['user']['level'] == 'VIP'}"
```

请求体不是合法 JSON 时，`#json` 为 null。访问前可以判断：

```yaml
json:
  userName: "${spel: #json != null ? #json['user']['name'] : null}"
```

## 7. 同名查询参数

```yaml
# 请求：/test?tag=a&tag=b
json:
  first: "${spel: #queryValues['tag'][0]}"
  second: "${spel: #queryValues['tag'][1]}"
  count: "${spel: #queryValues['tag'].size()}"
```

`#query['tag']` 是生效值，通常只包含第一个值；要完整列表用 `#queryValues`。

## 8. 有状态 CRUD

```yaml
json:
  total: "${spel: #store['count'] + 1}"
  title: "${spel: #store['item']['title']}"
```

`#store` 的键来自当前 store 操作：`item`、`items`、`count`。没有对应键时取到 null。

## 9. 默认值

SpEL 自身用 Elvis：

```yaml
json:
  name: "${spel: #query['name'] ?: '匿名'}"
```

占位符层面的 `:-` 兜底也仍然可用，适用于表达式返回 null 或空串的情况：

```yaml
json:
  name: "${spel: #query['name']:-匿名}"
```

注意 `:-` 会先被占位符解析器截断，因此表达式内部不要出现 `:-` 文本。

## 10. 类型保留

结构化 `json`/`xml` 中，整个字段只有一个 SpEL 占位符时保留原始类型：

```yaml
json:
  age: "${spel: #params['age']}"          # 数字
  adult: "${spel: #params['age'] >= 18}"  # 布尔
  tags: "${spel: #queryValues['tag']}"    # 数组
```

混入文本时转成字符串：

```yaml
json:
  message: "age=${spel: #params['age']}, adult=${spel: #params['age'] >= 18}"
```

## 11. 与 scenarios 的分工

SpEL 目前只参与**响应模板求值**，不参与 `scenarios.when` 的条件判断。

- 需要整段响应不同：用 `scenarios + when`
- 需要某个字段在两种值之间切换：用 SpEL 三元表达式
- 需要按请求头/参数选择不同状态码、延迟、响应体：仍用 scenarios

```yaml
scenarios:
  - name: vip
    when:
      - source: header
        key: X-Level
        value: VIP
    response:
      status: 200
      json:
        level: gold
```

## 12. 常见限制

1. **表达式里不能出现 `}`**  
   占位符以第一个 `}` 结束，因此 SpEL 的 Map/List 字面量 `{...}` 和包含 `}` 的字符串都不能使用。需要列表时用 `#json`、`#queryValues`，或用 `T(java.util.List).of(...)`。

2. **不能嵌套 `${...}`**  
   SpEL 内部用 `#params`、`#query` 等变量，不要再写 `${query.name}`。

3. **变量名区分大小写**  
   `#params` 不是 `#Params`，`#traceId` 不是 `#traceid`。

4. **未声明参数不会自动带默认值**  
   `#query['x']` 是原始值；要默认值和类型转换，先在 `request.params` 声明，再用 `#params['x']`。

5. **语法错误在启动期发现，变量错误在运行期发现**  
   `ConfigValidator` 会解析 SpEL 语法并阻止错误配置启动；变量不存在、类型不匹配、空值调用方法等在请求执行时才报错。

6. **每次出现独立求值**  
   同一个响应里写两次 `${spel: #uuid}` 会得到两个 UUID；需要一致值时先写入一个字段，再在别处通过 `#store` 或响应字段复用。

## 13. 错误处理

表达式执行失败返回 500，错误码 `SPEL_ERROR`，消息包含接口 id、原始表达式和底层原因：

```json
{
  "code": "SPEL_ERROR",
  "message": "SpEL 表达式执行失败: ${spel: #query['name'].toUpperCase()}，接口 test-spel：EL1011E: ...",
  "status": 500
}
```

常见原因：

| 现象 | 原因 | 处理 |
| --- | --- | --- |
| `Attempted to call method ... on null context object` | 变量为 null，仍调用了方法 | 用 `?.`，或声明默认值，或先判断非空 |
| 数字比较/相加报类型错误 | 参数是字符串 | 声明 `type: INT/LONG/DOUBLE` |
| `EL1008E` 找不到变量/属性 | 变量名拼错，或 Map 键不存在 | 检查大小写与键名；用 `#params` 前确认已声明 |
| 启动期 `SpEL 表达式无法解析` | 表达式语法错误，或包含 `}` | 修正语法，移除 `}` |

## 14. 安全边界

SpEL 使用标准求值上下文，支持方法调用、类型引用（`T(...)`）等能力，接近一段脚本。它只适合内部可信配置：

- 不要把可被外部人员修改的 YAML 交给该服务加载
- 不要在多租户共享环境里开放配置编辑权限
- 配置等同代码，需要评审后再上线

如果将来要在不可信环境使用，应改用受限的 `SimpleEvaluationContext`，或只开放白名单函数。

## 15. 完整示例

```yaml
- id: demo-spel
  path: /demo/spel
  methods: [GET]
  request:
    params:
      - name: age
        in: QUERY
        type: INT
        default-value: "18"
      - name: name
        in: QUERY
        default-value: guest
      - name: price
        in: QUERY
        type: DOUBLE
        default-value: "99.5"
      - name: count
        in: QUERY
        type: INT
        default-value: "2"
      - name: X-Level
        in: HEADER
        default-value: normal
  response:
    type: json
    json:
      name: "${spel: #params['name']?.trim()?.toUpperCase()}"
      level: "${spel: #params['X-Level'] == 'VIP' || #params['age'] >= 60 ? 'priority' : 'normal'}"
      adult: "${spel: #params['age'] >= 18}"
      total: "${spel: #params['price'] * #params['count']}"
      traceId: "${spel: #traceId}"
```

## 16. 新增可用变量（开发）

可用变量不是 YAML 配置项，而是由 `SpelEvaluator.evaluate()` 在每次请求求值时注入。注意区分：

- **请求参数**：在接口 YAML 的 `request.params` 声明，走 `#params`，见第 2 节。
- **SpEL 变量**：在 `SpelEvaluator` 代码里注册，供所有接口表达式使用，本节说明。

调用链：

```text
${spel: #tenant}
  → PlaceholderResolver 命中 spel: 前缀
  → SpelEvaluator.evaluate(expression, context)
  → StandardEvaluationContext.setVariable(...)
  → SpelExpression.getValue(context)
```

新增变量只需要改 `SpelEvaluator`，不需要改 `PlaceholderResolver` 或 `PlaceholderSyntax`。

### 16.1 新增请求级变量

在 `evaluate()` 创建 `StandardEvaluationContext` 后，增加一行 `setVariable`：

```java
evaluation.setVariable("tenant", context.headers().get("X-Tenant"));
evaluation.setVariable("clientIp", context.request().getRemoteAddr());
evaluation.setVariable("randomNo", ThreadLocalRandom.current().nextInt(1000));
```

配置里即可使用：

```yaml
json:
  tenant: "${spel: #tenant ?: 'unknown'}"
  clientIp: "${spel: #clientIp}"
  randomNo: "${spel: #randomNo}"
```

要求：

- `setVariable("tenant", ...)` 的第一个参数不带 `#`；配置里引用时写 `#tenant`。
- 变量名使用 lowerCamelCase，避免与已有变量重名（`params`、`query`、`json` 等），也不要使用 SpEL 的 `root`、`this` 等保留名。
- 值必须是请求级数据，每次 `evaluate()` 重新计算。
- 不要把 `StandardEvaluationContext` 提成字段共用；每次请求新建，原因见第 17 节。
- 不要把全局可变对象直接暴露给表达式，表达式可能修改它。

### 16.2 新增结构化变量

简单值直接 `setVariable`。一组相关值建议先封装成 Map，再注入，避免变量表膨胀：

```java
private Map<String, Object> tenantInfo(GatewayRequestContext context) {
    Map<String, Object> info = new LinkedHashMap<>();
    info.put("id", context.headers().get("X-Tenant"));
    info.put("level", context.headers().get("X-Level"));
    info.put("traceId", context.traceId());
    return info;
}
```

```java
evaluation.setVariable("tenantInfo", tenantInfo(context));
```

```yaml
json:
  tenantId: "${spel: #tenantInfo['id']}"
  tenantLevel: "${spel: #tenantInfo['level']}"
```

如果值来自已声明参数，优先复用 `resolvedValues(...)`，这样可以自动带上默认值和类型转换：

```java
evaluation.setVariable("biz", resolvedValues(ParamLocation.QUERY, context.query(), context));
```

### 16.3 新增自定义函数

SpEL 原生支持方法调用，常见字符串、数学处理不需要注册函数：

```yaml
json:
  upper: "${spel: #params['name'].toUpperCase()}"
  maxValue: "${spel: T(java.lang.Math).max(#params['a'], #params['b'])}"
```

需要复用自定义逻辑时，新增一个无状态工具类，例如 `gateway/request/SpelFunctions.java`：

```java
public final class SpelFunctions {

    private SpelFunctions() {
    }

    public static String maskPhone(String phone) {
        if (phone == null || phone.length() < 7) {
            return phone;
        }
        return phone.substring(0, 3) + "****" + phone.substring(7);
    }
}
```

在 `evaluate()` 的 `try` 块内注册：

```java
evaluation.registerFunction("maskPhone",
        SpelFunctions.class.getMethod("maskPhone", String.class));
```

```yaml
json:
  phone: "${spel: #maskPhone(#params['phone'])}"
```

如果函数较多，也可以注册一个无状态 helper 对象，用 `#fn.xxx(...)` 调用。先把 `SpelFunctions` 声明为 Spring 组件并注入 `SpelEvaluator`：

```java
evaluation.setVariable("fn", spelFunctions);
```

```yaml
json:
  phone: "${spel: #fn.maskPhone(#params['phone'])}"
```

`SpelFunctions` 不应持有请求状态；需要请求数据的函数，把 `GatewayRequestContext` 作为参数传入，或在 `evaluate()` 里先算好再注入变量。

### 16.4 类型与空值

- 注入什么类型，SpEL 就看到什么类型。不要把 `Optional`、`JsonNode` 直接暴露，先转换成 String/Number/Map/List。
- 变量可以是 null；调用方法前用 `?.`，取默认值用 `?:`。
- 数值变量尽量使用 `Integer`、`Long`、`Double`，不要用字符串参与大小比较。
- Map 的键名区分大小写，建议与来源字段保持一致。

### 16.5 新增检查清单

1. 变量名是否与已有变量冲突。
2. 是否每次请求重新计算，是否误用了共享可变对象。
3. 值是否已转换成 SpEL 友好的普通 Java 类型。
4. 是否在 `docs/SPEL.md` 的变量表补充说明。
5. 是否在 `src/test/resources/gateway/test-endpoints.yml` 增加示例接口。
6. 是否在 `GatewayIntegrationTest` 增加断言，覆盖正常值和空值。
7. 运行 `mvn test`。
8. 如果暴露的是敏感信息，确认只用于内部可信配置。

新增变量不需要改 `ConfigValidator`：它只校验 SpEL 语法，变量是否存在、类型是否正确仍由运行期求值发现。如果希望变量拼写错误在启动期暴露，需要另外维护变量白名单，当前未实现。

## 17. 为什么每次请求都新建 EvaluationContext

`StandardEvaluationContext` 不是无状态工具，而是本次求值的变量容器。它保存了本次请求的 `params`、`query`、`now`、`uuid` 等值。

如果把它提成单例字段共用：

- 并发请求会互相覆盖变量，A 请求可能读到 B 请求的参数或租户信息。
- `#now`、`#uuid`、`#traceId` 会变成“最后一次请求的值”。
- 首次求值时的惰性初始化也会产生竞争。
- 上下文内部变量表虽然是 `ConcurrentHashMap`，但只保证写入安全，不保证请求隔离。

因此必须每次 `evaluate()` 新建。`SpelExpressionParser` 本身可以单例复用；如果后续要优化性能，应缓存解析后的 `Expression`，而不是缓存 `StandardEvaluationContext`。

