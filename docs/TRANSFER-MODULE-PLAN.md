# 文件传输模块融合方案

> 目标：同一个工程、同一个进程里，既跑「配置驱动的端点服务」，又跑「文件传输服务」；
> 目录端点复用后者的分片上传 / 断点续传 / 秒传 / 限速 / 配额能力，单文件支持几百 GB。
>
> 结论先行：**单仓库、单 Maven 模块、单进程；transfer 以内嵌模块迁入并保留原包名；
> 目录端点通过「桥接配置 + 浏览器直连」使用大文件能力；三个开关 + 两份配置，默认关闭 transfer。**

## 1. 能力差距

| 能力 | 现有网关目录端点 | file-transfer | 融合后 |
| --- | --- | --- | --- |
| 浏览 / 预览 / 建目录 | 有 | 有 | 网关保留页面，元数据可走 transfer |
| 单请求上传 | 有（整文件流式落盘） | 有（`PUT /upload/one`） | 小文件仍走网关，大文件走分片 |
| 分片上传 + 断点续传 | 无 | 有（init / chunk / status / complete） | 目录端点接入 |
| 秒传（SHA-256） | 无 | 有 | 目录端点接入 |
| 下载 Range / 断点 | 有（同步线程，8KB 循环） | 有（异步 + 限速） | 有 fileId 走 transfer，无则走网关 |
| 限速 / 配额 / 审计 | 无 | 有（IP / Key / 组合） | 沿用 transfer |
| 元数据库 | 无 | JPA（SQLite/H2/MySQL/PG/金仓） | 独立库，不碰网关数据源 |
| 磁盘水位 / 孤儿清理 | 无 | 有 | 沿用 |
| 控制台页面 | Vue 管理台 | 独立 web 控制台 | 同源挂载到 `/transfer/`，开关控制 |

关键差异不是「有没有上传」，而是**传输状态是否需要持久化**：几百 GB 的上传必须能中断、续传、校验、限速，这些都需要会话表和分片记录，网关现有实现是无状态的单请求流。

## 2. 兼容性实测（已完成）

把 transfer 的 90 个 Java 文件放入 Spring Boot 4.1.2 父 POM 下编译，结果 `BUILD SUCCESS`，只需两处改动：

1. `DiskHealthIndicator`：`org.springframework.boot.actuate.health` → `org.springframework.boot.health.contributor`（Boot 4 把健康抽象拆到 `spring-boot-health`）。
2. 显式保留 Jackson 2 的 `com.fasterxml.jackson.core:jackson-databind`（Boot 4 的 MVC 用 Jackson 3，transfer 代码里手动 `ObjectMapper` 仍是 2.x）。两者可共存，DTO 注解不用改。

运行期还需验证的三项（P2 验收项）：

- `META-INF/spring.factories` 里的 `EnvironmentPostProcessor` 在 Boot 4 是否仍被加载；若失效，把 `FileDatabaseDirectoryPostProcessor` 改成显式 `addListeners`（transfer 自己的 `SecretConfigListener` 已经是这个写法）。
- Hibernate 7 + `hibernate-community-dialects` 的 SQLite 方言类名。
- `spring-boot-starter-data-jpa` 在 Boot 4 下的自动配置行为（见 6.2）。

## 3. 目标结构

单 Maven 模块，按包划边界，不拆多模块：

```
com.zhangfuxing.profileservice
├── gateway/            配置驱动端点（现有，不动）
├── filetransfer/       ← 从独立工程 file-transfer 整包迁入（引擎本体，内部结构未改）
├── transfermodule/     传输模块装配层（开关、数据源、JPA、Web 前缀）
├── bridge/             目录端点 ↔ filetransfer 的桥接
└── ProfileServiceApplication
```

包名分工：

- `filetransfer` 是引擎：上传、下载、配额、限速、审计、元数据。改传输逻辑只动这里。
- `transfermodule` 是装配：`TransferModuleConfiguration`（总开关 + 扫描）、`TransferJpaConfiguration`、`TransferWebConfiguration`、`TransferPaths`。改开关、数据源、路由前缀只动这里。
- `bridge` 是适配：目录端点要用的 fileId 查询、签名直链、分片代理。

