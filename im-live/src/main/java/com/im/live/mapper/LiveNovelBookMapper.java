package com.im.live.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.im.live.dto.vo.NovelBookItemVO;
import com.im.live.entity.LiveNovelBook;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 书籍 Mapper，由启动类的 {@code @MapperScan("com.im.**.mapper")} 自动注册。
 *
 * <p>{@link #pageBooks} 是书城信息流的主查询，<b>必须手写 SQL</b>：它要把两张表的结果并成一个
 * 按时间/热度排序的流——真正的书（{@code im_live_novel_book}）与「单篇」（{@code im_live_novel}
 * 里 {@code book_id=0} 的行，伪装成 {@code chapter_count=1} 的单章书）。这种跨表 UNION + 统一排序
 * 的分页没法用 {@code LambdaQueryWrapper} 表达，只能落到注解里（口径同 {@code AiUsageMapper}：
 * {@code <script>} 动态标签 + {@code IPage} 参数走 MP 分页插件）。
 *
 * <p>UNION 外面再套一层 {@code SELECT * FROM (...) t}：让 MP 追加的 {@code LIMIT} 与 {@code ORDER BY}
 * 落在派生表整体上而不是某一个分支，避免「LIMIT 只截了 union 的最后一支」这类经典坑。
 *
 * <p>count 走独立的 {@link #countBooks} 而不是让 MP 自动推导：自动 count 会把整条 UNION（含热榜那段
 * 关联子查询）原样包一层再数，白算一遍 SUM；这里直接对两张表各 {@code COUNT(*)} 相加，便宜且与
 * WHERE 口径逐字一致。调用方需 {@code page.setSearchCount(false)} 后用本方法回填 total。
 */
public interface LiveNovelBookMapper extends BaseMapper<LiveNovelBook> {

    /**
     * 书城信息流分页：真书 ∪ 单篇，统一排序。
     *
     * @param page       MP 分页对象（调用方置 {@code searchCount=false}，total 由 {@link #countBooks} 回填）
     * @param category   分类精确过滤，空则不限
     * @param keyword    书名/标题模糊过滤（只搜标题，LONGTEXT 正文上的 LIKE 无索引可用），空则不限
     * @param uploaderId 「我的」频道传当前用户 ID 只看本人（含已隐藏），{@code null} 表示不限作者（公开书城，过滤 hidden=1）
     * @param hot        {@code true} 按热度倒序（V1.0.21 起阅读+点赞合并计分：单篇 {@code play_count+like_count}，
     *                   书为各章合计加书壳推荐票），否则按发布时间倒序
     */
    @Select("""
            <script>
            SELECT * FROM (
                SELECT b.id            AS book_id,
                       NULL            AS novel_id,
                       b.title         AS title,
                       b.category      AS category,
                       b.summary       AS summary,
                       b.cover_file_id AS cover_file_id,
                       b.cover_url     AS cover_url,
                       b.uploader_id   AS uploader_id,
                       b.chapter_count AS chapter_count,
                       b.word_count    AS word_count,
                       b.like_count    AS like_count,
                       b.status        AS status,
                       b.hidden        AS hidden,
                       b.create_time   AS create_time,
                       <choose>
                         <when test="hot">(SELECT COALESCE(SUM(c.play_count + c.like_count), 0) FROM im_live_novel c
                                            WHERE c.book_id = b.id AND c.deleted = 0 AND c.status = 1) + b.like_count</when>
                         <otherwise>0</otherwise>
                       </choose>       AS hot_score
                FROM im_live_novel_book b
                WHERE b.deleted = 0 AND b.status = 1
                  <if test="uploaderId == null">AND b.hidden = 0</if>
                  <if test="category != null and category != ''">AND b.category = #{category}</if>
                  <if test="keyword != null and keyword != ''">AND b.title LIKE CONCAT('%', #{keyword}, '%')</if>
                  <if test="uploaderId != null">AND b.uploader_id = #{uploaderId}</if>
                UNION ALL
                SELECT NULL            AS book_id,
                       n.id            AS novel_id,
                       n.title         AS title,
                       n.category      AS category,
                       n.summary       AS summary,
                       n.cover_file_id AS cover_file_id,
                       n.cover_url     AS cover_url,
                       n.uploader_id   AS uploader_id,
                       1               AS chapter_count,
                       n.word_count    AS word_count,
                       n.like_count    AS like_count,
                       n.status        AS status,
                       n.hidden        AS hidden,
                       n.create_time   AS create_time,
                       <choose>
                         <when test="hot">n.play_count + n.like_count</when>
                         <otherwise>0</otherwise>
                       </choose>       AS hot_score
                FROM im_live_novel n
                WHERE n.deleted = 0 AND n.status = 1 AND n.book_id = 0
                  <if test="uploaderId == null">AND n.hidden = 0</if>
                  <if test="category != null and category != ''">AND n.category = #{category}</if>
                  <if test="keyword != null and keyword != ''">AND n.title LIKE CONCAT('%', #{keyword}, '%')</if>
                  <if test="uploaderId != null">AND n.uploader_id = #{uploaderId}</if>
            ) t
            <choose>
              <when test="hot">ORDER BY t.hot_score DESC, t.create_time DESC</when>
              <otherwise>ORDER BY t.create_time DESC</otherwise>
            </choose>
            </script>
            """)
    IPage<NovelBookItemVO> pageBooks(IPage<NovelBookItemVO> page,
                                     @Param("category") String category,
                                     @Param("keyword") String keyword,
                                     @Param("uploaderId") Long uploaderId,
                                     @Param("hot") boolean hot);

    /** 书城信息流总数（{@link #pageBooks} 的 count），与两个分支的 WHERE 口径逐字一致 */
    @Select("""
            <script>
            SELECT
              (SELECT COUNT(*) FROM im_live_novel_book b
                WHERE b.deleted = 0 AND b.status = 1
                  <if test="uploaderId == null">AND b.hidden = 0</if>
                  <if test="category != null and category != ''">AND b.category = #{category}</if>
                  <if test="keyword != null and keyword != ''">AND b.title LIKE CONCAT('%', #{keyword}, '%')</if>
                  <if test="uploaderId != null">AND b.uploader_id = #{uploaderId}</if>
              )
            + (SELECT COUNT(*) FROM im_live_novel n
                WHERE n.deleted = 0 AND n.status = 1 AND n.book_id = 0
                  <if test="uploaderId == null">AND n.hidden = 0</if>
                  <if test="category != null and category != ''">AND n.category = #{category}</if>
                  <if test="keyword != null and keyword != ''">AND n.title LIKE CONCAT('%', #{keyword}, '%')</if>
                  <if test="uploaderId != null">AND n.uploader_id = #{uploaderId}</if>
              )
            </script>
            """)
    Long countBooks(@Param("category") String category,
                    @Param("keyword") String keyword,
                    @Param("uploaderId") Long uploaderId);
}
