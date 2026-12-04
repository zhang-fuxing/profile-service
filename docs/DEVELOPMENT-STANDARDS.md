# 开发规范

> 适用对象：后续接手 `profile-service` 的开发、测试、运维同学。
> 目标：配置可读、代码可扩展、问题可定位、上线可回滚。
> 本文与 `docs/ARCHITECTURE.md`、`docs/CONFIG-REFERENCE.md` 配套阅读。

## 1. 总则

1. **配置即代码**：YAML 变更同样需要 Review，不允许在生产直接改文件绕过发布流程。
2. **先建模后实现**：新增能力先判断属于「配置能表达」还是「需要扩展点」，不要为单个接口写特例代码。
3. **启动期失败优先**：能在启动时发现的错误，不留给运行期；新增配置项必须同步加入 `ConfigValidator`。
4. **错误必须可解释**：异常要带业务错误码与可读信息，禁止 `throw new RuntimeException("error")`。
5. **不破坏契约**：已对外发布的路径、字段、状态码变更视为不兼容变更，需评审并通知调用方。

## 2. 分层与依赖约束

| 包 | 职责 | 允许依赖 |
| --- | --- | --- |
| `gateway.config` | 全局配置、YAML 加载、CORS | model、support、Spring 配置 |
| `gateway.model` | 配置模型（纯 POJO） | 仅 JDK |
| `gateway.core` | 路由、匹配、场景、执行器、快照 | model、request、render、support |
| `gateway.request` | 请求上下文、参数解析、占位符 | model、support、Jackson、Spring Expression |
| `gateway.render` | 响应体渲染器 | model、request、support |
| `gateway.web` | HandlerMapping/Adapter、过滤器、管理端点 | 以上全部 + Servlet API |
| `gateway.openapi` | 配置 → OpenAPI | model、core、config |
| `gateway.support` | 异常、错误体、校验 | model、config |

硬性规则：

- `model` 不得依赖 Spring / Jackson 注解（保持可测试、可复用）。
- `core` 不得直接写 `HttpServletResponse`（渲染交给 `render`）。
- `render` 不得反向依赖 `core`（需要路由信息时通过 `GatewayRequestContext.endpoint()`）。
- 新增跨层调用前先确认依赖方向，禁止形成环。

## 3. 命名规范

| 对象 | 规则 | 示例 |
| --- | --- | --- |
| 接口 `id` | 小写 + 连字符，`动词-名词` | `get-profile`、`create-profile`、`export-profiles` |
| 路径 | 小写、复数资源、版本前缀 | `/api/v1/profiles/{profileId}` |
| 路径变量 | lowerCamel | `{profileId}`、`{reportId}` |
| 参数名 | 与外部契约一致；请求头保持原样 | `X-Tenant-Id`、`pageSize` |
| 配置键 | kebab-case | `default-value`、`delay-ms` |
| Java 类 | 大驼峰，后缀表达角色 | `RouteMatcher`、`JsonRenderer`、`GatewayRegistry` |
| 方法 | 动词开头 | `resolve`、`negotiate`、`writeUnexpected` |
| 常量 | 大写下划线 | `TRACE_HEADER` |
| 测试 | `shouldXxxWhenYyy` 或 `xxxYyy` | `missingRequiredHeaderUsesConfiguredStatus` |

## 4. 配置规范

1. **默认仓库只保留一个完整模板 `endpoints/example.yml`**，覆盖全部能力，便于新项目直接复制；正式项目再按业务域拆分（`01-profile.yml`、`02-report.yml`……前缀决定加载顺序）。
2. **一个文件只放同一 tag 的接口**，避免多人同时改一个文件产生冲突。
3. **每个接口必须写 `description`**，复杂参数写 `description`/`example`，这些会进入 OpenAPI 与管理端。
4. **路径不要与管理前缀冲突**（`/__gateway`），启动期会校验。
5. **同一路径不同方法可以共存**；同一路径 + 同一方法视为冲突。
6. **模糊匹配慎用**：`/**` 只用于兜底 mock；字面量路径优先，但仍建议避免多条规则覆盖同一路径。
7. **接口下线用 `enabled: false`**，保留定义一个版本周期，便于回滚与调用方排查。
8. **响应模板优先用结构化 `json`/`xml`**，少用字符串拼 JSON；必须拼时注意转义。
9. **敏感字段标 `sensitive: true`**（密码、证件号），为后续日志脱敏与 OpenAPI 标注留钩子。
10. **配置变更流程**：本地自测 → 测试环境 `POST /__gateway/reload` 验证 → 提交 MR → 生产随版本发布（生产禁止开自动 reload）。

