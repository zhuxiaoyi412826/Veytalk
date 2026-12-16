package com.im.live.service.impl;

import com.im.common.api.ResultCode;
import com.im.common.exception.BusinessException;
import com.im.live.entity.LiveNovel;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 极简 EPUB 读取器（V1.0.21）：{@code java.util.zip} 解包 + 正则抽取，<b>不引新依赖</b>。
 *
 * <p>解析链路是 EPUB 规范里最直的一条：ZIP → {@code META-INF/container.xml} 找 rootfile（OPF）
 * → OPF 的 {@code <manifest>} 建 id→href 表、{@code <spine>} 定章节顺序 → 逐个 XHTML 文档
 * 去标签转纯文本。EPUB 2/3 的加密（Adobe DRM）、媒体超链接、脚注回跳都不在这里的射程内——
 * 本项目的目标是把普通网文 EPUB 的文字读进小说板块，不是做一个完整排版引擎。
 *
 * <p>HTML 转文本后按段落空行分隔，正好对上板块的 Markdown 正文习惯（段落即双换行）。
 */
final class EpubReader {

    /** 章节数护栏（与 Service 侧同值，防恶意包） */
    private static final int MAX_CHAPTERS = 2000;

    private static final Pattern ROOTFILE = Pattern.compile("full-path\\s*=\\s*\"([^\"]+)\"");
    private static final Pattern MANIFEST_ITEM = Pattern.compile("<item\\b([^>]*)>", Pattern.CASE_INSENSITIVE);
    private static final Pattern SPINE_REF = Pattern.compile("<itemref\\b[^>]*idref\\s*=\\s*\"([^\"]+)\"", Pattern.CASE_INSENSITIVE);
    private static final Pattern ATTR_ID = Pattern.compile("\\bid\\s*=\\s*\"([^\"]+)\"");
    private static final Pattern ATTR_HREF = Pattern.compile("\\bhref\\s*=\\s*\"([^\"]+)\"");
    private static final Pattern ATTR_MEDIA = Pattern.compile("\\bmedia-type\\s*=\\s*\"([^\"]+)\"");
    private static final Pattern DC_TITLE = Pattern.compile("<dc:title[^>]*>(.*?)</dc:title>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern FIRST_HEADING = Pattern.compile("<h[1-3][^>]*>(.*?)</h[1-3]>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    private EpubReader() {
    }

    /** 一章：标题 + 纯文本正文（段落已归一成双换行分隔） */
    record EpubChapter(String title, String content) {
    }

    /** 解析 EPUB 流为章节列表；结构不合规范直接抛业务异常（调用方统一转 BAD_REQUEST） */
    static List<EpubChapter> read(InputStream in) throws Exception {
        Map<String, byte[]> files = new HashMap<>();
        try (ZipInputStream zip = new ZipInputStream(in, StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (entry.isDirectory()) {
                    continue;
                }
                files.put(normalize(entry.getName()), readAll(zip));
            }
        }
        byte[] container = files.get("META-INF/container.xml");
        if (container == null) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "不是有效的 EPUB（缺 META-INF/container.xml）");
        }
        Matcher root = ROOTFILE.matcher(new String(container, StandardCharsets.UTF_8));
        if (!root.find()) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "EPUB container.xml 里找不到 rootfile");
        }
        String opfPath = root.group(1);
        byte[] opf = files.get(opfPath);
        if (opf == null) {
            // container.xml 里的路径个别打包器会带 ./ 前缀，归一后再找一次
            opf = files.get(normalize(opfPath));
        }
        if (opf == null) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "EPUB 缺 OPF 清单文件");
        }
        String opfXml = new String(opf, StandardCharsets.UTF_8);
        String opfDir = opfPath.contains("/") ? opfPath.substring(0, opfPath.lastIndexOf('/') + 1) : "";

        // manifest：id → (href, media-type)；只要 XHTML 文档
        Map<String, String> docHref = new LinkedHashMap<>();
        Matcher item = MANIFEST_ITEM.matcher(opfXml);
        while (item.find()) {
            String attrs = item.group(1);
            Matcher idM = ATTR_ID.matcher(attrs);
            Matcher hrefM = ATTR_HREF.matcher(attrs);
            Matcher typeM = ATTR_MEDIA.matcher(attrs);
            if (!idM.find() || !hrefM.find() || !typeM.find()) {
                continue;
            }
            String type = typeM.group(1);
            if (type.startsWith("application/xhtml") || "text/html".equals(type)) {
                docHref.put(idM.group(1), hrefM.group(1));
            }
        }
        // spine：按 idref 顺序取章；manifest 有而 spine 没有的文档不算正文章
        List<EpubChapter> chapters = new ArrayList<>();
        Matcher ref = SPINE_REF.matcher(opfXml);
        while (ref.find() && chapters.size() < MAX_CHAPTERS) {
            String href = docHref.get(ref.group(1));
            if (href == null) {
                continue;
            }
            byte[] doc = files.get(resolve(opfDir, href));
            if (doc == null) {
                continue;
            }
            String html = new String(doc, StandardCharsets.UTF_8);
            String text = toPlainText(html);
            if (text.length() < 2) {
                // 纯图片/导航页一类的空壳章，跳过而不是落成空正文（WorkRules.content 会拒空）
                continue;
            }
            if (text.length() > LiveNovel.CONTENT_MAX) {
                throw new BusinessException(ResultCode.BAD_REQUEST,
                        "第 " + (chapters.size() + 1) + " 章正文超 20 万字符，请先在源头拆分");
            }
            chapters.add(new EpubChapter(heading(html, chapters.size() + 1), text));
        }
        if (chapters.isEmpty()) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "EPUB 的 spine 里没有可用的 XHTML 章节");
        }
        return chapters;
    }

    /** 章标题：文档首个 h1~h3，退化用文件名，再退化「第 N 章」 */
    private static String heading(String html, int index) {
        Matcher m = FIRST_HEADING.matcher(html);
        if (m.find()) {
            String t = decodeEntities(stripTags(m.group(1))).trim();
            if (!t.isEmpty() && t.length() <= 60) {
                return t;
            }
        }
        return "第 " + index + " 章";
    }

    /** 书名（本期不落到书壳，留作后续「导入即建书」用） */
    static String bookTitle(String opfXml) {
        Matcher m = DC_TITLE.matcher(opfXml);
        return m.find() ? decodeEntities(stripTags(m.group(1))).trim() : null;
    }

    /** HTML → 纯文本：块级结束符转行、去全部标签、实体解码、空行归一成双换行（Markdown 段落） */
    private static String toPlainText(String html) {
        String body = html;
        int bodyStart = body.indexOf("<body");
        if (bodyStart >= 0) {
            int gt = body.indexOf('>', bodyStart);
            int end = body.toLowerCase().indexOf("</body", gt);
            if (gt > 0 && end > gt) {
                body = body.substring(gt + 1, end);
            }
        }
        body = body.replaceAll("(?is)<(script|style)[^>]*>.*?</(script|style)>", "");
        body = body.replaceAll("(?i)<br\\s*/?>", "\n");
        body = body.replaceAll("(?i)</(p|div|h[1-6]|li|blockquote|section|article)>", "\n\n");
        String text = decodeEntities(stripTags(body));
        text = text.replaceAll("[ \\t\u3000]+\n", "\n");
        text = text.replaceAll("\n{3,}", "\n\n");
        return text.trim();
    }

    private static String stripTags(String html) {
        return html.replaceAll("(?s)<[^>]*>", "");
    }

    /** 常见命名实体 + 数字实体；EPUB 正文里出现率极高的那几个都覆盖到 */
    private static String decodeEntities(String text) {
        String out = text.replace("&nbsp;", " ").replace("&amp;", "&")
                .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
                .replace("&apos;", "'").replace("&mdash;", "—").replace("&ndash;", "–")
                .replace("&hellip;", "…").replace("&middot;", "·");
        Matcher m = Pattern.compile("&#(x?)([0-9a-fA-F]+);").matcher(out);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            int cp = Integer.parseInt(m.group(2), "x".equals(m.group(1)) ? 16 : 10);
            m.appendReplacement(sb, cp > 0 && cp < 0x10000 && !Character.isSurrogate((char) cp)
                    ? Matcher.quoteReplacement(String.valueOf((char) cp)) : "");
        }
        return m.appendTail(sb).toString();
    }

    /** ZIP 条目名归一：统一正斜杠、去掉开头的 ./ 与 / */
    private static String normalize(String name) {
        String n = name.replace('\\', '/');
        while (n.startsWith("./") || n.startsWith("/")) {
            n = n.substring(n.startsWith("./") ? 2 : 1);
        }
        return n;
    }

    /** OPF 同目录相对路径解析（href 可带 ../ 与 URL 编码的空格） */
    private static String resolve(String opfDir, String href) {
        int sharp = href.indexOf('#');
        if (sharp >= 0) {
            href = href.substring(0, sharp);
        }
        href = href.replace("%20", " ");
        String path = normalize(opfDir + href);
        // 手工消解 ../（条目名与拼出的路径都是 / 分隔）
        while (path.contains("../")) {
            int i = path.indexOf("../");
            if (i == 0) {
                path = path.substring(3);
                continue;
            }
            int prev = path.lastIndexOf('/', i - 1);
            path = (prev < 0 ? "" : path.substring(0, prev)) + path.substring(i + 3);
        }
        return path;
    }

    private static byte[] readAll(InputStream in) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        in.transferTo(bos);
        return bos.toByteArray();
    }
}
