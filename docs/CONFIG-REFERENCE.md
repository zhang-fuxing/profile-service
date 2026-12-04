# 配置参考

配置分两层：

1. `application.yml` 中的 `gateway.*`：全局行为（管理端点、校验开关、跨域、访问日志等）。
2. `gateway.endpoint-files` 指向的接口文件：默认只有一个完整模板 `example.yml`，结构为 `endpoints: [...]`；正式项目可按业务域拆分多个文件。

所有键均为 **kebab-case**；枚举大小写不敏感；**未知字段会直接报错**（拼写错误不会被忽略）。

## 1. 全局配置 `gateway.*`

| 字段 | 类型 | 默认 | 说明 |
| --- | --- | --- | --- |
| `admin-path` | string | `/__gateway` | 管理端点前缀 |
| `admin-enabled` | bool | `true` | 是否启用管理端点 |
| `admin-token` | string | 空 | 非空时所有管理 API 需请求头 `X-Admin-Token` 或登录后签发的 HttpOnly 会话 Cookie；`/ui/**` 放行由前端弹令牌入口，`/health` 保持公开。为空表示开发模式不鉴权 |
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
| `recording.enabled` | bool | `true` | 是否录制请求（管理台可查看并生成回放 YAML） |
| `recording.max-entries` | int | `200` | 内存环形缓冲最大条数 |
| `recording.max-body-chars` | int | `4000` | 内存中请求体/响应体保留的最大字符数；`full-capture` 或落盘开启时不生效 |
| `recording.full-capture` | bool | `false` | 完整录制：请求体/响应体不截断，内存占用随响应体增长 |
| `recording.persist-enabled` | bool | `false` | 每条录制追加落盘为 JSONL；开启后自动完整录制 |
| `recording.persist-dir` | string | `./recordings` | 落盘目录，按天生成 `requests-YYYY-MM-DD.jsonl` |
| `fault.error-rate` | double | `0` | 启动时的全局错误概率（0–1），运行时可改 |
| `fault.delay-ms` | long | `0` | 全局固定叠加延迟 |
| `fault.status` / `code` / `message` | int/string | `503` / `FAULT_INJECTED` / 中文文案 | 注入错误时的响应 |

### 1.1 管理端点

路径均挂在 `admin-path` 下（默认 `/__gateway`）。

| 路径 | 方法 | 鉴权 | 用途 |
| --- | --- | --- | --- |
| `/`、`/ui` | GET | 是 | 302 到 `/ui/`，由单页应用接管（无尾斜杠必须跳转，否则相对资源会解析到上一级） |
| `/ui/` | GET | 是 | 单页应用入口（返回构建产物 index.html）；未登录时由前端展示令牌入口 |
| `/ui/requests` | GET | 是 | 请求记录页；`spa` 模式下 302 到 `#/requests` |
| `/ui/config` | GET | 是 | 配置文件页；`spa` 模式下 302 到 `#/config` |
| `/ui/assets/**` | GET | 是 | 单页应用的 JS/CSS 静态资源，映射到 `classpath:/static/gateway/spa/assets/` |
| `/session` | GET | 否 | 当前认证状态：`{required, authenticated}` |
| `/session` | POST | 是 | 用 `X-Admin-Token` 登录，成功后写 `GW_ADMIN_SESSION`（HttpOnly、SameSite=Strict、12 小时） |
| `/session` | DELETE | 否 | 退出登录并清 Cookie |
| `/endpoints` | GET | 是 | 接口清单与加载元信息；每项含 `sourceFile`（内联配置为 `application.yml#gateway.endpoints`） |
| `/reload` | POST | 是 | 重新加载并校验配置，失败保留旧快照 |
| `/openapi.json` | GET | 是 | OpenAPI 3.0 文档 |
| `/health` | GET | 否 | 探活：状态、接口数、运行时长 |
| `/endpoints/{id}/enabled?enabled=` | POST | 是 | 运行时启停接口（不写回配置文件，重启失效）；省略参数表示取反 |
| `/fault` | GET | 是 | 当前故障注入设置 |
| `/fault?error-rate=&delay-ms=&status=` | POST | 是 | 调整故障注入；`reset=true` 清零 |
| `/requests?limit=&q=` | GET | 是 | 最近请求列表（`q` 过滤路径/接口 id） |
| `/recording` | GET | 是 | 录制配置与状态：是否完整录制、落盘目录、已归档条数 |
| `/requests/{id}` | GET | 是 | 请求详情，含请求/响应与回放 YAML |
| `/requests` | DELETE | 是 | 清空录制 |
| `/state` | GET | 是 | 各 store 的条目数与键列表 |
| `/state` / `/state/{name}` | DELETE | 是 | 清空全部或指定 store |
| `/config-files` | GET | 是 | 列出 `gateway.endpoint-files` 匹配到的配置文件；含 `name`、`path`、`writable`、`size`、`lastModified` |
| `/config-files/{name}` | GET | 是 | 读取文件原文 |
| `/config-files/{name}/validate` | POST | 是 | 请求体为 YAML 文本；按「当前配置去掉目标文件 + 新内容」整体校验，返回 `valid`、`endpointCount`、`endpointIds`、`errors`、`issues`（行号/列号/中文提示/原文片段） |
| `/config-files/{name}` | PUT | 是 | 校验通过后写回并热加载；仅允许 `file:` 磁盘资源，classpath 资源返回 409 |

「鉴权」指 `admin-token` 非空时校验请求头 `X-Admin-Token` 或会话 Cookie；`admin-token` 为空时不校验。配置文件写回采用临时文件替换，reload 失败时自动恢复原内容。

管理台页面里的「复制路径」「复制 YAML」不依赖 `navigator.clipboard`：只有 https/localhost 才有这个 API，内网 http + IP 访问时脚本会退回 `document.execCommand('copy')`；两条路都失败才会提示手动复制。

### 1.2 管理台前端工程（admin-ui）

管理台是独立的 Vue 3 + Vite + TypeScript 工程，源码在 `admin-ui/`，页面由浏览器渲染：后端只发 index.html，页面数据全部走上面的管理 API。旧的 Thymeleaf 管理台页面与 `static/gateway/admin-*.js` 已移除，Thymeleaf 只保留给目录共享页。

```bash
cd admin-ui
npm install
npm run dev              # 本地开发，5173 端口，/__gateway 代理到 127.0.0.1:3000
npm run build:jar        # 产物写进 src/main/resources/static/gateway/spa，随 jar 发布
npm run build:standalone # 产物写进 admin-ui/dist，交给 nginx 等静态服务器
npm run typecheck        # vue-tsc --noEmit
```

打包进 jar 有两种方式：

| 方式 | 命令 | 说明 |
| --- | --- | --- |
| 用已提交的产物 | `mvn package` | 构建机不需要 node，直接用仓库里的 `static/gateway/spa` |
| 现场重新构建前端 | `mvn -Pwith-ui package` | `with-ui` profile 在 `generate-resources` 阶段执行 `npm install` 与 `npm run build:jar`，需要本机有 node |

