package com.zhangfuxing.profileservice.filetransfer.web;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Component;

/**
 * 客户端地址的唯一入口。
 *
 * <p>地址被审计、文件记录、上传会话、配额账本和限速主体同时用到。以前这几处各自写
 * {@code request.getRemoteAddr()}，看着一样，但一旦要换策略（信任某层代理给的
 * {@code X-Forwarded-For}、改取 {@code X-Real-IP}、或者先做一次地址归一化），
 * 就得挨个改、还容易漏一处，漏掉的那处会悄悄让审计和配额对不上。</p>
 *
 * <p><b>当前策略：只认 {@code getRemoteAddr()}，应用层不解析任何转发头。</b>
 * 转发头的可信处理交给容器：{@code server.forward-headers-strategy=NATIVE} 配合
 * {@code server.tomcat.remoteip.*}，只有对端命中可信代理白名单时，
 * Tomcat 才会把 {@code remoteAddr} 改写成真实客户端地址。应用层再解析一遍，
 * 拿到的是已经被消费过的残值，而且任何人都能在请求里伪造一个 {@code X-Forwarded-For}。</p>
 *
 * <p><b>换策略只改这一个方法。</b> 如果改成自己解析转发头，必须同时配上可信代理白名单，
 * 否则等于允许任何调用方声明自己是 {@code 127.0.0.1}，按 IP 计的配额与限速会被直接绕过。</p>
 */
@Component
public class ClientIpResolver {

    /**
     * 取当前请求的客户端地址。
     *
     * <p>这层封装本身不做任何转换：取到什么就返回什么，保持与容器一致的语义
     * （含 IPv6 字面量、经 RemoteIpValve 改写后的值）。</p>
     *
     * @param request 当前请求，不能为 null
     * @return 客户端地址
     */
    public String resolve(HttpServletRequest request) {
        return request.getRemoteAddr();
    }
}
