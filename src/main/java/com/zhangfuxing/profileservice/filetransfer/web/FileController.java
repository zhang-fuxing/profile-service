package com.zhangfuxing.profileservice.filetransfer.web;

import com.zhangfuxing.profileservice.filetransfer.common.ApiResult;
import com.zhangfuxing.profileservice.filetransfer.common.BizException;
import com.zhangfuxing.profileservice.filetransfer.dto.BatchDeleteRequest;
import com.zhangfuxing.profileservice.filetransfer.dto.BatchDeleteResult;
import com.zhangfuxing.profileservice.filetransfer.dto.PurgeAllResult;
import com.zhangfuxing.profileservice.filetransfer.dto.RecordView;
import com.zhangfuxing.profileservice.filetransfer.entity.FileRecord;
import com.zhangfuxing.profileservice.filetransfer.repository.FileRecordRepository;
import com.zhangfuxing.profileservice.filetransfer.storage.FileLinkService;
import com.zhangfuxing.profileservice.filetransfer.storage.PathGuard;
import com.zhangfuxing.profileservice.filetransfer.storage.RecycleService;
import com.zhangfuxing.profileservice.filetransfer.storage.TransferLimiter;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 元数据查询、下载、删除与签名链接。下载只认 fileId，真实路径永远不出现在 URL 里。
 */
@Slf4j
@RestController
@RequestMapping("/api/v1/files")
public class FileController {

    private final FileRecordRepository repository;
    private final PathGuard pathGuard;
    private final RecycleService recycleService;
    private final FileLinkService linkService;
    private final TransferLimiter limiter;

    public FileController(FileRecordRepository repository, PathGuard pathGuard,
                          RecycleService recycleService, FileLinkService linkService,
                          TransferLimiter limiter) {
        this.repository = repository;
        this.pathGuard = pathGuard;
        this.recycleService = recycleService;
        this.linkService = linkService;
        this.limiter = limiter;
    }

    @GetMapping("/{fileId}")
    public ApiResult<FileRecord> detail(@PathVariable String fileId) {
        return ApiResult.ok(require(fileId));
    }

