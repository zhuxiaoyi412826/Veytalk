package com.im.live.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.im.common.entity.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.io.Serial;

/**
 * 直播页「小说」板块的<b>书籍</b>，对应 {@code im_live_novel_book}，<b>一行一本书</b>。
 *
 * <p>引入书这一层是为了解决「导入一本 TXT 被切成 N 篇、信息流平铺成 N 张卡片」：现在书城按书展示
 * （一书一卡片），点书进章节网格，点章节才落到 {@link LiveNovel} 那一篇正文。章节行靠
 * {@link LiveNovel#getBookId()} 归到书；{@code book_id=0} 的是单篇（手写单章或未被归组的存量），
 * 在书城作为「单章书」展示。
 *
 * <p>书<b>不存正文</b>：{@code content} 归章节行（{@link LiveNovel}），本表只有封面/分类/摘要/
 * 章节数/字数这些卡片要用的元数据。{@link #chapterCount} 与 {@link #wordCount} 由服务层在
 * 追加/删除章节时回写（各章 {@code word_count} 之和），不采信前端上报。
 *
 * <p>状态口径与 {@link LiveNovel} 一致：只有 1 正常 / 2 已下架，不带文章那套审核状态机。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("im_live_novel_book")
public class LiveNovelBook extends BaseEntity {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 状态：正常（在书城展示） */
    public static final int STATUS_NORMAL = 1;
    /** 状态：已下架（不展示） */
    public static final int STATUS_OFF = 2;

    /** 隐藏：公开（缺省，所有人可见） */
    public static final int HIDDEN_NO = 0;
    /** 隐藏：仅本人可见（作者自助开关；隐藏/取消隐藏时服务层级联同步章节行） */
    public static final int HIDDEN_YES = 1;

    /** 封面合规：合规（缺省，封面正常展示） */
    public static final int COVER_OK = 1;
    /** 封面合规：不合规（后台审核标记） */
    public static final int COVER_BAD = 2;

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    /** 作者用户 ID */
    private Long uploaderId;

    /** 书名（与章节标题同长 {@code VARCHAR(60)}，保证卡片一行放得下） */
    private String title;

    /** 分类（小说板块二级分类标签），缺省 综合 */
    private String category;

    /** 书籍摘要，空则取首章摘要 */
    private String summary;

    /** 封面图文件 ID（bizType=novel_cover），可空 */
    private Long coverFileId;

    /** 封面图受控访问地址，可空（前端退化为占位图） */
    private String coverUrl;

    /** 封面合规：1 合规 2 不合规（后台审核标记，缺省 1） */
    private Integer coverStatus;

    /** 章节数（追加/删除章节时回写） */
    private Integer chapterCount;

    /** 全书字数（各章 word_count 之和，回写） */
    private Integer wordCount;

    /** 点赞数（V1.0.21，推荐票口径：im_work_like 同事务原子 ±1 反范式计数） */
    private Integer likeCount;

    private Integer status;

    /** 隐藏：0 公开 1 仅本人可见（作者自助开关；隐藏时级联同步章节行） */
    private Integer hidden;

    /** 是否本人上传（决定前端能否编辑/追加章节） */
    public boolean ownedBy(Long userId) {
        return userId != null && userId.equals(uploaderId);
    }
}