两种部署方式共用同一份 `dist`：

- **jar 内嵌**：访问 `{admin-path}/ui/`，前端与 API 同源，令牌走 `X-Admin-Token` 请求头（跨域时 Cookie 不可用，所以不用 Cookie）。
- **独立部署**：静态服务器托管 `dist/`，两种接法任选其一：
  1. 反代（推荐）：把 `{admin-path}` 反代到后端，前端同源，零配置；
  2. 跨域直连：在 `dist/index.html` 的 `<head>` 里加一行
     `<script>window.__GATEWAY_ADMIN__={apiBase:"http://host:port/__gateway"};</script>`，
     并把 `gateway.cors.allowed-origins` 收窄到静态站点来源。

路由用 hash（`#/endpoints`、`#/requests`、`#/config`），因此刷新任意页面都不会 404，也不需要后端配置 history fallback；`admin-path` 改名后旧地址会自动 302 到对应 hash 路由。

接口前缀不靠猜：`AdminPageController` 返回 index.html 时会把 `contextPath + admin-path` 注入成 `window.__GATEWAY_ADMIN__.apiBase`，所以 `admin-path` 改成 `/admin`、或服务挂在 `server.servlet.context-path` 下都能直接工作。前端仍保留三级兜底（localStorage 手填 → 从 `/ui` 推断 → `/__gateway`），独立部署时可用右上角「连接设置」直接改后端地址并重试。

页面拿不到接口时（404、打到静态站点返回 HTML）会显示「连不上管理接口」而不是令牌输入框——令牌错误只可能是 401，其它情况一律先查地址。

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
| `enabled` | bool | `true` | 关掉后不注册路由；仍做字段/参数/正则等配置校验，但**不参与路由冲突判定**（可与启用接口复用 path+method） |
| `description` | string | — | 接口说明，写入 OpenAPI |
| `tags` | list | `[]` | OpenAPI 分组 |
| `consumes` | list | `[]` | 可接受的请求 Content-Type；仅在请求有 body 时校验 |
| `produces` | list | `[]` | 可返回的 Content-Type；用于 406 判断与 OpenAPI |
| `delay-ms` | long | `0` | 响应前延迟，用于模拟慢接口 |
| `access` | object | — | 端点访问控制，见 2.8 |
| `assertions` | object | — | 回放断言，见 2.9 |
| `request` | object | — | 见 2.2 |
| `response` | object | — | 见 2.3 |
| `scenarios` | list | `[]` | 见 2.5 |

### 2.2 `request`

| 字段 | 类型 | 默认 | 说明 |
| --- | --- | --- | --- |
| `params` | list | `[]` | 入参声明，见 2.2.1 |
| `required-headers` | list | `[]` | 必填请求头快捷写法，缺失返回 400 `HEADER_REQUIRED` |
| `body-required` | bool | `false` | 表单/JSON/文本/multipart 请求体不能为空 |

`application/x-www-form-urlencoded` 与 `multipart/form-data` 都会被解析：普通字段进入 `form.*`，文件可按字段名用 `file.<name>.*` 引用。multipart 文件内容会读入内存，整体受 `max-body-bytes` 限制。

#### 2.2.1 `param`

| 字段 | 类型 | 默认 | 说明 |
| --- | --- | --- | --- |
| `name` | string | 必填 | 参数名；`in: JSON`/`in: XML` 时是字段路径 `user.name`、`/user/name`，XML 数组用 `items[0].sku` |
| `in` | enum | `QUERY` | `QUERY` `PATH` `HEADER` `COOKIE` `JSON` `FORM` `XML` `BODY` |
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

`in: XML` 读取 XML 请求体：元素名即键，同名兄弟元素是列表，属性键带 `@` 前缀（`@id`），命名空间按 localName 匹配。
**SOAP 信封会自动下钻**到 `Envelope/Body` 下的唯一业务元素，因此 `name: InterfaceCode` 直接写元素名即可，不必写 `Body.CallInterface.InterfaceCode`。
只在声明了 `in: XML` 参数时，非法的 XML 请求体才返回 400 `INVALID_XML_BODY`；其他端点仍按原始 body 透传。
XML 请求体同时可通过占位符 `${xml.<路径>}` 读取（路径语义同 `name`），SpEL 里对应 `#xml`。

### 2.3 `response`

| 字段 | 类型 | 默认 | 说明 |
| --- | --- | --- | --- |
| `status` | int | 按 type | `redirect` 默认 302，`empty` 默认 204，其余 200 |
| `type` | enum | `json` | `json` `xml` `text` `file` `directory` `echo` `redirect` `empty` `proxy` |
| `content-type` | string | 按 type | 可覆盖，支持占位符 |
| `charset` | string | `UTF-8` | 文本响应自动补 `charset` |
| `headers` | map | `{}` | 响应头，值支持占位符；`Set-Cookie` 等可直接写 |
| `body` | string | — | 字符串模板（JSON 类型会做语法校验） |
| `json` | object | — | 结构化 JSON，字符串值支持占位符 |
| `xml` | object | — | 结构化 XML，见 2.3.1 |
| `xml-item-name` | string | `item` | XML 数组使用的子元素名（全局作用于该响应内的所有数组） |
| `file` | object | — | 文件流，见 2.4 |
| `directory` | object | — | 目录共享，见 2.4.1 |
| `store` | object | — | 有状态 CRUD 操作，见 2.6 |
| `proxy` | object | — | 代理透传到上游，见 2.7 |
| `location` | string | — | 重定向地址（`type: redirect` 必填） |
| `pretty` | bool | `false` | JSON 是否格式化输出 |
| `variants` | map | `{}` | 媒体类型 → 响应定义，按 `Accept` 选择 |

响应体优先级：`file` > `json`/`xml` > `body`。`type` 决定由哪个渲染器输出；`directory` 的响应体由目录实时生成，不能与 `body`/`json`/`xml`/`file` 同时配置。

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

#### 2.3.2 SOAP 接口（`text/xml`）

SOAP 客户端（如 .NET asmx）发的是 `Content-Type: text/xml` + `SOAPAction` 头 + `Accept: text/xml`。按响应形态分两种配法。

**A. 消费 SOAP 信封、返回 JSON（推荐给网关/联调）**

```yaml
- id: xinan.InterfaceBus
  path: /InterfaceBus.asmx
  methods: [POST]
  consumes: [text/xml, application/soap+xml]   # SOAP 1.2 客户端用 application/soap+xml
  produces: [application/json, text/xml]       # text/xml 只为放行 Accept，实际响应是 JSON
  request:
    body-required: true
    params:
      - name: InterfaceCode
        in: XML                                # 直接写元素名，信封层级自动下钻
        required: true
        status: 401
        message: 缺失目标接口代码
      - name: AccessAccount
        in: XML
      - name: AccessPassword
        in: XML
      - name: Paramters
        in: XML
  response:
    status: 200
    type: json
    json:
      Status: 1
      Error: ''
      Data:
        function: "${params.InterfaceCode}"
        username: "${params.AccessAccount}"
        securet: "${params.AccessPassword}"
        param: "${params.Paramters}"
```

