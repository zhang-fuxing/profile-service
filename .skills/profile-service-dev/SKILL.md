---
name: profile-service-dev
description: "维护和扩展 profile-service（Spring Boot 配置化 HTTP mock/gateway + 内嵌文件传输模块）时使用。场景包括：新增/修改响应类型与端点 YAML、目录共享与访问控制、Vue 3 管理台（admin-ui）与文件传输控制台（transfer-console）、大文件分片上传与断点下载、传输模块三开关、OpenAPI/Postman/HAR 导入、配置历史回滚、请求录制/回放/断言，以及排查路由、渲染、占位符、热加载和集成测试问题。"
---

# Profile Service 开发

项目根默认 `H:\zhangfx\github\profile-service`，Java 17 + Spring Boot 4.x + Maven。先确认当前仓库存在 `pom.xml` 且 `artifactId=profile-service`；路径不同就用当前目录。

## 必须遵守的规则

1. **先读再改**：改配置字段前读 `EndpointDefinition`、`EndpointConfigLoader`、`ConfigValidator`；改响应先读 `BodyRenderer`/`ResponseRendererRegistry`；改管理台先读 `AdminPageController` 与 `admin-ui/src` 下对应视图/`api.ts`。
2. **配置即契约**：新增 YAML 字段必须同步 model、loader（kebab-case）、validator、示例配置、文档、测试。启动期 `fail-fast`，错误配置直接让应用起不来。路由冲突只比较 `enabled: true` 的接口（disabled 不注册路由，可与启用接口同 path+method 共存），但 id 唯一、字段/参数/正则校验对全部接口一视同仁。
3. **动态目录路由只能用 `/**`**：`AntPathMatcher` 不支持 `{*path}` 这类捕获模式，运行时会抛 `Capturing patterns (*path) are not supported`。剩余路径由渲染器按通配符所在路径段截取。
4. **保存配置走整体校验**：`EndpointConfigFileService.save` 用「当前快照去掉目标文件 + 新内容」校验，写盘后 `registry.reload()`，失败回滚。不要绕过它直接写 YAML。
5. **安全边界不能省**：目录共享只允许文件系统路径，必须 `normalize`/`toRealPath` 防 `..`、绝对路径和目录外软链接；端点 `access` 在参数解析前执行；管理台令牌不进 URL。
6. **测试要跟着端点数量走**：新增测试端点会改变 `endpointCount`，同步更新 `GatewayIntegrationTest` 与 `AdminConsoleIntegrationTest` 的断言。
7. **只提交本次文件**：`src/main/resources/application.yml`、`endpoints/`、`src/test/java/.../AnyTest.java` 是用户本地内容，不要 stage。

## 构建与测试

```powershell
$env:JAVA_HOME='D:\env\java\17'
& "D:\env\maven\3.9.9\bin\mvn.cmd" -B -ntp -DskipTests compile
& "D:\env\maven\3.9.9\bin\mvn.cmd" -B -ntp test
```

单测示例：

```powershell
& "D:\env\maven\3.9.9\bin\mvn.cmd" -B -ntp -Dtest=GatewayIntegrationTest test
```

需要一次跑编译、全量测试和 `git status` 时执行 `scripts/verify.ps1`。

改管理台前端后（`admin-ui/`）：

```powershell
Push-Location admin-ui
npm install
npm run typecheck        # vue-tsc --noEmit，类型不过不要提交
npm run build:jar        # 产物写进 src/main/resources/static/gateway/spa
Pop-Location
```

`npm run build:standalone` 产出 `admin-ui/dist` 用于独立部署；`mvn -Pwith-ui package` 会在 Maven 里跑前两步，需要本机 node。

改文件传输控制台（`transfer-console/`）：

```powershell
Push-Location transfer-console
npm install
npm run build            # = vue-tsc --noEmit && vite build，产物进 ../src/main/resources/console
Pop-Location
```

两个前端工程都**不在** `src/main/` 下，产物都入 git；`mvn package` 直接用仓库里的产物，不需要 node。

