# profile-service

配置驱动的 HTTP 服务：**接口不写 Controller，改 YAML 就能改行为**。

技术栈：Java 17 / Spring Boot 4.1.2 / Spring MVC 7 / Jackson 3 / SnakeYAML。

## 能力清单

| 能力 | 说明 |
| --- | --- |
| 接口配置化 | 路径、方法、consumes/produces、超时延迟全部在 YAML 中声明 |
| 动态注册路由 | 启动时把配置编译成路由，注册到自定义 `HandlerMapping`，无需重启写代码 |
| 入参解析 | 来源支持 PATH / QUERY / HEADER / COOKIE / JSON / FORM / XML / BODY，参数名可直接在响应中引用；XML 支持 SOAP 信封自动下钻 |
| 入参校验 | 必填、正则、长度、数值范围、类型转换；失败状态码可按参数配置（如缺租户头返回 401） |
| 请求头契约 | 声明必填/可选请求头，参与校验、占位符与 OpenAPI 契约 |
| 响应头定制 | 响应头值支持占位符，可回显租户号、链路 ID、时间戳等 |
| 多种响应体 | JSON、XML（数组节点名可配）、文本、文件流（含模板编码可配）、目录共享（浏览/预览/下载/ZIP/断点续传 Range/ETag）、原样回显、重定向、空响应 |
| 目录读写 | 目录共享可开关上传文件与新建目录，写操作走 POST；按钮点开弹窗，上传支持点击/拖拽/`Ctrl+V` 粘贴，大文件走流式通道（不受 `max-body-bytes`，只受 `max-upload-bytes`），新建目录支持 `a/b/c` 多级；可限制单文件大小、是否覆盖同名文件 |
| 目录登录 | 目录可配用户名密码，浏览/下载/上传都需登录；密码由浏览器内置前端库（node-forge）RSA-OAEP 加密提交，会话用 HttpOnly Cookie，内网 http 也能用 |
| 内容协商 | 同一路径按 `Accept` 返回 JSON 或 XML（`variants`） |
| 场景剧本 | 按请求头/参数命中不同响应与延迟，模拟上游故障、慢接口、限流 |
| 运行时开关 | `POST /__gateway/endpoints/{id}/enabled` 即时停用/启用接口，无需改配置或重启 |
| 故障注入 | 全局错误率、固定延迟，可按请求头 `X-Mock-Fault` / `X-Mock-Delay-Ms` 强制命中或绕过 |
| 请求录制 | 环形缓冲记录最近请求（敏感头已脱敏），可配置完整录制并追加落盘为 JSONL，一键生成回放 YAML |
| 端点访问控制 | 端点可配令牌（Header/Query/Cookie）、Basic Auth、IP 白名单，规则可叠加，在参数解析前拦截 |
| 有状态 CRUD | 接口可挂内存 store，支持 list/get/create/update/delete，响应里用 `${store.*}` 引用 |
| 数据源查询 | 顶层 `datasources` 声明多个 JDBC 数据源（SQLite/PostgreSQL/MySQL 驱动内置），端点写 `datasource` + `sql` 即可查库；参数走 `#{}` 预编译绑定，结果用 `rows`/`row`/`count` 消费 |
| 结果集模板 | `response.template: freemarker` 时 body 由 FreeMarker 渲染（`<#list rows as r>` 循环、`?json_string` 转义），也可在结构化 `json` 里直接写 `"${rows}"` |
| 代理透传 | 配置 `type: proxy` 把请求转发到上游，回写状态码、Content-Type 与关键响应头 |
| 占位符引擎 | `${query.x}` `${header.X-Token}` `${json.user.name}` `${xml.CallInterface.InterfaceCode}` `${now:格式}` `${uuid}` `${random:6}` `:-默认值`；支持 `${spel: ...}` 做条件与运算；请求头未传在 JSON 里输出 null |
| 假数据 | `${fake:name}` `${fake:phone}` `${fake:id-card}` `${fake:date:-7}`，生成姓名、手机号、18 位身份证与相对日期 |
| multipart 上传 | 解析字段与文件，字段进 `form.*`，文件用 `${file.<name>.filename|size|content-type|base64|text}` |
| 多值查询参数 | 同名 `?tag=a&tag=b` 支持 `${query.tag[1]}` 与 `${query.tag[*]}`，原 `${query.tag}` 仍取第一个 |
| 统一错误结构 | 所有错误（含 404/405/406/415）返回 `{code,message,status,path,traceId,timestamp}` |
| 链路追踪 | `X-Request-Id` 继承 + `X-Trace-Id` 回写 + MDC + 访问日志（慢请求 WARN） |
| 热加载 | `POST /__gateway/reload`；可开启文件变更自动检测 |
| 管理端点 | 接口清单、健康检查、OpenAPI 3.0，内置浏览器管理控制台页面 |
| 配置增强 | 配置文件在线校验/保存、自动历史备份与回滚、OpenAPI/Postman/HAR 一键转 endpoints YAML |
| 回放与断言 | 请求记录一键重放；端点可配状态码、Content-Type、body 包含/不包含、耗时上限断言 |
| 启动即校验 | 路由冲突、正则非法、占位符拼错、文件缺失等在启动期暴露，fail-fast |
| 文件传输模块（可选） | 同一进程内嵌 `com.zhangfuxing.profileservice.filetransfer`：安全目录、分片上传/秒传/断点续传、限速、配额、Range 下载；默认关闭，`modules.transfer.enabled=true` 开启，挂在 `/transfer/**` |
| 目录端点复用大文件能力 | 目录配置 `transfer.root-id` 后：列表里的下载换成 transfer 签名直链（302），上传走网关代理分片（`/__gateway/directory-chunks`），未登记 fileId 的存量文件仍走本地流 |

