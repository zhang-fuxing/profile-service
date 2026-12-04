package com.zhangfuxing.profileservice.filetransfer.dto;

import lombok.Data;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 目录整体初始化请求：客户端先把目录扫一遍，把每个文件的相对路径和大小报上来，
 * 服务端一次性把会话建好。这样「目录里有几百 GB 的文件」也能走分片，而不是被 zip 卡死。
 */
@Data
public class BatchInitRequest {

    private String rootId;

    /** 期望分片大小，可为空走默认值 */
    private Integer chunkSize;

    /** rename | overwrite | skip | fail */
    private String overwritePolicy;

    /** 需要预先创建的空目录，保持目录结构完整 */
    private List<String> dirs = new ArrayList<>();

    private List<Item> files = new ArrayList<>();

    @Data
    public static class Item {
        /** 含文件名的完整相对路径 */
        private String relPath;
        private long size;
    }

    @Data
    public static class Result {
        private List<HugeInitResult> sessions = new ArrayList<>();
        private Map<String, String> errors = new LinkedHashMap<>();
        private List<String> createdDirs = new ArrayList<>();
    }
}
