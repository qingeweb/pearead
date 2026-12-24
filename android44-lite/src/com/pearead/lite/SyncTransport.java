package com.pearead.lite;

import java.util.Map;

/**
 * 统一同步存储传输层（与主程序 SyncTransport 对齐：prepare/list/read/write）。
 * 所有实现只负责存取 {actor}.a/b.json 快照，不参与 CRDT 合并。
 */
interface SyncTransport {
    /** 建立目录/会话；返回文件名 -> ETag（无强 ETag 时值为空串）。 */
    Map<String, String> listWithEtags() throws Exception;

    /** 读取快照原文（可能为 gzip 压缩），不存在返回 null。 */
    byte[] readBytes(String name) throws Exception;

    /** 读取快照文本，不存在返回 null。 */
    String read(String name) throws Exception;

    /** 写入快照原文（覆盖同名文件）。 */
    void writeBytes(String name, byte[] bytes) throws Exception;

    /** 写入快照（覆盖同名文件）。 */
    void write(String name, String text) throws Exception;

    /** 仅取 ETag，不支持返回 null。 */
    String etag(String name) throws Exception;

    /** 写入人类可读清单；不支持可忽略。 */
    void writeText(String name, String text) throws Exception;

    /** 槽位文件名 -> 最后修改时间（毫秒 UTC）；不支持返回空 Map，不触发清理。 */
    Map<String, Long> updatedAt() throws Exception;

    /** 删除历史设备槽位；只在 updatedAt 提供时间且策略判定安全后调用。 */
    void delete(String name) throws Exception;

    /** 是否支持并发读取；仅 WebDAV 多连接启用，低配其余传输保持单线程。 */
    boolean parallel();

    /** 并发读时创建独立连接/会话。 */
    SyncTransport fork() throws Exception;

    void close();
}
