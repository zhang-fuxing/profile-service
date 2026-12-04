package com.zhangfuxing.profileservice.filetransfer.dto;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 批量断点查询请求：客户端把整个目录的清单一次性报上来，拿回每个文件的状态。
 * 目录同步场景下，这一趟就能知道哪些传完了、哪些传到第几片、哪些还没开始。
 */
@Data
public class ResumeQueryRequest {

    private String rootId;

    private List<Item> files = new ArrayList<>();

    @Data
    public static class Item {
        private String relPath;
        private long size;
    }
}