    /**
     * 下载。支持 HTTP Range，浏览器/下载器断点续传与多线程下载都靠它。
     *
     * <p>用 {@link StreamingResponseBody} 而不是 {@code Resource}：{@code Resource} 走的是
     * 框架的 Range 处理，行为受配置影响；这里自己解析、自己定位，几百 GB 的文件也只占一个缓冲区。</p>
     */
    @GetMapping("/{fileId}/download")
    public ResponseEntity<StreamingResponseBody> download(
            @PathVariable String fileId,
            @RequestHeader(value = HttpHeaders.RANGE, required = false) String rangeHeader,
            HttpServletRequest request) {
        FileRecord record = require(fileId);
        Path path = pathGuard.resolve(record.getRootId(), record.getRelPath());
        if (!Files.isRegularFile(path)) {
            throw new BizException(40401, "文件已不存在: " + record.getRelPath());
        }
        long size = record.getFileSize();

        long start = 0;
        long end = size - 1;
        boolean partial = false;
        if (rangeHeader != null && !rangeHeader.isBlank()) {
            long[] range = parseRange(rangeHeader, size);
            if (range == null) {
                return ResponseEntity.status(HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE)
                        .header(HttpHeaders.CONTENT_RANGE, "bytes */" + size)
                        .build();
            }
            start = range[0];
            end = range[1];
            partial = true;
        }
        long length = end - start + 1;
        long from = start;

        // 限速与计量：必须在请求线程登记，在流线程里关闭——StreamingResponseBody 跑在异步线程，
        // ThreadLocal 里的调用方身份已经没了，所以身份信息在登记那一刻就固化进会话里
        TransferLimiter.Session session = limiter.openDownload(request, record.getOriginalName());
        StreamingResponseBody body = out -> {
            try (session; OutputStream shaped = session.wrap(out)) {
                writeRange(path, from, length, shaped);
            }
        };

        ResponseEntity.BodyBuilder builder = ResponseEntity.status(partial ? HttpStatus.PARTIAL_CONTENT : HttpStatus.OK)
                .contentType(mediaTypeOf(record))
                .contentLength(length)
                .header(HttpHeaders.ACCEPT_RANGES, "bytes")
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename(record.getOriginalName(), StandardCharsets.UTF_8)
                        .build().toString());
        if (partial) {
            builder.header(HttpHeaders.CONTENT_RANGE, "bytes " + start + "-" + end + "/" + size);
        }
        return builder.body(body);
    }

    /**
     * 批量逻辑删除：多选 / 全选之后一次送进回收站，文件本身不动，全部可恢复。
     *
     * <p>用 POST 不用 DELETE：一批 1000 个 32 位 id 拼进 URL 会撞上各种长度限制，
     * 中间代理丢掉 DELETE 的请求体也不是没发生过，POST + JSON 体最稳。</p>
     */
    @PostMapping("/delete-batch")
    public ApiResult<BatchDeleteResult> deleteBatch(@RequestBody BatchDeleteRequest request) {
        return ApiResult.ok(recycleService.moveToRecycleBatch(request.fileIds()));
    }

    /**
     * 逻辑删除，文件进回收站，保留期内可恢复。
     */
    @DeleteMapping("/{fileId}")
    public ApiResult<FileRecord> delete(@PathVariable String fileId) {
        return ApiResult.ok(recycleService.moveToRecycle(fileId));
    }

    /**
     * 从回收站恢复。
     */
    @PostMapping("/{fileId}/restore")
    public ApiResult<FileRecord> restore(@PathVariable String fileId) {
        return ApiResult.ok(recycleService.restore(fileId));
    }

    /**
     * 直接删除：立即物理清除磁盘文件与记录，不经过回收站，不可恢复。
     *
     * <p>这就是「有时不需要回收站」时要用的接口。它不要求文件先被逻辑删除——
     * 在用的（{@code status=0}）和已在回收站的（{@code status=1}）都能一步删掉，
     * 因为 {@code RecycleService#purge} 用的是「两态都认」的查找。</p>
     *
     * <p>删除前的状态通过 {@code audit.note} 交给审计：清空回收站与「直接删在用文件」
     * 破坏力相同，但事后看日志应该能分清操作者当时走没走回收站那一步。</p>
     */
    @DeleteMapping("/{fileId}/purge")
    public ApiResult<Void> purge(@PathVariable String fileId, HttpServletRequest request) {
        RecycleService.PurgeOutcome outcome = recycleService.purge(fileId);
        request.setAttribute(AuditInterceptor.NOTE_ATTR,
                outcome.fromRecycle() ? "从回收站清除" : "直接删除，跳过回收站");
        return ApiResult.ok(null);
    }

    /**
     * 回收站列表。
     *
     * <p>返回 {@link RecordView} 而不是实体：实体里的 {@code LocalDateTime} 会被序列化成
     * {@code 2026-12-01T17:01:05.684103} 这种带 T 和微秒的串，前端还得自己格式化，
     * 而记录页用的是已经格式化好的视图——同一个页面里两种时间格式就是在制造困惑。</p>
     */
    @GetMapping("/recycle")
    public ApiResult<List<RecordView>> recycleBin() {
        return ApiResult.ok(recycleService.listRecycleBin().stream().map(RecordView::of).toList());
    }

    /**
     * 清空回收站：把里面所有文件连记录一起物理删除，不可恢复。
     *
     * <p>只动 {@code status=1} 的记录，在用的文件不受影响。返回清除与失败条数——
     * 文件被占用而删不掉的会留在回收站里，客户端可以稍后重试。</p>
     */
    @DeleteMapping("/recycle")
    public ApiResult<PurgeAllResult> clearRecycleBin() {
        return ApiResult.ok(recycleService.purgeAll());
    }

    /**
     * 签发有时效的下载链接。
     *
     * <p>链接里带 expires 与 HMAC 签名，任何人拿到都能下载，但过期或被改动即失效。
     * 适合丢给没有 API Key 的同事或临时嵌到页面上。</p>
     */
    @PostMapping("/{fileId}/link")
    public ApiResult<Map<String, Object>> link(@PathVariable String fileId,
                                              @RequestParam(required = false) Long expireSeconds,
                                              HttpServletRequest request) {
        FileRecord record = require(fileId);
        String url = linkService.issue(record.getFileId(), expireSeconds, request.getContextPath());
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("fileId", record.getFileId());
        data.put("fileName", record.getOriginalName());
        data.put("fileSize", record.getFileSize());
        data.put("url", url);
        data.put("expiresAt", linkService.expiresAt(expireSeconds));
        return ApiResult.ok(data);
    }

    /**
     * 解析 Range 头，只取第一个区间（多区间场景下载器会自己拆成多个请求）。
     *
     * @return {start, end}，语法非法或越界返回 null，调用方返回 416
     */
    private long[] parseRange(String header, long size) {
        String value = header.trim();
        if (!value.startsWith("bytes=") || size <= 0) {
            return null;
        }
        String spec = value.substring("bytes=".length()).split(",")[0].trim();
        int dash = spec.indexOf('-');
        if (dash < 0) {
            return null;
        }
        String startText = spec.substring(0, dash).trim();
        String endText = spec.substring(dash + 1).trim();
        try {
            long start;
            long end;
            if (startText.isEmpty()) {
                // bytes=-N 表示最后 N 个字节
                if (endText.isEmpty()) {
                    return null;
                }
                long suffix = Long.parseLong(endText);
                if (suffix <= 0) {
                    return null;
                }
                start = Math.max(0, size - suffix);
                end = size - 1;
            } else {
                start = Long.parseLong(startText);
                end = endText.isEmpty() ? size - 1 : Long.parseLong(endText);
            }
            if (start < 0 || start >= size || end < start) {
                return null;
            }
            return new long[]{start, Math.min(end, size - 1)};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * 定位写入响应流。用 FileChannel.transferTo 由内核直接搬数据，避免中间再拷一次缓冲区。
     */
    private void writeRange(Path path, long start, long length, OutputStream out) throws IOException {
        try (FileChannel channel = FileChannel.open(path, StandardOpenOption.READ)) {
            long position = start;
            long remaining = length;
            var target = Channels.newChannel(out);
            while (remaining > 0) {
                long transferred = channel.transferTo(position, remaining, target);
                if (transferred <= 0) {
                    break;
                }
                position += transferred;
                remaining -= transferred;
            }
            out.flush();
        } catch (IOException e) {
            // 客户端主动断开（暂停下载、关页面）是常态，不当错误
            log.debug("下载中断 file={} start={} length={} : {}", path.getFileName(), start, length, e.getMessage());
        }
    }

    private MediaType mediaTypeOf(FileRecord record) {
        String mime = record.getMimeType();
        if (mime == null || mime.isBlank()) {
            return MediaType.APPLICATION_OCTET_STREAM;
        }
        try {
            return MediaType.parseMediaType(mime);
        } catch (Exception e) {
            return MediaType.APPLICATION_OCTET_STREAM;
        }
    }

    private FileRecord require(String fileId) {
        return repository.findByFileIdAndStatus(fileId, 0)
                .orElseThrow(() -> new BizException(40400, "文件不存在: " + fileId));
    }
}

