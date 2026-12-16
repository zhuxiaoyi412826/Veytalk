package com.im.message.spi;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.im.common.domain.AdminMetricDTO;
import com.im.common.spi.AdminMetricsSpi;
import com.im.message.entity.Message;
import com.im.message.mapper.MessageMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 消息模块贡献给后台看板的数字。
 *
 * <p>三条指标里「今日」「近 7 天」两条带 {@code send_time} 范围，走 {@code idx_send_time}，
 * 代价与时间窗口成正比、与表总量无关。
 *
 * <p><b>「消息总数」是全表 COUNT，代价要写明白</b>：{@code im_message} 是全库最大的一张表，
 * {@code SELECT COUNT(*)} 在 InnoDB 上是把二级索引整页扫一遍，行数上千万时一次查询就是几秒起步。
 * 之所以仍然加上，是后台看板需要「平台累计消息量」这个头牌数字；它靠上层那 60 秒聚合缓存
 * （{@code im.admin.dashboard-cache-seconds}）兜住刷新压力，只有人手点「强制刷新」才真跑一遍。
 * 一旦消息表上了百万级，正解是改读一张按日汇总表让离线任务累加总量，而不是每次刷新都硬扫——
 * 这条取舍就是留给后来的待办。
 *
 * <p>类名带模块前缀是必需的，原因见 {@code AdminMetricsSpi} 接口注释。
 */
@Service
@RequiredArgsConstructor
public class MessageAdminMetricsSpiImpl implements AdminMetricsSpi {

    /** 趋势窗口（天），与后台其他分区同口径 */
    private static final int TREND_DAYS = 7;

    private final MessageMapper messageMapper;

    @Override
    public String source() {
        return "message";
    }

    @Override
    public String sectionTitle() {
        return "消息";
    }

    @Override
    public List<AdminMetricDTO> metrics() {
        LocalDateTime todayStart = LocalDate.now().atStartOfDay();
        LocalDateTime weekStart = todayStart.minusDays(TREND_DAYS - 1L);
        List<AdminMetricDTO> metrics = new ArrayList<>(3);
        metrics.add(metric("totalMessages", "消息总数",
                messageMapper.selectCount(Wrappers.<Message>lambdaQuery()),
                "全表累计消息数，走后台 60 秒聚合缓存；数据量上百万后应改读按日汇总表而非全表 COUNT"));
        metrics.add(metric("todayMessages", "今日新增消息",
                messageMapper.selectCount(Wrappers.<Message>lambdaQuery()
                        .ge(Message::getSendTime, todayStart)),
                "按发送时间统计，口径为今日零点起，走 send_time 索引"));
        metrics.add(metric("weekMessages", "近 7 天新增消息",
                messageMapper.selectCount(Wrappers.<Message>lambdaQuery()
                        .ge(Message::getSendTime, weekStart)),
                "含今日，起点为 7 天前的零点；不含逻辑删除（消息表本就无删除标记）"));
        return metrics;
    }

    /**
     * 打包一格数字。取数失败时让异常冒到后台那一层去标记「数据获取失败」，
     * 这里不要把异常吞成 0——0 和「没查到」在看板上是两句话。
     */
    private AdminMetricDTO metric(String key, String label, Long value, String hint) {
        return AdminMetricDTO.builder()
                .key(key)
                .label(label)
                .value(value)
                .hint(hint)
                .build();
    }
}
