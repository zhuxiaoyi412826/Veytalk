package com.im.admin.dto.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 告警行展示对象（三期补强）：{@code im_system_alert} 给监控页看的那一份。
 *
 * <p>实体只多不漏地镜像，{@code detail} 原样回传（前端自行按类型渲染 JSON），
 * 服务端不替前端解析——不同告警类型的明细结构本就不同，这里塞死一种反而绑住手脚。
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
@Schema(description = "系统告警行")
public class SystemAlertVO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @Schema(description = "告警 ID")
    private Long id;

    @Schema(description = "类型：ERROR_SPIKE/LOGIN_ANOMALY/TRANSCODE_FAIL/DISK_WATERMARK")
    private String type;

    @Schema(description = "严重级别：INFO/WARN/CRITICAL")
    private String severity;

    @Schema(description = "标题（人看的当前态描述）")
    private String title;

    @Schema(description = "结构化明细 JSON（阈值/实际值/样本等，供展开）")
    private String detail;

    @Schema(description = "去重键")
    private String dedupKey;

    @Schema(description = "状态：FIRING/ACK/RESOLVED")
    private String status;

    @Schema(description = "持续期内累计命中次数")
    private Integer occurCount;

    @Schema(description = "首次触发时刻")
    private LocalDateTime firstTime;

    @Schema(description = "最近命中时刻")
    private LocalDateTime lastTime;

    @Schema(description = "确认人 adminId")
    private Long ackBy;

    @Schema(description = "确认时刻")
    private LocalDateTime ackTime;

    @Schema(description = "落库时刻")
    private LocalDateTime createTime;
}