## 快速开始
```bash
mvn spring-boot:run
# 或
mvn -DskipTests package && java -jar target/profile-service-1.0.0-SNAPSHOT.jar
```

端口 `3000`（`application.yml` 的 `server.port`）。

## 目录结构

```
profile-service
├── pom.xml
├── README.md
├── docs
│   ├── ARCHITECTURE.md           # 整体框架与请求流程
│   ├── CONFIG-REFERENCE.md       # 配置字段完整参考
│   ├── SPEL.md                   # SpEL 表达式用法、语法与扩展
│   └── DEVELOPMENT-STANDARDS.md  # 开发规范（接手必读）
└── src
    ├── main/java/com/zhangfuxing/profileservice
    │   ├── ProfileServiceApplication.java
    │   └── gateway
    │       ├── config      # 配置模型、YAML 加载、CORS
    │       ├── core        # 路由快照、匹配、场景选择、执行器、运行时开关、请求录制、内存 store
    │       ├── request     # 上下文、参数解析、占位符引擎
    │       ├── render      # json/xml/text/file/directory/echo/redirect/empty/proxy 渲染器
    │       ├── web         # HandlerMapping/Adapter、trace、管理端点、错误出口、响应抓取
    │       ├── openapi     # 配置 → OpenAPI 3.0
    │       └── support     # 异常、错误体、配置校验、回放配置生成
    ├── main/resources
    │   ├── application.yml
    │   ├── gateway/endpoints/example.yml  # 完整示例模板（20 个接口，覆盖全部能力）
    │   └── sample/profiles-export.csv
    └── test  # 34 个端到端用例，真实启动 Tomcat
```

## 文件传输模块（可选）

传输模块是「内嵌」形态：同一份 jar、同一个进程、同一条启动命令，只是默认关闭。

```bash
# 只跑端点服务（默认，与融合前完全一致）
java -jar target/profile-service-1.0.0-SNAPSHOT.jar

# 两个模块一起开
java -jar target/profile-service-1.0.0-SNAPSHOT.jar --modules.transfer.enabled=true
```

三个开关（`application.yml`）：

| 配置 | 作用 |
| --- | --- |
| `modules.transfer.enabled` | 总开关：是否装配传输模块（数据源、JPA、`/transfer/**`、过滤器） |
| `file.storage.console.enabled` | 传输模块自带的管理台页面，默认关闭，避免与主应用静态资源冲突 |
| `gateway.*` 相关开关 | 端点服务与之前一致，不受传输模块影响 |

两套配置各管各的，互不覆盖：

- `application.yml`（+ `endpoints/*.yml`）：网关、端点、管理台；
- `transfer.yml`：`file.storage.*`（安全目录、分片、配额、限速、鉴权 Key）与 `transfer.datasource.*` / `transfer.jpa.*`（传输模块自己的元数据库，默认 SQLite）。通过 `spring.config.import: optional:classpath:transfer.yml` 引入。

