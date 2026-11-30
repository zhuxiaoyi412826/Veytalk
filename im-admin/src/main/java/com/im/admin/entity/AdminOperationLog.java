package com.im.admin.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 管理员操作审计行，对应 {@code im_admin_operation_log}（V1.0.12，一次后台写动作一行、只 INSERT）。
 *
 * <p>没有 update_time / deleted 列：这张表被设计成「写下去就不再变」，
 * 后端也不给它提供任何更新/删除入口（{@code AdminAuditController} 只有读与验真）。
 *
 * <p>{@code seq} 由数据库自增（全库「主键不用自增」约定的唯一例外）：哈希链要求
 * 链序 = 物理插入序，雪花 ID 并发下可能乱序，用它排链会自我断链。MP 默认字段策略
 * 忽略 null 列，插入时不送 seq 即由 InnoDB 分配。
 *
 * <p>{@code prevHash}/{@code rowHash} 的口径（{@code AdminAuditService} 计算与重算）：
 * row_hash = SHA256(prev_hash ‖ module ‖ action ‖ admin_id ‖ target ‖ params ‖ result ‖ create_time 秒级 epoch)，
 * 字段间以 U+0001 连接消除拼接歧义，链首 prev_hash 为 64 个 0。
 */
@Data
@TableName("im_admin_operation_log")
public class AdminOperationLog {

    /** 结果：成功 */
    public static final int RESULT_OK = 1;
    /** 结果：失败 */
    public static final int RESULT_FAIL = 0;

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    /** 链序号，数据库自增；只在验链与断点报告里出现，不给前端当业务编号 */
    private Long seq;

    private Long adminId;

    /** 冗余操作时账号名/昵称：账号后续注销或删除后仍可追责 */
    private String adminName;

    private String module;

    private String action;

    /** 对象标识（userId / roomId 等，批量逗号拼接），来自 @AdminOperation#targetExpr */
    private String target;

    private String method;

    private String uri;

    /** 脱敏并截断后的入参 JSON（SensitiveMasker 产出） */
    private String params;

    /** 1 成功 0 失败（业务异常或 Result.code 非成功均记 0） */
    private Integer result;

    private String errorMsg;

    private Integer costMs;

    private String clientIp;

    private String userAgent;

    /** 1 高危（审计写失败中止请求）0 普通（仅 ERROR 告警） */
    private Integer critical;

    private String prevHash;

    private String rowHash;

    /** 发生时刻由 service 显式赋值（要参与 row_hash 计算），不能等库默认值 */
    private LocalDateTime createTime;
}