`in: XML` 的取值规则：

- 元素名即参数名；嵌套写 `CallInterface.InterfaceCode` 或 `/CallInterface/InterfaceCode`；数组写 `items[0].sku`。
- SOAP 信封 `Envelope/Body/业务元素` 会自动下钻一层，所以直接写 `InterfaceCode` 就够，不必带 `Body` 前缀。
- 命名空间（`xmlns:soap`、`xmlns="http://tempuri.org/"`）按 localName 忽略，不用配。
- 属性以 `@` 前缀读（`@id`）；`xmlns*` 声明不进树。
- 同名兄弟元素是列表，`tags.tag[1]` 取第二个。
- `type` 转换、`required`、`pattern`、`min/max` 与 JSON 参数完全一致；整段信封也可以用 `in: BODY` 或 `${body}` 拿。
- 解析失败**只在端点声明了 `in: XML` 参数时**返回 400 `INVALID_XML_BODY`；没声明的端点仍按原始 body 透传。解析器禁用 DOCTYPE 与外部实体（XXE）。
- 同时提供 `${xml.<路径>}` 占位符与 SpEL 的 `#xml` 变量，路径语义与参数名一致。

`produces` 里那个 `text/xml` 是**接受声明**：`strict-content-negotiation` 默认 `true`，只要 `Accept: text/xml` 打进来而 `produces` 没有 `text/xml`，就会在路由层 406；加上它以后请求能进端点，实际响应的 `Content-Type` 仍由 `response.type`/`content-type` 决定（这里是 `application/json`）。

**B. 返回 SOAP 信封（标准 SOAP 服务端）**

`XmlWriter` 的元素/属性名只接受 `[A-Za-z_][A-Za-z0-9._-]*`，**不接受 `soap:` 这类带冒号的前缀**，所以 `type: xml` 生成不出 `<soap:Envelope>`。要精确控制前缀、`xsi:type`、CDATA，用 `type: text` 手写信封：

最小可用写法（响应入参回显，实测 200 + `text/xml;charset=utf-8`）：

```yaml
- id: xinan.InterfaceBus
  path: /InterfaceBus.asmx
  methods: [POST]
  consumes: [text/xml, application/soap+xml]     # SOAP 1.2 客户端用 application/soap+xml
  produces: [text/xml;charset=utf-8]
  request:
    body-required: true
    params:
      - name: InterfaceCode
        in: XML
  response:
    status: 200
    type: text
    content-type: text/xml;charset=utf-8
    body: |
      <?xml version="1.0" encoding="utf-8"?>
      <soap:Envelope xmlns:soap="http://schemas.xmlsoap.org/soap/envelope/">
        <soap:Body>
          <CallInterfaceResponse xmlns="http://tempuri.org/">
            <CallInterfaceResult><![CDATA[{"Status":1,"Error":"","Data":{"function":"${params.InterfaceCode}"}}]]></CallInterfaceResult>
          </CallInterfaceResponse>
        </soap:Body>
      </soap:Envelope>
```

要点：

- 业务值放进 `<![CDATA[...]]>`，`type: text` **不做任何 XML 转义**；JSON 里含引号的内层字段再补 `.replace('"', '\\"')`，否则 CDATA 保住 XML 合法性、JSON 本身却是坏的。
- 取值优先用 `in: XML`/`${xml.*}`，不要再用 `#body.replaceAll(...)` 手搓正则——无匹配时它会原样返回整段 body，把整个信封回显出去。
- 同时服务 SOAP 与 JSON 调用方用 `variants`（`text/xml` 放第一项，无 `Accept` 时取第一项）：

```yaml
  consumes: [text/xml, application/json]
  produces: [text/xml;charset=utf-8, application/json;charset=utf-8]
  response:
    variants:
      text/xml:
        type: text
        content-type: text/xml;charset=utf-8
        body: |
          ...
      application/json:
        type: json
        json: { Status: 1, Error: '' }
```

- **错误响应**：参数校验失败、`body-required`、路由 406/415 的错误体固定是 `application/json`，SOAP 客户端往往直接报解析失败。要返回规范 Fault，就把 `params.required` 交给场景判断（场景条件支持 `source: xml`，可按元素是否存在命中）：

```yaml
  request:
    body-required: false
  response: { ... 正常信封 ... }
  scenarios:
    - name: missing-interface-code
      when:
        - source: xml
          key: InterfaceCode
          exists: false
      response:
        status: 500
        type: text
        content-type: text/xml;charset=utf-8
        body: |
          <?xml version="1.0" encoding="utf-8"?>
          <soap:Envelope xmlns:soap="http://schemas.xmlsoap.org/soap/envelope/">
            <soap:Body>
              <soap:Fault>
                <faultcode>soap:Client</faultcode>
                <faultstring>缺失目标接口代码</faultstring>
              </soap:Fault>
            </soap:Body>
          </soap:Envelope>
```


### 2.4 `file`

| 字段 | 类型 | 默认 | 说明 |
| --- | --- | --- | --- |
| `path` | string | 必填 | `classpath:` / `file:` / 绝对或相对路径，支持占位符 |
| `filename` | string | 文件原名 | 下载文件名，支持占位符；自动 RFC 5987 编码 |
| `attachment` | bool | `true` | `attachment` / `inline` |
| `content-type` | string | 按扩展名 | 可覆盖 |
| `render-template` | bool | `false` | 是否把文本文件内容当模板渲染（CSV/TXT/XML/HTML） |
| `encoding` | string | `UTF-8` | 模板读写编码（如 `GBK`），仅在 `render-template=true` 时生效 |

### 2.4.1 `directory`

把一个文件系统目录挂到 HTTP 路径上，访问目录返回 HTML 文件列表，访问文件直接流式输出。路由路径必须以 `/**` 结尾，通配符匹配到的剩余路径会作为目录内相对路径。

```yaml
- id: share-files
  path: /share/**
  methods: [GET, POST]        # 需要上传/新建目录/登录时必须有 POST
  description: 共享目录浏览与下载
  response:
    type: directory
    directory:
      path: ./shared
      listing: true
      download: true
      show-hidden: false
      upload: true            # 允许上传文件
      mkdir: true             # 允许新建目录
      max-upload-bytes: 10485760
      overwrite: false
      auth:                   # 不配置则公开访问
        username: demo
        password: change-me
        session-ttl-minutes: 120
```

