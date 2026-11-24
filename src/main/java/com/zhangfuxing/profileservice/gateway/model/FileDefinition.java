package com.zhangfuxing.profileservice.gateway.model;

/**
 * 文件流响应定义。
 */
public class FileDefinition {

    /**
     * 文件位置，支持：
     * <ul>
     *     <li>{@code classpath:sample/export.csv} —— 打成 jar 后仍可读取</li>
     *     <li>{@code file:/data/export.csv} —— 绝对路径</li>
     *     <li>{@code D:/data/export.csv}、{@code ./data/export.csv} —— 相对/绝对文件系统路径</li>
     * </ul>
     * 支持占位符，例如 {@code file:${query.date}/report.csv}。
     */
    private String path;

    /** 下载文件名，支持占位符；缺省取文件本身的名字。 */
    private String filename;

    /** true 表示 Content-Disposition: attachment，false 为 inline。 */
    private boolean attachment = true;

    /** 覆盖响应 Content-Type，缺省按扩展名推断。 */
    private String contentType;

    /** 是否把文件内容当作文本模板做占位符渲染（适合 CSV/TXT/XML/HTML 导出）。 */
    private boolean renderTemplate;

    /** 模板读写编码，默认 UTF-8；仅在 render-template=true 时生效。 */
    private String encoding = "UTF-8";

    public String getPath() {
        return path;
    }

    public void setPath(String path) {
        this.path = path;
    }

    public String getFilename() {
        return filename;
    }

    public void setFilename(String filename) {
        this.filename = filename;
    }

    public boolean isAttachment() {
        return attachment;
    }

    public void setAttachment(boolean attachment) {
        this.attachment = attachment;
    }

    public String getContentType() {
        return contentType;
    }

    public void setContentType(String contentType) {
        this.contentType = contentType;
    }

    public boolean isRenderTemplate() {
        return renderTemplate;
    }

    public void setRenderTemplate(boolean renderTemplate) {
        this.renderTemplate = renderTemplate;
    }

    public String getEncoding() {
        return encoding;
    }

    public void setEncoding(String encoding) {
        this.encoding = encoding;
    }
}
