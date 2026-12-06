package com.im.admin.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.im.admin.alert.entity.SystemAlert;

/**
 * 应用内告警 Mapper（V1.0.13）。
 *
 * <p>放在 {@code com.im.admin.mapper} 而非 alert 功能子包：与 {@code AdminOperationLogMapper} 同规——
 * {@code @MapperScan("com.im.**.mapper")} 只认 mapper 包，功能包不放 Mapper。
 * 本表允许更新（去重冷却时改 {@code last_time/occur_count/severity}、ack 时改状态），
 * 与「只 INSERT」的审计表语义不同，故这里就是裸 BaseMapper，更新口径全在 {@code SystemAlertService}。
 */
public interface SystemAlertMapper extends BaseMapper<SystemAlert> {
}
