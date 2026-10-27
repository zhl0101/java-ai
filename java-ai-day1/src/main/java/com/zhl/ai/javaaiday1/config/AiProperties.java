package com.zhl.ai.javaaiday1.config;

import lombok.Data;
import lombok.EqualsAndHashCode;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * @author zhl
 * @version 1.0.0
 * @Description 多厂商模型注册表配置（前缀 app.ai）
 *              端点配置细化到「能力」甚至「模型」级别：同一厂商的文生图、图生图、文生视频等
 *              可以各自使用不同的域名与路径（如百炼 MaaS 专属域名 + 原生 DashScope 域名混用）。
 *              新增厂商只需在 application.yaml 的 app.ai.providers 下增加一段配置，无需改动 Java 代码。
 * @createTime 2026年10月26日 14:20
 */
@Data
@Component
@ConfigurationProperties(prefix = "app.ai")
public class AiProperties {

    /** 默认厂商，接口未显式指定时使用 */
    private String defaultProvider = "dashscope";

    /** 生成结果对外访问地址，用于拼接图片/视频的可预览 URL */
    private String publicBaseUrl = "http://localhost:9876";

    /** 厂商注册表：key 为厂商标识（如 dashscope、openai、deepseek） */
    private Map<String, Provider> providers = new LinkedHashMap<>();

    /** 生成结果与上传素材的存储配置 */
    private Media media = new Media();

    /**
     * 按 id 获取厂商配置，id 为空时回退到默认厂商
     */
    public Provider provider(String id) {
        String target = StringUtils.hasText(id) ? id : defaultProvider;
        Provider provider = providers.get(target);
        if (provider == null) {
            throw new IllegalArgumentException("未找到厂商配置 [" + target + "]，可选厂商：" + providers.keySet());
        }
        if (!provider.isEnabled()) {
            throw new IllegalArgumentException("厂商 [" + target + "] 已被禁用，请在 application.yaml 中开启");
        }
        return provider;
    }

