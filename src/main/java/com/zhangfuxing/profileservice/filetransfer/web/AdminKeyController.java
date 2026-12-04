package com.zhangfuxing.profileservice.filetransfer.web;

import com.zhangfuxing.profileservice.filetransfer.common.ApiResult;
import com.zhangfuxing.profileservice.filetransfer.common.BizException;
import com.zhangfuxing.profileservice.filetransfer.config.FileStorageProperties;
import com.zhangfuxing.profileservice.filetransfer.config.SessionPolicy;
import com.zhangfuxing.profileservice.filetransfer.dto.ApiKeyCreateRequest;
import com.zhangfuxing.profileservice.filetransfer.dto.ApiKeyCreatedView;
import com.zhangfuxing.profileservice.filetransfer.dto.ApiKeyView;
import com.zhangfuxing.profileservice.filetransfer.dto.PageView;
import com.zhangfuxing.profileservice.filetransfer.dto.SessionTypeRequest;
import com.zhangfuxing.profileservice.filetransfer.storage.ApiKeyService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 动态密钥管理。
 *
 * <p>只有管理员主体能操作。签发结果里的明文只回这一次，之后只能看到前缀——
 * 服务端存的是 SHA-256，谁也拿不回原文。</p>
 *
 * @author kingshine
 */
@RestController
@RequestMapping("/api/v1/admin/keys")
public class AdminKeyController {

    private final ApiKeyService apiKeyService;

    private final FileStorageProperties properties;

    private final SessionPolicy sessionPolicy;

    public AdminKeyController(ApiKeyService apiKeyService, FileStorageProperties properties,
                              SessionPolicy sessionPolicy) {
        this.apiKeyService = apiKeyService;
        this.properties = properties;
        this.sessionPolicy = sessionPolicy;
    }

    /**
     * 签发一把新 Key。
     *
     * @param request 请求体；{@code admin} 默认 false，{@code expiresInDays} 不传表示长期
     * @param http    用于取操作人
     * @return 含明文的一次性视图
     */
    @PostMapping
    public ApiResult<ApiKeyCreatedView> create(@RequestBody(required = false) ApiKeyCreateRequest request,
                                               HttpServletRequest http) {
        requireAdmin(http);
        return ApiResult.ok(apiKeyService.create(request, AuthContext.of(http).name()));
    }

    /**
     * 列出全部 Key：配置文件来的只读展示，库里的分页。
     *
     * @param keyword 名称或前缀模糊匹配
     * @param status  0 正常 / 1 已停用 / 2 已删除，不传表示正常与停用
     * @param page    页码，从 0 开始
     * @param size    每页条数，1–100
     * @param http    请求
     * @return 配置项 + 分页结果 + 能力开关
     */
    @GetMapping
    public ApiResult<Map<String, Object>> list(
            @RequestParam(value = "keyword", required = false) String keyword,
            @RequestParam(value = "status", required = false) Integer status,
            @RequestParam(value = "page", defaultValue = "0") int page,
            @RequestParam(value = "size", defaultValue = "20") int size,
            HttpServletRequest http) {
        requireAdmin(http);
        FileStorageProperties.Auth.DynamicKey cfg = properties.getAuth().getDynamicKey();
        PageView<ApiKeyView> view = apiKeyService.list(keyword, status, page, size);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("configKeys", apiKeyService.configKeys());
        data.put("page", view);
        data.put("dynamicEnabled", cfg.isEnabled());
        data.put("allowAdminGrant", cfg.isAllowAdminGrant());
        data.put("maxExpiresDays", cfg.getMaxExpiresDays());
        data.put("maxTotal", cfg.getMaxTotal());
        data.put("activeCount", apiKeyService.activeCount());
        // 两档的实际分钟数，前端下拉直接显示，免得页面里再写死一份 30 / 480
        data.put("sessionTtlMinutes", Map.of(
                "SHORT", sessionPolicy.shortMinutes(),
                "LONG", sessionPolicy.longMinutes()));
        data.put("longSessionEnabled", sessionPolicy.longEnabled());
        return ApiResult.ok(data);
    }

