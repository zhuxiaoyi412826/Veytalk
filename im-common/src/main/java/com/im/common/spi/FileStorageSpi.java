package com.im.common.spi;

import com.im.common.domain.FileDTO;
import com.im.common.domain.UploadCmd;

import java.io.InputStream;

/**
 * 文件存储契约，由 im-file 模块实现，底层可切换 MinIO 与本地磁盘。
 */
public interface FileStorageSpi {

    /**
     * 上传文件并保存元数据。相同 MD5 命中秒传时直接返回已存在的记录。
     */
    FileDTO upload(UploadCmd cmd);

    /**
     * 查询文件元数据。
     *
     * @return 不存在时返回 {@code null}
     */
    FileDTO getById(Long fileId);

    /**
     * 附件本体是否真的还在：既看元数据记录（逻辑删后 {@code selectById} 过滤即 false），
     * 又回底层存储 statObject 确认对象没被控制台手工删除或生命周期回收。
     *
     * <p>与 {@link #getById} 的区别正是后台判「源文件已被删除」所需的：{@code getById} 只读库，
     * 库里留着一条指向空气的记录时它仍返回非空，据此放行的下载会在流式读取处炸开。
     *
     * @return 记录缺失、存储实现不匹配或对象不在时返回 {@code false}
     */
    boolean exists(Long fileId);

    /**
     * 打开文件输入流，调用方负责关闭。
     */
    InputStream openStream(FileDTO file);

    /**
     * 返回后端受控访问地址（需登录态），前端可直接用于 img src 之外的场景。
     */
    String accessUrl(Long fileId);

    /**
     * 返回临时直链地址；MinIO 实现返回预签名 URL，本地实现返回带一次性 token 的后端地址。
     *
     * @param ttlSeconds 有效期（秒）
     */
    String presignedUrl(Long fileId, long ttlSeconds);

    /**
     * 判断用户是否有权访问该文件：本人上传、或与该文件所在会话/群有关联。
     */
    boolean canAccess(Long fileId, Long userId);

    /**
     * 销毁文件记录（逻辑删，存储字节保留）：幂等，记录不存在时静默返回。
     *
     * <p>供闪照阅后即焚调用：销毁后任何人的下载请求都会变成「文件不存在」。
     */
    void destroyById(Long fileId);
}
