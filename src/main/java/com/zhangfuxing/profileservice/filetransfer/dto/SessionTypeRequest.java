package com.zhangfuxing.profileservice.filetransfer.dto;

/**
 * 修改某把动态 Key 的会话档位。
 *
 * <p>为什么不复用签发/轮换接口：改档位不该换明文。调用方可能已经把这把 Key
 * 配到了别的系统里，为了把 30 分钟调成 8 小时就作废旧明文，代价太大。</p>
 *
 * @param sessionType SHORT / LONG
 */
public record SessionTypeRequest(String sessionType) {
}
