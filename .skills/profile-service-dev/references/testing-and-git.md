# 测试与 Git 规范

## 目录
- [测试布局](#测试布局)
- [运行方式](#运行方式)
- [集成测试写法](#集成测试写法)
- [易碎点](#易碎点)
- [Git 收尾](#git-收尾)

## 测试布局

| 测试 | 覆盖 |
| --- | --- |
| `GatewayIntegrationTest` | 路由、参数、占位符、响应类型、目录、访问控制、管理 API、重放 |
| `AdminConsoleIntegrationTest` | 管理台页面/接口、配置读取与校验、导入预览、认证 |
| `AdminConfigSaveIntegrationTest` | 可写配置文件保存、reload、历史、回滚 |
| `SpecImporterTest` | OpenAPI/Postman/HAR 转换单元测试 |

测试配置：`src/test/resources/application-test.yml`，`endpoint-files` 指 `classpath:gateway/test-endpoints.yml`，录制开启且 full-capture。

端点测试数据：`src/test/resources/gateway/test-endpoints.yml`；目录数据在 `src/test/resources/gateway/share/`。

## 运行方式

全量：

```powershell
$env:JAVA_HOME='D:\env\java\17'
& "D:\env\maven\3.9.9\bin\mvn.cmd" -B -ntp test
```

单个测试：

```powershell
& "D:\env\maven\3.9.9\bin\mvn.cmd" -B -ntp -Dtest=GatewayIntegrationTest test
```

只编译：

```powershell
& "D:\env\maven\3.9.9\bin\mvn.cmd" -B -ntp -DskipTests compile
```

脚本 `scripts/verify.ps1` 一次完成编译、全量测试、`git status`。

## 集成测试写法

- `@SpringBootTest(webEnvironment = RANDOM_PORT)` + `@ActiveProfiles("test")`，用 `@Value("${local.server.port}")` 和 `java.net.http.HttpClient`。
- 管理 API 默认 `admin-token` 为空；需要认证的测试加 `properties="gateway.admin-token=test-admin-token"` 并带 `X-Admin-Token`。
- 可写配置测试用静态临时目录，`@DynamicPropertySource` 注册 `gateway.endpoint-files[0]=file:.../*.yml`，在测试前写入 YAML。
- 断言统一错误先取 `code`，再看 status/message，避免只断言状态码。
- 新增端点后同步更新端点总数断言（当前 `GatewayIntegrationTest` 与 `AdminConsoleIntegrationTest` 都是 30）。
- 新增目录安全行为时，覆盖：列表、隐藏过滤、下载、inline、无尾斜杠 302、穿越 403、中文名、Range、304、ZIP、index、隐藏直链 403。

## 易碎点

- 端点数量断言是硬编码；每次加 `test-endpoints.yml` 条目都要改。
- 录制是全局开启的；重放测试先发一次请求，再按 `q=/path` 查记录，取最新 id。
- 重放使用录制头，`Authorization/Cookie` 会被打码；不要用安全端点做无凭证重放断言。
- 历史测试用独立 `history.yml`，但 `saveResult.endpointCount` 是全部文件总数，不是单文件数。
- `FileSystemResource` 才可写；classpath 资源只读，测试要验证 409 `CONFIG_FILE_READONLY`。
- Windows 原子替换可能失败并退回普通替换；测试不要依赖临时文件存在性。
- 目录 ZIP 测试用 `ZipInputStream` 读第一个 entry，不假设压缩顺序。
- 时区/日期断言用固定偏移或只校验格式，避免跨天失败。

## Git 收尾

```powershell
& "D:\tools\git\Git\cmd\git.exe" status --short
& "D:\tools\git\Git\cmd\git.exe" add <本次相关文件>
& "D:\tools\git\Git\cmd\git.exe" commit -m "feat(scope): 中文摘要"
& "D:\tools\git\Git\cmd\git.exe" push origin main
```

规则：

- 不提交用户本地文件：`src/main/resources/application.yml`、`endpoints/`、`src/test/java/.../AnyTest.java`。
- 不提交 `.config-history`、`target/`、测试临时文件。
- 一个提交只装一个功能域；配置字段、validator、文档、测试放同一提交。
- 提交前必须全量测试通过；提交后确认 `origin/main` 已同步。
- 远程：`git@github.com:zhang-fuxing/profile-service.git`。
- 用户偏好：调试接口被拦截可临时加 `@OpenAPI`，用完必须删除，不留在提交里；联调推送日志保留不清理。
