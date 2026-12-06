package com.im.ai.dto.req;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.util.List;

/**
 * 面试对话请求。
 *
 * <p>对话历史仍由前端持有并每次带上（这样多端打开面试页互不干扰，
 * 服务重启也不影响正在进行的会话）。服务端的 {@code InterviewAuditService} 只另存一份
 * 用于事后复盘的问答副本，不反过来参与对话组装。
 */
@Data
@Schema(description = "AI 面试对话请求")
public class InterviewChatRequest {

    /**
     * 对话历史，按时间升序，最后一条必须是 user。
     * 空列表表示「开始新面试」，由面试官先出阶段 1 的开场问题。
     */
    @Valid
    @Size(max = 100, message = "对话历史过长，请重新开始面试")
    @Schema(description = "对话历史（role=user/assistant），空数组表示开始新面试")
    private List<Message> messages;

    /**
     * 发送通道：{@code text}=文字页（键盘/按住说话），扣文字条数池；
     * {@code realtime}=电话或视频通话内的一轮，受实时时长池门控（时长另由 start/stop 结算）。
     * 为空按 {@code text} 处理。
     */
    @Pattern(regexp = "text|realtime", message = "channel 只能是 text 或 realtime")
    @Schema(description = "发送通道：text=文字（默认），realtime=电话/视频通话内", example = "text")
    private String channel;

    @Data
    @Schema(description = "单条对话消息")
    public static class Message {

        @NotBlank(message = "消息角色不能为空")
        @Pattern(regexp = "user|assistant", message = "消息角色只能是 user 或 assistant")
        @Schema(description = "角色：user=候选人，assistant=面试官")
        private String role;

        @NotBlank(message = "消息内容不能为空")
        @Schema(description = "消息文本")
        private String content;
    }
}
