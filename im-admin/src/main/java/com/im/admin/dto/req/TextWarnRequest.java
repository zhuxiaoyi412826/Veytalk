package com.im.admin.dto.req;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;

/**
 * 后台「发送内容警告」入参。
 *
 * <p>{@code content} <b>允许为空</b>：留空即按服务端默认模板下发（{@code AdminTextModerationService}
 * 里的常量），这样前端弹框预填的模板被清空也不会发出一条空警告。上限 500 与
 * {@code im_text_moderation_log.warn_content} 的 VARCHAR(500) 对齐——存与发同一串，避免对不上账。
 */
@Data
@Schema(description = "后台发送内容警告入参")
public class TextWarnRequest implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @Schema(description = "警告文案，留空则用默认模板；可逐条编辑", example = "【安全提醒】您的消息包含违规内容，请文明交流。")
    @Size(max = 500, message = "警告文案不能超过 500 字符")
    private String content;
}
