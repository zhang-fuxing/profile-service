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
| 控制台页面 | Vue 管理台 | 独立 web 控制台 | 先关掉，只暴露 API |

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
├── filetransfer/       ← 从 D:\workspace\kingshine\file-transfer 迁入（保留 com.kingshine.filetransfer 包名亦可）
├── bridge/             目录端点 ↔ transfer 的桥接（新增）
└── ProfileServiceApplication
```

迁入时保留原包名 `com.kingshine.filetransfer`，作为「内嵌模块」看待：

- 上游（file-transfer 仓库）后续更新可以直接整包覆盖，冲突面小；
- 与 `com.zhangfuxing.profileservice.gateway` 的命名空间天然分离，一眼看得出哪部分是外来的；
- 将来若要拆成独立 jar / 独立进程，只需移动目录 + 改 `@ComponentScan`，不用改包名。

不拆 Maven 多模块的理由：产出仍是一份 fat jar、一条启动命令；多模块只会让 IDE 与脚本变复杂，运行期隔离并不因为拆模块而自动获得（依赖仍在同一 classpath）。真正的隔离靠第 4 节的装配边界。

## 4. 模块边界与装配

| 包 | 职责 | 允许依赖 |
| --- | --- | --- |
| `gateway` | 端点 YAML 加载、路由、渲染、管理台、目录页面 | 不依赖 `filetransfer` |
| `filetransfer` | 分片上传、下载、配额、限速、审计、元数据 | 不依赖 `gateway` |
| `bridge` | 目录配置解析、票据桥接、fileId 查询、降级 | 两边都依赖 |

装配规则：

- `filetransfer` 整体用 `@ConditionalOnProperty(prefix = "modules.transfer", name = "enabled", havingValue = "true")` 包一层 `@Configuration`，里面 `@ComponentScan("com.kingshine.filetransfer")` + `@EnableJpaRepositories` + `@EntityScan`。
- 关闭时这些类**不进入容器**：不建连接池、不建表、不注册 Filter、不占端口。
- `bridge` 用 `@ConditionalOnProperty(prefix = "modules.transfer", name = "enabled")` + `@ConditionalOnBean(StorageRegistry.class)`，避免 transfer 关闭时桥接类找不到依赖。

JPA 是最大的装配风险：主应用没有 JPA，一旦引入 `spring-boot-starter-data-jpa`，Spring Boot 会尝试自动配置 `DataSource`。处理方式：

```java
@Configuration
@ConditionalOnProperty(prefix = "modules.transfer", name = "enabled", havingValue = "true")
@EnableJpaRepositories(
        basePackages = "com.kingshine.filetransfer.repository",
        entityManagerFactoryRef = "transferEntityManagerFactory",
        transactionManagerRef = "transferTransactionManager")
@EntityScan("com.kingshine.filetransfer.entity")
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

### 7.2 上传流程（浏览器直连）

```
目录页 JS
  │ 1. POST /transfer/api/v1/upload/init
  │    rootId=docs&relPath=a/b.bin&totalSize=...&sha256=...
  │    → 命中秒传：直接完成
  │    → 未命中：返回 uploadId + chunkSize
  │ 2. PUT /transfer/api/v1/upload/{uploadId}/chunk/{n}   （2~4 并发）
  │ 3. POST /transfer/api/v1/upload/{uploadId}/complete
  ▼
transfer 落盘（预分配 + 随机写 + 原子 rename）
```

- 字节不经过 gateway，网关只负责页面与登录态；
- 断点续传：刷新页面后 `POST /upload/status-batch` 查已传分片，继续传；
- 目录上传：`POST /upload/init-batch` 一次建好整棵目录的会话，再逐个分片；
- 秒传前提：`file.storage.huge.require-verified-instant-source=true`（默认），只认同服务端算过哈希的记录。

### 7.3 下载流程

目录列表渲染时，每个条目按 `relPath` 查一次 transfer 的 `GET /api/v1/storage/roots/{rootId}/tree?path=...`，拿到 `fileId`：

- **有 `fileId`**：链接指向 `/transfer/api/v1/files/{fileId}/download`，支持 Range、断点、限速；
- **无 `fileId`**（历史文件、直接拷进磁盘的文件）：走网关原有 `renderFile`，行为不变。

