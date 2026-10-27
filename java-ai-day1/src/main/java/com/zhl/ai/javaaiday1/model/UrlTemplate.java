package com.zhl.ai.javaaiday1.model;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * @author zhl
 * @version 1.0.0
 * @Description URL 模板填充：配置里的 path / task-path 可以写 {taskId}、{VIDEO_ID}、{models} 等占位符，
 *              占位符名大小写、下划线不敏感（统一按小写匹配，别名由调用方给出），
 *              替换值会做 URL 编码，未识别的占位符原样保留，便于在 /ai/providers 里看出漏配
 * @createTime 2026年10月27日 10:20
 */
public final class UrlTemplate {

    /** 形如 {taskId} / {VIDEO_ID} 的占位符 */
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{([A-Za-z_][A-Za-z0-9_]*)}");

    private UrlTemplate() {
    }

    /**
     * 按变量表替换占位符
     *
     * @param template  含占位符的 URL 模板
     * @param variables 变量表，key 为小写占位符名（不含花括号）
     */
    public static String fill(String template, Map<String, String> variables) {
        if (template == null || template.isEmpty() || variables == null || variables.isEmpty()) {
            return template;
        }
        Matcher matcher = PLACEHOLDER.matcher(template);
        StringBuilder builder = new StringBuilder();
        while (matcher.find()) {
            String value = variables.get(matcher.group(1).toLowerCase(Locale.ROOT));
            matcher.appendReplacement(builder,
                    Matcher.quoteReplacement(value == null ? matcher.group(0) : encode(value)));
        }
        matcher.appendTail(builder);
        return builder.toString();
    }

    /**
     * 查询参数安全的编码：空格编码为 %20，避免变成 +
     */
    public static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