## 关键代码地图

| 区域 | 入口 |
| --- | --- |
| 路由注册 | `gateway/web/GatewayHandlerMapping`、`RouteMatcher`、`GatewayRegistry` |
| 请求执行链 | `GatewayEndpointExecutor`、`GatewayRequestContextFactory`、`GatewayParamResolver`、`ScenarioSelector` |
| 渲染 | `render/BodyRenderer`、`ResponseRendererRegistry`、各 `*Renderer` |
| 配置 | `config/EndpointConfigLoader`、`EndpointDefinition`、`ResponseDefinition`、`support/ConfigValidator` |
| 管理台页面 | `web/AdminPageController`（发 index.html + 302）、`web/GatewayAdminUiConfig`（`/ui/assets/**` 资源映射）、`admin-ui/src/views/*.vue`、`admin-ui/src/lib/yaml-editor.ts`；产物 `static/gateway/spa/` |
| 管理 API | `web/GatewayAdminController`；认证 `GatewayAdminAuthFilter`、`AdminAuthService` |
| 目录共享 | `DirectoryDefinition`、`render/DirectoryRenderer`、`render/DirectoryAuthService`、`templates/gateway/directory.html`、`directory-login.html` |
| 目录写操作 | `DirectoryRenderer.handleWrite`（上传/新建目录） + `static/gateway/directory.js`；大文件走 `DirectoryUploadRequest` + `storeStreamedFile` 流式落盘 |
| 访问控制 | `AccessDefinition`、`core/EndpointAccessGuard` |
| 数据源/查询 | `db/DatasourceRegistry`（Hikari 池，reload 时按签名复用）、`db/QueryExecutor`（JDBC + `#{}` 绑定 + 行数/超时限制）、`db/SqlGuards`（只读 SQL 校验与占位符转换） |
| 结果集模板 | `render/FreemarkerTemplateEngine`、`render/TemplateRenderer`（按 `response.template` 分派） |
| 配置历史/导入 | `EndpointConfigFileService`、`admin/SpecImporter` |
| 录制/回放/断言 | `RequestRecorder`、`RequestArchive`、`admin/RequestReplayService`、`admin/ResponseAssertionEvaluator` |
| 传输装配 | `transfermodule/TransferModuleConfiguration`、`TransferJpaConfiguration`、`TransferWebConfiguration`、`TransferPaths`；配置 `src/main/resources/transfer.yml` |
| 传输桥（目录端点） | `bridge/TransferDirectoryBridge`（列表 fileId + 签名直链）、`bridge/DirectoryChunkController`（`/__gateway/directory-chunks`）、`render/DirectoryRenderer` 的 `applyTransferLinks`/`redirectToTransfer` |
| 传输控制台 | 源码 `transfer-console/`（产物 `src/main/resources/console/`）；`filetransfer/web/ConsoleGuardInterceptor`、`filetransfer/config/WebMvcConfig`；入口 `GatewayAdminController.health` 的 `transferConsoleUrl` |

## 请求生命周期（改执行逻辑时按这个顺序想）

1. `GatewayHandlerMapping` 匹配路径、方法、Content-Type、Accept。
2. `GatewayHandlerAdapter` 创建响应捕获 → `GatewayEndpointExecutor.execute`。
3. Executor：接口开关 → `EndpointAccessGuard` → `GatewayRequestContextFactory` → `GatewayParamResolver` →（有 `datasource` 时 `QueryExecutor`，结果进 `context.resultSetValues()`）→ `ScenarioSelector` → store → 写状态/头 → `BodyRenderer`。
4. 异常统一由 `GatewayErrorWriter` 输出 `{code,message,status,path,traceId,timestamp}`。
5. `RequestRecorder` 记录请求；记录页可重放，重放时按端点 `assertions` 校验。

## 新增/修改端点配置的标准流程