目录端点复用大文件能力，只需加一段 `transfer`：

```yaml
- id: share-docs
  path: /share/docs/**
  methods: [GET, POST]
  response:
    type: directory
    directory:
      path: ${FILE_ROOT:./data/transfer}/docs   # 必须与 safe-roots 指向同一目录
      upload: true
      transfer:
        root-id: docs       # 对应 file.storage.safe-roots[].id
        mode: chunked
        chunk-size: 8388608
```

开启后：

- `GET /transfer/api/v1/storage/roots`（带 `X-API-Key`）可独立使用传输模块 API；
- 目录页下载链接自动指向 transfer 签名直链，直接访问文件路径会 302 过去，支持 Range/断点；
- 目录页上传自动切片，刷新后重选同一个文件可续传；没配 `transfer` 的目录端点行为不变；
- 带上 `--file.storage.console.enabled=true` 时，`/transfer/` 提供文件传输控制台（文件浏览、上传队列、会话、回收站、审计、API Key），管理台顶部会出现「文件传输」入口；关闭时页面与 `assets` 一律 404。

控制台是独立前端工程 `transfer-console/`（Vue3 + Vite + ant-design-vue），产物构建到 `src/main/resources/console/`，随 jar 发布：

```bash
cd transfer-console && npm install && npm run build
```

配置字段、开关矩阵与实现取舍见 `docs/TRANSFER-MODULE-PLAN.md`。

## 示例接口

启动后可直接调用（数据全部来自 `src/main/resources/gateway/endpoints`）：

| 方法 | 路径 | 演示点 |
| --- | --- | --- |
| GET | `/api/v1/profiles/{profileId}` | 路径变量、查询参数默认值、必填请求头、响应头回显 |
| POST | `/api/v1/profiles` | JSON 请求体字段引用、类型校验、201 + Location |
| GET | `/api/v1/reports/{reportId}` | 按 `Accept` 返回 JSON 或 XML |
| GET | `/api/v1/profiles/export` | 文件流下载、中文文件名、文件内容模板渲染 |
| GET | `/api/v1/unstable/{id}` | 场景剧本：`X-Scenario: error` 返回 500，`?delay=1` 慢响应 |
| POST/PUT | `/api/v1/echo` | 原样回显请求体 |
| GET | `/api/v1/docs/redirect` | 302 重定向 |
| GET | `/api/v1/ping` | 文本响应与内置占位符 |
| GET | `/api/v1/headers` | 按名引用请求头，未传输出 `null` |
| DELETE | `/api/v1/profiles/{profileId}` | 204 空响应 |
| POST | `/api/v1/login` | 表单入参、敏感字段、Set-Cookie |
| POST/GET | `/api/v1/todos` | 有状态 CRUD：新增、列出（内存 store） |
| GET/PUT/DELETE | `/api/v1/todos/{todoId}` | 查询、更新、删除；不存在返回 404 |
| GET | `/api/v1/proxy/ping` | 代理透传：`X-Upstream` 指定上游，转发 `X-Request-Id` |
| GET | `/api/v1/demo/fake` | 假数据：姓名、手机号、身份证、相对日期 |
| GET | `/api/v1/demo/query` | 同名查询参数：`?tag=a&tag=b` |
| POST | `/api/v1/demo/upload` | multipart：字段 + 文件元信息 |

