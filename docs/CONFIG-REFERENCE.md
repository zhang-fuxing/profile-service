# 配置参考

配置分两层：

1. `application.yml` 中的 `gateway.*`：全局行为（管理端点、校验开关、跨域、访问日志等）。
2. `gateway.endpoint-files` 指向的接口文件：一个文件一个业务域，结构为 `endpoints: [...]`。

所有键均为 **kebab-case**；枚举大小写不敏感；**未知字段会直接报错**（拼写错误不会被忽略）。

## 1. 全局配置 `gateway.*`

| 字段 | 类型 | 默认 | 说明 |
| --- | --- | --- | --- |
| `admin-path` | string | `/__gateway` | 管理端点前缀 |
| `admin-enabled` | bool | `true` | 是否启用管理端点 |
| `admin-token` | string | 空 | 非空时 `/endpoints`、`/reload`、`/openapi.json` 需请求头 `X-Admin-Token`，常量时间比较；`/health` 与 `/ui` 页面不鉴权（页面本身不含数据） |
| `endpoint-files` | list | — | 接口文件位置，支持 `classpath:gateway/endpoints/*.yml`、`file:./config/*.yml` |
| `endpoints` | list | `[]` | 直接内联的接口定义，适合临时验证 |
| `fail-fast` | bool | `true` | 配置校验失败是否阻止启动 |
| `strict-placeholders` | bool | `true` | 占位符解析不到值时报 500（否则替换为空串） |
| `strict-content-negotiation` | bool | `true` | `produces` 与 `Accept` 不匹配返回 406 |
| `max-body-bytes` | int | `2097152` | 请求体上限，超出 413 |
| `reload-interval-seconds` | int | `0` | 文件变更检查间隔；0 关闭自动重载 |
| `access-log.enabled` | bool | `true` | 是否打印访问日志 |
| `access-log.slow-threshold-ms` | long | `800` | 超过该耗时用 WARN 打印 |
| `cors.allowed-origins` | list | `["*"]` | 允许来源（支持通配模式） |
| `cors.allowed-methods` | list | GET/POST/... | 允许方法 |
| `cors.allowed-headers` | list | `["*"]` | 允许请求头 |
| `cors.exposed-headers` | list | `X-Trace-Id, X-Endpoint` | 暴露给浏览器的响应头 |
| `cors.allow-credentials` | bool | `false` | 是否允许携带 Cookie |
| `cors.max-age` | long | `3600` | 预检缓存秒数 |
| `api-info.title/version/description` | string | — | OpenAPI 文档信息 |

### 1.1 管理端点

路径均挂在 `admin-path` 下（默认 `/__gateway`）。

| 路径 | 方法 | 鉴权 | 用途 |
| --- | --- | --- | --- |
| `/`、`/ui` | GET | 否 | 管理控制台页面（清单、搜索、重载、OpenAPI） |
| `/endpoints` | GET | 是 | 接口清单与加载元信息 |
| `/reload` | POST | 是 | 重新加载并校验配置，失败保留旧快照 |
| `/openapi.json` | GET | 是 | OpenAPI 3.0 文档 |
| `/health` | GET | 否 | 探活：状态、接口数、运行时长 |

「鉴权」指 `admin-token` 非空时校验请求头 `X-Admin-Token`。

## 2. 接口文件

```yaml
version: "1.0"          # 可选，契约版本
endpoints:
  - id: get-profile
    ...
```

### 2.1 `endpoint`

| 字段 | 类型 | 默认 | 说明 |
| --- | --- | --- | --- |
| `id` | string | 必填 | 全局唯一，用于日志、管理端、OpenAPI `operationId` |
| `path` | string | 必填 | 以 `/` 开头，支持 `{var}`、`*`、`**` |
| `methods` | list | `[]` | HTTP 方法；空表示不限方法 |
| `enabled` | bool | `true` | 关掉后不注册路由，但仍参与配置校验 |
| `description` | string | — | 接口说明，写入 OpenAPI |
| `tags` | list | `[]` | OpenAPI 分组 |
| `consumes` | list | `[]` | 可接受的请求 Content-Type；仅在请求有 body 时校验 |
| `produces` | list | `[]` | 可返回的 Content-Type；用于 406 判断与 OpenAPI |
| `delay-ms` | long | `0` | 响应前延迟，用于模拟慢接口 |
| `request` | object | — | 见 2.2 |
| `response` | object | — | 见 2.3 |
| `scenarios` | list | `[]` | 见 2.5 |

### 2.2 `request`

