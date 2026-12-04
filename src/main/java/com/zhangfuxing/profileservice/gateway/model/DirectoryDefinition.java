package com.zhangfuxing.profileservice.gateway.model;

/**
 * 目录共享响应定义：把一个文件系统目录挂到 HTTP 路径上，支持浏览、预览与下载。
 *
 * <p>路由路径必须以 {@code /**} 结尾，通配符匹配到的剩余路径会被解析为目录内的相对路径。
 * 渲染器会拒绝 {@code ..} 越界与指向目录外的软链接。</p>
 *
 * <p>可选能力：{@code upload}/{@code mkdir} 打开写操作（需要路由 methods 包含 POST）；
 * {@code auth} 配置用户名密码后，浏览、下载与写操作都需要先登录，密码由浏览器用 RSA 加密提交。</p>
 */
public class DirectoryDefinition {

    /**
     * 共享目录根路径，仅支持文件系统路径（不支持 {@code classpath:}）：
     * <ul>
     *     <li>{@code ./share}、{@code ../data/share} —— 相对工作目录</li>
     *     <li>{@code D:/share}、{@code /data/share} —— 绝对路径</li>
     *     <li>{@code file:./share} —— 兼容 Spring 资源前缀，等价于去掉前缀后的路径</li>
     * </ul>
     * 支持占位符，例如 {@code ${query.base}/reports}。
     */
    private String path;

    /** 是否允许浏览目录（返回 HTML 列表）；false 时目录请求返回 403。 */
    private boolean listing = true;

    /** 直接访问文件时是否默认作为附件下载；false 时默认 inline 预览。 */
    private boolean download = true;

    /** 目录列表是否显示以 . 开头或带隐藏属性的文件。 */
    private boolean showHidden;

    /** 单次目录列表最多返回的条目数，超出时截断并在页面上提示。 */
    private int maxEntries = 2000;

    /** 目录首页文件名；目录内存在该文件时直接展示，不再输出列表。留空表示关闭。 */
    private String indexFile = "index.html";

    /** 是否允许把当前目录打包成 ZIP 下载（?download=zip）。 */
    private boolean zip = true;

    /** 单文件下载上限（字节），0 表示不限。 */
    private long maxFileBytes;

    /** ZIP 打包的总大小上限（字节），0 表示不限；超过时返回 413。 */
    private long maxZipBytes;

    /**
     * 是否允许向当前目录上传文件（POST + multipart/form-data）。
     * 打开后端点路由的 methods 必须包含 POST。
     */
    private boolean upload;

    /** 是否允许在当前目录新建子目录（POST 表单 action=mkdir）；同样要求路由包含 POST。 */
    private boolean mkdir;

    /** 单文件上传上限（字节），0 表示不限（仍受 gateway.max-body-bytes 约束）。 */
    private long maxUploadBytes;

    /** 上传同名文件时是否允许覆盖；默认 false，返回 409。 */
    private boolean overwrite;

    /** 目录访问凭据；未配置时目录公开可访问。 */
    private DirectoryAuthDefinition auth;

    /**
     * 可选：把该目录接到文件传输模块，复用它的分片上传与断点下载。
     *
     * <p>不配置时目录行为与融合前完全一致（本地流式读写）。配置后：
     * 列表里能查到 fileId 的文件，下载改为 transfer 的签名直链；
     * 上传与分片协议由 bridge 包处理。</p>
     */
    private TransferOptions transfer;

    public String getPath() {
        return path;
    }

    public void setPath(String path) {
        this.path = path;
    }

    public boolean isListing() {
        return listing;
    }

    public void setListing(boolean listing) {
        this.listing = listing;
    }

    public boolean isDownload() {
        return download;
    }

    public void setDownload(boolean download) {
        this.download = download;
    }

    public boolean isShowHidden() {
        return showHidden;
    }

    public void setShowHidden(boolean showHidden) {
        this.showHidden = showHidden;
    }

    public int getMaxEntries() {
        return maxEntries;
    }

    public void setMaxEntries(int maxEntries) {
        this.maxEntries = maxEntries;
    }

    public String getIndexFile() {
        return indexFile;
    }

    public void setIndexFile(String indexFile) {
        this.indexFile = indexFile;
    }

    public boolean isZip() {
        return zip;
    }

    public void setZip(boolean zip) {
        this.zip = zip;
    }

    public long getMaxFileBytes() {
        return maxFileBytes;
    }

    public void setMaxFileBytes(long maxFileBytes) {
        this.maxFileBytes = maxFileBytes;
    }

    public long getMaxZipBytes() {
        return maxZipBytes;
    }

    public void setMaxZipBytes(long maxZipBytes) {
        this.maxZipBytes = maxZipBytes;
    }

    public boolean isUpload() {
        return upload;
    }

    public void setUpload(boolean upload) {
        this.upload = upload;
    }

    public boolean isMkdir() {
        return mkdir;
    }

    public void setMkdir(boolean mkdir) {
        this.mkdir = mkdir;
    }

    public long getMaxUploadBytes() {
        return maxUploadBytes;
    }

    public void setMaxUploadBytes(long maxUploadBytes) {
        this.maxUploadBytes = maxUploadBytes;
    }

    public boolean isOverwrite() {
        return overwrite;
    }

    public void setOverwrite(boolean overwrite) {
        this.overwrite = overwrite;
    }

    public DirectoryAuthDefinition getAuth() {
        return auth;
    }

    public void setAuth(DirectoryAuthDefinition auth) {
        this.auth = auth;
    }

    /** 是否启用了目录级认证。 */
    public boolean isAuthConfigured() {
        return auth != null && auth.isConfigured();
    }

    /** 是否允许任何写操作（上传或新建目录）。 */
    public boolean isWritable() {
        return upload || mkdir;
    }

    public TransferOptions getTransfer() {
        return transfer;
    }

    public void setTransfer(TransferOptions transfer) {
        this.transfer = transfer;
    }

    /** 是否配置了传输模块桥接（rootId 非空才生效）。 */
    public boolean isTransferConfigured() {
        return transfer != null && transfer.getRootId() != null && !transfer.getRootId().isBlank();
    }

    /**
     * 目录与传输模块的对接参数。
     *
     * <p>{@code root-id} 必须与 {@code file.storage.safe-roots[].id} 一致；
     * 两个 path 指向同一目录时，浏览与落盘才不会分叉。</p>
     */
    public static class TransferOptions {

        /** 传输模块的安全目录 id，例如 docs */
        private String rootId;

        /** 上传模式：{@code chunked}（分片，默认）或 {@code proxy}（网关代理单片直传） */
        private String mode = "chunked";

        /** 分片大小，0 表示用 transfer 的默认值（64MB） */
        private long chunkSize;

        public String getRootId() {
            return rootId;
        }

        public void setRootId(String rootId) {
            this.rootId = rootId;
        }

        public String getMode() {
            return mode;
        }

        public void setMode(String mode) {
            this.mode = mode;
        }

        public long getChunkSize() {
            return chunkSize;
        }

        public void setChunkSize(long chunkSize) {
            this.chunkSize = chunkSize;
        }

        /**
         * 实际分片大小：配置为 0 时用 8MB。
         *
         * <p>transfer 自己的默认是 64MB，但那是给 API 客户端的；浏览器分片还要经过网关进程，
         * 8MB 在「单个请求内存占用」和「重传代价」之间更平衡。</p>
         */
        public int effectiveChunkSize() {
            if (chunkSize <= 0) {
                return 8 * 1024 * 1024;
            }
            return chunkSize > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) chunkSize;
        }
    }
}
