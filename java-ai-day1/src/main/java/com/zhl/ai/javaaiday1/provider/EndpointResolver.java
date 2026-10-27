package com.zhl.ai.javaaiday1.provider;

import com.zhl.ai.javaaiday1.model.GenerationType;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * @author zhl
 * @version 1.0.0
 * @Description 端点解析工具：
 *              1. 统一协议名称（openai / responses / messages / dashscope 及常见别名）
 *              2. 按协议给出各能力的默认路径，配置里只写 base-url 也能用
 *              3. 协议不认识时（如厂商自定义名）按请求路径自动推断
 *              4. 智能拼接 base-url 与 path：base-url 已包含 /v1、/api/v1 等前缀时不会重复拼接
 * @createTime 2026年10月26日 16:10
 */
@Component
public class EndpointResolver {

    public static final String PROTOCOL_DASHSCOPE = "dashscope";

    /** OpenAI Chat Completions（含各类兼容网关） */
    public static final String PROTOCOL_OPENAI = "openai-compatible";

    /** OpenAI Responses API */
    public static final String PROTOCOL_OPENAI_RESPONSES = "openai-responses";

    /** Anthropic Messages API（Claude 及其兼容网关） */
    public static final String PROTOCOL_ANTHROPIC = "anthropic-messages";

    public static final String MODE_CHAT = "chat";
    public static final String MODE_RESPONSES = "responses";
    public static final String MODE_MESSAGES = "messages";

    private static final String DEFAULT_DASHSCOPE_BASE_URL = "https://dashscope.aliyuncs.com";
    private static final String DEFAULT_TASK_PATH = "/api/v1/tasks/{taskId}";
    private static final String DEFAULT_CHAT_PATH = "/v1/chat/completions";
    private static final String DEFAULT_RESPONSES_PATH = "/v1/responses";
    private static final String DEFAULT_MESSAGES_PATH = "/v1/messages";

    /**
     * 统一协议名，未知协议原样返回（交由调用方给出可读错误或按路径推断）
     */
    public String normalize(String protocol) {
        if (!StringUtils.hasText(protocol)) {
            return PROTOCOL_OPENAI;
        }
        String value = protocol.trim().toLowerCase(Locale.ROOT).replace('_', '-');
        return switch (value) {
            case "dashscope", "aliyun" -> PROTOCOL_DASHSCOPE;
            case "openai", "openai-compatible", "compatible", "openai-compat", "openai-chat", "chat" ->
                    PROTOCOL_OPENAI;
            case "responses", "openai-responses", "openai-response", "response" -> PROTOCOL_OPENAI_RESPONSES;
            case "messages", "anthropic", "anthropic-messages", "claude", "claude-messages" -> PROTOCOL_ANTHROPIC;
            default -> value;
        };
    }

    /**
     * 生成类能力只支持 dashscope 与 openai-compatible；协议未配置或写成自定义名时，按请求路径推断
     */
    public String resolve(String protocol, String path) {
        String normalized = normalize(protocol);
        if (PROTOCOL_DASHSCOPE.equals(normalized) || PROTOCOL_OPENAI.equals(normalized)) {
            return normalized;
        }
        if (StringUtils.hasText(path)) {
            String lower = path.toLowerCase(Locale.ROOT);
            if (lower.contains("/aigc/") || lower.contains("/tasks")) {
                return PROTOCOL_DASHSCOPE;
            }
            return PROTOCOL_OPENAI;
        }
        return PROTOCOL_OPENAI;
    }

    /**
     * 文本类能力的协议由接口形态（chat / responses / messages）决定
     */
    public String defaultTextProtocol(String mode) {
        return switch (normalizeMode(mode)) {
            case MODE_RESPONSES -> PROTOCOL_OPENAI_RESPONSES;
            case MODE_MESSAGES -> PROTOCOL_ANTHROPIC;
            default -> PROTOCOL_OPENAI;
        };
    }

    public String normalizeMode(String mode) {
        if (!StringUtils.hasText(mode)) {
            return MODE_CHAT;
        }
        String value = mode.trim().toLowerCase(Locale.ROOT).replace('_', '-');
        return switch (value) {
            case "responses", "response" -> MODE_RESPONSES;
            case "messages", "anthropic", "claude", "message" -> MODE_MESSAGES;
            default -> MODE_CHAT;
        };
    }

    public boolean isTextProtocol(String protocol) {
        String normalized = normalize(protocol);
        return PROTOCOL_OPENAI.equals(normalized)
                || PROTOCOL_OPENAI_RESPONSES.equals(normalized)
                || PROTOCOL_ANTHROPIC.equals(normalized);
    }

