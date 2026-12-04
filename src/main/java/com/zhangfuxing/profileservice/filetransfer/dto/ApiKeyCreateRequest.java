package com.zhangfuxing.profileservice.filetransfer.dto;

/**
 * 签发 / 轮换动态 Key 的请求体。
 *
 * @param name          主体名，全局唯一，进审计与配额账本
 * @param admin         是否要管理员权限；默认 false，且要求配置允许
 * @param expiresInDays 多少天后过期；null 表示长期有效（仍受配置上限约束）
 * @param remark        备注，便于日后认领
 * @param sessionType   会话档位：SHORT（默认，不传即此）/ LONG。签发时 null 按 SHORT，
 *                      轮换时 null 表示沿用原档位
 */
public record ApiKeyCreateRequest(String name, Boolean admin, Integer expiresInDays, String remark,
                                  String sessionType) {
}
