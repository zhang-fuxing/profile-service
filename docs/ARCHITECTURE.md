# 整体架构

## 1. 设计目标

1. **接口即配置**：新增/修改接口不写 Java 代码，只改 YAML。
2. **契约可校验**：配置写错在启动期失败，而不是等调用方联调时才发现。
3. **响应形态可控**：JSON、XML、文本、文件流、重定向、原样回显统一建模。
4. **可观测**：每个请求有 traceId、访问日志、命中接口标识。
5. **易扩展**：新增响应类型 / 占位符 / 参数来源都是「加一个 Bean 或加一个 case」，不牵动主流程。

明确的非目标：不做通用反向代理、不做数据持久化、不做鉴权中心。

## 2. 分层

```
┌────────────────────────────────────────────────────────────┐
│ web         GatewayHandlerMapping / GatewayHandlerAdapter   │
│             TraceIdFilter / AdminController / ErrorWriter   │
├────────────────────────────────────────────────────────────┤
│ core        RouteMatcher / ScenarioSelector / Executor      │
│             GatewayRegistry（路由快照 + 热加载）              │
│             RuntimeControls / RequestRecorder / RequestArchive / StateStore │
├────────────────────────────────────────────────────────────┤
│ request     RequestContext / ParamResolver / Placeholder    │
├────────────────────────────────────────────────────────────┤
│ render      BodyRenderer 实现（json/xml/text/file/directory/echo/...） │
├────────────────────────────────────────────────────────────┤
│ support     ConfigValidator / GatewayException / ApiError    │
├────────────────────────────────────────────────────────────┤
│ config      GatewayProperties / EndpointConfigLoader / CORS  │
└────────────────────────────────────────────────────────────┘
```

依赖方向自上而下；`core` 不依赖 Servlet 细节以外的 Web 组件，渲染器只依赖 `HttpServletResponse`。

## 3. 请求生命周期

```
Tomcat
  → CorsFilter（跨域）
  → TraceIdFilter（traceId / MDC / 访问日志）
  → DispatcherServlet
      → GatewayHandlerMapping.getHandlerInternal
          → RouteMatcher：路径 → 方法 → Content-Type → Accept
             ├─ 未命中：返回 null，交给后续映射（管理端点、/error → 404）
             ├─ 方法/媒体类型不匹配：返回 GatewayError（405/415/406）
             └─ 命中：返回 RouteMatch（路由 + 路径变量）
      → GatewayHandlerAdapter
          → GatewayEndpointExecutor
              0. RuntimeControls 接口开关 → AccessGuard（IP/Basic/令牌）→ 故障注入（可选延迟/错误）
              1. RequestContextFactory：解析查询串（保留同名多值）/头/Cookie/表单/multipart/请求体（限 2MB）
              2. ParamResolver：默认值 → 必填 → 正则/长度/范围 → 类型转换
              3. ScenarioSelector：场景命中 → Accept 选变体 → 得出响应与延迟
              4. StoreExecutor：list/get/create/update/delete 写入请求级 store 结果
              5. 写状态码、响应头、Content-Type
              6. BodyRenderer 输出响应体（proxy 类型在此发起上游调用）
              7. flush
          → 录制：ResponseCapture 包裹响应，finally 交给 RequestRecorder；
             persist-enabled 时由 RequestArchive 同步追加 JSONL
```

关键点：参数校验失败、文件不存在、占位符缺失等异常都在 **Adapter 内**被 `GatewayErrorWriter` 输出为统一 `ApiError`。原因见第 5 节。

## 4. 路由匹配规则

1. **路径**：`AntPathMatcher` 支持 `{var}` 与 `*`、`**`；路径变量做 URL 解码。
2. **方法**：路由声明为空表示不限；`GET` 路由自动允许 `HEAD`。
3. **Content-Type**：仅当请求**有请求体**时校验 `consumes`，避免 GET 被 Content-Type 误伤。
4. **Accept**：`strict-content-negotiation=true` 时，`produces` 与 Accept 不兼容返回 406。
5. **优先级**：字面量越多、通配符越少越优先（`Route.SPECIFICITY_ORDER`）。例如
   `/api/v1/profiles/export` 会优先于 `/api/v1/profiles/{profileId}`。

失败语义：

| 场景 | 状态 | 关键响应头 |
| --- | --- | --- |
| 路径未命中 | 404 | — |
| 路径命中但方法不符 | 405 | `Allow` |
| 请求体类型不匹配 | 415 | `Accept`（可接受的请求类型） |
| 无法产生期望响应 | 406 | — |

## 5. 为什么自定义 HandlerMapping / HandlerAdapter

候选方案对比：

| 方案 | 问题 |
| --- | --- |
| `@RequestMapping("/**")` 兜底 Controller | 会吞掉静态资源、管理端点；405/406 语义要手写；URL 与注解映射耦合 |
| 运行时像 `RequestMappingHandlerMapping` 那样注册映射 | 需要伪造 `HandlerMethod`，配置参数无法自然绑定，复杂度高 |
| 自定义 `HandlerMapping` + `HandlerAdapter`（本方案） | 只接管配置内的路径，未命中自动回退；天然支持路径变量、方法语义、优先级；错误出口可控 |

