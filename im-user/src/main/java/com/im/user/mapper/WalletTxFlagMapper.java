package com.im.user.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.im.user.entity.WalletTxFlag;
import org.apache.ibatis.annotations.Mapper;

/**
 * 流水异常标记 Mapper（V1.0.11）。
 *
 * <p>纯 MyBatis-Plus 通用方法就够：写侧靠 {@code uk_tx_id} 唯一键先查后插/改（后台单线程
 * 语义的低频动作，不用 upsert 方言），读侧由 {@code WalletAdminSpiImpl} 按当页 txId 集合
 * in 批补，没有自定义 SQL。
 */
@Mapper
public interface WalletTxFlagMapper extends BaseMapper<WalletTxFlag> {
}