1. 在 `EndpointDefinition`（或嵌套 model）加字段与 getter/setter，保持 kebab-case YAML 映射。
2. 在 `ConfigValidator` 加约束；需要整份快照的约束放 `validate`，单端点放 `validateEndpoint`。
3. 如涉及请求处理，接入 Executor 或 Renderer 的明确位置；不要越过 `access` 和参数校验。
4. 在 `src/test/resources/gateway/test-endpoints.yml` 加用例；必要时补测试数据文件。
5. 更新 `src/main/resources/gateway/endpoints/example.yml` 注释示例、`docs/CONFIG-REFERENCE.md`、`README.md`。
6. 跑全量测试；更新端点数量断言。
7. 只 stage 相关文件并提交，提交信息用 `feat(scope): 中文摘要`。

## 常用配置骨架

```yaml
endpoints:
  - id: demo
    path: /api/demo/{id}
    methods: [GET]
    produces: [application/json]
    request:
      params:
        - name: id
          in: PATH
          required: true
    response:
      status: 200
      type: json
      json:
        id: "${path.id}"
        ok: true
    access:
      token: change-me
    assertions:
      status: 200
      content-type: application/json
      body-contains: ["\"ok\":true"]
      max-duration-ms: 1000
```

响应体优先级：`file` > `json`/`xml` > `body`。`directory` 不能与 `file/body/json/xml` 同时配置。

## 入参解析要点

- 来源枚举在 `ParamLocation`：`QUERY/PATH/HEADER/COOKIE/JSON/FORM/XML/BODY`。新增来源必须同时补 `GatewayRequestContext.stringValue` 与 `effectiveValue` 两处 switch（枚举 switch 无 default，漏了编译不过）。
- `in: XML` 由 `XmlBodyParser`（DOM，禁用 DOCTYPE/外部实体）把请求体转成 Map/List 树，`XmlPathLite` 按 `a.b.c`、`/a/b/c`、`items[0].x` 取值；**SOAP 信封自动下钻** `Envelope/Body` 下的唯一业务元素。命名空间按 localName 忽略，属性键带 `@`。
- XML 解析失败只在端点声明了 `in: XML` 参数时才 400 `INVALID_XML_BODY`，其余端点保持原始 body 透传，避免误伤 proxy/echo。
- 占位符 `${xml.<路径>}` 与 SpEL `#xml` 复用同一棵树；`${params.X}` 走已解析参数，和 JSON 完全一致。
- SOAP 客户端带 `Accept: text/xml` 时，`produces` 必须含 `text/xml` 才不会被 406 拦；响应类型仍由 `response.type` 决定（可以继续返 JSON）。需要返回信封时 `XmlWriter` 不接受 `soap:` 前缀，要用 `type: text` 手写。

## 目录共享要点