| 字段 | 类型 | 默认 | 说明 |
| --- | --- | --- | --- |
| `params` | list | `[]` | 入参声明，见 2.2.1 |
| `required-headers` | list | `[]` | 必填请求头快捷写法，缺失返回 400 `HEADER_REQUIRED` |
| `body-required` | bool | `false` | 表单/JSON/文本请求体不能为空 |

#### 2.2.1 `param`

| 字段 | 类型 | 默认 | 说明 |
| --- | --- | --- | --- |
| `name` | string | 必填 | 参数名；`in: JSON` 时是字段路径 `user.name` 或 `/user/name` |
| `in` | enum | `QUERY` | `QUERY` `PATH` `HEADER` `COOKIE` `JSON` `FORM` `BODY` |
| `required` | bool | `false` | 缺失时按 `status`/`message` 返回 |
| `default-value` | string | — | 原样使用，不做占位符解析 |
| `type` | enum | `STRING` | `STRING` `INT` `LONG` `DOUBLE` `BOOLEAN` `DATE` `DATETIME` `JSON` |
| `format` | string | ISO | 仅 DATE/DATETIME，如 `yyyy-MM-dd` |
| `pattern` | string | — | 正则**全匹配**，作用于字符串原值 |
| `min-length` / `max-length` | int | — | 字符串长度 |
| `min` / `max` | double | — | 数值范围（类型转换后判断） |
| `status` | int | `400` | 校验失败状态码，4xx/5xx（如缺签名头用 401） |
| `message` | string | 自动 | 校验失败自定义文案 |
| `trim` | bool | `true` | 是否去首尾空白 |
| `sensitive` | bool | `false` | 敏感标记（用于文档/后续脱敏） |
| `description` / `example` | string | — | OpenAPI 说明与示例 |

`type: BOOLEAN` 接受 `true/false/1/0/yes/no/on/off`。
`type: JSON` 会把值解析为对象/数组，可直接在结构化响应中引用。

### 2.3 `response`

| 字段 | 类型 | 默认 | 说明 |
| --- | --- | --- | --- |
| `status` | int | 按 type | `redirect` 默认 302，`empty` 默认 204，其余 200 |
| `type` | enum | `json` | `json` `xml` `text` `file` `echo` `redirect` `empty` |
| `content-type` | string | 按 type | 可覆盖，支持占位符 |
| `charset` | string | `UTF-8` | 文本响应自动补 `charset` |
| `headers` | map | `{}` | 响应头，值支持占位符；`Set-Cookie` 等可直接写 |
| `body` | string | — | 字符串模板（JSON 类型会做语法校验） |
| `json` | object | — | 结构化 JSON，字符串值支持占位符 |
| `xml` | object | — | 结构化 XML，见 2.3.1 |
| `file` | object | — | 文件流，见 2.4 |
| `location` | string | — | 重定向地址（`type: redirect` 必填） |
| `pretty` | bool | `false` | JSON 是否格式化输出 |
| `variants` | map | `{}` | 媒体类型 → 响应定义，按 `Accept` 选择 |

响应体优先级：`file` > `json`/`xml` > `body`。`type` 决定由哪个渲染器输出。

#### 2.3.1 XML 结构约定

```yaml
xml:
  response:                 # 顶层单键 = 根元素
    @id: "1001"             # @ 开头 = 属性
    code: 0
    tags:                   # 数组 → <tags><item>...
      - vip
      - active
```

数组元素统一渲染为 `<item>`；需要精确控制时改用 `body` 字符串模板。

### 2.4 `file`

| 字段 | 类型 | 默认 | 说明 |
| --- | --- | --- | --- |
| `path` | string | 必填 | `classpath:` / `file:` / 绝对或相对路径，支持占位符 |
| `filename` | string | 文件原名 | 下载文件名，支持占位符；自动 RFC 5987 编码 |
| `attachment` | bool | `true` | `attachment` / `inline` |
| `content-type` | string | 按扩展名 | 可覆盖 |
| `render-template` | bool | `false` | 是否把文本文件内容当模板渲染（CSV/TXT/XML/HTML） |

### 2.5 `scenario`

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `name` | string | 场景名，出现在管理端与 OpenAPI |
| `description` | string | 说明 |
| `delay-ms` | long | 覆盖接口级延迟 |
| `when` | list | 条件列表，**全部满足**才命中；为空视为配置错误 |
| `response` | object | 命中后的响应；省略表示只改延迟，沿用默认响应 |

条件字段：

