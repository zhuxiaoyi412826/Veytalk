package com.im.common.log;

import ch.qos.logback.classic.pattern.ClassicConverter;
import ch.qos.logback.classic.spi.ILoggingEvent;
import com.im.common.util.PiiScrubber;

/**
 * logback 自定义转换词：把日志正文（{@code %msg}）在落盘前过一遍 {@link PiiScrubber} 的值级 PII 脱敏。
 *
 * <p>为什么要有它：{@code WebLogAspect}/{@code SlowSqlInterceptor} 走的是 {@code SensitiveMasker}（按字段名遮），
 * 但项目里还有大量 {@code log.info("...{}", 变量)} 直接打印——手机号、身份证号可能就藏在某个自由文本参数里，
 * 字段名遮罩管不到。在<b>appender 的 pattern 层</b>换成 {@code %piiMsg}，等于给所有走文件的日志正文兜一道底，
 * 落盘原文就不再有裸 PII，而不只在读取/审计时才遮。
 *
 * <p>只作用于 message 段（时间戳/级别/线程/traceId/logger 名等结构字段仍由 pattern 里其它转换词产出），
 * 不影响堆栈：异常栈由 {@code %msg} 之后的 {@code %ex}（Boot defaults 提供）单独渲染，不经过本转换器。
 *
 * <p>性能：{@link PiiScrubber#scrub} 有廉价预筛，无长数字串/无邮箱时直接返回，绝大多数日志几乎零额外开销。
 */
public class PiiMessageConverter extends ClassicConverter {

    @Override
    public String convert(ILoggingEvent event) {
        return PiiScrubber.scrub(event.getFormattedMessage());
    }
}