- 路径必须 `/**`；配置 `response.type: directory`，`directory.path` 只支持文件系统（不支持 `classpath:`）。
- URL 无尾 `/` 先 302 补斜杠；目录有 `index-file`（默认 `index.html`）优先展示首页，否则列表。
- 文件默认 `attachment`；`?download=false` inline，`?download=true` 强制下载，`?download=zip` 流式打包。
- 支持单段 `Range`（206/416）、`ETag`/`Last-Modified`/304；`max-file-bytes`、`max-zip-bytes` 为 `0` 表示不限。
- 断点续传只覆盖单段 `Range`：`bytes=a-b` / `a-` / `-n` 都支持，多段按 416（不拼 `multipart/byteranges`）；ZIP 是 chunked 流，不支持 Range；上传是整文件写入，不支持分片续传。
- 隐藏文件直链 403；越界 403；超限 413；目录条目与 ZIP 文件数受 `max-entries` 限制。
- 写操作：`upload`/`mkdir` 打开后路由 `methods` 必须含 `POST`；multipart 不带 `action` 默认按上传，`action=mkdir&name=...` 建目录，成功 303 回列表。
- 页面上传走流式通道：`POST ?action=upload&filename=xxx`，body 就是文件字节。`DirectoryUploadRequest.isStreaming()` 命中时 `GatewayRequestContextFactory` **不读 body**（只记一条摘要），由 `DirectoryRenderer.storeStreamedFile` 写同目录临时文件再 move；因此大文件不受 `gateway.max-body-bytes` 限制，只受 `directory.max-upload-bytes`（0 不限，`SizeLimitedInputStream` 边读边计数，超限删临时文件并 413）。改这块时别再改成 `readAllBytes`/`getParts()`，否则大文件必然 OOM 或被 2 MB 挡掉。
- 新建目录支持多级：`name=a/b/c` 按 `/`（或 `\`）拆段、逐段 `validateName`，已存在目录复用（幂等），段是文件 → 409，层级上限 `MAX_DIRECTORY_DEPTH=32`；`ensureInsideRoot` 用 `toRealPath` 防止复用软链接段穿越根目录。
- 上传名称会去掉浏览器带的目录前缀，再拒绝分隔符/保留名/隐藏前缀；软链接目标一律 403。
- 上传区是 `#upload-dialog` 里的 dropzone（`#upload-dropzone`）：工具栏按钮打开，点击选择、拖拽、`Ctrl+V` 粘贴都汇入前端队列（`#upload-queue`），可逐个移除，再按 `data-max-upload-bytes` 预校验；提交仍是一个文件一个请求。前端命名/过滤只是体验优化，服务端校验不变。
- 新建目录弹窗 `#mkdir-dialog` 走 `URLSearchParams` 提交 `action=mkdir`，支持多级写法；两个弹窗都用原生 `<dialog>`，脚本在 `directory.js`，CSP 下不能写内联脚本。
- 目录登录：`auth.username`/`auth.password` 成对配置才生效；密码由浏览器端 node-forge（`static/gateway/vendor/forge.min.js`）用 `RSA-OAEP-SHA256` 加密，服务端 `DirectoryAuthService` 用显式 `OAEPParameterSpec(MGF1ParameterSpec.SHA256)` 解密（默认 MGF1 是 SHA-1，会解不开）。
- 不要改用 WebCrypto：`crypto.subtle` 只在 https/localhost 等安全上下文存在，内网 http 会拿不到；forge 是纯 JS，无此限制。vendor 文件不要手改，升级时整体替换并保留 `forge.LICENSE.txt`。
- 同类坑：`navigator.clipboard` 也只在安全上下文存在。前端统一用 `window.GatewayUI.copy()`（`admin-common.js`，内部 `execCommand('copy')` 兜底），不要直接调 `navigator.clipboard`，否则 Linux + http + IP 部署后「复制路径」点了没反应。
- 会话 Cookie `GW_DIR_<摘要>`（HttpOnly/SameSite=Strict/path=路由前缀），HMAC 签名不落存储；页面 CSP 为 `script-src 'self'`，脚本只能放 `static/gateway/`。

## 访问控制要点

- `access` 规则是 **AND**：IP 白名单 → Basic Auth → 令牌，所有已配置项都要通过。
- 令牌可来自 Header（默认 `X-Access-Token`）、Query、Cookie；Basic 必须成对配置。
- IP 取 `request.getRemoteAddr()`，不信任 `X-Forwarded-For`；支持精确 IP 与 `*` 通配。
- 失败返回 401/403，Basic 场景带 `WWW-Authenticate`；校验在参数解析之前。

## 数据源要点