装配层不叫 `transfer`：它和引擎的 `filetransfer` 只差一个前缀，看代码时总要停顿一下分辨。`transfermodule` 指向「模块的装配边界」，与引擎、与桥都不重叠。它必须留在主扫描范围内（`TransferModuleConfiguration` 靠主扫描发现自己再判开关），所以不能并进被排除的 `filetransfer`，也不适合并进只做跨模块适配的 `bridge`。

迁入时曾保留上游包名 `com.kingshine.filetransfer`（理由：上游若继续维护可整包覆盖）。上游不再维护后已统一到 `com.zhangfuxing.profileservice.filetransfer`，`filetransfer` 这一段保留，用来区分「引擎」与「装配」。

不拆 Maven 多模块的理由：产出仍是一份 fat jar、一条启动命令；多模块只会让 IDE 与脚本变复杂，运行期隔离并不因为拆模块而自动获得（依赖仍在同一 classpath）。真正的隔离靠第 4 节的装配边界。

## 4. 模块边界与装配

| 包 | 职责 | 允许依赖 |
| --- | --- | --- |
| `gateway` | 端点 YAML 加载、路由、渲染、管理台、目录页面 | 不依赖 `filetransfer` |
| `filetransfer` | 分片上传、下载、配额、限速、审计、元数据 | 不依赖 `gateway` |
| `bridge` | 目录配置解析、票据桥接、fileId 查询、降级 | 两边都依赖 |

装配规则：

- `filetransfer` 整体用 `@ConditionalOnProperty(prefix = "modules.transfer", name = "enabled", havingValue = "true")` 包一层 `@Configuration`，里面 `@ComponentScan("com.zhangfuxing.profileservice.filetransfer")` + `@EnableJpaRepositories` + `@EntityScan`。扫描必须写精确到 `filetransfer`，不能放宽到 `com.zhangfuxing.profileservice`——那会把 gateway 的 bean 一并纳进这个开关。
- 关闭时这些类**不进入容器**：不建连接池、不建表、不注册 Filter、不占端口。
- `bridge` 用 `@ConditionalOnProperty(prefix = "modules.transfer", name = "enabled")` + `@ConditionalOnBean(StorageRegistry.class)`，避免 transfer 关闭时桥接类找不到依赖。

JPA 是最大的装配风险：主应用没有 JPA，一旦引入 `spring-boot-starter-data-jpa`，Spring Boot 会尝试自动配置 `DataSource`。处理方式：

```java
@Configuration
@ConditionalOnProperty(prefix = "modules.transfer", name = "enabled", havingValue = "true")
@EnableJpaRepositories(
        basePackages = "com.zhangfuxing.profileservice.filetransfer.repository",
        entityManagerFactoryRef = "transferEntityManagerFactory",
        transactionManagerRef = "transferTransactionManager")
@EntityScan("com.zhangfuxing.profileservice.filetransfer.entity")
public class TransferJpaConfiguration {

    @Bean
    @ConfigurationProperties("transfer.datasource")
    public DataSource transferDataSource() {
        return DataSourceBuilder.create().build();
    }

    @Bean
    public LocalContainerEntityManagerFactoryBean transferEntityManagerFactory(
            EntityManagerFactoryBuilder builder, @Qualifier("transferDataSource") DataSource ds) { ... }

    @Bean
    public PlatformTransactionManager transferTransactionManager(
            @Qualifier("transferEntityManagerFactory") EntityManagerFactory emf) { ... }
}
```

同时在主 `application.yml` 里排除 JPA 自动配置：

```yaml
spring:
  autoconfigure:
    exclude:
      - org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration
      - org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration
```

> 包名以 Boot 4 实际为准（`spring-boot-autoconfigure` 已按技术拆分），实现时以 `--debug` 输出确认。

`@Transactional` 在 transfer 代码里是默认事务管理器；显式指定 `transferTransactionManager`，或把它标 `@Primary`（不推荐，主应用未来可能加自己的事务）。

## 5. 开关设计

三层开关，默认值保证「不配即旧行为」：