    /**
     * 在注册表中查找第一个满足条件的可用厂商
     */
    public Provider firstAvailable(Predicate<Provider> predicate) {
        Provider def = providers.get(defaultProvider);
        if (def != null && def.isEnabled() && predicate.test(def)) {
            return def;
        }
        return providers.values().stream()
                .filter(Provider::isEnabled)
                .filter(predicate)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("没有可用的厂商配置，请检查 app.ai.providers"));
    }

    @Data
    public static class Provider {

        private boolean enabled = true;

        private String apiKey;

        /** 允许空 key，本地 Ollama 等场景使用 */
        private boolean allowEmptyKey = false;

        /** 厂商默认协议：dashscope（原生协议）| openai-compatible（OpenAI 兼容协议），能力下可单独覆盖 */
        private String defaultProtocol = "openai-compatible";

        /** 兜底基础地址：能力未配置 base-url 时使用 */
        private String baseUrl;

        private Chat chat = new Chat();

        /** OpenAI Responses API 形态的文本接口（可单独配置地址与模型） */
        private Chat responses = new Chat();

        /** Anthropic Messages API 形态的文本接口（可单独配置地址与模型） */
        private Chat messages = new Chat();

        private Image image = new Image();

        private Video video = new Video();

        /** 是否具备可用凭据 */
        public boolean isReady() {
            return enabled && (StringUtils.hasText(apiKey) || allowEmptyKey);
        }

        public String apiKeyOrDefault() {
            return StringUtils.hasText(apiKey) ? apiKey : "not-required";
        }

        public String defaultChatModel() {
            return textModel(chat);
        }

        /**
         * 按接口形态获取文本配置：chat（Chat Completions）/ responses / messages
         */
        public Chat textMode(String mode) {
            if ("responses".equalsIgnoreCase(mode)) {
                return responses;
            }
            if ("messages".equalsIgnoreCase(mode)) {
                return messages;
            }
            return chat;
        }

        /**
         * 取该文本接口的默认模型（没写 default-model 时用 models 的第一个）
         */
        public String textModel(Chat mode) {
            if (mode == null) {
                return null;
            }
            if (StringUtils.hasText(mode.getDefaultModel())) {
                return mode.getDefaultModel();
            }
            return mode.getModels().isEmpty() ? null : mode.getModels().get(0);
        }

        /**
         * 已配置模型的文本接口列表，按 chat -> responses -> messages 顺序
         */
        public List<String> textModes() {
            List<String> modes = new ArrayList<>();
            if (StringUtils.hasText(textModel(chat))) {
                modes.add("chat");
            }
            if (StringUtils.hasText(textModel(responses))) {
                modes.add("responses");
            }
            if (StringUtils.hasText(textModel(messages))) {
                modes.add("messages");
            }
            return modes;
        }

        /**
         * 默认文本接口：优先 chat，其次 responses，最后 messages
         */
        public String defaultTextMode() {
            List<String> modes = textModes();
            return modes.isEmpty() ? "chat" : modes.get(0);
        }
    }

    /**
     * 端点配置：不同能力可以完全不同的协议/域名/路径
     */
    @Data
    public static class Endpoint {

        /** 协议：dashscope | openai-compatible */
        private String protocol;

        /** 基础地址，如 https://dashscope.aliyuncs.com，也可直接写带前缀的形式 */
        private String baseUrl;

        /** 请求路径，如 /api/v1/services/aigc/text2image/image-synthesis；也可以直接写完整 URL */
        private String path;

        /** 异步任务查询路径，支持 {taskId}、{task_id}、{video_id}、{VIDEO_ID} 等占位符，如 /api/v1/tasks/{taskId} */
        private String taskPath;

        /**
         * 附加请求字段：原样合并进厂商请求体，用于传递厂商私有参数（如 mode、aspect_ratio、size=720P），
         * key 含 . 时按层级展开（如 extra_body.response_format）；优先级高于适配层生成的同名字段
         */
        private Map<String, Object> extra = new LinkedHashMap<>();
    }

    @Data
    @EqualsAndHashCode(callSuper = true)
    public static class Chat extends Endpoint {
        private String defaultModel;
        private List<String> models = new ArrayList<>();
    }

    @Data
    @EqualsAndHashCode(callSuper = true)
    public static class Image extends Endpoint {
        private boolean enabled = true;
        private String defaultModel;
        private List<String> models = new ArrayList<>();
        /** 图片编辑（P图）专用端点与模型 */
        private Mode edit;
        /** 按模型覆盖端点：key 为模型名 */
        private Map<String, Endpoint> overrides = new LinkedHashMap<>();
    }

    @Data
    @EqualsAndHashCode(callSuper = true)
    public static class Video extends Endpoint {
        private boolean enabled = true;
        private String defaultModel;
        private List<String> models = new ArrayList<>();
        /** 图生视频专用端点与模型 */
        private Mode imageToVideo;
        /** 视频编辑（P视频）专用端点与模型 */
        private Mode edit;
        /** 按模型覆盖端点：key 为模型名 */
        private Map<String, Endpoint> overrides = new LinkedHashMap<>();
    }

    /**
     * 细化能力的端点（图片编辑 / 图生视频 / 视频编辑）
     */
    @Data
    @EqualsAndHashCode(callSuper = true)
    public static class Mode extends Endpoint {
        private String model;
        /** 厂商的功能参数，如 description_edit、video_repainting */
        private String function;
    }

    @Data
    public static class Media {
        /** 本地存储根目录，生成结果与上传素材都保存在这里 */
        private String storageDir = "./data";
        /** 生成任务记录目录：单独存放，勿放在 storage-dir 下，避免被静态资源映射直接访问 */
        private String taskStoreDir = "./tasks";
        /** 静态资源访问前缀，对应 {publicBaseUrl}{urlPrefix}/** */
        private String urlPrefix = "/files";
        /** 上传图片传给厂商的方式：base64（本地开发）| url（需要公网可访问） */
        private String imageSourceMode = "base64";
        /**
         * 同一任务向厂商查询状态的最小间隔（秒）。实测视频任务排队 + 生成常需 5~10 分钟，
         * 间隔过小会频繁打到厂商并触发频控；前端多标签页轮询也会被这个值合并
         */
        private int minQueryIntervalSeconds = 10;
        /** 厂商返回队列满 / 限流等临时错误时，首次失败后最多重试的次数（0 关闭） */
        private int submitRetries = 3;
        /** 首次重试间隔（毫秒），后续按 2 倍递增 */
        private long submitRetryDelayMs = 5000;
        /** 重试仍遇队列满时，任务保持 PENDING 在后台排队重提的最长时长（毫秒），0 表示不排队 */
        private long queueRetryWindowMs = 600_000;
        /** 后台排队重提的间隔（毫秒） */
        private long queueRetryDelayMs = 20_000;
    }
}