- 池配置在 `db/DatasourceRegistry`：`initializationFailTimeout=-1` 是有意的——数据库晚于服务启动时网关仍要能起，连通性问题留到第一次查询（502 `QUERY_FAILED`）。`connectivity-check-on-startup: true` 才在启动时探一次。
- **不要在 Hikari 上设 `readOnly`**：SQLite 驱动不支持 `setReadOnly`，Hikari 会判连接无效并重试到 `connectionTimeout`（表现为 `total=0` 且 3 秒超时）。只读改为执行期 `connection.setReadOnly(true)` + 忽略不支持异常，主防线是 `SqlGuards` 的静态检查。
- `#{name}` 不能直接进 `prepareStatement`：必须经 `SqlGuards.prepare` 转成 `?` 并按顺序绑定。请求值永不拼进 SQL 文本，`sql` 里出现 `${...}` 直接校验失败。
- 结果列名用 `TreeMap(CASE_INSENSITIVE_ORDER)`：Oracle/金仓返回大写列名时，模板里写 `${row.username}` 也能取到。
- 热加载按 `DatasourceDefinition.signature()` 复用池，只有 url/驱动/账号/池参数变化才重建；配置里删掉的数据源会 close。
- 行数上限用 `setMaxRows(maxRows + 1)` 再判断截断，别直接 `setMaxRows(maxRows)`，否则无法区分「刚好满」和「被截断」。
- FreeMarker 配置里 `numberFormat=computer`、`booleanFormat=true,false` 是硬要求：默认格式会把 1000 输出成 `1,000`、布尔直接插值报错，拼出来的 JSON 就废了。
- `template: freemarker` 与 `${}` 占位符是两条互斥路径：FreeMarker 模板里写 `r.age!"0"`，不要写 `${x:-默认值}`；校验器对这类 body 跳过占位符检查，改做 `Template.check` 编译。
- 测试用 SQLite 文件库，`@BeforeEach` 里 **drop/create 而不是删库文件**：池里的连接指向同一 inode，删文件会让新连接和旧表对不上。内存库（`jdbc:sqlite::memory:`）在连接池下每个连接各一份，不可用。

## 管理台约定

- 前端是独立工程 `admin-ui/`（Vue 3 + Vite + TS），源码在 `admin-ui/src`：`views/*.vue` 三页、`api.ts`（apiBase 运行时解析 + `X-Admin-Token`）、`lib/yaml-editor.ts`（TS 版编辑器）、`styles/admin.css`。后端只发 index.html。
- 路由用 hash：`#/endpoints`、`#/requests`、`#/config`；`AdminPageController` 把 `/ui`、`/ui/endpoints|requests|config` 302 到对应地址，`/ui/` 读 index.html 并把 `contextPath + admin-path` 注入成 `window.__GATEWAY_ADMIN__.apiBase` 再返回。**注入不能删**：`admin-path` 改名、挂 context-path、admin-path 为空时全靠它，否则前端会把 `/_gateway/session` 拼错成 `/session` 一直 404。
- 前端 API base 三级兜底：入口页注入 → localStorage 手填（右上角「连接设置」）→ 从 `/ui` 前缀推断 → `/__gateway`。`/session` 请求失败时显示「连不上管理接口」卡片而不是令牌框；令牌错只可能是 401，别把 404 也导向令牌输入。
- **不要加 history fallback**，也别把 Vite `base` 从 `./` 改成绝对路径；`wrap="off"` 等编辑器约束见下。
- 资源映射在 `web/GatewayAdminUiConfig`：`{admin-path}/ui/assets/**` → `classpath:/static/gateway/spa/assets/`。改产物目录要同步这里。
- 旧的 Thymeleaf 管理台页面与 `static/gateway/admin-*.js` 已删除，不要恢复；Thymeleaf 只服务目录共享页（`templates/gateway/directory*.html`）。
- 构建：`npm run build:jar` 内嵌、`npm run build:standalone` 独立部署、`npm run typecheck`。`mvn package` 用仓库里已提交的 spa 产物（不依赖 node），`mvn -Pwith-ui package` 才现场重建。
- 页面认证：`admin-token` 非空时先 `GET /session` 判断 `required/authenticated`，前端 `POST /session` 换 Cookie；跨域部署用 `sessionStorage` + `X-Admin-Token`（`allow-credentials=false`，不能靠第三方 Cookie）。
- 配置页保存前先 `validate`，保存后刷新历史；导入只接受 OpenAPI/Postman/HAR 的 **JSON**，不支持 YAML。
- 历史备份在配置文件同目录 `.config-history/<文件名>/`，每文件最多 100 份。
- 编辑器行号栏不是独立滚动容器，而是内部 `.yaml-gutter-inner` 用 `translateY(-scrollTop)` 平移，改这里别再回到 `gutter.scrollTop`（可滚范围不同会卡住、错行）。`wrap="off"` + `white-space: pre` 必须保留，软换行会让行号与视觉行对不上。
- 编辑行为用 `setRangeText` 而不是 `value=`，为了保住浏览器撤销栈；`setRangeText` **不会派发 `input` 事件**，所以每次改文本后要显式调用 `refresh()`（行号、滚动、体检）。组件卸载必须 `dispose()`，否则 keydown/resize/ResizeObserver 泄漏。
- 缩进体检是纯函数 `scanIndent(text, 2)`，只提示不改内容（自动格式化会丢注释）。多行文本块按首行缩进整体放行，避免误报。`example.yml` 与 `test-endpoints.yml` 必须零告警，改规则先跑这两个文件。
- 校验错误定位后端在 `support/YamlErrors`：`MarkedYAMLException` → line/column（Mark 是 0-based，要 +1）+ 中文 `hint` + `snippet`；结果通过 `ValidationResult.issues` 返回，`errors` 首条同时带「第 N 行第 M 列」以便纯文本场景。改错误文案时别把行号从 `errors` 里去掉，集成测试断言它以「第 」开头。
- 测试分工：`AdminSpaIntegrationTest` 验 SPA 入口 302、旧地址跳转与资源映射；`AdminConsoleIntegrationTest` 验认证与配置/导入接口（不再断言页面内容）。

