package com.zhangfuxing.profileservice.filetransfer.dto;

import java.util.List;

/**
 * 安全目录的对外视图，不暴露服务器真实路径。
 */
public record RootView(String id, String name, List<String> allowedExt) {
}