| 字段 | 说明 |
| --- | --- |
| `source` | `header` `query` `path` `cookie` `form` `json` `body`，默认 header |
| `key` | 来源中的键 |
| `value` | 精确匹配 |
| `matches` | 正则全匹配 |
| `exists` | `true` 存在 / `false` 不存在 |
| `in` | 候选值集合 |
| `ignore-case` | 字符串比较忽略大小写 |

`value` / `matches` / `exists` / `in` 至少配置一个；多个同时配置时是 AND。

## 3. 占位符

语法 `${表达式}`，支持 `${表达式:-默认值}`。

| 表达式 | 示例 | 结果 |
| --- | --- | --- |
| `params.<name>` | `${params.profileId}` | 已解析入参（保留类型） |
| `<name>` | `${profileId}` | 等价于 `params.<name>` |
| `query.<key>` | `${query.fields}` | 查询参数生效值（含默认值） |
| `path.<var>` | `${path.id}` | 路径变量 |
| `header.<name>` | `${header.X-Tenant-Id}` | 请求头，大小写不敏感；未传时输出 `null` |
| `cookie.<name>` | `${cookie.sid}` | Cookie |
| `form.<name>` | `${form.username}` | 表单字段 |
| `json.<path>` | `${json.user.name}` / `${json./user/name}` / `${json.items[0].sku}` | JSON 请求体字段 |
| `endpoint.id` / `endpoint.path` | `${endpoint.id}` | 当前接口 |
| `uuid` | `${uuid}` | 随机 UUID |
| `seq` | `${seq}` | 进程内自增序号 |
| `now` | `${now}` | `yyyy-MM-dd'T'HH:mm:ss` |
| `now:<pattern>` | `${now:yyyyMMdd}` | 自定义时间格式 |
| `timestamp` | `${timestamp}` | 毫秒时间戳 |
| `traceId` / `trace-id` / `requestId` | `${traceId}` | 当前请求链路 ID |
| `body` | `${body}` | 原始请求体（表单/multipart 除外） |
| `method` / `path` / `queryString` | `${method}` | 请求元信息 |
| `random:<n>` | `${random:8}` | n 位随机数字（返回数值） |
| `random-int:<min>,<max>` | `${random-int:100,999}` | 区间随机整数 |
| `:-` 默认值 | `${json.nickname:-匿名}` | 解析不到时使用默认值 |

规则：

- 结构化 `json`/`xml` 中，**整体**就是一个占位符时保留原始类型（数字/布尔/数组/对象）；混在文本里则转成字符串。
- 已声明但未传的可选参数返回空串，不会触发严格模式报错。
- 请求头（`header.<name>`，以及声明为 `in: HEADER` 的可选入参）未传时输出 null，不报占位符错误：结构化 JSON 里是 `null` 值，XML 里是空元素，文本/响应头/文件模板里是字符串 `null`。需要别的值时用 `${header.X-Token:-默认值}`，兜底优先于 null。
- `random`/`uuid`/`seq` 每次出现独立求值；需要多处一致时先落到一个字段，或使用请求级常量（`traceId`）。

## 4. 启动期校验清单

- id/path 必填、path 以 `/` 开头、不占用管理前缀
- 方法名合法；媒体类型可解析；`type` 合法
- 同一路径 + 方法重叠视为冲突（`{id}` 与 `{profileId}` 归一化后比较）
- `PATH` 参数必须出现在 path 模板中；参数重复声明
- 正则、日期格式可编译；`min-length ≤ max-length`、`min ≤ max`
- 响应体与类型匹配：`json`/`xml` 需有 `json`/`xml`/`body`，`file` 需 `file.path`，`redirect` 需 `location`
- XML 顶层单键、元素名合法
- 场景必须有 `when`
- 占位符：括号配对、命名空间合法、未声明参数名报错
- 条件至少有一个判定字段

任何一条失败：`fail-fast=true` 阻止启动；`false` 打印 ERROR 后继续。

## 5. 常见坑

1. **重复占位符生成不同随机值**：`Location` 和 body 都写 `${random:8}` 会得到两个值。
2. **可选查询参数**：直接 `${query.x}` 是安全的（声明过就返回空串）；未声明的键请用 `${query.x:-}`，否则严格模式 500。
3. **JSON 模板转义**：`body` 模板里手工拼 JSON 时，字符串值要自行转义；优先用结构化 `json`。
4. **XML 数组**：统一 `<item>`，需要自定义节点名请用 `body`。
5. **文件路径**：`file:` 前缀既可读 classpath 也可读磁盘；配置等同代码，必须评审。
6. **管理端点**：生产环境配置 `admin-token` 或 `admin-enabled: false`。
7. **表单与 multipart**：multipart 不解析，表单仅支持 `application/x-www-form-urlencoded`。
