package com.im.common.spi;

import com.im.common.api.PageResult;
import com.im.common.domain.AdminNovelBookDTO;
import com.im.common.domain.AdminNovelBookUpdateDTO;
import com.im.common.domain.AdminWorkDTO;
import com.im.common.domain.AdminWorkQueryDTO;

import java.util.List;

/**
 * 后台「小说书籍」维度管理契约，由 im-live 实现（{@code WorkAdminSpiImpl}）。
 *
 * <p>为什么不并进 {@link AdminWorkSpi}：那一套是「一套接口吃三个板块、每个方法都带 {@code type}」的
 * 章节级通用契约；书籍是小说板块<b>独有</b>的一层（图片/音乐没有「书」），方法天然不带 {@code type}。
 * 硬塞进去会让「image 也能调 pageBooks」这种无意义组合出现在契约上。分成两个 SPI，实现仍收在同一个
 * {@code WorkAdminSpiImpl}（它同时 implements 两者），既清晰又不必新建实现类。
 *
 * <p>星型架构同 {@link AdminWorkSpi}：im-admin 不 import {@code LiveNovelBookMapper}，
 * 书籍的翻页/查看/编辑只有持有该表的 im-live 能做；im-admin 侧用 {@code ObjectProvider} 消费，
 * 没装直播模块时显示「模块未装配」而不是 500。权限点复用小说章节那一个（{@code system:novel:manage}），
 * 由 im-admin 侧的 {@code WorkAuthGuard.check("novel")} 校验，不在本契约里。
 */
public interface AdminNovelBookSpi {

    /**
     * 翻页查书籍，<b>含已下架</b>（status=2）；固定按创建时间倒序，分页上限由实现方自己夹。
     *
     * <p>入参复用 {@link AdminWorkQueryDTO}：{@code type} 字段对书籍无意义（实现方忽略），
     * 其余 keyword（按书名模糊，纯数字认书 ID/作者 ID）/status/category/uploaderId/current/size 全部适用。
     */
    PageResult<AdminNovelBookDTO> pageBooks(AdminWorkQueryDTO query);

    /**
     * 查一本书的章节（<b>不含正文</b>），按雪花 ID 升序即导入顺序；含已下架章节（运营要能核对）。
     * 复用 {@link AdminWorkDTO}——一章本就是一条小说作品行。书不存在抛业务异常。
     */
    List<AdminWorkDTO> listChapters(Long bookId);

    /**
     * 编辑书籍：只改传了值的字段（书名/分类/上下架），不改归属。书不存在抛业务异常。
     *
     * @param operatorId 操作管理员，进审计日志
     */
    AdminNovelBookDTO updateBook(Long id, AdminNovelBookUpdateDTO dto, Long operatorId);
}