| 字段 | 类型 | 默认 | 说明 |
| --- | --- | --- | --- |
| `path` | string | 必填 | 共享目录根路径，仅支持文件系统；支持 `./share`、`D:/share`、`file:./share`，不支持 `classpath:`；支持占位符 |
| `listing` | bool | `true` | 是否允许目录浏览；`false` 时目录请求返回 403（存在 `index-file` 时仍会展示首页） |
| `download` | bool | `true` | 直接访问文件时默认 `attachment`；`false` 时默认 `inline` |
| `show-hidden` | bool | `false` | 是否在列表中显示 `.` 开头或带隐藏属性的文件；关闭时直链访问隐藏文件返回 403 |
| `max-entries` | int | `2000` | 单次列表最多展示的条目数，超出会截断并提示；同时限制 ZIP 内文件数 |
| `index-file` | string | `index.html` | 目录首页文件名；存在时优先返回该文件而不是列表，置空可关闭 |
| `zip` | bool | `true` | 是否允许 `?download=zip` 把当前目录流式打包下载 |
| `max-file-bytes` | long | `0` | 单文件下载大小上限，超过返回 413；`0` 表示不限 |
| `max-zip-bytes` | long | `0` | ZIP 打包总大小上限，超过返回 413；`0` 表示不限 |
| `upload` | bool | `false` | 是否允许向当前目录上传文件（POST + `multipart/form-data`）；需要路由 `methods` 含 `POST` |
| `mkdir` | bool | `false` | 是否允许在当前目录新建子目录（POST 表单 `action=mkdir&name=...`）；同样需要 `POST` |
| `max-upload-bytes` | long | `0` | 单个上传文件的上限，超过返回 413；`0` 表示不限（仍受 `gateway.max-body-bytes` 限制） |
| `overwrite` | bool | `false` | 是否允许覆盖同名文件；`false` 时返回 409 |
| `auth.username` / `auth.password` | string | — | 目录访问凭据；两项都配置才启用登录，只配一项是配置错误 |
| `auth.session-ttl-minutes` | long | `120` | 登录会话有效期（分钟），Cookie 为 HttpOnly + SameSite=Strict，作用路径为该目录路由前缀 |
| `transfer.root-id` | string | — | 复用传输模块的安全目录 id（须存在于 `file.storage.safe-roots`）；配置后下载走 transfer 签名直链、上传走网关代理分片 |
| `transfer.mode` | string | `chunked` | 上传模式：`chunked`（分片）或 `proxy`；目前两者都落到网关代理分片 |
| `transfer.chunk-size` | long | `8388608` | 浏览器分片大小（字节），`0` 表示取默认 8 MB |

文件访问行为：

- 目录 URL 没有结尾 `/` 时返回 302，补上 `/` 后再展示列表，保证列表内的相对链接正确。
- 文件默认 `Content-Disposition: attachment`；追加 `?download=false` 可改为 `inline` 预览，`?download=true` 可强制下载。
- 目录追加 `?download=zip` 可下载 ZIP 包；ZIP 采用流式写出，不整体读入内存，内嵌路径保留相对目录结构。
- `Content-Type` 按扩展名推断，文本类型会补 `charset`；中文文件名按 RFC 5987 编码。
- 相对路径会与根目录拼接并规范化；`..` 越界、绝对路径、指向根目录外的软链接返回 403；路径不存在返回 404。
- 支持断点续传式下载：响应带 `Accept-Ranges: bytes`，单段 `Range` 返回 206（三种写法都支持：`bytes=0-99`、`bytes=900-`、`bytes=-100`），不可满足返回 416 并带 `Content-Range: bytes */总长度`。
- `ETag`/`Last-Modified` 支持 `If-None-Match`/`If-Modified-Since` 返回 304；`If-Range` 与当前 ETag/时间不匹配时退回整文件 200。
- 多段 `Range`（如 `bytes=0-1,3-4`）按 416 处理，不生成 `multipart/byteranges`；`?download=zip` 是 chunked 流式打包，不支持 `Range`；未接入传输模块时上传是整文件流式写入，不支持分片续传。
- 目录信息实时读取，不缓存；文件按流输出，不整体读入内存。

写操作（需要 `methods` 包含 `POST`）：

| 请求 | 说明 |
| --- | --- |
| `POST multipart/form-data`，文件字段任意（不写 `action` 时按上传处理） | 上传文件到当前目录；多文件请逐个请求（每个请求一个文件字段） |
| `POST application/x-www-form-urlencoded`，`action=upload` | 同上，显式声明上传 |
| `POST ?action=upload&filename=docs.zip`，请求体就是文件字节 | 列表页用的流式上传：服务端边收边写盘（先写同目录临时文件再改名），支持大文件，**不受 `gateway.max-body-bytes` 限制**，只受 `directory.max-upload-bytes` 约束 |
| `POST application/x-www-form-urlencoded`，`action=mkdir&name=docs` | 新建子目录 |
| `POST application/x-www-form-urlencoded`，`action=mkdir&name=a/b/c` | 一次创建多级目录；`\` 也当分隔符，多余斜杠忽略，已存在的层级直接复用 |
| `POST ...?action=logout`（任意表单） | 退出目录登录，清理会话 Cookie |

- 成功统一返回 `303` 跳回目录列表；失败返回统一错误结构（400 名称非法、403 未开启写操作、409 同名冲突、413 超过上传上限）。
- 文件名会去掉浏览器带上的目录前缀，再校验路径分隔符、Windows 保留名（`CON`/`NUL`/`COM1`…）、隐藏名前缀；`show-hidden=false` 时不允许创建 `.` 开头的条目。
- 只会在当前目录内创建条目，目标为软链接时一律 403，避免借软链接写到共享根之外。
- 列表页只在工具栏放「上传文件」「新建目录」两个按钮，点开才是弹窗；上传弹窗里可以点击选择、把文件拖进去，或直接按 `Ctrl+V` 粘贴截图/文件（截图按时间戳重命名为 `paste-yyyyMMdd-HHmmss.png`）。文件先进入待上传队列，可逐个移除，前端会按 `max-upload-bytes` 先做一次预校验；提交时仍是「一个文件一个请求」，顺序上传。
- 页面上传走上面的流式通道，所以 37 MB、几百 MB 的文件都能传，不占服务端内存；multipart 上传保留给脚本客户端，但那条路仍受 `gateway.max-body-bytes`（默认 2 MB）约束，超了会直接 413。
- 如果前面有反向代理，记得放开限制：nginx 默认 `client_max_body_size 1m`，需要调大并重载，否则浏览器只会看到连接被中断。
- 新建目录弹窗支持多级写法（如 `docs/2026/11`），一次请求即可建完整路径；每一段都要过名称校验，所以 `..`、隐藏前缀、系统保留名照样被拒绝。层级上限 32 层。

目录登录（配置 `auth` 后）：

- 未登录访问任意路径（含文件直链、ZIP、上传）会返回登录页（HTML，状态 200）；对 POST 请求直接返回 401 `DIRECTORY_UNAUTHORIZED`。
- 登录页下发 RSA 公钥（SPKI Base64），浏览器用随应用托管的 node-forge（`static/gateway/vendor/forge.min.js`）以 `RSA-OAEP` + `SHA-256` 加密密码后提交；服务端要求字段 `password-algorithm=rsa-oaep-sha256`，明文密码直接 400 拒绝。
- 密码比对使用常量时间比较，失败返回 401 并重新渲染登录页；会话 Cookie 名为 `GW_DIR_<接口 id 摘要>`，值为 HMAC-SHA256 签名的 `v1.<用户>.<过期时间>`，进程重启后失效。
- 加密不依赖 WebCrypto，所以内网 `http://192.168.x.x` 这类非安全上下文也能正常登录；整页只从本站加载脚本，CSP 为 `script-src 'self'`。

