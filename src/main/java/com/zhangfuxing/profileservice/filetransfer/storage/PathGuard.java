package com.zhangfuxing.profileservice.filetransfer.storage;

import com.zhangfuxing.profileservice.filetransfer.common.BizException;
import com.zhangfuxing.profileservice.filetransfer.config.FileStorageProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 路径守卫：把客户端传来的相对路径安全地解析到安全目录之下。
 *
 * <p>这里是整个服务最关键的防线，所有落盘/读取都必须经过它。防护要点：</p>
 * <ul>
 *   <li>拒绝绝对路径、盘符、UNC、协议前缀；</li>
 *   <li>拒绝 {@code ..} 与 {@code .} 路径段，拒绝 Windows 保留名与非法字符；</li>
 *   <li>normalize 后用 {@link Path#startsWith} 判断前缀——它按路径元素比较，
 *       不会被 {@code /docs} 与 {@code /docs-evil} 这种字符串前缀陷阱骗过；</li>
 *   <li>限制层级深度，避免超深目录拖垮文件系统。</li>
 * </ul>
 */
@Slf4j
@Component
public class PathGuard {

    /** Windows 保留设备名，创建后无法删除或行为异常 */
    private static final Pattern WIN_RESERVED =
            Pattern.compile("(?i)^(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])(\\..*)?$");

    private static final String ILLEGAL_CHARS = "<>:\"|?*";

    private final StorageRegistry registry;
    private final int maxDepth;

    public PathGuard(StorageRegistry registry, FileStorageProperties properties) {
        this.registry = registry;
        this.maxDepth = properties.getMaxDepth();
    }

    /**
     * 把相对路径解析为目标绝对路径，任何越界或非法输入直接抛 {@link BizException}。
     *
     * @param rootId       安全目录 id
     * @param relativePath 相对路径，允许为空（表示根目录本身），允许正斜杠或反斜杠
     */
    public Path resolve(String rootId, String relativePath) {
        StorageRegistry.RootEntry root = registry.require(rootId);
        Path base = root.realPath();
        String rel = normalizeRelative(relativePath);
        if (rel.isEmpty()) {
            return base;
        }
        Path target = base.resolve(rel).normalize();
        if (!target.startsWith(base)) {
            throw new BizException(40002, "路径越界: " + relativePath);
        }
        Path relative = base.relativize(target);
        if (relative.getNameCount() > maxDepth) {
            throw new BizException(40003, "目录层级超过限制 " + maxDepth + ": " + relativePath);
        }
        for (Path segment : relative) {
            validateSegment(segment.toString(), relativePath);
        }
        return target;
    }

    /** 目录 + 文件名的组合解析，文件名单独清洗 */
    public Path resolveChild(String rootId, String relativeDir, String fileName) {
        String cleanName = cleanFileName(fileName);
        String dir = normalizeRelative(relativeDir);
        return resolve(rootId, dir.isEmpty() ? cleanName : dir + "/" + cleanName);
    }

    /**
     * 归一化相对路径：统一分隔符、拒绝绝对路径与盘符、拒绝 {@code ..}。
     */
    public static String normalizeRelative(String raw) {
        if (!StringUtils.hasText(raw)) {
            return "";
        }
        String s = raw.replace('\\', '/').trim();
        if (s.startsWith("/") || s.startsWith("//") || s.contains(":")) {
            throw new BizException(40002, "非法的相对路径: " + raw);
        }
        List<String> parts = new ArrayList<>();
        for (String part : s.split("/")) {
            if (part.isEmpty() || ".".equals(part)) {
                continue;
            }
            if ("..".equals(part)) {
                throw new BizException(40002, "相对路径不允许包含 '..': " + raw);
            }
            parts.add(part);
        }
        return String.join("/", parts);
    }

    /**
     * 清洗文件名：只保留最后一段，去掉路径部分，拒绝非法字符与保留名。
     */
    public static String cleanFileName(String raw) {
        if (!StringUtils.hasText(raw)) {
            throw new BizException(40004, "文件名为空");
        }
        String name = raw.replace('\\', '/');
        int slash = name.lastIndexOf('/');
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        name = name.trim();
        if (name.isEmpty() || ".".equals(name) || "..".equals(name)) {
            throw new BizException(40004, "非法文件名: " + raw);
        }
        validateSegment(name, raw);
        return name;
    }

    private static void validateSegment(String segment, String origin) {
        if (segment.isEmpty() || ".".equals(segment) || "..".equals(segment)) {
            throw new BizException(40004, "非法路径段: " + origin);
        }
        if (segment.indexOf('\0') >= 0 || segment.indexOf('\r') >= 0 || segment.indexOf('\n') >= 0) {
            throw new BizException(40004, "路径含控制字符: " + origin);
        }
        for (char c : segment.toCharArray()) {
            if (ILLEGAL_CHARS.indexOf(c) >= 0 || c < 0x20) {
                throw new BizException(40004, "路径含非法字符 '" + c + "': " + origin);
            }
        }
        // Windows 会把结尾的点和空格静默吃掉，"a.txt." 与 "a.txt" 指向同一文件，
        // 可能造成意外覆盖，必须直接拒绝
        if (segment.endsWith(".") || segment.endsWith(" ")) {
            throw new BizException(40004, "文件名不能以点或空格结尾: " + origin);
        }
        if (WIN_RESERVED.matcher(segment).matches()) {
            throw new BizException(40004, "文件名使用了系统保留名: " + origin);
        }
        if (segment.length() > 200) {
            throw new BizException(40004, "文件名过长: " + origin);
        }
        if (log.isDebugEnabled()) {
            log.debug("路径段校验通过: {}", segment);
        }
    }

    /** 取小写扩展名，不含点；无扩展名返回空串 */
    public static String extOf(String fileName) {
        int dot = fileName.lastIndexOf('.');
        if (dot < 0 || dot == fileName.length() - 1) {
            return "";
        }
        return fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
    }
}
