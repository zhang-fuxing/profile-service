package com.zhangfuxing.profileservice.filetransfer.dto;

/**
 * 批量逻辑删除（删到回收站）的结果。
 *
 * @param deleted  已进入回收站的条数
 * @param notFound 没找到（已被删掉、或者传错 id）的条数——不报错，客户端据此对齐自己的列表
 * @param total    本次提交的 id 总数
 */
public record BatchDeleteResult(int deleted, int notFound, int total) {
}
