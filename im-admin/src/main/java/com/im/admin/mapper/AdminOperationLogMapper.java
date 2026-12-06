package com.im.admin.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.im.admin.entity.AdminOperationLog;

/**
 * 管理员操作审计 Mapper（只 INSERT + 翻页/验链读，永不更新删除）。
 *
 * <p>不给它写任何 update/delete 调用点：防篡改的边界在代码层同样成立——
 * 「审计表能被谁改」的答案必须是「没有任何代码路径能改」。
 * 实体在 {@code com.im.admin.entity}、本接口必须在 {@code com.im.admin.mapper}：
 * {@code @MapperScan("com.im.**.mapper")} 只认 mapper 包，audit 功能包不放 Mapper。
 */
public interface AdminOperationLogMapper extends BaseMapper<AdminOperationLog> {
}