代价：自定义 handler 不是 `HandlerMethod`，`@RestControllerAdvice` 不会作用于它。因此：

- 路由阶段错误包装成 `GatewayError` handler；
- 执行阶段异常由 `GatewayErrorWriter` 直接写 `ApiError`；
- `@RestControllerAdvice` 仍服务管理端点等注解 Controller，两者错误结构一致。

## 6. 配置加载与热更新

- `EndpointConfigLoader`：读取内联 `gateway.endpoints` + 外部文件（支持 `classpath:` / `file:` 通配符），YAML 用**独立 ObjectMapper**（kebab-case、未知字段报错）。
- `ConfigValidator`：校验必填项、枚举、正则/日期格式、路由冲突（`{id}` 与 `{profileId}` 视作同一路径）、占位符命名空间、响应体完整性。失败时 `fail-fast=true` 直接阻止启动。
- `GatewayRegistry`：把校验后的配置编译成 `Route` 列表，整体替换 `AtomicReference<Snapshot>`。
- 热加载：`POST /__gateway/reload`（可配令牌）；`reload-interval-seconds > 0` 时后台线程比较「文件指纹」自动重载。校验失败保留旧快照，线上不受影响。
- 管理控制台：独立前端工程 `admin-ui/`（Vue 3 + Vite + TS）构建成单页应用，产物放在 `classpath:/static/gateway/spa/`，入口 `{admin-path}/ui/`，hash 路由分为 `#/endpoints`（接口概览）、`#/requests`（请求记录）、`#/config`（配置文件）。后端 `AdminPageController` 只发 index.html 并把 `/ui`、`/ui/endpoints|requests|config` 302 到对应地址，`GatewayAdminUiConfig` 把 `{admin-path}/ui/assets/**` 映射到产物目录。数据由 `/endpoints`、`/reload`、`/openapi.json`、`/health`、`/fault`、`/requests`、`/requests/{id}/replay`、`/state`、`/config-files`、`/config-files/{name}/history`、`/import/preview` 提供。配置 `admin-token` 后 `/ui/**` 仍放行、由前端弹令牌入口，提交后签发 HttpOnly 会话 Cookie，接口同时接受 `X-Admin-Token`；`admin-token` 为空时开发模式不鉴权。配置保存前在 `.config-history/<文件名>/` 备份旧版本，保留 100 份；导入器只把 OpenAPI/Postman/HAR 转成 YAML 预览，不直接落盘，最终仍走保存校验。
- 运行时状态与配置分离：接口开关（`RuntimeControls`）、故障参数、录制缓冲、store 都在内存，`/reload` 只替换路由快照，不会清掉这些运行时状态。

快照不可变 + 整体替换，保证请求线程看到的路由集合一致，不会出现半新半旧。

## 7. 参数与占位符

- 参数先按声明的 `type` 转换，再放入 `params` 表；`params` 中的值保持 Java 类型，因此结构化 JSON 里数字仍是数字。
- 占位符命名空间读取**生效值**：已声明参数优先（含默认值、类型转换），已声明但未传的可选参数返回空串，不会报 500。
- 请求头是例外：`header.<name>` 与声明为 `in: HEADER` 的可选入参缺失时输出 null（结构化 JSON 为 `null` 值，文本/响应头为字符串 `null`），既不让模板报 500，也不退化成空串；`:-默认值` 仍然优先生效。
- 未声明且不存在 → `strict-placeholders=true` 时 500，避免拼写错误静默变空串；可用 `:-默认值` 兜底。
- 内置函数（`uuid`/`seq`/`now`/`random`/`fake:*` 等）**每次出现独立求值**。需要「同一值多处复用」时，先赋值给结构化字段，或使用 `traceId` 这类请求级常量。
- 占位符解析采用注册表分派：无参函数走精确匹配，命名空间与带参函数走前缀匹配（最长前缀优先），最后才回落到未声明参数名。语法常量集中在 `PlaceholderSyntax`，新增函数只注册实现，不改 `lookup`；假数据生成独立在 `FakeDataGenerator`。
- `${spel: ...}` 由 `SpelEvaluator` 使用标准 SpEL 求值上下文执行，暴露 params/query/path/header/form/json/store 等变量，适合条件、算术与方法调用；标准上下文具备脚本能力，只应加载可信配置。
- 同名查询参数同时保留「首个值」与「完整列表」：`${query.tag}` 兼容旧语义取第一个，`${query.tag[i]}` / `${query.tag[*]}` 取指定位置或数组。
- multipart：字段写入 `form`，文件保存为 `UploadedFile(filename, contentType, size, bytes)`，通过 `file.<name>.*` 读取；原始 multipart 报文不进入 `body`。

## 8. 响应渲染

`BodyRenderer` 是唯一扩展点：

