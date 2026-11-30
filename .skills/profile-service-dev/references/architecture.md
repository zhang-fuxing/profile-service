# 架构与扩展点

## 目录
- [请求链路](#请求链路)
- [配置加载与热更新](#配置加载与热更新)
- [渲染器](#渲染器)
- [管理台与 API](#管理台与-api)
- [配置历史、导入、回放](#配置历史导入回放)
- [扩展点速查](#扩展点速查)

## 请求链路

```text
GatewayHandlerMapping
  → RouteMatcher（路径 / 方法 / Content-Type / Accept）
  → GatewayHandlerAdapter（创建 BoundedResponseCapture）
  → GatewayEndpointExecutor
      0. RuntimeControls 开关
      1. EndpointAccessGuard（IP / Basic / Token）
      2. GatewayRequestContextFactory（query/header/cookie/form/multipart/body）
      3. GatewayParamResolver（默认值/必填/正则/长度/范围/类型）
      4. ScenarioSelector（场景 + Accept 变体）
      5. StateStore
      6. 写状态码、响应头、Content-Type
      7. BodyRenderer
  → RequestRecorder（finally，响应捕获）
  → RequestArchive（可选 JSONL 落盘）
```

异常在 `GatewayHandlerAdapter` 内由 `GatewayErrorWriter` 统一输出 `ApiError`：`code/message/status/path/traceId/timestamp`。不要在新代码里另写错误 JSON。

## 配置加载与热更新

- `EndpointConfigLoader` 读取 `gateway.endpoints` 内联配置与 `gateway.endpoint-files` 文件；YAML 用独立 mapper，kebab-case、枚举大小写不敏感、未知字段报错。
- `ConfigValidator` 做全量校验：id/path、方法、媒体类型、路由冲突、参数、占位符、响应类型、directory、access、assertions、store、proxy、scenario。
- `GatewayRegistry.reload()` 先加载再校验，成功后整体替换 `AtomicReference<Snapshot>`；失败保留旧快照。
- `POST /__gateway/reload` 触发重载；`gateway.hot-reload` 可按文件指纹自动检测。
- 运行时状态（接口开关、故障参数、录制缓冲、store）与配置快照分离；reload 不会清空它们。

## 渲染器

`ResponseRendererRegistry` 按 `response.type` 选择 `BodyRenderer`。当前类型：

`json` `xml` `text` `file` `directory` `echo` `redirect` `empty` `proxy`。

新增渲染器步骤：

1. 实现 `BodyRenderer`：`type()`、`supports(ResponseDefinition)`、`render(context, request, response)`。
2. 在 `ResponseRendererRegistry` 注册。
3. 在 `EndpointDefinition`/`ResponseDefinition` 加配置字段。
4. 在 `ConfigValidator` 加类型匹配与字段约束。
5. 在 `OpenApiBuilder` 补媒体类型/schema（若需要）。
6. 加集成测试和文档。

注意事项：

- 渲染器不要自行决定访问控制；`access` 已在 Executor 之前执行。唯一例外是目录自身的登录（`directory.auth`），由 `DirectoryRenderer` 在读写前用 `DirectoryAuthService` 校验，因为它需要渲染登录页与签发目录会话。
- `response.setStatus` 只在特殊语义（如 Range 206、304、重定向）覆盖；普通响应沿用配置状态。
- 目录的 POST 写操作也走同一渲染器：`action=upload|mkdir|login|logout`，成功后统一 303 回列表，失败抛 `GatewayException` 交给 `GatewayErrorWriter`。
- 目录页与登录页受 CSP 限制（`script-src 'self'`），新增交互请放 `static/gateway/*.js`，不要写内联脚本。
- 文件/目录流式输出时不要整体读入内存；注意 HEAD 跳过响应体。
- `Content-Length`、`Content-Type`、`Content-Disposition` 的编码（中文 RFC 5987）统一走现有辅助类。

## 管理台与 API

页面：

- `/__gateway/ui`：接口概览、搜索/来源过滤、reload、OpenAPI、故障注入、state 清理。
- `/__gateway/ui/requests`：请求记录、详情、回放 YAML、一键重放与断言 PASS/FAIL。
- `/__gateway/ui/config`：配置文件编辑/校验/保存、历史查看/回滚、OpenAPI/Postman/HAR 导入。

页面由 `AdminPageController` + Thymeleaf 模板 `templates/gateway/pages/*.html` 渲染；共用 `templates/gateway/fragments/header.html`；CSS/JS 在 `static/gateway/`。

认证：

- `gateway.admin-token` 为空：开发模式不鉴权。
- 非空：页面登录后签发 HttpOnly `GW_ADMIN_SESSION`，`SameSite=Strict`、path=`adminPath`、12h；API 同时接受 `X-Admin-Token`。
- `GatewayAdminAuthFilter` 统一拦截；控制器不要重复实现鉴权。白名单含 `/health`、登录/页面路由。

主要 API（前缀 `${gateway.admin-path:/__gateway}`）：

| 方法 | 路径 | 用途 |
| --- | --- | --- |
| GET | `/endpoints` | 接口清单、来源、计数 |
| POST | `/reload` | 热加载 |
| GET | `/openapi.json` | OpenAPI 3 |
| GET | `/health` | 健康检查 |
| GET/DELETE | `/requests` | 请求记录 / 清空内存 |
| GET | `/requests/{id}` | 详情 + 回放 YAML |
| POST | `/requests/{id}/replay` | 本机重放 + assertions |
| GET | `/recording` | 录制配置/落盘状态 |
| GET | `/config-files` | 配置文件列表 |
| GET | `/config-files/{name}` | 读取 |
| POST | `/config-files/{name}/validate` | 整体校验 |
| PUT | `/config-files/{name}` | 保存 + reload + 回滚 |
| GET | `/config-files/{name}/history` | 历史列表 |
| GET | `/config-files/{name}/history/{id}` | 历史内容 |
| POST | `/config-files/{name}/history/{id}/rollback` | 回滚 |
| POST | `/import/preview?format=` | 规格导入预览 |
| POST | `/endpoints/{id}/enabled` | 运行时开关 |
| GET/POST | `/fault` | 故障注入 |
| GET/DELETE | `/state`、`/state/{name}` | 内存 store |

## 配置历史、导入、回放

### 历史

`EndpointConfigFileService.save` 在写盘前把当前文件字节备份到 `.config-history/<文件名>/<timestamp>-<uuid>.yml`，每文件裁剪到 100 份；备份失败只 warn，不阻断保存。回滚读取历史内容后再次走 `save`，所以会先备份当前版本，回滚可撤销。

### 导入

`SpecImporter` 只解析 JSON：

- OpenAPI 3：`paths` + 方法，收集 path/query/header/cookie 参数，选第一个 2xx/default 响应，`example` 或 schema 生成示例。
- Postman 2.1：递归 `item`，`request.url` 提取 path/query，`:id` 转 `{id}`，取第一条 `response`。
- HAR：`log.entries`，按 method+path 去重，取 `response.content`。
- 输出完整 `endpoints:` YAML 供预览；不直接写盘，最终走配置页保存校验。

### 回放与断言

`RequestReplayService` 用当前请求的 scheme/host/port 拼本机 URL，重放记录的方法/路径/query/body 和非敏感请求头；跳过 `Host/Content-Length/Transfer-Encoding/...` 和 `[redacted]`。响应交给 `ResponseAssertionEvaluator`，逐项返回 PASS/FAIL。

断言只在回放执行，普通请求不额外读取响应体。

## 扩展点速查

| 想做什么 | 改哪里 |
| --- | --- |
| 新响应类型 | `render/*Renderer` + `ResponseRendererRegistry` + `ResponseDefinition` + validator + tests |
| 新端点字段 | `EndpointDefinition` + loader + `ConfigValidator` + example + docs + tests |
| 新占位符变量 | `PlaceholderResolver` / `SpelEvaluator`，补 `knownNames` 校验规则 |
| 新管理页 | `AdminPageController` + template + header + static JS |
| 新管理 API | `GatewayAdminController` + 对应 service + 测试 |
| 新存储/代理行为 | `StateStore` / `ProxyRenderer`，不要改路由层 |
| 改错误结构 | `GatewayErrorWriter`，保持所有出口一致 |
| 改配置保存 | `EndpointConfigFileService`，保留整体校验、原子写、reload 回滚、历史备份 |