    /**
     * 停用（沿用 DELETE 语义，代码里叫 revoke）。立即生效：认证每次都查库，
     * 它换出去的会话票据也会因为主体失效而一起作废。停用可恢复，永久作废走 {@link #purge}。
     *
     * @param keyId 对外 id
     * @param http  请求
     * @return 停用后的视图
     */
    @DeleteMapping("/{keyId}")
    public ApiResult<ApiKeyView> revoke(@PathVariable("keyId") String keyId, HttpServletRequest http) {
        requireAdmin(http);
        return ApiResult.ok(apiKeyService.revoke(keyId, AuthContext.of(http).name()));
    }

    /**
     * 轮换：同主体换一把新明文，旧明文立刻失效。
     *
     * @param keyId   对外 id
     * @param request 可选，只用到 expiresInDays 与 sessionType；不传表示各自沿用原值
     * @param http    请求
     * @return 含明文的一次性视图
     */
    @PostMapping("/{keyId}/rotate")
    public ApiResult<ApiKeyCreatedView> rotate(@PathVariable("keyId") String keyId,
                                               @RequestBody(required = false) ApiKeyCreateRequest request,
                                               HttpServletRequest http) {
        requireAdmin(http);
        Integer expiresInDays = request == null ? null : request.expiresInDays();
        String sessionType = request == null ? null : request.sessionType();
        return ApiResult.ok(apiKeyService.rotate(keyId, expiresInDays, sessionType, AuthContext.of(http).name()));
    }

    /**
     * 只改会话档位：不换明文、不改有效期，调用方手里的 Key 继续能用。
     *
     * <p>改完立即生效——已签出的旧票据会在下一次请求时按新档位重签。</p>
     *
     * @param keyId   对外 id
     * @param request 新档位
     * @param http    请求
     * @return 改完的视图
     */
    @PostMapping("/{keyId}/session-type")
    public ApiResult<ApiKeyView> changeSessionType(@PathVariable("keyId") String keyId,
                                                   @RequestBody(required = false) SessionTypeRequest request,
                                                   HttpServletRequest http) {
        requireAdmin(http);
        String sessionType = request == null ? null : request.sessionType();
        return ApiResult.ok(apiKeyService.changeSessionType(keyId, sessionType, AuthContext.of(http).name()));
    }

    /**
     * 从停用状态恢复。恢复的是「能用」这件事，不是有效期——停用期间过期的，恢复后仍需轮换。
     *
     * @param keyId 对外 id
     * @param http  请求
     * @return 恢复后的视图
     */
    @PostMapping("/{keyId}/restore")
    public ApiResult<ApiKeyView> restore(@PathVariable("keyId") String keyId, HttpServletRequest http) {
        requireAdmin(http);
        return ApiResult.ok(apiKeyService.restore(keyId, AuthContext.of(http).name()));
    }

    /**
     * 彻底删除：擦掉明文哈希，不可恢复，只留一行审计痕迹。
     *
     * <p>与文件回收站的「彻底删除」同一语义：只能删已经进了回收站（已停用）的，
     * 正常在用的 Key 得先停用，免得手一滑把线上客户端踢下线。</p>
     *
     * @param keyId 对外 id
     * @param http  请求
     * @return 删除后的视图
     */
    @DeleteMapping("/{keyId}/purge")
    public ApiResult<ApiKeyView> purge(@PathVariable("keyId") String keyId, HttpServletRequest http) {
        requireAdmin(http);
        return ApiResult.ok(apiKeyService.purge(keyId, AuthContext.of(http).name()));
    }

    private void requireAdmin(HttpServletRequest request) {
        AuthContext.Principal principal = AuthContext.of(request);
        if (!principal.admin()) {
            throw new BizException(40302, "该接口仅管理员可用，当前身份: " + principal.name());
        }
    }
}
