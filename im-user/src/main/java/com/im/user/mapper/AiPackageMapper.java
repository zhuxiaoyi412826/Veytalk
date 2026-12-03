package com.im.user.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.im.user.entity.AiPackage;
import org.apache.ibatis.annotations.Mapper;

/**
 * AI 充值套餐 Mapper（V1.0.14）。
 *
 * <p>列表查询用 {@code LambdaQueryWrapper}（{@code status=1} + 按 {@code sort} 升序）即可，
 * 逻辑删除条件由 MyBatis-Plus 自动追加，无需手写 SQL。
 */
@Mapper
public interface AiPackageMapper extends BaseMapper<AiPackage> {
}
