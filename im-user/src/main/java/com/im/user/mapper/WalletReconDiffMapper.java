package com.im.user.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.im.user.entity.WalletReconDiff;
import org.apache.ibatis.annotations.Mapper;

/**
 * 钱包对账差异 Mapper（V1.0.23）。
 *
 * <p>纯 MyBatis-Plus 通用方法就够：对账扫描时批量 insert {@code pending} 行，后台处置时按主键
 * update {@code status}/{@code operator_id}/{@code handled_time}/{@code fix_tx_id}；差错队列用
 * {@code selectPage} 按 id 倒序 + 状态/类型/用户过滤。无自定义 SQL。
 */
@Mapper
public interface WalletReconDiffMapper extends BaseMapper<WalletReconDiff> {
}
