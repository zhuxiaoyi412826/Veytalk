package com.im.common.domain;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 后台「用户登录历史」弹窗里的一行，数据来自 {@code im_login_log}，由 im-user 经
 * {@code AdminUserSpi#listLoginRecords} 提供。
 *
 * <p>与面向用户本人的 {@code LoginRecordVO}（im-user 内部 DTO）分开是刻意的：那一份的
 * 注释写着「只回给本人」，因为它把设备名、IP 这些隐私原样摊开给账号主人看；
 * 后台这一份给的是<b>处置判断材料</b>（谁在什么时候从哪个 IP 用什么端进来过），
 * 字段形状相似但职责不同，合并成一份就会有一边将来想加字段时把另一边也暴露出去。
 *
 * <p>★ 只到 IP 不到城市：全仓没有 ip2region / GeoLite 这类离线归属地库（实测零命中），
 * 宁可显示「192.168.1.20」，也不能凭空编一个城市名。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AdminLoginRecordDTO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 记录 ID（雪花，时间倒序排序键） */
    private Long id;

    /** 事件码：1 登录成功 2 登录失败 3 注销 4 同端顶下线 5 被后台踢下线 6 撤销设备 7 凭证变更全端下线 */
    private Integer event;

    /** 事件文案，可直接展示 */
    private String eventDesc;

    /** 设备类型码：web / pc / android / ios / mini */
    private String deviceType;

    /** 设备类型中文名（浏览器 / 桌面客户端 / 安卓…） */
    private String deviceTypeDesc;

    /** 展示用设备名（客户端上送，UA 兜底） */
    private String deviceName;

    /** 客户端 IP（未接归属地库，只到 IP） */
    private String ip;

    /** 补充说明：失败原因 / 顶掉它的那台设备名 / 操作来源 */
    private String detail;

    /** 发生时间 */
    private LocalDateTime createTime;
}