## 5. 编码规范

### 5.1 依赖注入

- 统一**构造器注入**，字段 `final`；禁止 `@Autowired` 字段注入。
- 可选依赖用 `ObjectProvider`，不要用 `@Autowired(required = false)`。

### 5.2 不可变与线程安全

- 配置对象、`Route`、`Snapshot` 启动后视为只读；需要变更必须走 reload 生成新快照。
- 请求级状态放 `GatewayRequestContext`，禁止放进单例字段。
- 单例组件里如需计数，用 `AtomicLong`/`AtomicReference`。
- 渲染器必须无状态；需要缓存时说明失效策略。

### 5.3 异常

- 业务失败抛 `GatewayException(status, code, message)`，必要时带 `headers`。
- 禁止捕获异常后静默返回默认值；至少 `log.warn` 并保留 traceId。
- `catch (Exception)` 只允许出现在边界（Adapter、Filter、错误出口），且必须记录日志。
- 异常信息面向调用方，不暴露类名、SQL、绝对路径、堆栈。

### 5.4 日志

- 使用 SLF4J 占位符，禁止字符串拼接。
- 访问日志由 `TraceIdFilter` 统一输出，业务代码不要重复打印请求行。
- 关键动作（配置加载、reload、管理操作）用 INFO；可疑但可恢复用 WARN；需要人工介入用 ERROR。
- 禁止打印完整请求体、密码、Token；敏感参数只打印是否存在/长度。

### 5.5 空值与集合

- 配置模型集合字段初始化为空集合，setter 对 null 做兜底（现有模型已统一处理）。
- 对外返回的空集合用 `List.of()` / `Map.of()`，避免 null。
- 读取 Map 前确认 key 语义；请求头使用大小写不敏感 Map。

### 5.6 代码风格

- 4 空格缩进，单行不超过 120 字符。
- 禁止通配符 import；按 `java` → `jakarta` → 三方 → `org.springframework` → 本项目 的顺序分组。
- public 类/方法写 Javadoc，说明「做什么、边界、异常」；内部实现用行内注释解释「为什么」。
- 魔法值抽常量；状态码、错误码不要散落。

## 6. 错误码规范

| 前缀/类别 | 示例 | 何时新增 |
| --- | --- | --- |
| 参数类 | `PARAM_REQUIRED`、`PARAM_PATTERN`、`PARAM_TYPE` | 新增校验维度时 |
| 路由类 | `METHOD_NOT_ALLOWED`、`UNSUPPORTED_MEDIA_TYPE`、`NOT_ACCEPTABLE`、`NOT_FOUND` | 匹配语义变化时 |
| 配置/模板类 | `PLACEHOLDER_NOT_FOUND`、`INVALID_JSON_RESPONSE`、`FILE_NOT_FOUND`、`UNKNOWN_RESPONSE_TYPE` | 新渲染器/新解析能力时 |
| 基础设施类 | `PAYLOAD_TOO_LARGE`、`DELAY_INTERRUPTED`、`INTERNAL_ERROR` | 框架级保护 |
| 运行时能力类 | `ENDPOINT_DISABLED`、`FAULT_INJECTED`、`PROXY_ERROR`、`STORE_ITEM_NOT_FOUND`、`STORE_BODY_REQUIRED` | 新增运行时开关/代理/store 能力时 |

新增错误码要求：