```java
String type();                 // 配置里的 type
String defaultContentType();   // 默认 Content-Type，可为 null
void render(def, context, response);
```

已注册：`json`、`xml`、`text`、`file`、`directory`、`echo`、`redirect`、`empty`、`proxy`。
新增类型 = 新增一个 `@Component` 实现，`ResponseRendererRegistry` 自动收录；重复 type 启动即报错。

`proxy` 用 JDK `HttpClient` 发起请求，方法/请求体原样透传，只回写安全且必要的响应头；`store` 不是渲染器，它在渲染前修改上下文（`store.item` 等），因此任何响应类型都能配合使用。

XML 结构渲染由 `XmlWriter` 完成，数组子元素名来自 `response.xml-item-name`（默认 `item`）；文件模板按 `file.encoding` 读写，默认 UTF-8。目录共享由 `DirectoryRenderer` 处理：把通配符捕获的剩余路径拼到 `directory.path` 根目录并做 `normalize`/`toRealPath` 越界校验，目录用 Thymeleaf 模板输出 HTML 列表（存在 `index-file` 时优先返回首页），文件按扩展名流式输出，支持单段 `Range`、`ETag`/`Last-Modified` 条件请求、`?download=false` 预览与 `?download=zip` 流式打包；隐藏文件直链、越界与超限分别返回 403/413。

`variants` 内容协商在 `ScenarioSelector` 内完成，变体只写差异，状态码/公共响应头从外层继承（`ResponseDefinitions.inherit`）。

## 9. 错误模型

```json
{
  "code": "PARAM_REQUIRED",
  "message": "缺少必填参数 \"X-Tenant-Id\"(header)",
  "status": 401,
  "path": "/api/v1/profiles/1001",
  "traceId": "cdc2adf1...",
  "timestamp": "2026-11-23T05:45:10Z"
}
```

错误码分三层：

- 框架级：`METHOD_NOT_ALLOWED`、`UNSUPPORTED_MEDIA_TYPE`、`NOT_ACCEPTABLE`、`NOT_FOUND`、`PAYLOAD_TOO_LARGE`
- 参数级：`PARAM_REQUIRED`、`PARAM_PATTERN`、`PARAM_LENGTH`、`PARAM_RANGE`、`PARAM_TYPE`、`HEADER_REQUIRED`
- 配置/运行级：`PLACEHOLDER_NOT_FOUND`、`INVALID_PLACEHOLDER`、`SPEL_ERROR`、`INVALID_JSON_RESPONSE`、`FILE_NOT_FOUND`、`UNKNOWN_RESPONSE_TYPE`、`INTERNAL_ERROR`
- 运行时能力：`ENDPOINT_DISABLED`、`FAULT_INJECTED`、`ENDPOINT_NOT_FOUND`、`INVALID_FAULT`、`REQUEST_NOT_FOUND`、`STORE_ITEM_NOT_FOUND`、`STORE_BODY_REQUIRED`、`STORE_KEY_REQUIRED`、`INVALID_STORE`、`PROXY_ERROR`、`INVALID_PROXY`

## 10. 并发与线程安全

- 路由快照、配置对象在启动后不再修改（`Route`、`EndpointDefinition` 视为只读）。
- `RequestContext` 与参数表为请求级对象。
- `ConfigValidator` 在启动期单线程执行；reload 加锁串行。
- 渲染器无状态，唯一可变字段是占位符的 `seq`（`AtomicLong`）。
- `RuntimeControls`：开关是 `ConcurrentHashMap`，故障设置用 `volatile` 整体替换；调整无需加锁。
- `RequestRecorder`：`ArrayDeque` 加锁保护，写满丢最旧；`BoundedResponseCapture` 默认只保留前 N 字符，`full-capture`/落盘开启时不设上限。
- `RequestArchive`：写盘串行化（单锁），按天滚动 JSONL；写失败只 WARN，不影响响应；同步写在请求线程内，保证返回时已落盘。
- `StateStore`：每个 store 一个 `ConcurrentHashMap` + `AtomicLong`，跨请求可见；只保证单条操作原子，不支持事务。

## 11. 后续扩展路线

1. ~~**反向代理/录制回放**~~（已实现：`proxy` 渲染器 + `RequestRecorder` + 回放 YAML 生成）
2. ~~**限流与故障注入**~~（故障注入已实现；按接口 QPS 限流仍待做）
3. **鉴权插件**：`request.auth`（API Key/HMAC/JWT），在 ParamResolver 之前执行。
4. **配置来源外置**：Nacos/Apollo/数据库，替换 `EndpointConfigLoader` 即可。
5. **OpenAPI 导入**：把现有 OpenAPI 转成内部模型，降低接入成本。
6. **多环境配置**：`application-dev/test/prod.yml` 覆盖 `endpoint-files`，敏感接口默认关闭管理端点。
7. ~~**录制落盘**~~（已实现：`recording.persist-enabled` 追加 JSONL，含 `replayYaml`）
