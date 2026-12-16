package com.im.live.spi;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.im.common.domain.AdminMetricDTO;
import com.im.common.spi.AdminMetricsSpi;
import com.im.live.entity.Article;
import com.im.live.entity.LiveImage;
import com.im.live.entity.LiveMusic;
import com.im.live.entity.LiveNovel;
import com.im.live.entity.LiveVideo;
import com.im.live.mapper.ArticleMapper;
import com.im.live.mapper.LiveImageMapper;
import com.im.live.mapper.LiveMusicMapper;
import com.im.live.mapper.LiveNovelMapper;
import com.im.live.mapper.LiveVideoMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * 内容板块（图片 / 视频 / 音乐 / 小说 / 文章）贡献给后台看板的数字：各板块累计作品数。
 *
 * <p>与 {@code LiveAdminMetricsSpiImpl}（只管直播间场次）分开成一个「内容」分区：直播是「一场一场」，
 * 内容作品是「一条一条」，两类数量口径不同，混在一个卡里反而看不清。
 *
 * <p>五条指标都是<b>全表 COUNT</b>，统计的是各表累计行数（含已下架 / 已隐藏 / 待审核的），
 * 反映平台内容总量。这些表远小于消息表，现在全表扫还便宜；一旦某板块上了百万级，
 * 与消息表同一个道理——正解是改读按日汇总表，而不是每次刷新看板都硬扫。缓存由后台那一层兜（默认 60 秒）。
 *
 * <p>类名带模块前缀是必需的，原因见 {@code AdminMetricsSpi} 接口注释。
 */
@Service
@RequiredArgsConstructor
public class ContentAdminMetricsSpiImpl implements AdminMetricsSpi {

    private final LiveImageMapper imageMapper;
    private final LiveVideoMapper videoMapper;
    private final LiveMusicMapper musicMapper;
    private final LiveNovelMapper novelMapper;
    private final ArticleMapper articleMapper;

    @Override
    public String source() {
        return "content";
    }

    @Override
    public String sectionTitle() {
        return "内容板块";
    }

    @Override
    public List<AdminMetricDTO> metrics() {
        List<AdminMetricDTO> metrics = new ArrayList<>(5);
        metrics.add(metric("imageCount", "图片",
                imageMapper.selectCount(Wrappers.<LiveImage>lambdaQuery()),
                "im_live_image 累计作品数，含已下架 / 已隐藏"));
        metrics.add(metric("videoCount", "视频",
                videoMapper.selectCount(Wrappers.<LiveVideo>lambdaQuery()),
                "im_live_video 累计作品数，含已下架 / 已隐藏"));
        metrics.add(metric("musicCount", "音乐",
                musicMapper.selectCount(Wrappers.<LiveMusic>lambdaQuery()),
                "im_live_music 累计作品数，含已下架 / 已隐藏"));
        metrics.add(metric("novelCount", "小说",
                novelMapper.selectCount(Wrappers.<LiveNovel>lambdaQuery()),
                "im_live_novel 小说单篇累计数，含草稿 / 已下架 / 已隐藏"));
        metrics.add(metric("articleCount", "文章",
                articleMapper.selectCount(Wrappers.<Article>lambdaQuery()),
                "im_article 累计作品数，含草稿 / 待审核 / 已下架"));
        return metrics;
    }

    private AdminMetricDTO metric(String key, String label, Long value, String hint) {
        return AdminMetricDTO.builder()
                .key(key)
                .label(label)
                .value(value)
                .hint(hint)
                .build();
    }
}