```bash
# JSON 查询：响应里的 tenantId 来自请求头
curl -i -H 'X-Tenant-Id: tenant-a' 'http://localhost:3000/api/v1/profiles/1001?fields=all'

# 请求头按名引用：没传的 X-Client 在 JSON 里是 null
curl -i 'http://localhost:3000/api/v1/headers'
curl -i -H 'X-Client: web' 'http://localhost:3000/api/v1/headers'

# 同一接口换 XML
curl -i -H 'Accept: application/xml' 'http://localhost:3000/api/v1/reports/R-100'

# 创建
curl -i -X POST -H 'Content-Type: application/json' -H 'X-Tenant-Id: tenant-a' \
  -d '{"name":"李四","age":30,"tags":["vip"]}' 'http://localhost:3000/api/v1/profiles'

# 下载文件
curl -OJ 'http://localhost:3000/api/v1/profiles/export?keyword=vip'

# 模拟上游故障
curl -i -H 'X-Scenario: error' 'http://localhost:3000/api/v1/unstable/9'

# 有状态 CRUD
curl -X POST -H 'Content-Type: application/json' -d '{"title":"first"}' 'http://localhost:3000/api/v1/todos'
curl 'http://localhost:3000/api/v1/todos'

# 代理透传（上游地址由请求头指定）
curl -H 'X-Upstream: http://127.0.0.1:3000' -H 'X-Request-Id: demo' 'http://localhost:3000/api/v1/proxy/ping'

# 假数据与多值查询
curl 'http://localhost:3000/api/v1/demo/fake'
curl 'http://localhost:3000/api/v1/demo/query?tag=a&tag=b'

# multipart 上传
curl -X POST -F 'title=hello' -F 'avatar=@README.md' 'http://localhost:3000/api/v1/demo/upload'

# 运行时停用/启用接口
curl -X POST 'http://localhost:3000/__gateway/endpoints/ping/enabled?enabled=false'
curl -X POST 'http://localhost:3000/__gateway/endpoints/ping/enabled?enabled=true'

# 故障注入：100% 失败，再重置
curl -X POST 'http://localhost:3000/__gateway/fault?error-rate=1.0'
curl -X POST 'http://localhost:3000/__gateway/fault?reset=true'

# 管理端点（配置了 admin-token 时需携带请求头）
curl -H 'X-Admin-Token: your-token' 'http://localhost:3000/__gateway/endpoints'
curl -H 'X-Admin-Token: your-token' 'http://localhost:3000/__gateway/openapi.json'
curl -H 'X-Admin-Token: your-token' 'http://localhost:3000/__gateway/requests?limit=10'
curl -H 'X-Admin-Token: your-token' 'http://localhost:3000/__gateway/recording'
curl -H 'X-Admin-Token: your-token' 'http://localhost:3000/__gateway/state'

# 配置文件列表、读取、校验、写回
curl -H 'X-Admin-Token: your-token' 'http://localhost:3000/__gateway/config-files'
curl -H 'X-Admin-Token: your-token' 'http://localhost:3000/__gateway/config-files/demo.yml'
curl -X POST -H 'X-Admin-Token: your-token' -H 'Content-Type: text/plain' \
  --data-binary @endpoints/demo.yml 'http://localhost:3000/__gateway/config-files/demo.yml/validate'
curl -X PUT -H 'X-Admin-Token: your-token' -H 'Content-Type: text/plain' \
  --data-binary @endpoints/demo.yml 'http://localhost:3000/__gateway/config-files/demo.yml'

# 配置历史与回滚
curl -H 'X-Admin-Token: your-token' 'http://localhost:3000/__gateway/config-files/demo.yml/history'
curl -X POST -H 'X-Admin-Token: your-token' \
  'http://localhost:3000/__gateway/config-files/demo.yml/history/<id>/rollback'

# 导入 OpenAPI / Postman / HAR（请求体是 JSON 原文）
curl -X POST -H 'X-Admin-Token: your-token' -H 'Content-Type: text/plain' \
  --data-binary @openapi.json 'http://localhost:3000/__gateway/import/preview?format=openapi'

# 重放一条请求记录并按端点 assertions 校验
curl -X POST -H 'X-Admin-Token: your-token' 'http://localhost:3000/__gateway/requests/1/replay'
```

管理控制台是 Vue 3 + Vite + TypeScript 单页应用（源码在 `admin-ui/`），按功能分三个 hash 路由：

- `http://localhost:3000/__gateway/ui/#/endpoints`：接口概览、搜索/来源过滤、重载、OpenAPI、故障注入与内存数据清理。
- `http://localhost:3000/__gateway/ui/#/requests`：请求记录、详情、回放 YAML 与一键重放（按端点断言显示 PASS/FAIL）。
- `http://localhost:3000/__gateway/ui/#/config`：端点配置文件查看、编辑、校验、保存、历史版本回滚，以及 OpenAPI/Postman/HAR 导入预览。编辑器带行号与缩进辅助（Tab/Shift+Tab 整块缩进、Enter 自动跟随、粘贴 Tab 自动转空格、实时缩进体检），校验失败按「第 N 行第 M 列」定位并可点击跳转。