> 该响应类型默认没有额外鉴权，等同于把配置指定的目录开放给能访问该端口的调用方；需要凭据时用 `directory.auth`，需要机器间调用时也可在端点级 `access` 上叠加令牌、Basic Auth 或 IP 白名单。生产环境仍应只绑定内网地址，并避免把含敏感信息的目录配置为共享根。

接入传输模块后（配置了 `transfer.root-id` 且 `modules.transfer.enabled=true`）的额外行为：

- 列表渲染时一次查出当前目录所有 `relPath → fileId`；有 `fileId` 的条目下载链接换成 transfer 的签名直链（`/transfer/api/v1/files/{id}/download?expires=..&signature=..`），支持 Range、断点与限速；直接访问文件路径返回 302 到该直链。
- 没有 `fileId` 的文件（历史文件、直接拷进磁盘的文件）继续走网关本地流，行为与未接入时一致，不需要迁移元数据。
- 上传由页面 JS 自动切片，走网关代理接口，浏览器不需要 transfer 的 API Key：
  - `POST /__gateway/directory-chunks/init?endpoint=<id>&dir=<当前目录>&filename=<名>&size=<字节>` → `{uploadId, chunkSize, chunkCount, uploaded[], skipped, fileId}`
  - `POST /__gateway/directory-chunks/chunk?endpoint=<id>&uploadId=..&index=<n>`，请求体就是分片字节
  - `POST /__gateway/directory-chunks/complete?endpoint=<id>&uploadId=..` → `{fileId, fileName, size, downloadHref}`
- `init` 会复用同路径、同大小的未完成会话并返回已落分片，刷新页面后重选同一个文件即可续传；同名文件按「自动追加序号」处理。
- 权限完全由目录自己的会话（`directory.auth`）或公开可写策略决定；传输模块的 `X-API-Key` 不会下发给浏览器。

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
| `source` | `header` `query` `path` `cookie` `form` `json` `xml` `body`，默认 header |
| `key` | 来源中的键；`xml` 来源写元素路径（同 `in: XML`），`body` 来源必须显式给空串 `key: ''` |
| `value` | 精确匹配 |
| `matches` | 正则全匹配 |
| `exists` | `true` 存在 / `false` 不存在；`false` 命中即视为条件成立，不再做后续值判定 |
| `in` | 候选值集合 |
| `ignore-case` | 字符串比较忽略大小写 |

`value` / `matches` / `exists` / `in` 至少配置一个；多个同时配置时是 AND。

### 2.6 `store`（有状态 CRUD）

```yaml
response:
  type: json
  store:
    name: todos
    operation: create
    id-field: id
  json:
    code: 0
    item: "${store.item}"
    total: "${store.count}"
```

| 字段 | 类型 | 默认 | 说明 |
| --- | --- | --- | --- |
| `name` | string | 必填 | store 名，进程内全局共享 |
| `operation` | enum | 必填 | `list` `get` `create` `update` `delete` |
| `key` | string | 自动 | 定位条目用的键名，按 PATH → QUERY → HEADER → FORM 顺序查找 |
| `id-field` | string | `id` | `create` 时写入自增 ID 的字段名；请求体已带该字段则沿用 |

行为：

- `create` 请求体必须是 JSON 对象，否则 400 `STORE_BODY_REQUIRED`；未带 `id-field` 时自动填自增 ID。
- `get` / `update` / `delete` 找不到条目返回 404 `STORE_ITEM_NOT_FOUND`；`update` 用请求体整体覆盖。
- 操作用于写入上下文，再交给 `json`/`text` 等渲染：`${store.item}` 单条、`${store.items}` 全部、`${store.count}` 数量、`${store.item.<field>}` 单字段。
- 数据只在内存（`ConcurrentHashMap`），进程重启即清空；管理端 `DELETE /__gateway/state` 可重置。

### 2.7 `proxy`（代理透传）

```yaml
response:
  type: proxy
  proxy:
    base-url: "http://127.0.0.1:8080"
    path: /upstream/api
    timeout-ms: 3000
    forward-headers: [X-Request-Id]
    forward-query: true
```

| 字段 | 类型 | 默认 | 说明 |
| --- | --- | --- | --- |
| `base-url` | string | 必填 | 上游根地址，支持占位符（可按请求头动态指定） |
| `path` | string | 当前请求 path | 上游路径，支持占位符 |
| `timeout-ms` | long | `3000` | 连接+读取超时 |
| `forward-headers` | list | `[]` | 额外透传的请求头；`Content-Type`/`Accept` 自动携带，`Host`/`Content-Length` 等不转发 |
| `forward-query` | bool | `true` | 是否把当前查询串拼到上游 URL |

上游返回的状态码、`Content-Type`、`Content-Disposition`、`Cache-Control` 会回写；网络异常或超时统一 502 `PROXY_ERROR`。请求方法与方法体原样透传。

### 2.8 `access`（端点访问控制）

```yaml
- id: secured-api
  path: /api/secure
  methods: [GET]
  access:
    token: "s3cret-token"
    header: X-Access-Token
    query: access_token
    cookie: GW_ACCESS_TOKEN
    basic-username: demo
    basic-password: demo123
    allow-ips: [127.0.0.1, "10.0.*.*"]
  response:
    type: json
    json:
      ok: true
```

| 字段 | 类型 | 默认 | 说明 |
| --- | --- | --- | --- |
| `token` | string | — | 期望的令牌值，常量时间比较；为空表示不启用令牌 |
| `header` | string | `X-Access-Token` | 令牌请求头名 |
| `query` | string | — | 可选：同时接受该查询参数名中的令牌 |
| `cookie` | string | — | 可选：同时接受该 Cookie 中的令牌 |
| `basic-username` / `basic-password` | string | — | Basic Auth 用户名与密码，必须成对配置 |
| `allow-ips` | list | `[]` | IP 白名单，支持精确 IP 与 `*` 通配（如 `10.0.*.*`）；为空表示不限制 |

规则按 `IP 白名单 → Basic Auth → 令牌` 顺序校验，**所有已配置的规则都必须通过**；未配置任何规则时启动校验会直接报错。IP 不通过返回 403 `ACCESS_IP_FORBIDDEN`；Basic/令牌不通过返回 401 `ACCESS_UNAUTHORIZED`，Basic 场景会带 `WWW-Authenticate` 响应头。

`access` 在参数解析与响应渲染之前执行，未通过时不会记录请求体、也不会执行业务逻辑。IP 取 `request.getRemoteAddr()`，不信任 `X-Forwarded-For`；部署在反向代理后时，应让代理直连或按代理地址配置白名单。

