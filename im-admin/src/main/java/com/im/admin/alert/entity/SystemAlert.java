package com.im.admin.alert.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 应用内告警行，对应 {@code im_system_alert}（V1.0.13，一条 = 一类持续告警的当前态）。
 *
 * <p>不继承 {@code AuditEntity}：告警是运维事实记录，不做逻辑删除，也不带 update_by——
 * 它的「谁处置的」记在 {@link #ackBy}/{@link #ackTime}（确认动作），比通用审计列更贴语义。
 *
 * <p>去重口径：{@link #dedupKey} 命中且距 {@link #lastTime} 未过冷却窗时<b>只更新计数与时间、不新插</b>，
 * 让一条 FIRING 行代表一段持续期（{@code occurCount} 累加），而不是每扫一次刷一行把列表淹掉。
 */
@Data
@TableName("im_system_alert")
public class SystemAlert {

    /* ==================== 告警类型 ==================== */
    /** 错误率突增：窗口内 error.log 新增行数超阈值 */
    public static final String TYPE_ERROR_SPIKE = "ERROR_SPIKE";
    /** 登录异常风暴：窗口内 warn.log 登录失效/code=1002 计数超阈值 */
    public static final String TYPE_LOGIN_ANOMALY = "LOGIN_ANOMALY";
    /** 转码连续失败：warn.log 内转码失败关键字连续达阈值 */
    public static final String TYPE_TRANSCODE_FAIL = "TRANSCODE_FAIL";
    /** 日志磁盘水位：占用达 totalSizeCap 的告警百分比 */
    public static final String TYPE_DISK_WATERMARK = "DISK_WATERMARK";

    /* ==================== 严重级别 ==================== */
    public static final String SEVERITY_INFO = "INFO";
    public static final String SEVERITY_WARN = "WARN";
    public static final String SEVERITY_CRITICAL = "CRITICAL";

    /* ==================== 状态机 ==================== */
    /** 触发中（未确认） */
    public static final String STATUS_FIRING = "FIRING";
    /** 已确认（管理员点过 ack） */
    public static final String STATUS_ACK = "ACK";
    /** 已恢复（保留态，本期不自动落，预留） */
    public static final String STATUS_RESOLVED = "RESOLVED";

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    /** 告警类型（TYPE_* 之一） */
    private String type;

    /** 严重级别（SEVERITY_* 之一） */
    private String severity;

    /** 人看的标题（如「错误率突增：最近 60s 新增 34 条 ERROR」） */
    private String title;

    /** 结构化明细（JSON 文本：阈值/实际值/样本签名/目录占比等），供页面展开 */
    private String detail;

    /** 去重键：同类型 + 稳定子维度（如磁盘档位），冷却窗内命中只更新本行 */
    private String dedupKey;

    /** 状态（STATUS_* 之一） */
    private String status;

    /** 本告警代表一段持续期内的累计命中次数（冷却窗内累加） */
    private Integer occurCount;

    private LocalDateTime firstTime;

    /** 最近一次命中时刻，冷却窗据此判定 */
    private LocalDateTime lastTime;

    /** 确认人 adminId（未确认为 null） */
    private Long ackBy;

    private LocalDateTime ackTime;

    /** 落库时刻（本表 create_time 有库默认值，实体读多写少，插入交给库） */
    private LocalDateTime createTime;
}
