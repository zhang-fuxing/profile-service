# 文件传输控制台（transfer-console）

传输模块的控制台页面：Vue 3 + Vite + TypeScript + Ant Design Vue。

它已经并入 `profile-service` 仓库，作为传输模块的前端工程存在：构建产物打进同一个 jar，由 `/transfer` 前缀对外提供，不单独部署、不占新端口。开关是 `file.storage.console.enabled`，关闭时页面与静态资源一律 404。

## 跑起来

```bash
cd transfer-console
npm install      # SDK 从 vendor/file-transfer-sdk.tgz 解包安装

# 开发：/api 被代理到 http://127.0.0.1:3000/transfer/api
npm run dev
# 换后端：VITE_API_TARGET=http://127.0.0.1:8081 npm run dev -- --port 5174

# 构建：类型检查 + 打包到 ../src/main/resources/console
npm run build
```

打开 `http://localhost:5173`，填 API Key 连接即可。Key 只用于换一张票据，换完前端就不再持有。

开发期之所以能直连，是因为 `vite.config.ts` 把 `/api` 重写成了 `/transfer/api`（SDK 自己拼 `/api/v1/...`，所以这里只给前缀），生产环境的 `baseUrl` 也是 `'/transfer'`。

### 与 SDK 的关系

和外部接入方一样，走压缩包安装：

```json
"@kingshine/file-transfer-sdk": "file:vendor/file-transfer-sdk.tgz"
```

`vendor/file-transfer-sdk.tgz` 随仓库入库，新 clone 直接 `npm install` 就能装上。代码里只写：

```ts
import { FileTransferClient } from '@kingshine/file-transfer-sdk';
```

注意装进 `node_modules` 的是一份解包副本，不是软链。**升级 SDK 时**要自己 `npm pack` 出新的 tgz 覆盖 `vendor/` 里的同名文件，再 `npm install` —— 原来那套 `scripts/sdk.mjs` 快照校验脚本随源码剥离已删除，工程只依赖这一个 tgz。

`@kingshine` 这个 npm scope **不在包名统一的范围里**：它是 tgz 里已经定好的包标识（`name` 字段 + lock 里的引用），改它要重新 pack、改 `package.json`/`package-lock.json` 和所有 import，收益只是名字好看。Java 包名已统一到 `com.zhangfuxing.profileservice.filetransfer`，两者互不影响。

## 打进 jar

`npm run build` 内部是 `vue-tsc --noEmit && vite build`，`outDir` 在 `vite.config.ts` 里固定为 `../src/main/resources/console`。

- 产物目录**入 git**（与管理台 `static/gateway/spa` 同规则），所以打包顺序只有一条 `mvn package`；
- `--emptyOutDir` 默认开启，上一版带 hash 的 `assets/*` 会被清掉，不会越攒越多；
- `base: './'` 让 `index.html` 用相对路径引 `assets/`，改前缀（`transfer.web.prefix`）或加 `context-path` 都不会 404；
- 产物**不能**放 `static/`：那样 Boot 会无条件暴露，关掉开关也能打开页面。放 `console/` 后只由 `TransferWebConfiguration` 显式映射 `/*.html`、`/favicon.*`、`/assets/**` 三类路径。

忘了构建不会让打包失败，但 jar 里没有页面、`/transfer/` 会 404；启动日志会打一条
`Web 控制台：已启用但找不到 console/index.html` 的 WARN 提醒。

页面与 API 天然同源（同一个端口、同一个 `/transfer` 前缀），既不需要 Vite 代理也不需要 Nginx 反代。

## 为什么开发期必须走同源

后端没有开 CORS，票据 Cookie 是 `HttpOnly + SameSite=Strict`，前端直连后端会被浏览器拦掉。
所以浏览器只访问 Vite 自己的源，`/api` 由代理转发到 `/transfer/api`（`vite.config.ts` 的 `server.proxy`，后端地址取 `VITE_API_TARGET`）。

代理要同时改写 `Host` 与 `Origin`。后端 `AuthFilter#isCrossSite` 比的是 `Origin` 的 host 和请求的 Host，
只改 Host 的话后端会看到 `Origin: http://localhost:5173` 配 `Host: 127.0.0.1:8081`，直接返回 `40303`。
这一步已经在 `vite.config.ts` 的 `configure` 里写好；生产环境同源，不需要反代。

## 目录

```
src/
├── App.vue       登录态分流：确认会话 / 登录卡 / 工作台
├── AppShell.vue  工作台骨架 + 侧栏导航 + 页签切换
├── lib/          sdk 实例、错误转义、格式化、确认框、提示、剪贴板
├── stores/       session（票据）/ browse（目录与列表）/ queue（上传队列）
├── components/   DirTree、FileTable、UploadQueue
├── views/        Files / Transfers / Recycle / Sessions / Records / Audits / Keys / Settings
├── styles/       main.css（布局与少量本地样式，组件样式由 antd 提供）
└── main.ts
```

