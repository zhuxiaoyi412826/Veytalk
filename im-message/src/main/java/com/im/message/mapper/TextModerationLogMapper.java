package com.im.message.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.im.message.entity.TextModerationLog;
import org.apache.ibatis.annotations.Mapper;

/**
 * 文字敏感词命中流水 Mapper。
 *
 * <p>取数形状与 {@code ModerationLogMapper} 同构：后台按维度过滤 + 主键倒序翻页
 * （在 {@code TextModerationAdminSpiImpl} 里用 wrapper 拼），没有自定义 SQL。
 * 正文列不做 UPDATE / DELETE；唯一允许的更新是 {@code markWarned} 回写 {@code warn_*} 四列
 * （一次性补写，不涂改判定/正文）。
 */
@Mapper
public interface TextModerationLogMapper extends BaseMapper<TextModerationLog> {
}