1. 全大写下划线；语义单一，不复用。
2. 同步补充本文档与调用方文档。
3. 必须有测试覆盖（至少一条断言 code）。

## 7. 扩展指南

### 7.1 新增响应类型

1. 在 `gateway/render` 下实现 `BodyRenderer`：

```java
@Component
public class CsvRenderer implements BodyRenderer {
    @Override public String type() { return "csv"; }
    @Override public String defaultContentType() { return "text/csv"; }
    @Override public void render(ResponseDefinition def, GatewayRequestContext ctx,
                                 HttpServletResponse response) throws IOException {
        // 写出响应体
    }
}
```

2. 在 `ConfigValidator.RESPONSE_TYPES` 加入 `csv`，并按需校验必填字段。
3. 在 `docs/CONFIG-REFERENCE.md` 补充字段说明。
4. 在 `GatewayIntegrationTest` 增加一条端到端用例。

### 7.2 新增占位符函数

1. 在 `PlaceholderSyntax` 登记函数名或前缀常量（解析器与 `ConfigValidator` 共用这一份语法定义）。
2. 在 `PlaceholderResolver.registerResolvers()` 中注册实现：无参函数用 `exact(...)`，带参函数用 `prefix(...)`；不要再向 `lookup` 堆 `if` 分支。前缀按最长优先匹配，兼容 `random-int:` 与 `random:` 这种包含关系。
3. 若函数涉及假数据等独立数据源，放到 `FakeDataGenerator` 一类辅助类，保持解析器只负责编排。
4. 补集成测试：命中、缺失、默认值三种路径。
5. 若函数有副作用（随机、自增），在文档注明「每次出现独立求值」。