## 传输模块（内嵌）

单仓库、单 Maven 模块、单进程。文件传输服务以「内嵌模块」存在，包按职责分三段：引擎 `com.zhangfuxing.profileservice.filetransfer`（原独立工程整包迁入）、装配 `com.zhangfuxing.profileservice.transfermodule`（开关/数据源/JPA/前缀）、桥 `com.zhangfuxing.profileservice.bridge`（目录端点）。对外挂在 `transfer.web.prefix`（默认 `/transfer`）。装配包叫 `transfermodule` 而不是 `transfer`，是为了和引擎的 `filetransfer` 一眼区分。

- **三个开关**：`modules.transfer.enabled`（总闸：数据源/JPA/`/**` 路由/鉴权过滤器）、`file.storage.console.enabled`（控制台页面）、`directory.transfer.root-id` 之类按端点开（目录端点各自配 `transfer`）。默认全关，关闭时启动行为与只有网关时完全一致。
- **两套配置**：网关走 `endpoints/*.yml` + `application.yml`；传输模块走 `src/main/resources/transfer.yml` 的 `file.storage.*` + `transfer.datasource` / `transfer.jpa`，**独立元数据库**，不碰网关数据源。`spring.autoconfigure.exclude` 里的 `DataSourceAutoConfiguration`/`HibernateJpaAutoConfiguration` 不能删，否则 Boot 会按 `spring.datasource` 再建一套。
- **装配**：`TransferModuleConfiguration`、`TransferJpaConfiguration`（`@EnableJpaRepositories` + 显式 EMF）、`TransferWebConfiguration`（`FilterRegistrationBean` 限定 `/transfer/*` + 静态映射）、`TransferDataSourceProperties`、`TransferPaths`。这几个类必须带 `@ConditionalOnProperty(modules.transfer.enabled)`——主应用从 `com.zhangfuxing.profileservice` 起扫，漏了注解就是关着也装配。
- **`@ComponentScan` 只写 `...filetransfer`，不要放宽到 `...profileservice`**：否则 gateway 的 bean 会跟着传输模块的开关一起进/出容器。
- **不要用 `@ConditionalOnBean` 判断仓储**：`@EnableJpaRepositories` 注册晚于条件求值，判断永远不成立，会静默丢桥接。
- 元数据库建库前要 `TransferPaths.ensureDatabaseDirectory`：Boot 4 不再读 `spring.factories` 的 `EnvironmentPostProcessor`，池子会先于建目录执行。

### 目录端点怎么接的

