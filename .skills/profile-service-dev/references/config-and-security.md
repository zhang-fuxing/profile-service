# 配置与安全速查

## 目录
- [端点字段](#端点字段)
- [响应类型](#响应类型)
- [目录共享](#目录共享)
- [访问控制](#访问控制)
- [断言](#断言)
- [占位符与 SpEL](#占位符与-spel)
- [校验与常见错误](#校验与常见错误)
- [安全边界](#安全边界)

## 端点字段

```yaml
endpoints:
  - id: user-detail          # 全局唯一
    path: /api/users/{id}    # 必须以 / 开头
    methods: [GET]
    enabled: true
    description: 用户详情
    tags: [user]
    consumes: [application/json]
    produces: [application/json]
    delay-ms: 0
    request: {}              # params/required-headers/body-required
    response: {}             # 见响应类型
    scenarios: []            # when + response
    access: {}               # 见访问控制
    assertions: {}           # 见断言
```

- 路径支持 `{var}`、`*`、`**`；`{id}` 与 `{profileId}` 视为同一路由形状，做冲突检测。
- 空 `methods` 表示不限方法；空 `produces` 不做 406 判断。
- `delay-ms` 叠加全局故障延迟；负数校验失败。
- `request.params` 的 `in` 支持 `QUERY/PATH/HEADER/COOKIE/JSON/FORM/BODY`；`type` 支持 `STRING/INT/LONG/DOUBLE/BOOLEAN/DATE/DATETIME/JSON`。

## 响应类型

| `type` | 关键字段 | 说明 |
| --- | --- | --- |
| `json` | `json` 或 `body` | 结构化占位符保留原始类型 |
| `xml` | `xml`/`body`、`xml-item-name` | 数组节点名可配 |
| `text` | `body` | 文本 |
| `file` | `file.path`、`filename`、`render-template`、`encoding` | classpath 或磁盘；模板编码可配 |
| `directory` | `directory.*` | 目录列表/文件流 |
| `echo` | — | 回显请求 |
| `redirect` | `location` | 3xx |
| `empty` | — | 无响应体 |
| `proxy` | `proxy.base-url`、`path`、`timeout-ms`、`forward-headers`、`forward-query` | 透传上游 |

优先级：`file` > `json`/`xml` > `body`。`directory` 不能与 `body/json/xml/file` 同配。

## 目录共享

```yaml
response:
  type: directory
  directory:
    path: ./shared          # 只支持文件系统，不支持 classpath:
    listing: true
    download: true
    show-hidden: false
    max-entries: 2000
    index-file: index.html  # 置空可关闭
    zip: true
    max-file-bytes: 0       # 0 = 不限
    max-zip-bytes: 0        # 0 = 不限
```

- 路由必须 `/**`；否则子路径无法定位。
- 目录无尾 `/` → 302；有 `index-file` 返回首页，否则列表；`listing:false` 且无 index → 403。
- 文件默认 attachment；`?download=false` inline；`?download=true` 强制下载；`?download=zip` 流式 ZIP。
- 单段 `Range` 206/416；ETag/Last-Modified/304；`Accept-Ranges: bytes`。
- 隐藏文件直链 403；`..`/绝对路径/目录外软链接 403；超过 `max-file-bytes`/`max-zip-bytes` 413。
- `max-entries` 同时限制列表和 ZIP 文件数。

## 访问控制

```yaml
access:
  token: change-me
  header: X-Access-Token
  query: access_token
  cookie: GW_ACCESS_TOKEN
  basic-username: demo
  basic-password: demo123
  allow-ips: [127.0.0.1, "10.0.*.*"]
```

- 顺序：IP → Basic → Token；配置了多项就是 AND，不是二选一。
- 令牌常量时间比较；Header 默认 `X-Access-Token`；Query/Cookie 可选。
- Basic 用户名/密码必须成对；失败 401 + `WWW-Authenticate`。
- IP 取 `request.getRemoteAddr()`，不信任 `X-Forwarded-For`；支持精确与 `*` 通配。
- 在参数解析前执行；未通过不会执行 store、渲染或记录请求体。

## 断言

```yaml
assertions:
  status: 200
  content-type: application/json
  body-contains: ['"ok":true']
  body-not-contains: ["error"]
  max-duration-ms: 800
```

- 只在 `/requests/{id}/replay` 时执行。
- Content-Type 比较忽略大小写与 `charset` 等参数。
- `status` 100-599；`max-duration-ms >= 0`；空断言配置校验失败。

## 占位符与 SpEL

- 语法 `${expr}`，支持 `${expr:-默认值}`。
- 常用：`params.x`、`query.x`、`query.x[1]`、`query.x[*]`、`path.x`、`header.X`、`cookie.x`、`form.x`、`json.user.name`、`endpoint.id`、`uuid`、`seq`、`now:yyyyMMdd`、`timestamp`、`traceId`、`body`、`method`、`random:8`、`fake:name`。
- 未传 header 在 JSON 里输出 `null`；文本/响应头输出字符串 `null`；用 `:-默认值` 兜底。
- `${spel: ...}` 变量：`#params/#query/#queryValues/#path/#header/#headers/#cookie/#cookies/#form/#json/#body/#store/#traceId/#uuid/#timestamp/#now/#today/#request/#endpoint`。
- **SpEL 表达式内不能出现 `}`**（会提前结束占位符）；列表/Map 字面量用 `#json` 或先声明参数。
- SpEL 是标准求值上下文，能力等同脚本；只加载可信配置。

## 校验与常见错误

启动期校验包括：

- id/path 必填、path 以 `/` 开头、不占管理前缀。
- 方法合法、媒体类型可解析、`type` 合法。
- 同路径 + 方法冲突。
- PATH 参数必须在 path 模板中；参数重复。
- 正则/日期格式可编译；长度/范围上下界。
- 响应体与类型匹配：`json/xml` 需 `json/xml/body`，`file` 需 `file.path`，`directory` 需 `directory.path` 且 `/**`，`redirect` 需 `location`。
- `directory.max-entries > 0`，`max-file-bytes/max-zip-bytes >= 0`。
- `access` 至少一项有效规则；Basic 成对。
- `assertions` 至少一项；status/duration 合法。
- 场景必须有 `when`；store 有 name/operation；proxy 有 base-url。

常见错误：

| 错误 | 原因 |
| --- | --- |
| `Capturing patterns (*path) are not supported` | 目录路由写成了 `/{*path}`，改 `/**` |
| `CONFIG_FILE_INVALID` | 保存内容整体校验失败，看 `errors` |
| `CONFIG_FILE_READONLY` | classpath/jar 资源不可写，改磁盘文件 |
| `CONFIG_RELOAD_FAILED` | 写盘后 reload 失败，服务已回滚原文件 |
| `HEADER_REQUIRED` | `request.required-headers` 缺失 |
| `PLACEHOLDER_NOT_FOUND` | 引用未声明变量；strict 模式直接报错 |
| `UNKNOWN_RESPONSE_TYPE` | `type` 未注册 |

## 安全边界

1. **管理端点**：生产必须配 `admin-token` 或 `admin-enabled:false`；令牌用环境变量，不进 Git。录制可能含完整 body，`recording.persist-dir` 放受控目录。
2. **文件响应**：`file.path` 属受信配置；不要把外部参数直接拼路径；动态目录用枚举/白名单。
3. **目录共享**：根目录只指向受控目录，不指向源码根/用户目录/密钥目录；默认无鉴权，优先内网 + `access` + `listing:false` + `zip:false`。
4. **端点访问控制**：令牌/Basic 密码不写 Git；`allow-ips` 不信任转发头；多项规则是 AND。
5. **导入**：只解析 JSON，不执行外部请求；导入结果仍需人工预览 + 保存校验。
6. **回放**：只重放到本机，不跟随重定向；打码头不还原，安全端点需重新提供凭证。