| 配置 | 默认 | 作用 |
| --- | --- | --- |
| `modules.gateway.enabled` | `true` | 端点服务、管理台、目录页面 |
| `modules.transfer.enabled` | `false` | 文件传输模块整体（含 JPA、Filter、Controller） |
| `modules.transfer.directory-bridge` | `true` | 目录端点是否走 transfer；transfer 关闭时此项无效 |

行为矩阵：

| gateway | transfer | 结果 |
| --- | --- | --- |
| on | off | 现有行为，零变化（默认） |
| on | on（bridge=false） | 两套 API 并存，目录端点仍用旧实现 |
| on | on（bridge=true） | 目录端点上传/下载走 transfer |
| off | on | 只有文件传输 + actuator，端点路由不装配 |

启动示例：

```bash
# 只跑端点服务（默认）
java -jar profile-service.jar

# 两个模块都开
java -jar profile-service.jar --modules.transfer.enabled=true
```

关闭 `modules.gateway.enabled` 时，`GatewayRegistry`、`EndpointConfigLoader`、管理台 Controller、目录渲染器都不装配；`/__gateway/**` 返回 404。这个开关主要用于「文件服务单独部署」的形态，日常不关。

## 6. 配置分离

### 6.1 文件布局

```
src/main/resources/
├── application.yml            # 主：gateway.* + modules.* + import
├── transfer.yml               # transfer 专属：file.storage.* + transfer.datasource
└── gateway/endpoints/*.yml    # 端点定义（现有）
```

`application.yml`：

```yaml
spring:
  config:
    import: optional:classpath:transfer.yml
  autoconfigure:
    exclude:
      - org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration
      - org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration

modules:
  gateway:
    enabled: true
  transfer:
    enabled: false          # 打开后才会读 transfer.yml 里的 file.storage
    directory-bridge: true

gateway:
  admin-path: /__gateway
  endpoint-files:
    - file:./endpoints/service.yml
```

`transfer.yml`：

```yaml
file:
  storage:
    temp-dir: ${FILE_ROOT:./data/transfer}/tmp
    safe-roots:
      - id: docs
        name: 文档库
        path: ${FILE_ROOT:./data/transfer}/docs
      - id: share
        name: 共享盘
        path: ${FILE_ROOT:./data/transfer}/share
    huge:
      chunk-size: 67108864
      max-total-size: 1099511627776
      session-idle-hours: 72
    auth:
      enabled: true
      keys:
        - name: internal
          key: ${TRANSFER_INTERNAL_KEY:change-me}
          admin: true
    quota:
      enabled: true
    disk:
      enabled: true

transfer:
  datasource:
    url: jdbc:sqlite:${FILE_ROOT:./data/transfer}/meta.db
    driver-class-name: org.sqlite.JDBC
    hikari:
      maximum-pool-size: 4
```

分离原则：

1. **前缀不重叠**：`gateway.*` 与 `file.storage.*` / `transfer.*` 各自绑定，互不读取。
2. **数据源不共用**：`gateway.datasources` 是业务查询库（只读、按需建池）；`transfer.datasource` 是元数据库（JPA，需要读写）。两者物理隔离，避免 transfer 的 DDL 动到业务库。
3. **文件可缺省**：`optional:classpath:transfer.yml`，没有该文件也能启动（transfer 关闭时）。
4. **环境覆盖**：路径统一用 `${FILE_ROOT:...}`，密钥用 `${TRANSFER_INTERNAL_KEY:...}`，部署时不改配置文件。

若更习惯 profile：

```yaml
spring:
  profiles:
    group:
      full: gateway, transfer
```

配 `application-gateway.yml` + `application-transfer.yml`，效果等价；`import` 方式少一层 profile 心智，推荐前者。

### 6.2 与网关数据源的关系

- 网关的 `DatasourceRegistry` 自己 `new HikariDataSource(...)`，不注册成 Spring Bean；
- transfer 的 `transferDataSource` 是唯一被 Spring 管理的 `DataSource`；
- 因此 `DataSourceAutoConfiguration` 必须排除，否则 Boot 会因为「有一个 DataSource Bean」而尝试装配 JPA 的默认 EMF，和我们的显式 EMF 打架。