### 2.9 `assertions`（回放断言）

```yaml
- id: check-profile
  path: /api/profile
  methods: [GET]
  response:
    type: json
    json:
      ok: true
  assertions:
    status: 200
    content-type: application/json
    body-contains: ['"ok":true']
    body-not-contains: ["error"]
    max-duration-ms: 800
```

| 字段 | 类型 | 默认 | 说明 |
| --- | --- | --- | --- |
| `status` | int | — | 期望状态码，100-599 |
| `content-type` | string | — | 期望 Content-Type，忽略大小写与 `charset` 等参数 |
| `body-contains` | list | `[]` | 响应体必须全部包含的文本 |
| `body-not-contains` | list | `[]` | 响应体不能包含的文本，命中任一即失败 |
| `max-duration-ms` | long | — | 最大允许耗时，不能为负数 |

断言只在「请求记录一键重放」时执行，返回逐项 PASS/FAIL；普通线上请求不额外读取响应体。重放使用服务本机地址，录制时被打码的 `Authorization`/`Cookie` 不会自动带回，安全端点需要重新提供凭证。

### 2.10 `datasources` 与 SQL 查询

接口文件顶层可以声明多个数据源，端点上写 `datasource` + `sql` 即可在返回前执行查询，结果通过 `rows`/`row`/`count` 进入响应模板。

```yaml
version: "1.0"

datasources:
  - name: SQLITE_DB
    url: jdbc:sqlite:${FILE_DB:./db/commons.db}
    driver-class-name: org.sqlite.JDBC
  - name: POSTGRESQL
    url: jdbc:postgresql://${DB_HOST:127.0.0.1}:${DB_PORT:5432}/${DB_NAME:commons}
    driver-class-name: org.postgresql.Driver
    username: ${DB_USER:postgres}
    password: ${DB_PASSWORD:postgres}
    hikari:
      maximum-pool-size: 10
      minimum-idle: 2

endpoints:
  - id: commons-query
    path: /api/v1/commons
    methods: [GET]
    datasource: SQLITE_DB
    sql: |
      select username, age from userinfo
      where (#{name} is null or username like '%' || #{name} || '%')
      order by username
    request:
      params:
        - name: name
          in: QUERY
    response:
      type: json
      template: freemarker
      body: |
        {
          "status": 200,
          "count": ${count?c},
          "data": [
        <#list rows as r>
            {"username": "${r.username?json_string}", "age": ${r.age?c}}<#sep>,</#sep>
        </#list>
          ]
        }
```

**数据源字段**

| 字段 | 说明 |
| --- | --- |
| `name` | 必填，端点用它引用；同名冲突直接报错 |
| `url` | 必填，支持 `${ENV:默认值}` 环境占位符，只在启动/热加载时解析一次 |
| `driver-class-name` | 可选；内置 SQLite（`org.sqlite.JDBC`）、PostgreSQL（`org.postgresql.Driver`）、MySQL（`com.mysql.cj.jdbc.Driver`），其他库自行加依赖 |
| `username` / `password` | 可选 |
| `read-only` | 默认 true；执行期按连接设置，驱动不支持（如 SQLite）时静默跳过 |
| `connectivity-check-on-startup` | 默认 false：数据库晚于服务启动也能起 |
| `hikari.*` | 池参数，白名单：`maximum-pool-size`、`minimum-idle`、`connection-timeout-ms`、`idle-timeout-ms`、`max-lifetime-ms`、`keepalive-time-ms`、`validation-timeout-ms`、`leak-detection-threshold-ms`、`initialization-fail-timeout-ms`、`pool-name`、`connection-test-query`、`auto-commit`，其余键报错 |

数据源也可以写在 `application.yml` 的 `gateway.datasources` 下（连接串属于环境配置时更方便），与接口文件里的声明合并。

**端点字段**

| 字段 | 说明 |
| --- | --- |
| `datasource` | 引用数据源名，与 `sql` 必须成对出现 |
| `sql` | 只允许单条 `select` / `with`；兼容别名 `result-set` |
| `max-rows` | 单次最多返回行数，超出截断；默认取 `gateway.datasource-defaults.max-rows`（1000） |
| `query-timeout-seconds` | 查询超时，默认 10 秒，超时返回 502 |

**参数绑定**

- SQL 里写 `#{参数名}`，执行时转成 JDBC 的 `?` 走 `PreparedStatement`，**请求值永远不拼进 SQL 文本**。
- `#{参数名}` 必须对应 `request.params` 里已声明的入参，否则启动期报错。
- 禁止在 `sql` 里写 `${...}`：那是字符串拼接，配置校验直接拒绝。

**结果变量**

| 变量 | 类型 | 说明 |
| --- | --- | --- |
| `rows` | `List<Map>` | 全部行；列名大小写不敏感 |
| `row` | `Map` | 首行；无数据时为空 Map |
| `count` | 数字 | 实际返回行数 |
| `truncated` | 布尔 | 是否因 `max-rows` 被截断 |

`rows` 也可以直接放进结构化 `json`：`data: "${rows}"` 会原样序列化成数组，适合「查出来直接返回」。

**响应模板引擎**

`response.template` 可选 `spel`（默认）或 `freemarker`。选 `freemarker` 时 `body` 由 FreeMarker 渲染：

- 循环 `<#list rows as r> ... </#list>`，分隔符 `<#sep>,</#sep>`，条件 `<#if>`；
- 字符串进 JSON 用 `${r.username?json_string}`（自动转义引号/反斜杠），数字用 `${r.age?c}`；
- 缺失字段渲染为空串（`classic_compatible`），也可写 `${r.age!"0"}`；
- 数字统一按计算机格式输出（`1000` 而不是 `1,000`），保证拼出的 JSON 合法；
- 语法在保存配置时就会编译检查，错误定位到模板行号。

FreeMarker 与占位符是两条互不干扰的路径：只有标了 `template: freemarker` 的响应才走 FreeMarker，其余端点行为不变。

**安全与运维**

- 只读：SQL 静态校验（单条 select/with、禁止多语句、禁止 `${}`）+ 连接级 `setReadOnly`（驱动支持时）。
- 限流：`max-rows` 截断、`query-timeout-seconds` 超时、单列文本超过 64KB 截断。
- 错误：查询失败返回 502 `QUERY_FAILED`，错误消息截断 300 字符，不回显完整 SQL。
- 管理端 `GET {admin-path}/datasources` 返回各池的名称、URL、驱动与 active/idle/total 连接数（不含密码）。

## 3. 占位符

语法 `${表达式}`，支持 `${表达式:-默认值}`。

