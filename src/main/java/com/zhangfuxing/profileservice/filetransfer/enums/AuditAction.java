package com.zhangfuxing.profileservice.filetransfer.enums;

/**
 * 审计动作类型。取值稳定，可据此做统计与告警。
 */
public enum AuditAction {

    /**
     * 曾经的单文件上传（multipart）。
     *
     * @deprecated 接口已删除，保留枚举值只为历史审计仍能显示；新记录只产生 {@link #UPLOAD_ONE}
     */
    @Deprecated
    UPLOAD_SINGLE,
    /**
     * 曾经的批量上传（multipart 多文件）。
     *
     * @deprecated 接口已删除，批量改由客户端逐个走 one / 分片，服务端不再有「一包多文件」
     */
    @Deprecated
    UPLOAD_BATCH,
    /**
     * 曾经的 zip 整体上传。
     *
     * @deprecated 接口已删除，目录同步改用 init-batch + 分片
     */
    @Deprecated
    UPLOAD_ZIP,
    /**
     * 曾经的独立秒传接口。
     *
     * @deprecated 已并入 {@code POST /upload/init} 的 sha256 参数，命中时同样记 HUGE_INIT
     */
    @Deprecated
    UPLOAD_INSTANT,
    /** 单片直传（PUT /upload/one）：一次请求落盘，写入时边算 SHA-256 */
    UPLOAD_ONE,
    /** 分片会话初始化 */
    HUGE_INIT,
    /** 目录分片初始化 */
    HUGE_INIT_BATCH,
    /** 分片写入 */
    HUGE_CHUNK,
    /** 分片合并完成 */
    HUGE_COMPLETE,
    /** 分片会话查询 */
    HUGE_STATUS,
    /** 分片会话取消 */
    HUGE_CANCEL,
    /** 批量断点查询 */
    HUGE_STATUS_BATCH,
    /** 下载 */
    DOWNLOAD,
    /** 查询文件元数据 */
    FILE_INFO,
    /** 生成签名链接 */
    FILE_LINK,
    /** 逻辑删除（进回收站） */
    FILE_DELETE,
    /** 批量逻辑删除（多选 / 全选，进回收站） */
    FILE_DELETE_BATCH,
    /** 从回收站恢复 */
    FILE_RESTORE,
    /** 物理删除 */
    FILE_PURGE,
    /** 清空回收站（批量物理删除，不可恢复） */
    RECYCLE_CLEAR,
    /** 查看安全目录 */
    STORAGE_ROOT_LIST,
    /** 浏览目录 */
    STORAGE_TREE,
    /** 创建目录 */
    STORAGE_MKDIR,
    /** 删除空目录（非递归，目录里还有内容时会被拒绝） */
    STORAGE_RMDIR,
    /** 鉴权失败被拦截 */
    AUTH_REJECT,
    /** 分片 CRC32 与声明值不一致（warn 模式：接受但留痕） */
    UPLOAD_CRC_MISMATCH,
    /** 因配额或磁盘水位被拒 */
    STORAGE_REJECT,
    /** 管理端重算文件哈希、把记录标为「已校验」（决定它能否当秒传源） */
    RECORD_VERIFY,
    /** 管理端扫描失效文件记录（只读，不改任何数据） */
    RECORD_ORPHAN_SCAN,
    /** 管理端清理失效文件记录（只删库里的行，磁盘本来就无文件可删） */
    RECORD_ORPHAN_PURGE,
    /** 换发或退出浏览器会话票据 */
    AUTH_SESSION,
    /** 签发动态密钥 */
    API_KEY_CREATE,
    /** 停用动态密钥（界面文案叫停用，接口与枚举名沿用 revoke） */
    API_KEY_REVOKE,
    /** 轮换动态密钥 */
    API_KEY_ROTATE,
    /** 从停用状态恢复动态密钥 */
    API_KEY_RESTORE,
    /** 彻底删除动态密钥（擦除明文哈希，不可恢复） */
    API_KEY_DELETE,
    /** 调整动态密钥的会话档位（短会话 / 长会话），不换明文 */
    API_KEY_SESSION_TYPE,
    /** 其他 */
    OTHER
}