## 7. 目录端点接入大文件

### 7.1 配置模型

`DirectoryDefinition` 增加一段可选配置：

```yaml
- id: share-docs
  path: /share/docs/**
  methods: [GET, POST]
  response:
    type: directory
    directory:
      path: ${FILE_ROOT:./data/transfer}/docs
      upload: true
      mkdir: true
      transfer:
        root-id: docs        # 必须与 file.storage.safe-roots[].id 一致
        mode: chunked        # chunked（默认）| proxy
        chunk-size: 67108864 # 可选，默认取 transfer 配置
```

约束校验（加载端点时做，fail-fast）：

- `transfer.root-id` 必须在 `file.storage.safe-roots` 里存在；
- `directory.path` 与 `safe-roots[].path` 必须指向同一目录（`toRealPath()` 后比较），否则上传落到 A、浏览看到 B；
- `modules.transfer.enabled=false` 时配置了 `transfer` 段 → 启动报错，而不是静默降级。

### 7.2 上传流程（网关代理，已实现）

浏览器不直连 transfer，也不持有 transfer 的 API Key：

```
目录页 JS
  │ 1. POST /__gateway/directory-chunks/init?endpoint=..&dir=..&filename=..&size=..
  │    → 网关校验目录会话/公开可写、大小上限、路径不越界
  │    → 调 HugeFileStorage.init(resume=true)，返回 uploadId/chunkSize/chunkCount/uploaded
  │ 2. POST /__gateway/directory-chunks/chunk?uploadId=..&index=n   （请求体=分片字节，串行）
  │ 3. POST /__gateway/directory-chunks/complete?uploadId=..
  ▼
transfer 落盘（预分配 + 随机写 + 原子 rename），目录页刷新后拿到签名直链
```

为什么单独开 `/__gateway/directory-chunks` 而不是复用目录端点的 `POST ?action=chunk`：网关构建请求上下文时会预读请求体（给模板/SpEL 用），等到目录渲染器取输入流时已经是空的，分片必须独占请求体。

当前实现边界：

- **断点续传**：`init` 复用同路径、同大小的未完成会话并返回 `uploaded`，刷新页面重选同一个文件只补缺片；
- **同名策略**：`RENAME`，与网关原来的「自动追加序号」一致；
- **未做**：sha256 秒传（页面没算哈希）、`init-batch` 批量建目录、并发分片（现在是串行，单文件稳定，后续可按 `directory.transfer.concurrency` 放开）；
- 权限：完全由目录会话（或公开可写）决定，传输入口不接受 transfer 的 Key。

### 7.3 下载流程（已实现）

目录列表渲染时，用 `FileRecordRepository.findByRootIdAndStatusAndRelPathIn` **一次**查出当前目录所有 `relPath → fileId`：

- **有 `fileId`**：列表里的下载链接换成 `FileLinkService.issue()` 签发的直链（只对单个 fileId 有效、带时效），直接访问文件路径则 302 到该直链，支持 Range、断点、限速；
- **无 `fileId`**（历史文件、直接拷进磁盘的文件）：走网关原有 `renderFile`，行为不变。

这样存量目录不需要迁移元数据，天然兼容；只有经过 transfer 上传的新文件才享受大文件能力。

### 7.4 鉴权（已实现，比原方案更轻）

原方案打算「目录登录后用内部 Key 换 transfer 会话票据，再把 `ft_session` 回写浏览器」。实现时没有走这条路：

- 上传：网关在同一进程内直接调 `HugeFileStorage`，凭据是目录自己的会话 Cookie；transfer 的 Key 不下发；
- 下载：用签名直链（`fileId` + `expires` + `signature`），浏览器不需要任何 transfer 凭据，公开目录也能安全使用。

结论：不需要票据桥，少一套 Cookie 生命周期，也不用担心浏览器拿到 transfer 全量 API 的权限。

### 7.5 降级

