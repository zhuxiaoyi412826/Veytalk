package com.im.ai.controller;

import cn.dev33.satoken.annotation.SaCheckLogin;
import com.im.ai.dto.req.InterviewChatRequest;
import com.im.ai.dto.req.InterviewTtsRequest;
import com.im.ai.service.AudioService;
import com.im.ai.service.AiGuardService;
import com.im.ai.service.InterviewAuditService;
import com.im.ai.service.InterviewService;
import com.im.common.api.Result;
import com.im.common.api.ResultCode;
import com.im.common.exception.BusinessException;
import com.im.common.security.ratelimit.RateLimit;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.Map;

/**
 * AI 面试官接口。
 *
 * <p>/chat 返回 SSE 流而不是 Result JSON：模型逐 token 生成，
 * 等全文再返回意味着候选人盯着空屏等十几秒，流式是唯一可接受的交互。
 * 进入流之前的失败（未启用、参数错误、限流）仍走全局异常处理器的
 * HTTP 200 + Result JSON，前端按 Content-Type 区分两条路径。
 *
 * <p>限流按用户 20 次/分钟：每次调用都是一次真实的大模型计费请求，
 * 比其余接口更需要护栏；正常面试节奏（读题+思考+作答）远低于这个频率。
 */
@Tag(name = "08-后端 Java 全栈面试", description = "基于知识库 RAG 的智能面试对话")
@RestController
@RequestMapping("/api/ai/interview")
@RequiredArgsConstructor
@SaCheckLogin
public class InterviewController {

    private final InterviewService interviewService;
    private final InterviewAuditService auditService;
    private final AudioService audioService;

    @Operation(summary = "面试对话（SSE 流式）",
            description = "请求体携带完整对话历史（空数组=开始新面试）与 channel（text=文字/realtime=电话视频）；"
                    + "响应为 text/event-stream，事件：delta（增量文本 JSON）、done（本轮结束）、error（失败原因 JSON）。"
                    + "text 通道成功一轮扣一条文字额度，realtime 通道受实时时长池门控")
    @RateLimit(count = 20, seconds = 60, dimension = RateLimit.Dimension.USER, key = "ai.interview.chat")
    @PostMapping(value = "/chat", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter chat(@RequestBody @Valid InterviewChatRequest request) {
        // 5 分钟：给「模型排队 + 长回答」留足余量，超时会触发 onTimeout 由容器收尾
        SseEmitter emitter = new SseEmitter(300_000L);
        interviewService.chatAsync(request.getMessages(), request.getChannel(), emitter);
        return emitter;
    }

    @Operation(summary = "开始实时通话（电话/视频）",
            description = "进入电话或视频面试时调用，mode=voice/video（默认 voice）；服务端按当前余额推导最长可通话时长，"
                    + "返回积分概况（pointsEnabled/balance/mode/rate/maxSeconds）；上一通若未收尾会先按墙钟结算并扣分。余额不够一分钟拒 10010")
    @RateLimit(count = 20, seconds = 60, dimension = RateLimit.Dimension.USER, key = "ai.interview.rt.start")
    @PostMapping("/realtime/start")
    public Result<Map<String, Object>> realtimeStart(
            @RequestParam(value = "mode", required = false, defaultValue = "voice") String mode) {
        return Result.ok(interviewService.startRealtime(mode));
    }

    @Operation(summary = "结束实时通话（电话/视频）",
            description = "挂断或切出通话时调用，服务端按墙钟结算本通时长（向上取整分钟）扣分并记 ai_voice/ai_video 流水，返回最新积分概况")
    @RateLimit(count = 30, seconds = 60, dimension = RateLimit.Dimension.USER, key = "ai.interview.rt.stop")
    @PostMapping("/realtime/stop")
    public Result<Map<String, Object>> realtimeStop() {
        return Result.ok(interviewService.stopRealtime());
    }

    @Operation(summary = "面试官状态",
            description = "返回知识库目录、文件数、片段数与模型配置概况，前端状态条展示用；"
                    + "另外附带 proctor 监考策略，面试页据此决定挂哪些监听、阈值多少")
    @GetMapping("/status")
    public Result<Map<String, Object>> status() {
        Map<String, Object> status = interviewService.status();
        // 监考策略合进状态接口而不是新开一个：前端本来就要在 onMounted 拉一次状态，
        // 分两个请求就会多一种「状态拿到了、策略还没到」的中间态
        status.put("proctor", auditService.proctorView());
        return Result.ok(status);
    }

    @Operation(summary = "语音转文字（ASR）",
            description = "multipart 上传 16k 单声道 WAV（前端 utils/audioRec.js 自编码），返回 {text}；"
                    + "channel=text（按住说话）受文字额度门控、channel=realtime（通话内）受实时时长门控；"
                    + "转写文本进普通消息流，后续问答仍走 /chat SSE")
    @RateLimit(count = 30, seconds = 60, dimension = RateLimit.Dimension.USER, key = "ai.interview.asr")
    @PostMapping("/asr")
    public Result<Map<String, String>> asr(@RequestPart("file") MultipartFile file,
                                           @RequestParam(defaultValue = "text") String channel) {
        String contentType = file.getContentType();
        if (contentType == null || !contentType.startsWith("audio/")) {
            throw new BusinessException(ResultCode.AI_ASR_FAILED.getCode(), "只接受音频文件（16k 单声道 WAV）");
        }
        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException e) {
            throw new BusinessException(ResultCode.AI_ASR_FAILED.getCode(), "读取上传音频失败，请重试");
        }
        // 按住说话的 ASR 归文字池（条数在 /chat 上扣），通话内的 ASR 归实时池（不逐次扣）
        String scene = "realtime".equals(channel)
                ? AiGuardService.SCENE_INTERVIEW_RT_CHAT : AiGuardService.SCENE_INTERVIEW_TEXT;
        return Result.ok(Map.of("text", audioService.transcribe(bytes, "wav", scene)));
    }

    @Operation(summary = "文字合成朗读（TTS）",
            description = "返回 audio/wav 字节流（神经音色，阿里云 omni 聚合后整段下发）；"
                    + "前端不选神经音色时用浏览器 speechSynthesis，不经这个接口")
    @RateLimit(count = 30, seconds = 60, dimension = RateLimit.Dimension.USER, key = "ai.interview.tts")
    @PostMapping(value = "/tts", produces = "audio/wav")
    public ResponseEntity<byte[]> tts(@RequestBody @Valid InterviewTtsRequest request) {
        byte[] wav = audioService.synthesize(request.getText());
        // 语音片段短周期重复拉取（同一段回答切音色重听），给了缓存反而会让新文本命中旧音频
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("audio/wav"))
                .header("Cache-Control", "no-store")
                .body(wav);
    }
}