    /**
     * 能力的默认请求路径
     */
    public String defaultPath(String protocol, GenerationType type) {
        boolean dashScope = PROTOCOL_DASHSCOPE.equals(protocol);
        return switch (type) {
            case IMAGE -> dashScope
                    ? "/api/v1/services/aigc/text2image/image-synthesis"
                    : "/v1/images/generations";
            case IMAGE_EDIT -> dashScope
                    ? "/api/v1/services/aigc/image2image/image-synthesis"
                    : "/v1/images/edits";
            case VIDEO, IMAGE_TO_VIDEO, VIDEO_EDIT -> dashScope
                    ? "/api/v1/services/aigc/video-generation/video-synthesis"
                    : null;
        };
    }

    public String defaultChatPath() {
        return DEFAULT_CHAT_PATH;
    }

    /**
     * 文本接口的默认路径
     */
    public String defaultTextPath(String mode) {
        return switch (normalizeMode(mode)) {
            case MODE_RESPONSES -> DEFAULT_RESPONSES_PATH;
            case MODE_MESSAGES -> DEFAULT_MESSAGES_PATH;
            default -> DEFAULT_CHAT_PATH;
        };
    }

    public String defaultBaseUrl(String protocol) {
        return PROTOCOL_DASHSCOPE.equals(protocol) ? DEFAULT_DASHSCOPE_BASE_URL : null;
    }

    public String defaultTaskPath(String protocol) {
        return PROTOCOL_DASHSCOPE.equals(protocol) ? DEFAULT_TASK_PATH : null;
    }

    /**
     * 拼接 base-url 与 path：
     * - path 是完整 URL 时直接返回
     * - base-url 与 path 的公共路径段（如 /v1、/api/v1）只保留一份
     */
    public String join(String baseUrl, String path) {
        if (!StringUtils.hasText(path)) {
            return StringUtils.hasText(baseUrl) ? trimEndSlash(baseUrl) : null;
        }
        if (isAbsolute(path)) {
            return path.trim();
        }
        if (!StringUtils.hasText(baseUrl)) {
            return path.trim();
        }

        String base = trimEndSlash(baseUrl.trim());
        List<String> baseSegments = segments(base);
        List<String> pathSegments = segments(path);

        int overlap = 0;
        int max = Math.min(baseSegments.size(), pathSegments.size());
        for (int candidate = max; candidate > 0; candidate--) {
            boolean matched = true;
            for (int i = 0; i < candidate; i++) {
                if (!baseSegments.get(baseSegments.size() - candidate + i)
                        .equalsIgnoreCase(pathSegments.get(i))) {
                    matched = false;
                    break;
                }
            }
            if (matched) {
                overlap = candidate;
                break;
            }
        }

        StringBuilder builder = new StringBuilder(base);
        for (int i = overlap; i < pathSegments.size(); i++) {
            builder.append('/').append(pathSegments.get(i));
        }
        return builder.toString();
    }

    /**
     * 去掉 URL 中已存在的前缀，返回「根地址 + 完整路径」，供只接受 baseUrl + path 的客户端使用
     */
    public SplitUrl split(String absoluteUrl) {
        if (!StringUtils.hasText(absoluteUrl)) {
            throw new IllegalArgumentException("请求地址为空，请检查 app.ai.providers 下的 base-url 配置");
        }
        String url = absoluteUrl.trim();
        int schemeIndex = url.indexOf("://");
        if (schemeIndex < 0) {
            throw new IllegalArgumentException("请求地址缺少协议头（http/https）：" + url);
        }
        int pathIndex = url.indexOf('/', schemeIndex + 3);
        if (pathIndex < 0) {
            return new SplitUrl(url, "/");
        }
        String origin = url.substring(0, pathIndex);
        String path = url.substring(pathIndex);
        return new SplitUrl(origin, path);
    }

    private boolean isAbsolute(String value) {
        String lower = value.trim().toLowerCase(Locale.ROOT);
        return lower.startsWith("http://") || lower.startsWith("https://");
    }

    private String trimEndSlash(String url) {
        String result = url;
        while (result.endsWith("/")) {
            result = result.substring(0, result.length() - 1);
        }
        return result;
    }

    private List<String> segments(String value) {
        List<String> segments = new ArrayList<>();
        for (String segment : value.trim().split("/")) {
            if (StringUtils.hasText(segment)) {
                segments.add(segment);
            }
        }
        return segments;
    }

    public record SplitUrl(String origin, String path) {
    }
}
