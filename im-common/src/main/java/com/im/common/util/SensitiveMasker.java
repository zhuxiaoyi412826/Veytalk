package com.im.common.util;

import com.im.common.constant.ImConstants;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 敏感字段统一脱敏器：把任意对象转成「凭证已打码」的 JSON 文本。
 *
 * <p>原本这套逻辑私有在 {@code WebLogAspect} 里，管理员操作审计（V1.0.12）落
 * {@code im_admin_operation_log.params} 时要遮同一批字段——两处各留一份迟早漂移，
 * 而漂移的后果是密码明文进日志文件或进审计表（审计表还会被后台页面读出来，比日志扩散得更广）。
 * 于是照 {@link ImConstants#SENSITIVE_KEY_WORDS} 注释里既有的收口思路抽成公共组件。
 *
 * <p>为什么在结构化树上遮而不是序列化完拿正则替换 JSON 文本：密码里若含转义引号，
 * 正则会提前截断，反而把密码的后半段留在产物里。
 */
@Component
@RequiredArgsConstructor
public class SensitiveMasker {

    /** 遮罩占位值 */
    public static final String MASKED_VALUE = "***";

    private static final List<String> SENSITIVE_KEY_WORDS = ImConstants.SENSITIVE_KEY_WORDS;

    private final JsonUtil jsonUtil;

    /**
     * 脱敏 + 序列化 + 截断的成品文本，供日志与审计 params 列使用。
     *
     * <p>转换失败时回落 {@code String.valueOf}——日志/审计降级可以，脱敏逻辑不能反过来影响请求。
     *
     * @param maxLength 超长截断上限，尾部带 {@code ...(truncated,n)} 标记让读的人知道有截
     */
    public String maskedJson(Object value, int maxLength) {
        if (value == null) {
            return "null";
        }
        String text;
        try {
            text = jsonUtil.toJson(mask(value));
        } catch (Exception e) {
            text = null;
        }
        if (text == null) {
            text = String.valueOf(value);
        }
        // 值级兜底：按字段名遮完后，对成品文本再扫一遍「长得像手机/身份证/银行卡/邮箱」的数字串，
        // 专治「换了个字段名却装着 PII」。只遮数字形态，不动上面已按字段名遮好的密码（此时已是 ***）。
        text = PiiScrubber.scrub(text);
        return text.length() > maxLength
                ? text.substring(0, maxLength) + "...(truncated," + text.length() + ")"
                : text;
    }

    /**
     * 把对象转成可变的 Map/List 树，按字段名遮掉敏感值（值为 null 时保留 null：
     * 遮成 *** 反而像「密码是空串被遮了」）。
     */
    public Object mask(Object value) {
        if (value == null || value instanceof String || value instanceof Number || value instanceof Boolean) {
            return value;
        }
        try {
            Object tree = jsonUtil.mapper().convertValue(value, Object.class);
            maskTree(tree);
            return tree;
        } catch (Exception e) {
            return value;
        }
    }

    @SuppressWarnings("unchecked")
    private void maskTree(Object node) {
        if (node instanceof Map<?, ?> raw) {
            // convertValue 产出的 JSON 对象键必然是 String，值必然是 Object 子树，这个 cast 是安全的；
            // 用 Map<?, ?> 遍历则 entry.setValue 会被通配符 capture 拒绝
            Map<Object, Object> map = (Map<Object, Object>) raw;
            for (Map.Entry<Object, Object> entry : map.entrySet()) {
                Object child = entry.getValue();
                if (entry.getKey() instanceof String key && isSensitiveKey(key)) {
                    if (child != null) {
                        entry.setValue(MASKED_VALUE);
                    }
                } else {
                    maskTree(child);
                }
            }
        } else if (node instanceof List<?> list) {
            // 数组元素没有字段名可判断，只递归里面的对象
            for (Object child : list) {
                maskTree(child);
            }
        }
    }

    private boolean isSensitiveKey(String key) {
        String lower = key.toLowerCase(Locale.ROOT);
        for (String word : SENSITIVE_KEY_WORDS) {
            if (lower.contains(word)) {
                return true;
            }
        }
        return false;
    }
}