状态用 `reactive` 单例，没引 Pinia：这份界面只有三个状态域，多一层 store 框架反而碍事。

## 功能

- 连接：API Key 换票据，刷新页面自动续用（Cookie 里还有效的话）
- 浏览：多安全目录、懒加载目录树、面包屑、当前目录过滤
- 上传：拖拽 / 选文件 / 选文件夹（保留层级）、队列、分片大小、分片并发、限速、重名策略、进度与速率、取消（保留断点）
- 文件：下载、复制 1 小时有效的签名链接、删除（进回收站）、批量删除
- 目录：新建（支持 `a/b` 多级）、删除空目录（非空由服务端拒绝）
- 回收站：恢复、彻底删除、清空
- 传输：服务端实时采样（需管理员 Key）+ 本地队列明细
- 设置：配额、磁盘水位、会话信息、退出
- 管理（仅管理员可见）：上传会话、文件记录、审计日志、密钥

## 管理页

四个管理视图（上传会话 / 文件记录 / 审计日志 / 密钥）的接口全部走 `admin*` 系列：

| 页面 | 接口 | 干什么 |
| --- | --- | --- |
| 上传会话 | `GET/DELETE /api/v1/admin/sessions`、`POST .../cleanup` | 找回关页面后留下的 `.xxx.uploading`，取消并释放预分配空间；表里只有进行中的会话，没有历史状态 || 文件记录 | `GET /api/v1/admin/records`、`POST .../{fileId}/verify` | 看库里记了什么；给老记录补算哈希，让它能当秒传源 |
| 审计日志 | `GET /api/v1/admin/audits` | 按动作 / 结果 / 主体 / 关键字 / 日期查操作痕迹 |
| 密钥 | `/api/v1/admin/keys` 全套 | 签发、停用、恢复、轮换、改会话档位、彻底删除 |

这几页在 `AppShell.vue` 的 `MENU` 里带 `adminOnly: true`，非管理员登录看不到入口——
对应接口都要求 admin，放出来只会让人点进去吃 40302。

几个实现上的取舍：

1. **上传会话的统计和列表在同一个响应里**（`SessionPageView`）。分成两个请求会出现「在途 3 个 / 表格 2 行」对不上的情况。表里只有进行中的会话，所以这一页没有状态筛选——判断一条是死是活看「空闲」多久，超过 30 分钟默认算僵尸。
2. **密钥明文走一次性卡片**，签发和轮换后才有内容。服务端存的是 SHA-256，关掉就再也拿不回来，所以卡片要用户自己点「我已保存」才消失。
3. **会话档位可以在行内直接改**（`POST /keys/{id}/session-type`），不换明文、不改有效期，调用方手里的 Key 继续能用。
4. **复制走两级降级**（`lib/clipboard.ts`）：`navigator.clipboard` 被拒就退回 `textarea + execCommand`。要点是 `focus()` 必须在 `select()` 前面，否则选区是空的、复制出来是空串。
5. **审计动作清单是前端常量**（`AuditsView.vue` 的 `ACTIONS`）。服务端没有「列出枚举」的接口，加枚举值时两边都要改。

### 传输页的两套口径

页面上是两张表，数不一样是正常的，别当成 bug：

| 口径 | 来源 | 粒度 |
| --- | --- | --- |
| 服务端表 / 在途任务 / 总速率 | `GET /api/v1/admin/transfers`，每 0.8 秒采样 | 服务端按**字节流**记账，最实时 |
| 本地队列 / 本次已传 | SDK 的 `onProgress` | 按**分片确认**记账，比服务端滞后一片 |

两个刻意的取舍：

1. **分片大小取 8MB**（服务端默认 64MB）。进度是「整片回来才算数」的，64MB 一片在 10MB/s 限速下要 6 秒，再除以并发 4 就是 25 秒——进度条会长时间停在 0 B，看着像没传。8MB 在任何档限速下都能几秒跳一次。
2. **队列里的速率是「本次平均」**，不是瞬时值。分片制下瞬时值会在 0 和两倍限速之间乱跳，平均速率才和限速下拉对得上。

服务端那一侧，`complete` / `cancel` 成功后会立刻把这次传输从在途表里摘掉（`TransferTracker#finish`），空闲条目的速率也会在 2 秒后归零，所以不会再出现「下面已完成、上面还在跑 25 MB/s」。

服务端表的「类型」列区分上传和下载。注意后端的 `kind` 是**大写枚举** `UPLOAD` / `DOWNLOAD`（`TransferTracker#begin` 里写死的），
前端 `isDownload()` 做了大小写不敏感判断，别改成 `record.kind === 'download'`，那样永远是「上传」。

### 下载为什么走签名链接

点下载后文件是浏览器自己的下载器落盘的，前端不碰字节。

早期实现是 SDK 的 `client.download()`：`response.arrayBuffer()` 把整个文件读进内存，再 `new Blob()` 存盘。
几百 MB 就开始吃内存，4.4 GB 直接撞浏览器缓冲区上限，表现就是用户看到的那一幕——传输列表多出一条任务，然后报错。

