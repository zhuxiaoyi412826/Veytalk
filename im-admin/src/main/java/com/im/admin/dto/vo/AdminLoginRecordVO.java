package com.im.admin.dto.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 后台「历史登录」弹窗的一行（1.0.10），来自 im-user 经 {@code AdminUserSpi#listLoginRecords} 的档案。
 *
 * <p>与 {@code AdminLoginRecordDTO} 字段几乎同形仍要各留一份：SPI 契约归 im-common 所有，
 * 演进节奏由用户模块定；后台的展示层 DTO 一旦和契约合体，将来契约加一个内部字段
 * 就直接从后台接口漏出去了。同一份注释里的取舍，{@code AdminUserVO} 与 {@code AdminUserDTO} 也是这么分的。
 *
 * <p>★ 只有 IP 没有城市：服务端没有离线归属地库，「地点」这一列展示的就是 IP，前端表头不要写成城市。
 */
@Data
@Schema(description = "后台用户登录历史行")
public class AdminLoginRecordVO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @Schema(description = "记录 ID（雪花，时间倒序排序键）")
    private Long id;

    @Schema(description = "事件码：1 登录成功 2 登录失败 3 注销 4 同端顶下线 5 被后台踢下线 6 撤销设备 7 凭证变更全端下线")
    private Integer event;

    @Schema(description = "事件文案，可直接展示")
    private String eventDesc;

    @Schema(description = "设备类型码：web / pc / android / ios / mini")
    private String deviceType;

    @Schema(description = "设备类型中文名（浏览器 / 桌面客户端 / 安卓…）")
    private String deviceTypeDesc;

    @Schema(description = "展示用设备名（客户端上送，UA 兜底）")
    private String deviceName;

    @Schema(description = "客户端 IP；未接归属地库，因此只有 IP，没有城市")
    private String ip;

    @Schema(description = "补充说明：失败原因 / 顶掉它的那台设备名 / 操作来源")
    private String detail;

    @Schema(description = "发生时间")
    private LocalDateTime createTime;
}