前端工程有两种构建与两种部署方式，同一份 `dist` 两边通用：

```bash
cd admin-ui
npm install
npm run dev               # 开发：5173，/__gateway 代理到 127.0.0.1:3000
npm run build:jar         # 产物写进 src/main/resources/static/gateway/spa，随 jar 发布
npm run build:standalone  # 产物写进 admin-ui/dist，交给 nginx 等静态服务器
```

- **打进 jar**：默认 `mvn package` 直接用仓库里已提交的产物，构建机不需要 node；改了前端源码后执行 `mvn -Pwith-ui package` 现场重建。
- **分开部署**：静态服务器托管 `dist/`，把 `/__gateway` 反代到后端即可（同源零配置）；不方便反代时在 `dist/index.html` 的 `<head>` 注入 `window.__GATEWAY_ADMIN__={apiBase:"http://host:port/__gateway"}`，并把 `gateway.cors.allowed-origins` 收窄到站点来源。也可以不改文件，直接在页面右上角「连接设置」里填后端地址（存 localStorage），立即重试。

入口页由后端注入真实的接口前缀（`contextPath + admin-path`），所以改了 `gateway.admin-path` 或部署在 context-path 下都不用重新构建前端。

配置了 `admin-token` 时，页面会先显示令牌入口，提交后由服务端签发 HttpOnly 会话 Cookie（12 小时），刷新页面无需重复输入；也可在控制台右上角直接填写令牌，令牌只存在浏览器 `sessionStorage`，不会拼进 URL。配置文件保存前会按「当前运行配置去掉该文件 + 编辑内容」整体校验，保存成功后自动热加载，失败则回滚原文件；写盘前会自动备份到同目录 `.config-history/<文件名>/`，最多保留 100 份；classpath 内的配置只读。

## 配置入口

- 全局项：`src/main/resources/application.yml` 的 `gateway.*`
- 接口定义：`gateway.endpoint-files` 指向的 YAML（默认 `classpath:gateway/endpoints/*.yml`）
- 数据源：`gateway.datasources`（`application.yml`）或接口文件顶层 `datasources`，端点用 `datasource` + `sql` 引用
- 字段说明：见 [docs/CONFIG-REFERENCE.md](docs/CONFIG-REFERENCE.md)（数据源见 2.10）

新增一个接口的最小配置：

```yaml
endpoints:
  - id: hello
    path: /api/hello
    methods: [GET]
    request:
      params:
        - name: name
          in: QUERY
          default-value: world
    response:
      type: json
      json:
        hello: "${query.name}"
```

## 录制落盘

默认只保留最近请求的预览（body 截断到 4000 字符）。需要完整留档时打开两个开关：

```yaml
gateway:
  recording:
    enabled: true
    max-body-chars: 4000     # 仅在不完整录制时生效
    full-capture: true       # 请求体/响应体不截断
    persist-enabled: true    # 每条追加到 JSONL
    persist-dir: ./recordings
```

- 开启 `persist-enabled` 后自动按完整模式抓取，无需再设 `full-capture`。
- 文件按天滚动：`recordings/requests-2026-11-23.jsonl`，一行一条，字段含请求/响应头、完整 body、`replayYaml`。
- `DELETE /__gateway/requests` 只清内存缓冲，磁盘文件保留；`recordings/` 已加入 `.gitignore`。
- 写盘在请求线程内完成，请求返回时文件已落盘；大响应/高并发场景请只在对账、联调环境开启。

## 设计边界

- 本服务面向**接口模拟、契约桩、集成测试联调**；代理透传只做按接口声明的转发，不做全站反向代理；store 与录制数据都在内存里，不持久化（录制可按配置落盘 JSONL）。
- 配置等同于代码：`file:` 路径、管理端点令牌都需要评审与权限控制。
- multipart 字段和文件会读入内存，整体受 `max-body-bytes` 限制；大文件上传请走专门的文件服务。
- 同名查询参数默认取第一个值，需要全部值时用 `${query.x[i]}` 或 `${query.x[*]}`。

## 文档

- [整体架构](docs/ARCHITECTURE.md)
- [配置参考](docs/CONFIG-REFERENCE.md)
- [SpEL 表达式](docs/SPEL.md)
- [开发规范](docs/DEVELOPMENT-STANDARDS.md)