| 情况 | 行为 |
| --- | --- |
| transfer 未启用 | 目录端点走旧实现；配置了 `transfer` 段则启动失败（`TransferDirectoryValidator`） |
| 模块开启但端点没配 `transfer` | 上传仍走网关整文件流式上传，下载走本地流 |
| 文件无 `fileId` | 下载回落网关本地流 |
| 磁盘水位超限 / 配额不足 | transfer 抛 507/配额错误，前端显示原始错误消息，不静默重试 |

## 8. 实施阶段

| 阶段 | 内容 | 验收 |
| --- | --- | --- |
| P0（已完成） | Boot 4 编译探测 | 90 类 `BUILD SUCCESS`，2 处改动 |
| P1（已完成，`1043990`） | 迁入代码、包结构、三开关、`transfer.yml`、JPA 显式装配 | 关闭时启动与原来完全一致；开启后 99 个测试全绿 |
| P2（已完成） | transfer 原样跑通：API、建表、上传下载冒烟 | 分片上传 + Range + 鉴权 + 前缀隔离实测通过（1GB 压测未单独做） |
| P3（已完成，`afe5119`、`54a20f4`） | 目录桥：`transfer` 配置段、校验、列表 fileId、签名直链下载、网关代理分片上传 | 112 个测试全绿；上传 23B 多分片 → 目录直链 → 302 下载内容一致 |
| P4（部分完成） | 控制台同源挂载（已完成）；配额/限速联调、监控指标、运维手册 | 1GB 压测 + 断点续传实测 |

P1 是分水岭：它只加装配、不改业务代码，风险最低。P2 之后再动目录页面。

## 9. 风险与对策

| 风险 | 影响 | 对策 |
| --- | --- | --- |
| Boot 4 运行时差异（`spring.factories`、Hibernate 7 方言、Jackson 2/3） | 启动失败或序列化异常 | P2 第一件事：空库启动 + 建表 + 一次上传下载；失败点逐个改，编译已证明面很小 |
| JPA 自动配置与网关数据源冲突 | 启动即失败 | 排除两个 AutoConfiguration + 显式 EMF/事务管理器（6.2） |
| transfer 的 `AuthFilter` 全局拦截 | 网关端点被 401 | `FilterRegistrationBean` 限定 `urlPatterns("/transfer/*")`；不要用 `@Component` 直接注册 |
| `@RestControllerAdvice` 全局生效 | 错误响应格式互相污染 | transfer 的 advice 加 `basePackages`；网关的 advice 加 `@Order` 并限定包 |
| `spring.servlet.multipart.enabled` 冲突 | 目录 multipart 上传失效 | 保持开启；transfer 的 raw PUT 不走 multipart，实测确认 `application/octet-stream` 不被解析 |
| 静态资源冲突（`/index.html`、`/assets/**`） | 管理台或控制台 404 | 控制台产物放 `classpath:/console/`，只在 `TransferWebConfiguration` 里映射 `prefix + "/*.html"`、`prefix + "/favicon.*"`、`prefix + "/assets/**"`；不要放 `static/`（否则关掉开关也能访问） |
| 包名统一后引擎被主扫描吃掉 | 关闭态启动失败（缺 `ObjectMapper`），或路由在但认证过滤器没挂 | 启动类改用 `@SpringBootConfiguration` + `@EnableAutoConfiguration` + 显式 `@ComponentScan` 并用 `REGEX` 排除 `...filetransfer.*`；`@ConfigurationPropertiesScan` 只扫 `...gateway` |
| `mvn package` 不带 clean | 关闭态页面仍能打开、jar 里有旧包 class | `target/classes` 不自动清理，历史产物会一起打包；发布一律 `mvn clean package` |
| 几百 GB 预分配与磁盘 | 磁盘打满、元数据库挂 | `disk.reject-ratio` + `quota` + 同分区 temp；不要跨盘 rename |
| 存量文件无元数据 | 无法走 transfer 下载 | 列表 fileId 为空时回落网关流（7.3） |
| Windows 长路径 / 大小写 | 路径校验误判 | 冲突校验统一 `toRealPath()`；保留 transfer 现有 `PathGuard` |

## 10. 明确不做

