package com.im.live.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.im.live.entity.WorkFavorite;

/** 收藏 Mapper，由启动类的 {@code @MapperScan("com.im.**.mapper")} 自动注册；查询都走 Wrapper，无需手写 SQL */
public interface WorkFavoriteMapper extends BaseMapper<WorkFavorite> {
}
