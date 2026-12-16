package com.im.user.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.im.user.entity.WalletReconRun;
import org.apache.ibatis.annotations.Mapper;

/**
 * 钱包对账批次 Mapper（V1.0.23）。
 *
 * <p>纯 MyBatis-Plus 通用方法就够：一轮对账 insert 一行 {@code running}，结束时按主键
 * update 回 {@code done}/{@code failed} 与统计数字；历史翻页用 {@code selectPage} 按 id 倒序。
 * 无自定义 SQL。
 */
@Mapper
public interface WalletReconRunMapper extends BaseMapper<WalletReconRun> {
}