现在的做法：

1. 先 `POST /api/v1/files/{fileId}/link` 拿一条 1 小时有效的签名链接（站内路径，补成绝对地址）；
2. 用 `a.download` + `a.click()` 交给浏览器；
3. 后端 `GET /api/v1/files/{fileId}/download` 本身是 `StreamingResponseBody` + Range + `Content-Disposition: attachment`，天生就是给浏览器直连的。

签名链接不是一次性的、支持 Range，所以断点续传和速度都由浏览器接管；
`AuthFilter` 里 `DOWNLOAD_PATTERN` + `FileLinkService#verify` 负责放行这类不带 API Key 的请求。

## 界面：Ant Design Vue

组件全部走 [Ant Design Vue](https://antdv.com/)（`ant-design-vue@4`），不再自己写卡片、表格、树、弹窗、进度条。
接手的人按 antdv 的文档改就行，`src/styles/main.css` 里只剩布局和少量本地补充。

**接入方式**

- 按需引入：`unplugin-vue-components` + `AntDesignVueResolver`，模板里写 `<a-table>` 就自动 import，包体只含用到的组件。
- `importStyle: false` 是必须的。antd 4 用 CSS-in-JS，样式运行时注入，设为 true 会让解析器去找不存在的 less 文件。
- 只引 `ant-design-vue/dist/reset.css`，其余样式组件自带。
- `vite.config.ts` 里把 antd 单独切一块（`manualChunks.antd`），它只在升级时变，改业务代码不用让用户重下 800 kB。

**三个刻意的取舍**

这版 antd（4.2.6）+ Vue 3.5 有几个组合坑，踩过之后就不再用了，别改回去：

1. **布局骨架用原生 flex，不用 `a-layout` / `a-layout-content`。**
   antd 的 Layout 把子节点当稳定插槽，props 不变就整棵子树跳过补丁，
   表现为「菜单高亮和标题都变了，内容区还是上一页」。
2. **侧栏导航是自己写的按钮组，不用 `a-menu`。**
   `a-menu` 只要传了 `selectedKeys`（受控或 `default-`），换值时内部补丁会读到 `component` 已置空的旧 vnode，
   抛 `Cannot read properties of null`，补丁一中断内容区就停住。导航只有 4 项，自己写反而更好维护。
3. **内容区和目录树都按状态重建（`:key`）。**
   内容区随页签重建；目录树随「根目录 / 当前路径 / 展开集合」重建，
   因为 `a-tree` 在 `treeData` 与 `expandedKeys` 分两次更新时，会拿新 key 查旧实体而报 `Cannot read properties of undefined`。
   节点数量很小，重建没有感知。

**加一个页面**：在 `views/` 里新建组件，然后往 `AppShell.vue` 的 `TAB_VIEWS` 和 `MENU` 各加一行。

**已知噪音**：目录树展开/收起时开发者工具会刷几条 antd 内部的 watcher 告警，不影响展开、选中和列表联动。

## 把 SDK 接进工程化前端时踩到的问题

这一节是这次迁移的主要产出：UMD 版 SDK 在「有构建步骤」的环境里并不直接可用。

1. **没有具名导出**。`client.js` 是 UMD，`import { FileTransferClient } from './client.js'` 在浏览器与
   Vite/Rollup 里都报 "does not provide an export named"。Node 的 ESM 能过，是因为 Node 自己做了 CJS interop，
   换运行时就不成立。
   → 新增 `npm run build:sdk`，用 esbuild 把它转成 ESM 并补齐具名导出（`sdk/js/dist/client.mjs`）。

2. **`baseUrl` 不接受空字符串**。同源代理部署只能传 `''`，但构造函数里 `if (!baseUrl) throw` 直接拦掉，
   逼着人写死绝对地址，反而撞上跨域。
   → 改成只拒绝 `undefined / null`。

3. **类型定义与实现漂移**。`index.d.ts` 里 `tree()` 的返回写的是 `{ name, path, modified }`，
   实际是 `{ name, relPath, lastModified, fileId }`；`removeDir`、`apiKey` 字段压根没声明。
   TS 按错签名写代码能编过，运行期全是 `undefined`。
   → 一并修正，并补上 `TreeNode` 接口。

4. **浏览器包里的 `require('fs')`**。SDK 用一个 `requireNodeFs()` 兼容 Node 读文件，打包器解析 `fs` 会失败。
   → 构建时标为 external；运行时那段本来就有 `typeof require !== 'function'` 的保护，浏览器走到会抛
   「请改用 readChunk」的明确错误，不会静默失败。

5. **跨站的 `40303`**。票据只接受同源请求，代理不改写 `Origin` 就会被判跨站（见上一节）。
   这条不是 SDK 的 bug，但工程化部署一定会撞上，所以写进配置和文档。

另外：浏览器环境下 `uploadHuge` 必须用 `readChunk` 按偏移切 `File`（`file.slice` 是惰性的，不会把整个文件读进内存）；
`filePath` 只在 Node 里可用。
