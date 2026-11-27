package com.zhangfuxing.profileservice.gateway.model;

/**
 * 目录共享响应定义：把一个文件系统目录挂到 HTTP 路径上，支持浏览、预览与下载。
 *
 * <p>路由路径必须以 {@code /**} 结尾，通配符匹配到的剩余路径会被解析为目录内的相对路径。
 * 渲染器会拒绝 {@code ..} 越界与指向目录外的软链接。</p>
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
}