| 表达式 | 示例 | 结果 |
| --- | --- | --- |
| `params.<name>` | `${params.profileId}` | 已解析入参（保留类型） |
| `<name>` | `${profileId}` | 等价于 `params.<name>` |
| `query.<key>` | `${query.fields}` | 查询参数生效值（含默认值）；同名参数只取第一个 |
| `query.<key>[i]` / `query.<key>[*]` | `${query.tag[1]}` / `${query.tag[*]}` | 同名查询参数的第 i 个值 / 全部值（数组） |
| `path.<var>` | `${path.id}` | 路径变量 |
| `header.<name>` | `${header.X-Tenant-Id}` | 请求头，大小写不敏感；未传时输出 `null` |
| `cookie.<name>` | `${cookie.sid}` | Cookie |
| `form.<name>` | `${form.username}` | 表单字段 |
| `json.<path>` | `${json.user.name}` / `${json./user/name}` / `${json.items[0].sku}` | JSON 请求体字段 |
| `xml.<path>` | `${xml.CallInterface.InterfaceCode}` / `${xml.tags.tag[1]}` | XML/SOAP 请求体元素，语义同 `in: XML`；属性写 `@id` |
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
| `fake:name` | `${fake:name}` | 随机中文姓名 |
| `fake:phone` | `${fake:phone}` | 随机 11 位手机号（合法号段） |
| `fake:id-card` | `${fake:id-card}` | 随机 18 位身份证号，校验位正确 |
| `fake:date:±n` | `${fake:date:-7}` / `${fake:date:+3:yyyyMMdd}` | 相对今天偏移 n 天，可追加日期格式 |
| `file.<name>.<field>` | `${file.avatar.filename}` | multipart 文件：`filename`/`content-type`/`size`/`base64`/`text` |
| `store.item` / `store.items` / `store.count` | `${store.items}` | 当前 store 操作结果：单条/全部/数量 |
| `store.item.<field>` | `${store.item.title}` | 单条记录字段 |
| `rows` / `row` / `count` / `truncated` | `${rows}` / `${row.username}` | 数据源查询结果（见 2.10） |
| `spel:<expr>` | `${spel: #params['age'] >= 18 ? 'adult' : 'minor'}` | 执行 SpEL 表达式，可做条件、算术、字符串方法与类型引用 |
| `:-` 默认值 | `${json.nickname:-匿名}` | 解析不到时使用默认值 |

规则：

- 结构化 `json`/`xml` 中，**整体**就是一个占位符时保留原始类型（数字/布尔/数组/对象）；混在文本里则转成字符串。
- 已声明但未传的可选参数返回空串，不会触发严格模式报错。
- 请求头（`header.<name>`，以及声明为 `in: HEADER` 的可选入参）未传时输出 null，不报占位符错误：结构化 JSON 里是 `null` 值，XML 里是空元素，文本/响应头/文件模板里是字符串 `null`。需要别的值时用 `${header.X-Token:-默认值}`，兜底优先于 null。
- `random`/`uuid`/`seq`/`fake:*` 每次出现独立求值；需要多处一致时先落字段，或使用请求级常量（`traceId`）。
- `fake:date:±n` 中的 `:-` 是负号，不会被当成默认值分隔符。
- `${spel: ...}` 提供以下变量：`#params`（已解析入参，保留类型）、`#query`/`#queryValues`、`#path`、`#header`/`#headers`、`#cookie`/`#cookies`、`#form`、`#json`（Map/List）、`#body`、`#store`、`#traceId`、`#uuid`、`#timestamp`、`#now`、`#today`、`#request`、`#endpoint`。
- `#query`、`#path`、`#header`、`#cookie`、`#form` 会合并已声明参数的生效值，因此包含默认值与类型转换；`#queryValues` 保留同名查询参数的全部原始值。
- SpEL 表达式内不能出现 `}`（会提前结束占位符）；需要列表/Map 字面量时改用 `#json` 或提前声明参数。表达式中的 `}` 字符串同样不支持。
- SpEL 使用标准求值上下文，可调用方法、引用类型，能力等同脚本；仅用于内部可信配置，不要加载外部人员可修改的 YAML。

完整的 SpEL 变量、运算符、类型保留、错误处理、新增变量/函数的开发步骤见 [SPEL.md](SPEL.md)。

## 4. 启动期校验清单

- id/path 必填、path 以 `/` 开头、不占用管理前缀
- 方法名合法；媒体类型可解析；`type` 合法
- 启用中的接口之间：同一路径 + 方法重叠视为冲突（`{id}` 与 `{profileId}` 归一化后比较；`enabled: false` 的接口不参与，所以可用它保留旧版本配置）
- `PATH` 参数必须出现在 path 模板中；参数重复声明
- 正则、日期格式可编译；`min-length ≤ max-length`、`min ≤ max`
- 响应体与类型匹配：`json`/`xml` 需有 `json`/`xml`/`body`，`file` 需 `file.path`，`directory` 需 `directory.path` 且 path 以 `/**` 结尾，`redirect` 需 `location`
- XML 顶层单键、元素名合法；`xml-item-name` 合法
- 场景必须有 `when`
- `store` 必须有 `name` 与合法 `operation`；`proxy` 必须有 `base-url`
- `file.encoding` 必须是 JVM 支持的字符集；`directory.max-entries` 必须大于 0，`max-file-bytes`/`max-zip-bytes` 不能为负数
- `access` 必须至少配置 token、Basic 或 IP 白名单之一；Basic 用户名与密码必须成对出现
- `assertions` 至少配置一项；`status` 在 100-599，`max-duration-ms` 不能为负数
- 占位符：括号配对、命名空间合法、未声明参数名报错；`fake:` 只接受 name/phone/id-card/date；`spel:` 表达式可解析
- 数据源：名称唯一、url 必填、驱动类可加载、池参数键在白名单内；`datasource` 与 `sql` 成对出现、引用的数据源已声明、SQL 单条只读、`#{}` 参数已在 `request.params` 声明
- `response.template` 只能是 `spel` / `freemarker`；`freemarker` 时 `body` 必填且语法可编译
- 条件至少有一个判定字段

任何一条失败：`fail-fast=true` 阻止启动；`false` 打印 ERROR 后继续。

## 4.1 在管理台改配置：缩进与错误定位

配置页的编辑器是原生 textarea 的增强版（`admin-ui/src/lib/yaml-editor.ts`，零第三方依赖），专门解决「网页里手写 YAML 缩进容易写坏」：

| 操作 | 行为 |
| --- | --- |
| `Tab` | 插入 2 空格；有选区时整块缩进（多行同时右移） |
| `Shift+Tab` | 整块退一层（每行最多去掉 2 个前导空格） |
| `Enter` | 按当前行自动缩进：`key:` 后加一层；`- 标量` 自动补 `- `；`- key: value` 与键对齐 |
| 行首 `Backspace` | 一次退 2 格，不用逐个数空格 |
| 粘贴含 Tab 的内容 | Tab 自动换成 2 个空格并提示 |
| `Ctrl+S` / `⌘+S` | 等同「校验并保存」 |
| 「Tab 转空格」 | 只替换行首缩进区里的 Tab，行内文本不动 |