- 列表：`TransferDirectoryBridge` 按 `relPath` 批量查 `FileRecordRepository`，`DirectoryRenderer` 覆盖 `downloadHref` 为签名直链（`FileLinkService.issue`，单 fileId + 时效）。存量文件没有 fileId 时回落网关流式下载。
- 上传：**网关代理分片**，不给浏览器发 transfer 票据。前端 `directory.js` 切片 → `POST /__gateway/directory-chunks/{init,chunk,complete}`（`DirectoryChunkController`），由后端调 `HugeFileStorage`。
- 分片必须走独立路径：`GatewayRequestContextFactory.readBody` 会在网关处理前预读请求体，复用 `POST ?action=chunk` 会读到 0 字节。
- 路径校验：`RootEntry.realPath().resolve(rel).normalize()` + `startsWith`；`OverwritePolicy` 用 `RENAME`。

### 控制台

- 前端是独立工程 `transfer-console/`（Vue3 + Vite + TS + ant-design-vue，9 个视图），**不在 `src/main/` 下**：`node_modules` 会被 Maven 资源插件当资源扫。与管理台 `admin-ui/` 平级。
- 构建：`cd transfer-console && npm install && npm run build` → `src/main/resources/console/`（`vite.config.ts` 固定 `outDir`、`base: './'`、`emptyOutDir: true`）。产物入 git。
- 开发：`npm run dev` 起 5173，`/api` 重写成 `/transfer/api` 代理到 `VITE_API_TARGET`（默认 `http://127.0.0.1:3000`，即主应用端口）。
- **产物不能放 `static/`**：Boot 无条件暴露，关掉开关也能打开页面。放 `console/` 后只由 `TransferWebConfiguration` 映射 `prefix + "/*.html"`、`prefix + "/favicon.*"`、`prefix + "/assets/**"`。
- 资源映射写精确的 `/transfer/index.html` 会 404（匹配后剩余路径为空，解析成目录），必须用 `/*.html`。
- `ConsoleGuardInterceptor` 必须**常驻**注册（`WebMvcConfig`，自身判开关），只在开关为真时注册的话关闭后静态映射仍会命中；关闭时统一 `404 + 40410`，`/transfer` 与 `/transfer/` 302 到 `index.html`。
- 管理台入口靠 `GET /__gateway/health` 的 `transferConsoleUrl`（开关都开时才返回），`AppHeader.vue` 据此渲染外链，前端不重复判开关。

### 测试

- `TransferModuleIntegrationTest`（8 个）、`TransferConsoleIntegrationTest`（5 个）、`TransferPathsTest`（6 个），全量 118 个。
- 测试库用 **H2 内存库**（`jdbc:h2:mem:transfer_it_<uuid>;DB_CLOSE_DELAY=-1` + `H2Dialect`）：SQLite 单写者，测试 JVM 内多连接会锁；生产 SQLite 靠 `PRAGMA busy_timeout=5000` 兜。
- 测试目录 `target/transfer-it`、`target/transfer-console-it` 已 gitignore；清理放 `@DynamicPropertySource`（上下文创建前），放 `@BeforeEach` 会和上下文启动顺序打架。
- 测试端点 `src/test/resources/gateway/transfer-endpoints.yml`，`path: /transfer-docs/**`，`transfer.root-id: docs`。

### 主扫描与引擎包的边界（改启动类前必读）

