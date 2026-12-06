package com.im.common.util;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 值形态 PII（个人身份信息）兜底脱敏器：不认字段名，只认「长得像手机号/身份证/银行卡/邮箱的一串」。
 *
 * <p>为什么还需要它，{@link SensitiveMasker} 不是已经在脱敏了吗：{@code SensitiveMasker} 走的是
 * <b>按字段名</b>在结构化树上遮（{@code ImConstants.SENSITIVE_KEY_WORDS}），一旦有人把手机号塞进
 * 一个名字不带 phone/mobile 的字段（{@code remark="联系13812345678"}、{@code bizNo=身份证号}），
 * 名单就漏了。本类是对成品文本的<b>值级兜底</b>，专治「换了字段名却装着 PII」。
 *
 * <p>刻意只碰数字形态（手机/身份证/银行卡）与邮箱，<b>不碰密码那套转义</b>：
 * {@link SensitiveMasker} 的类注释讲过「正则替换 JSON 文本会因为密码里的转义引号提前截断」——
 * 本类只在密码已由字段名遮罩<b>之后</b>对剩余文本跑，且匹配的是离散数字串/邮箱，
 * 天然不会切到密码字段（密码早成 {@code ***} 了），规避了那条风险。
 *
 * <p>代价要知道：雪花 ID / 订单号这类 18~19 位纯数字会被误伤遮掉中段。这是「宁滥勿漏」的有意取舍——
 * 日志排障少看一截数字，远好过把某个真实身份证号原样落盘。需要看完整 ID 时走结构化审计，不靠抓日志。
 *
 * <p>所有方法都<b>不抛异常</b>：脱敏是日志链路上的一环，绝不能因为一条畸形文本把打日志这件事弄崩。
 */
public final class PiiScrubber {

    private PiiScrubber() {
    }

    /** 身份证 18 位：17 位数字 + 末位数字或校验位 X/x */
    private static final Pattern ID_CARD_18 = Pattern.compile("(?<!\\d)\\d{17}[\\dXx](?!\\d)");
    /** 身份证 15 位（老式，全数字） */
    private static final Pattern ID_CARD_15 = Pattern.compile("(?<!\\d)\\d{15}(?!\\d)");
    /** 大陆手机号：1 开头，第二位 3-9，共 11 位 */
    private static final Pattern MOBILE = Pattern.compile("(?<!\\d)1[3-9]\\d{9}(?!\\d)");
    /** 银行卡 / 其它 13~19 位连续数字（身份证/手机已在前几步遮掉，此处兜剩下的长数字串） */
    private static final Pattern BANK_CARD = Pattern.compile("(?<!\\d)\\d{13,19}(?!\\d)");
    /** 邮箱：用户名 + 域名，用户名中段遮 */
    private static final Pattern EMAIL = Pattern.compile("([A-Za-z0-9._%+-]+)@([A-Za-z0-9.-]+\\.[A-Za-z]{2,})");

    /** 短于这个长度的数字串不遮（保留前 3 后 4 至少要有中间可遮的一段，否则整串本就不该当 PII） */
    private static final int MIN_DIGIT_LEN = 8;

    /**
     * 对一段文本做值级 PII 兜底脱敏。null / 空串原样返回；命中项中段打码，保留前 3 后 4。
     *
     * <p>顺序有讲究：先遮定长且带校验位的身份证，再遮手机，最后用 13~19 位泛化模式兜银行卡——
     * 每遮一处都会把连续数字打断成带 {@code *} 的串，后续模式因边界 {@code (?<!\d)/(?!\d)} 不会重复命中已遮区。
     */
    public static String scrub(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        try {
            String out = text;
            // 已是遮罩态（无连续长数字且无邮箱）直接返回，省掉四次正则——日志量级下这是最常见的分支
            if (!mayContainPii(out)) {
                return out;
            }
            out = maskDigits(out, ID_CARD_18);
            out = maskDigits(out, ID_CARD_15);
            out = maskDigits(out, MOBILE);
            out = maskDigits(out, BANK_CARD);
            out = maskEmails(out);
            return out;
        } catch (Exception e) {
            // 脱敏永远不能反过来把日志/序列化流程弄崩；真出意外宁可退回原文（这是日志，不是拦截器）
            return text;
        }
    }

    /**
     * 廉价的预筛：既没有任何 ≥{@value #MIN_DIGIT_LEN} 位连续数字、也没有 '@'，就不值得跑那几条正则。
     * 绝大多数业务日志（纯中文/短英文）会走这条快速返回。
     */
    private static boolean mayContainPii(String text) {
        if (text.indexOf('@') >= 0) {
            return true;
        }
        int run = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= '0' && c <= '9') {
                if (++run >= MIN_DIGIT_LEN) {
                    return true;
                }
            } else {
                run = 0;
            }
        }
        return false;
    }

    /** 对命中数字串的匹配做「保留前 3 后 4，中段打码」；太短的（理论上不会命中）原样保留 */
    private static String maskDigits(String text, Pattern pattern) {
        Matcher m = pattern.matcher(text);
        StringBuilder sb = new StringBuilder(text.length() + 16);
        while (m.find()) {
            m.appendReplacement(sb, Matcher.quoteReplacement(maskMiddle(m.group())));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    /** 邮箱只遮用户名中段，域名保留（域名用于定位是哪个平台，本身不算个人号码） */
    private static String maskEmails(String text) {
        Matcher m = EMAIL.matcher(text);
        StringBuilder sb = new StringBuilder(text.length() + 16);
        while (m.find()) {
            String local = m.group(1);
            String masked = maskMiddle(local) + "@" + m.group(2);
            m.appendReplacement(sb, Matcher.quoteReplacement(masked));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    /**
     * 保留前 3 后 4，中间用固定四个 {@code *} 覆盖（不暴露真实长度）。
     * 长度 ≤7 时无中段可遮、且遮了也没保护意义，原样返回。
     */
    private static String maskMiddle(String value) {
        if (value.length() <= 7) {
            return value;
        }
        return value.substring(0, 3) + "****" + value.substring(value.length() - 4);
    }
}