编辑器高度跟随视口（`clamp(360px, 100vh - 320px, 900px)`），首屏一屏放得下，滚动只发生在文本域内部；行号栏高度由容器定量，不会被上千行行号撑开页面（只写 `overflow: hidden` 裁不住 auto 高度，页面会被撑到上万像素）。鼠标停在行号栏上滚动也会滚正文，滚动到边界不会把页面一起带走。

编辑器下方常驻缩进体检，实时列出：缩进里的 Tab、缩进不是 2 的倍数、比上一行多缩进 2 格以上、`-` 后缺空格、`key:value` 冒号后缺空格、行尾多余空格。多行文本块（`|` / `>`）内部按首行缩进整体放行，不误报；`example.yml` 与 `test-endpoints.yml` 实测零告警。

**刻意不做自动格式化**：YAML 重新序列化会丢注释、改锚点和文本块风格，反而会把写好的配置改坏。编辑器只提示问题，内容改动始终由使用者确认。

校验失败时后端返回结构化定位，前端把每条渲染成可点击按钮，点一下光标直接跳到该行并选中整行：

```json
{"valid": false,
 "errors": ["第 12 行第 9 列：缩进不齐：这一行的缩进与同层其他行不一致（原文：expected <block end>, but found ...）"],
 "issues": [{"line": 12, "column": 9, "hint": "缩进不齐：...", "snippet": "response:"}]}
```

保存链路另有三道兜底：写入前按「当前运行配置去掉该文件 + 新内容」整体校验（不通过不落盘）；写入后 `reload` 失败自动回滚原文件；每次保存前把旧内容备份到 `.config-history/<文件名>/`（最多 100 份，可一键回滚）。

## 5. 常见坑

1. **重复占位符生成不同随机值**：`Location` 和 body 都写 `${random:8}` 会得到两个值。
2. **可选查询参数**：直接 `${query.x}` 是安全的（声明过就返回空串）；未声明的键请用 `${query.x:-}`，否则严格模式 500。
3. **JSON 模板转义**：`body` 模板里手工拼 JSON 时，字符串值要自行转义；优先用结构化 `json`。
4. **XML 数组**：默认 `<item>`，可用 `response.xml-item-name` 改成 `<record>` 等；该名称作用于本响应内所有数组。
5. **文件路径**：`file:` 前缀既可读 classpath 也可读磁盘；配置等同代码，必须评审。`directory` 只支持文件系统目录，且路由必须以 `/**` 结尾，否则子文件无法被定位。
6. **管理端点**：生产环境配置 `admin-token` 或 `admin-enabled: false`。
7. **multipart**：字段和文件会读入内存，受 `max-body-bytes` 限制；同名文件只保留第一个，原始报文不会整体记录，录制里只写字段名和文件元信息。
8. **完整录制的代价**：`full-capture`/`persist-enabled` 会缓存完整响应体，文件下载类接口可能占用大量内存；同时落盘内容含真实请求体，目录要按敏感数据管理，`DELETE /requests` 不会删除已落盘文件。
9. **SpEL 是脚本能力**：标准求值上下文可调用方法、引用类型。只在内部临时测试环境使用，配置来源必须可信；表达式里也不要写 `}`。
10. **SOAP**：`Accept: text/xml` 打到 `produces` 只有 `application/json` 的端点会 406；入参用 `in: XML`（信封层级自动下钻），不要用 `in: JSON`；要返回信封时 `type: xml` 的元素名不接受 `soap:` 前缀，得用 `type: text` 手写。完整写法见 2.3.2。
11. **缩进报错看不懂**：SnakeYAML 报的是英文 `mapping values are not allowed here`，真正的错误往往在上一行。管理台会把问题翻译成「第 N 行第 M 列 + 中文猜测 + 原文片段」，并支持点击跳转（见 4.1）；先看行号，再检查该行和它上面一行的缩进差是否正好是 2 的倍数。
12. **同一 path 想留两份配置**：切版本时把旧端点改成 `enabled: false` 即可与新的共存，校验不会报冲突（它本来就不注册路由）；但 `id` 仍然全局唯一，别复制出重复 id。运行时接口 `POST /endpoints/{id}/enabled` 改的是内存开关，不会让 `enabled: false` 的端点真正注册路由，要生效得改配置文件并重载。

## 6. 传输模块配置（`transfer.yml`）

传输模块默认关闭。开关在 `application.yml`，配置在独立的 `transfer.yml`（通过 `spring.config.import: optional:classpath:transfer.yml` 引入），两份文件互不覆盖。

| 配置 | 默认 | 说明 |
| --- | --- | --- |
| `modules.transfer.enabled` | `false` | 总开关：为 `false` 时数据源、JPA、`/transfer/**`、鉴权过滤器都不装配 |
| `file.storage.console.enabled` | `false` | 传输模块控制台：为 `true` 时 `/transfer/` 提供页面（产物在 jar 的 `classpath:/console/`），关闭时页面与 `assets` 均 404；同源挂在 `/transfer` 前缀下，不需单独端口 |
| `file.storage.safe-roots[]` | 必填 | 安全目录：`id`、`name`、`path`（**必须绝对路径**）、可选的扩展名/大小限制；不允许嵌套、`temp-dir` 不能落在里面 |
| `file.storage.temp-dir` | `${FILE_ROOT}/tmp` | 分片临时目录，必须与安全目录同一分区（最终是原子 rename） |
| `file.storage.auth.keys[]` | — | 机器调用凭据；`name`、`key`、`admin`、可选 IP 白名单。`reject-default-key: true` 时不允许内置默认值 |
| `file.storage.auth.sign-secret` | — | 下载直链的签名密钥，泄露等于任何人可下载任意 fileId |
| `file.storage.huge.*` | — | 分片默认大小、单文件上限、并发写、CRC 策略、秒传开关 |
| `file.storage.quota.*` / `rate.*` | — | 配额与限速（按主体累计） |
| `file.storage.disk.*` | — | 磁盘水位保护，超过拒绝写入而不是把卷写满 |
| `transfer.datasource.*` | SQLite | 传输模块自己的元数据库：`url`、`driver-class-name`、`username`、`password`、池大小；与网关的 datasource 完全独立 |
| `transfer.jpa.*` | — | `ddl-auto`、`dialect`（默认 `SQLiteDialect`）、`batch-size`、`time-zone`、`show-sql` |
| `transfer.web.prefix` | `/transfer` | 传输模块的挂载前缀；改前缀时目录桥接的签名直链会跟着变 |

注意：

- `safe-roots[].path` 必须是绝对路径，`./data/transfer` 会在启动时报「安全目录必须是绝对路径」；建议写成 `${FILE_ROOT:${user.dir}/data/transfer}/docs` 这种形式。
- SQLite 同一时刻只有一个写者，`transfer.datasource.url` 若是 SQLite，连接池会自动加 `PRAGMA busy_timeout=5000`；并发写高的场景建议换 PostgreSQL/MySQL。
- 目录端点的 `directory.transfer.root-id` 必须能在 `safe-roots` 里找到，且 `directory.path` 与该安全目录解析后的真实路径一致，启动期校验不通过会直接失败。