- 不改 transfer 的分片协议与表结构（保持可与上游同步）；
- 不做对象存储（S3/MinIO）后端，当前是本地盘；
- 不做两套元数据的双写；网关不复制 transfer 的 `FileRecord`；
- 不把 transfer 的控制台重写进 Vue 管理台（技术栈不同：ant-design-vue vs 手写 CSS）。实际做法是**同源挂载 + 入口**：控制台独立构建后打进 jar 的 `classpath:/console/`，由 `/transfer/` 提供，管理台顶部只放一个外链入口，见第 11 节。

## 11. 控制台怎么进来的

结论：控制台**不重写、不拆服务、不占新端口**，把构建产物塞进同一个 jar，复用 `/transfer` 前缀对外提供，开关还是 `file.storage.console.enabled`。

### 11.1 为什么不合成一个 SPA

| 维度 | 传输控制台 | 网关管理台 |
| --- | --- | --- |
| 组件库 | ant-design-vue（表格、上传、树、Modal 一大堆） | 无，手写 CSS |
| 状态 | 上传队列、轮询进度、SDK 封装 | 端点列表、请求记录、YAML 编辑 |
| 鉴权 | API Key / `ft_session` 票据 | `admin-token` 请求头 |
| 页面量 | 9 个视图 | 3 个视图 |

合成一个工程意味着把 antd 全量引进入管理台、把两套鉴权揉在一起，收益只是「少一个入口」，代价是两块互不相干的代码长期耦合。所以保持两个前端工程，只在**部署形态**上合并。

### 11.2 路径与产物

- 源码：`transfer-console/`（原 `file-transfer/web`，已剥离 `scripts/sdk.mjs`，SDK 走本地 `vendor/file-transfer-sdk.tgz`）；
- 产物：`npm run build` 输出到 `src/main/resources/console/`，随 jar 发布，**入 git**（与管理台 `static/gateway/spa` 同规则）；
- 对外 URL：

| URL | 内容 |
| --- | --- |
| `GET /transfer` | 302 到 `/transfer/index.html` |
| `GET /transfer/index.html` | 控制台首页 |
| `GET /transfer/assets/**` | JS/CSS，30 天强缓存 |
| `GET /transfer/api/v1/**` | 传输模块 API（仍要 Key/票据） |

前缀由 `transfer.web.prefix` 决定，改了前缀上面全部跟着变。

### 11.3 三个必须踩准的点

1. **产物不能放 `static/`**：Boot 会无条件把 `classpath:/static/` 暴露成 `/index.html`、`/assets/**`，那样 `console.enabled=false` 也照样能打开页面。放 `console/` 后只有 `TransferWebConfiguration` 显式映射的三类路径可达。
2. **资源映射要用 `/*.html` 而不是 `/transfer/index.html`**：精确 pattern 匹配后剩余路径为空，解析成目录会 404。
3. **守卫必须常驻**：`ConsoleGuardInterceptor` 不能只在 `console.enabled=true` 时注册，否则关闭开关后静态映射仍会命中；它自己判断开关，关掉就返回 `404 + 40410`。

### 11.4 前端要改的两处

- `vite.config.ts`：`base: './'`（产物按相对路径引资源），`build.outDir: '../src/main/resources/console'`，dev 代理把 `/api` 重写到 `/transfer/api`；
- `src/lib/sdk.ts`：生产环境 `baseUrl = '/transfer'`（SDK 内部自己拼 `/api/v1/...`），开发环境留空走代理。

### 11.5 管理台入口

`GET /__gateway/health` 在传输模块与控制台都开启时多返回一个 `transferConsoleUrl`（`contextPath + prefix + "/index.html"`），管理台顶栏据此渲染「文件传输 ↗」外链。关闭时不返回该字段，入口自动消失——不需要前端再判断开关。

### 11.6 验证

`TransferConsoleIntegrationTest`（5 个用例）覆盖：`/transfer` 302、首页与 `assets` 可取、API 无 Key 仍 401、health 带入口地址、`/console/index.html` 不暴露；`TransferModuleIntegrationTest.consolePageIsClosedByDefault` 覆盖关闭态 404 + `40410`。全量 118 个测试通过。