这样存量目录不需要迁移元数据，天然兼容；只有经过 transfer 上传的新文件才享受大文件能力。

### 7.4 鉴权桥接

transfer 有自己的 API Key / 会话票据，目录页有自己的 RSA 登录，不能让用户登录两次：

1. 目录登录成功后，网关服务端用内部 Key 调 `POST /transfer/api/v1/auth/session`，拿到 `ft_session` 票据；
2. 网关把该 Cookie 回写给浏览器，`Path=/transfer`、`HttpOnly`、`SameSite=Lax`；
3. 浏览器后续的分片上传/下载自动携带，transfer 侧按票据鉴权；
4. 目录登出时同时清 `ft_session`。

网关侧只持有一把内部 Key（`file.storage.auth.keys` 里 `name: internal`），不落浏览器。

### 7.5 降级

| 情况 | 行为 |
| --- | --- |
| transfer 未启用 | 目录端点走旧实现，配置了 `transfer` 段则启动失败 |
| transfer 运行中不可用 | 上传接口 502 + 明确错误码；下载回落到网关本地流 |
| 文件无 `fileId` | 下载回落网关本地流 |
| 磁盘水位超限 | transfer 返回 507，目录页提示，不做静默重试 |

## 8. 实施阶段

| 阶段 | 内容 | 验收 |
| --- | --- | --- |
| P0（已完成） | Boot 4 编译探测 | 90 类 `BUILD SUCCESS`，2 处改动 |
| P1 | 迁入代码、包结构、三开关、`transfer.yml`、JPA 显式装配 | `--modules.transfer.enabled=false` 启动与现在完全一致；`=true` 能起 |
| P2 | transfer 原样跑通：API、元数据库建表、上传下载冒烟 | 1GB 分片上传 + Range 下载 + 重启续传 |
| P3 | 目录桥：`transfer` 配置段、校验、列表 fileId、上传组件改分片、票据桥 | 目录页传 10GB 文件，刷新后续传，下载断点 |
| P4 | 控制台（可选）、配额/限速联调、监控指标、文档 | 压测 + 运维手册 |

P1 是分水岭：它只加装配、不改业务代码，风险最低。P2 之后再动目录页面。

## 9. 风险与对策

| 风险 | 影响 | 对策 |
| --- | --- | --- |
| Boot 4 运行时差异（`spring.factories`、Hibernate 7 方言、Jackson 2/3） | 启动失败或序列化异常 | P2 第一件事：空库启动 + 建表 + 一次上传下载；失败点逐个改，编译已证明面很小 |
| JPA 自动配置与网关数据源冲突 | 启动即失败 | 排除两个 AutoConfiguration + 显式 EMF/事务管理器（6.2） |
| transfer 的 `AuthFilter` 全局拦截 | 网关端点被 401 | `FilterRegistrationBean` 限定 `urlPatterns("/transfer/*")`；不要用 `@Component` 直接注册 |
| `@RestControllerAdvice` 全局生效 | 错误响应格式互相污染 | transfer 的 advice 加 `basePackages`；网关的 advice 加 `@Order` 并限定包 |
| `spring.servlet.multipart.enabled` 冲突 | 目录 multipart 上传失效 | 保持开启；transfer 的 raw PUT 不走 multipart，实测确认 `application/octet-stream` 不被解析 |
| 静态资源冲突（`/index.html`、`/assets/**`） | 管理台或控制台 404 | P2 关闭 transfer 控制台（`console.enabled=false`）；P4 若要合并，统一挂 `/transfer/**` |
| 几百 GB 预分配与磁盘 | 磁盘打满、元数据库挂 | `disk.reject-ratio` + `quota` + 同分区 temp；不要跨盘 rename |
| 存量文件无元数据 | 无法走 transfer 下载 | 列表 fileId 为空时回落网关流（7.3） |
| Windows 长路径 / 大小写 | 路径校验误判 | 冲突校验统一 `toRealPath()`；保留 transfer 现有 `PathGuard` |

## 10. 明确不做

- 不改 transfer 的分片协议与表结构（保持可与上游同步）；
- 不做对象存储（S3/MinIO）后端，当前是本地盘；
- 不做两套元数据的双写；网关不复制 transfer 的 `FileRecord`；
- 不把 transfer 的控制台在 P1~P3 合并进 Vue 管理台。
