package com.im.admin.controller;

import cn.dev33.satoken.annotation.SaCheckLogin;
import com.im.admin.audit.AdminOperation;
import com.im.admin.service.AdminWorkService;
import com.im.admin.service.WorkAuthGuard;
import com.im.common.api.PageResult;
import com.im.common.api.Result;
import com.im.common.domain.AdminNovelBookDTO;
import com.im.common.domain.AdminNovelBookUpdateDTO;
import com.im.common.domain.AdminWorkDTO;
import com.im.common.domain.AdminWorkQueryDTO;
import com.im.common.util.SecurityUtil;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 后台的小说<b>书籍维度</b>管理：书籍翻页、查看某书的章节、编辑书籍（改名/改分类/上下架）。
 *
 * <p>与 {@link AdminWorkController}（章节级 {@code /api/admin/work/{type}/**}）分开成一套端点：
 * 书籍是小说板块独有的一层，动作也不同于「按 type 分发的六件事」，硬塞进那个 {@code {type}} 控制器
 * 会长出「image 也有 book」这种无意义分支。分开写，但<b>权限点复用小说那一个</b>——每个方法首行
 * {@link WorkAuthGuard#check(String)} 传死 {@code "novel"}，校验的是 {@code system:novel:manage}，
 * 与章节级同一道闸，不给「只有小说权限的管理员」留下两套入口两套校验的分歧。
 *
 * <p>删除刻意不做书籍级：下架一本书走 {@code PUT} 把 {@code status} 置 2；真要删内容仍走章节级
 * {@code AdminWorkController} 的既有删除，避免「删了书但章节行还散在库里 book_id 指向空气」。
 */
@Tag(name = "16-管理后台", description = "小说书籍管理：书籍翻页、查看章节、改名/改分类/上下架")
@RestController
@RequestMapping("/api/admin/novel/book")
@RequiredArgsConstructor
@SaCheckLogin
public class AdminNovelBookController {

    /** 本控制器只服务小说板块，权限点固定取 novel 那一个 */
    private static final String BOARD = "novel";

    private final AdminWorkService adminWorkService;
    private final WorkAuthGuard workAuthGuard;

    @Operation(summary = "书籍列表",
            description = "含已下架（status=2）；keyword 按书名模糊、纯数字时额外认书 ID 或作者 ID；固定按创建时间倒序。响应不含任何正文")
    @GetMapping("/page")
    public Result<PageResult<AdminNovelBookDTO>> page(AdminWorkQueryDTO query) {
        workAuthGuard.check(BOARD);
        query.setType(BOARD);
        return Result.ok(adminWorkService.pageBooks(query));
    }

    @Operation(summary = "书籍的章节",
            description = "按导入顺序（雪花 ID 升序）列出某书的章节，<b>不含正文</b>；含已下架章节供运营核对。书不存在回 NOT_FOUND")
    @GetMapping("/{id}/chapters")
    public Result<List<AdminWorkDTO>> chapters(@Parameter(description = "书籍 ID") @PathVariable("id") Long id) {
        workAuthGuard.check(BOARD);
        return Result.ok(adminWorkService.listBookChapters(id));
    }

    @Operation(summary = "编辑书籍",
            description = "只改传了值的字段（null 不改）：书名 / 分类 / 上下架（status 1 上架 2 下架）；不改归属、不做书籍级删除")
    @AdminOperation(module = "novel-book", action = "编辑书籍", targetExpr = "#id")
    @PutMapping("/{id}")
    public Result<AdminNovelBookDTO> update(@Parameter(description = "书籍 ID") @PathVariable("id") Long id,
                                            @RequestBody AdminNovelBookUpdateDTO dto) {
        workAuthGuard.check(BOARD);
        return Result.ok(adminWorkService.updateBook(id, dto, SecurityUtil.getUserId()), "书籍已保存");
    }
}
