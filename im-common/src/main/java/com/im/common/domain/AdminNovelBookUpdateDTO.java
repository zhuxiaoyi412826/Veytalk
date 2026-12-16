package com.im.common.domain;

import lombok.Data;

import java.io.Serial;
import java.io.Serializable;

/**
 * 后台编辑小说书籍的请求（{@code PUT /api/admin/novel/book/{id}}）。
 *
 * <p>只改传了值的字段（{@code null} 表示不改），与 {@link AdminWorkUpdateDTO} 同一「补丁」语义。
 * 后台书籍维度<b>只做改名 / 改分类 / 上下架 / 封面合规标记</b>四件事——不做书籍级删除（删除仍走章节级既有逻辑），
 * 也不在这里改封面/摘要（书籍封面在用户端建书时定，后台运营改的是「这本书叫什么、归哪类、在不在线、封面合不合规」）。
 *
 * <p>{@link #status} 直接并进本 DTO 而不是单开一个上下架端点：后台书籍编辑弹窗里「书名/分类/上下架」
 * 是一起提交的，拆成两个请求反而要前端串两次、还得处理「改了名但下架失败」的半成功态。
 */
@Data
public class AdminNovelBookUpdateDTO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 书名，null 不改 */
    private String title;

    /** 分类，null 不改 */
    private String category;

    /** 状态：1 上架 / 2 下架，null 不改 */
    private Integer status;

    /** 封面合规：1 合规 / 2 不合规，null 不改 */
    private Integer coverStatus;
}