`${spel: ...}` 是独立分支，由 `SpelEvaluator` 使用标准求值上下文执行，不走注册表；它允许方法调用与类型引用，改动时必须保持“只加载可信配置”的边界。新增 SpEL 变量或函数的完整步骤见 [SPEL.md 第 16 节](SPEL.md#16-新增可用变量开发)。

### 7.3 新增参数类型/来源

- 类型：在 `ParamType` 增加枚举 → `GatewayParamResolver.convert` 增加分支 → OpenAPI `schemaType` 映射 → 校验规则（长度/范围是否适用）。
- 来源：在 `ParamLocation` 增加枚举 → `GatewayRequestContext` 增加读取逻辑 → `stringValue`/`effectiveValue` → 文档。

### 7.4 新增管理端点

- 统一放在 `GatewayAdminController`，路径挂在 `${gateway.admin-path}` 下。
- `@RequestParam` / `@PathVariable` **一律写显式 `name`**：本项目未强制 `-parameters` 编译，靠参数名推断会在运行期绑不到值（曾导致故障注入参数恒为 0）。
- 鉴权统一交给 `GatewayAdminAuthFilter`（请求头令牌或会话 Cookie），控制器方法不要重复校验；`/health`、登录和页面路由按过滤器白名单处理。
- 返回结构保持 `Map<String,Object>` + 明确字段名，避免直接返回内部模型（防止后续字段变更破坏调用方）。
- 管理台页面默认由 `admin-ui/`（Vue 3 + Vite + TS）单页应用提供：新增管理接口时同步更新 `admin-ui/src/api.ts` 的类型与对应 `views/*.vue`，样式集中在 `admin-ui/src/styles/admin.css`，页面本身不放敏感数据，令牌只存 `sessionStorage` 并走 `X-Admin-Token` 请求头。
- 单页应用用 hash 路由，后端 `AdminPageController` 只负责发 index.html 与旧地址 302；`admin-path` 可配，前端不写死前缀，也不要在后端加 history fallback。
- 旧 Thymeleaf 页面（`templates/gateway/pages/*.html` + `static/gateway/admin-*.js`）在 `gateway.admin-ui=legacy` 下仍可用，仅作过渡期回退，不再新增功能。

### 7.5 替换配置来源（Nacos/DB）

- 只改 `EndpointConfigLoader`，保持 `LoadResult(endpoints, sources, warnings, fingerprint)` 契约。
- `GatewayRegistry` 的热加载与校验逻辑不要改。

## 8. 测试规范

### 8.1 必测清单

任何改动至少保证以下场景通过：

1. 正常 JSON 响应（含数字/布尔类型保持）
2. 必填参数缺失（按声明状态码返回）
3. 参数格式/类型错误（400）
4. 405（`Allow` 头）
5. 415（请求体类型）
6. 406（Accept 不匹配）
7. 文件下载（头 + 内容）
8. 场景命中（状态码/延迟）
9. 占位符缺失（严格模式 500；默认值兜底；请求头缺失输出 `null`）
10. 未知路径（统一 404）
11. 运行时开关（停用后 503 `ENDPOINT_DISABLED`，重新启用恢复）
12. 故障注入（强制命中返回配置状态码，`X-Mock-Fault: off` 可绕过）
13. 有状态 CRUD（create 自增 ID、get/update/delete、404）
14. 代理透传（转发请求头/查询串、回写状态码）
15. 请求录制（可查到记录并生成 YAML）
16. 完整录制与落盘（body 不截断、JSONL 文件包含完整内容）
17. 假数据占位符（手机号/身份证格式与日期偏移）
18. XML 数组节点名覆盖
19. 同名查询参数多值访问
20. multipart 字段与文件元信息
21. 文件模板编码覆盖（GBK 等）

### 8.2 约定

- 端到端测试用 `@SpringBootTest(RANDOM_PORT)` + JDK `HttpClient`，不用 MockMvc（自定义 HandlerMapping 必须在真实 Servlet 容器验证）。
- 测试配置放 `src/test/resources/application-test.yml`，接口定义放 `gateway/test-endpoints.yml`，不要复用生产接口文件（避免联动失败）。
- 涉及时间/随机的断言只校验格式或范围，不校验具体值。
- 慢响应延迟测试阈值放宽到 ≥ 延迟的 80%，避免 CI 抖动。

### 8.3 运行

```bash
mvn test                 # 全部
mvn -Dtest=GatewayIntegrationTest test
```

## 9. 安全规范

1. **管理端点**：生产必须配置 `admin-token`（`/endpoints`、`/reload`、`/openapi.json`、`/fault`、`/requests`、`/recording`、`/state` 均校验），或 `admin-enabled: false`；令牌通过环境变量注入，不写进 Git。录制内容可能含完整请求体，`recording.persist-dir` 必须放在受控目录并设置文件权限。
2. **文件响应**：`file.path` 属于受信配置；禁止把外部可控参数直接拼进路径而不加白名单（路径穿越风险）。需要动态目录时使用枚举/白名单校验。
3. **目录共享**：`directory.path` 只配置受控的文件系统根目录；不要指向源码根、用户主目录或含密钥的目录。渲染器已限制 `..`/绝对路径/目录外软链接，但这不等于访问控制：数据端点默认无鉴权，生产环境应只在内网开放，并优先关闭目录浏览（`listing: false`）、关闭 ZIP（`zip: false`）或通过外层网关限制访问。
4. **端点访问控制**：令牌/Basic 密码属于受信配置，生产用环境变量注入，不写进 Git；`allow-ips` 取直连地址，不信任 `X-Forwarded-For`。`access` 规则是“全部满足”，不要误以为令牌和 Basic 二选一。
4. **请求体**：保持 `max-body-bytes` 限制；multipart 文件会整体读入内存，不要用它承接大文件上传，走专门的文件服务。
5. **敏感信息**：响应中不要回显 Token、密码；参数标 `sensitive: true`。
6. **跨域**：默认放开仅限开发；生产收敛 `allowed-origins`，不要同时 `*` + `allow-credentials: true`。
7. **错误信息**：不要返回堆栈、类名、内部路径；`INTERNAL_ERROR` 只给 traceId。
8. **依赖升级**：Spring Boot / Jackson 大版本升级需回归全量端到端用例，并检查 Jackson 3 API 变化。

## 10. 可观测性

- 每个响应必须带 `X-Trace-Id`；入站 `X-Request-Id` 合法时直接复用（字符集 `[A-Za-z0-9._-]{1,64}`）。
- 日志格式已注入 MDC，排查时用 `grep traceId` 串起「访问日志 → 异常 → 上游调用」。
- 管理端 `/__gateway/endpoints` 提供当前生效配置与来源文件，线上排障先看它。
- 慢请求阈值按环境调整（测试环境可设 300ms，生产 800ms）。

## 11. Git 与评审

### 11.1 提交信息

```
feat(gateway): support csv response renderer
fix(config): reject duplicate route with wildcard path
docs(standards): add extension checklist
test(gateway): cover 406 when accept unsupported
```

类型：`feat` / `fix` / `refactor` / `test` / `docs` / `chore`。

### 11.2 分支与合并

- 分支：`feature/<topic>`、`fix/<topic>`；一个 MR 只做一件事。
- 配置变更与代码变更可以同 MR，但要在描述里单独列出「接口变更影响面」。
- 合并前必须：`mvn test` 通过 + 至少一人 Review + 配置字段与文档同步。

### 11.3 Review Checklist

- [ ] 新增/修改接口有 `id`、`description`、明确 `methods` 与 `produces`
- [ ] 入参有 `required`、`type`、必要的 `pattern`/范围校验
- [ ] 错误状态码符合业务语义（鉴权类 401/403，参数类 400）
- [ ] 响应不泄露敏感信息；错误信息不含内部细节
- [ ] 占位符命名空间/内置函数使用正确，无拼写错误
- [ ] 文件路径不来自不可信输入
- [ ] 管理端点鉴权未被绕过
- [ ] 新增错误码已登记
- [ ] 测试覆盖新增能力，且用测试专用配置文件
- [ ] 文档（README/CONFIG-REFERENCE/本文）同步

## 12. 交付与发布

1. **环境隔离**：`application-{profile}.yml` 覆盖 `endpoint-files`、`admin-token`、`access-log` 等差异项；生产不加载测试接口文件。
2. **打包**：`mvn -DskipTests package` 产出可执行 jar；镜像只包含 jar 与外部配置目录。
3. **发布**：随版本滚动发布；`POST /reload` 仅用于测试/预发验证，生产改配置走发布。
4. **回滚**：配置与代码同版本回滚；`enabled: false` 可作为快速下线手段。

## 13. 已知限制（接手先看）

1. 不支持大文件上传：multipart 会整包读入内存，没有流式落盘；超过 `max-body-bytes` 直接 413。
2. 同名查询参数：`${query.x}` 仍取第一个，全部值只能用 `${query.x[i]}` / `${query.x[*]}`。
3. XML 数组节点名可用 `xml-item-name` 统一覆盖，但同一响应内所有数组共用一个名字。
4. 占位符不支持表达式运算（如 `${a + b}`），需要运算请扩展函数或提前算好。
5. `variants` 不支持按 query 参数切换（只按 Accept）；需要参数切换用 `scenarios`。
6. 自动热加载依赖文件修改时间，jar 内 classpath 资源只能手动 reload 或重启。
7. 管理端点无权限体系，只有单一令牌；不要暴露到公网。
8. store 与请求录制都只在内存：重启丢数据，多实例之间不共享；需要持久化应接 Redis/DB。
9. 代理透传不做重试、熔断、连接池调优，只适合联调/桩服务；生产反向代理请用网关。
10. 录制缓冲达到 `max-entries` 后丢最旧记录；默认请求体/响应体只保留前 `max-body-chars` 个字符，`full-capture` 或 `persist-enabled` 才完整保留。
11. 落盘是同步写：`persist-enabled` 会给每个请求增加一次文件追加开销，未做异步队列/批量刷盘；大流量场景请勿开启。
12. 落盘按天滚动，不做清理/压缩；`DELETE /__gateway/requests` 只清内存，磁盘文件需自行轮转或删除。