- 启动类**故意不用 `@SpringBootApplication`**，用的是等价三件套：`@SpringBootConfiguration` + `@EnableAutoConfiguration` + 显式 `@ComponentScan(basePackages = "com.zhangfuxing.profileservice", excludeFilters = ...)`。原因是引擎包现在落在扫描根下，而 `@SpringBootApplication` 没有「排除子包」的开关。
- 排除的 filter 有三条：`TypeExcludeFilter`、`AutoConfigurationExcludeFilter`（`@SpringBootApplication` 自带的那两个）、以及 `REGEX` 排除 `com\.zhangfuxing\.profileservice\.filetransfer\..*`。删掉第三条的后果很直接：关闭态拿不到 `ObjectMapper` 直接起不来；就算补上 Bean，Controller 会注册、`AuthFilter` 因 `FilterRegistrationBean` 没挂而缺失，等于 `/transfer/api/**` 裸奔。
- `@ConfigurationPropertiesScan` 只扫 `...gateway`：`FileStorageProperties` 由 `TransferModuleConfiguration`、两个 `transfer.*` 由 `TransferJpaConfiguration` 各自 `@EnableConfigurationProperties` 显式启用，这样关掉开关时不会顺带绑定 `file.storage.*`。
- `pom.xml` 必须显式配 `spring-boot-maven-plugin` 的 `mainClass`：启动类不再是 `@SpringBootApplication` 后，插件认不出唯一启动类，会退化成「扫所有 main」，撞上 `SecretTool` 直接报 `Unable to find a single main class`。
- **发布用 `mvn clean package`，不要裸 `package`**：`target/classes` 不会被自动清理，历史产物（比如旧的 `static/transfer/index.html`、`com/kingshine/**` 的 class）会被原样打进 jar，表现为「关闭态页面还能打开」这类查不出代码原因的怪现象。

### 从 Boot 3.3.5 迁移踩到的

- 健康抽象换了包：`org.springframework.boot.health.contributor.Health` / `HealthIndicator`。
- MVC starter 是 `spring-boot-starter-webmvc`（不是 `web`）；MVC 用 Jackson 3（`tools.jackson.*`），**不提供 Jackson 2 的 `ObjectMapper` Bean**，需要就在 `TransferModuleConfiguration` 里显式给一个（`transferObjectMapper`）。
- `spring.factories` 的 `EnvironmentPostProcessor` 不再使用，改显式调用（见 `TransferPaths.ensureDatabaseDirectory`）。
- 全量测试从 111/112 修到 112/112 的过程都是上面这些包名/装配顺序问题，不是业务逻辑。

## 测试与排查技巧

- 集成测试用 `@SpringBootTest(webEnvironment=RANDOM_PORT)` + `HttpClient`；管理 API 测试带 `X-Admin-Token`。
- 可写配置测试用临时目录和 `gateway.endpoint-files` 动态属性；`FileSystemResource` 才可写，classpath 只读。
- 目录安全/隐藏/Range/ZIP 断言要覆盖真实文件；中文文件名按 RFC 5987 编码。
- 目录写操作用例把 `directory.path` 指向 `./target/xxx`，在 `@BeforeEach` 重建目录，避免把上传文件写进 `src/test/resources`。
- 目录登录用例从登录页 HTML 里取 `data-public-key`，用 Java `Cipher`（OAEP + `MGF1ParameterSpec.SHA256`）模拟浏览器加密，再带返回的 `Set-Cookie` 访问。
- 前端加密走内置 node-forge，与 WebCrypto 无关；验证时可用浏览器打开内网 IP（`isSecureContext=false`）确认能登录，或看 `data-public-key` + forge 加密后的 303。
- 录制页重放不会带回被打码的 `Authorization`/`Cookie`，安全端点重放会 401；这不是 bug。
- SpEL 表达式内不能出现 `}`，否则占位符提前结束。
- 配置保存出现 `CONFIG_RELOAD_FAILED` 时看是否新配置与当前其他文件冲突；保存服务会回滚原文件。
- Windows 原子替换失败会退回普通替换，仍会回滚；不要因此改成非原子写。

## Git 收尾

- `git status --short` 确认没有误 stage 用户本地文件。
- 只 `git add` 代码、模板、静态资源、测试、示例与文档。
- 提交后推送 `main`；远程是 `git@github.com:zhang-fuxing/profile-service.git`。
- 若用户要求“全部落实”，先建任务清单，按功能逐项提交，别把多个无关功能塞进一个提交。

## 参考文件

- `references/architecture.md`：组件、扩展点、管理 API 与数据流。
- `references/config-and-security.md`：字段语义、校验、占位符、安全边界、常见坑。
- `references/testing-and-git.md`：测试布局、易碎断言、Git 与提交规范。
