package com.zhl.ai.javaaiday1.provider;

import com.zhl.ai.javaaiday1.config.AiProperties;
import com.zhl.ai.javaaiday1.model.GenerationType;
import com.zhl.ai.javaaiday1.model.MediaTarget;
import com.zhl.ai.javaaiday1.model.ProviderInfo;
import com.zhl.ai.javaaiday1.model.UrlTemplate;
import com.zhl.ai.javaaiday1.service.ChatModelRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * @author zhl
 * @version 1.0.0
 * @Description 厂商能力注册中心：
 *              按「能力 -> 模型」逐级解析协议、域名与路径，同一个厂商的不同能力可以使用完全不同的地址，
 *              例如对话走百炼 MaaS 专属域名、出图走兼容模式、出视频走原生异步接口，都由配置决定；
 *              协议未配置或写成厂商自定义名时，按请求路径自动推断
 * @createTime 2026年10月26日 16:20
 */
@Slf4j
@Service
public class MediaProviderRegistry {

    private final AiProperties properties;

    private final EndpointResolver resolver;

    private final ChatModelRegistry chatModelRegistry;

    private final Map<String, MediaProvider> protocols = new LinkedHashMap<>();

    public MediaProviderRegistry(AiProperties properties, EndpointResolver resolver,
                                 ChatModelRegistry chatModelRegistry, List<MediaProvider> mediaProviders) {
        this.properties = properties;
        this.resolver = resolver;
        this.chatModelRegistry = chatModelRegistry;
        mediaProviders.forEach(provider -> protocols.put(provider.protocol(), provider));
        log.info("已注册的生成协议实现：{}", protocols.keySet());
    }

    /**
     * 解析厂商、协议实现、模型与请求地址
     */
    public Resolved resolve(String providerId, GenerationType type, String model) {
        AiProperties.Provider config = findProvider(providerId, type);
        checkAbility(config, type);

        Endpoints endpoints = compute(config, type, model);
        if (!StringUtils.hasText(endpoints.model())) {
            throw new IllegalArgumentException("厂商 [" + providerId(config) + "] 未配置「" + label(type)
                    + "」模型，请在 application.yaml 的 " + configPath(type) + " 下补充 model");
        }
        if (!StringUtils.hasText(endpoints.url())) {
            throw new IllegalArgumentException("厂商 [" + providerId(config) + "] 的「" + label(type)
                    + "」缺少请求地址，请检查 " + configPath(type) + " 下的 base-url / path");
        }

        MediaProvider provider = protocols.get(endpoints.protocol());
        if (provider == null) {
            throw new IllegalStateException("协议 [" + endpoints.protocol() + "] 没有对应实现，已支持："
                    + protocols.keySet() + "，请检查 " + configPath(type) + ".protocol");
        }
        if (!provider.supports(type)) {
            throw new IllegalArgumentException("协议 [" + endpoints.protocol() + "] 不支持「" + label(type)
                    + "」，请更换厂商或协议");
        }

        MediaTarget target = new MediaTarget(type, endpoints.protocol(), endpoints.model(),
                endpoints.url(), endpoints.taskUrl(), config, endpoints.extra());
        log.debug("解析生成目标 provider={} type={} protocol={} model={} url={}",
                providerId(config), type, endpoints.protocol(), endpoints.model(), endpoints.url());
        return new Resolved(provider, target, endpoints.model(), providerId(config),
                modeOf(config, type) == null ? null : modeOf(config, type).getFunction());
    }

    /**
     * 列出所有厂商能力，供前端下拉选择与排查
     */
    public List<ProviderInfo> listProviders() {
        List<ProviderInfo> infos = new ArrayList<>();
        properties.getProviders().forEach((id, config) -> infos.add(new ProviderInfo(
                id,
                resolver.normalize(config.getDefaultProtocol()),
                config.isEnabled(),
                config.isReady(),
                textModesOf(config),
                config.getChat().getModels(),
                config.defaultChatModel(),
                config.getImage().getModels(),
                config.getImage().getDefaultModel(),
                config.getImage().getEdit() == null ? null : config.getImage().getEdit().getModel(),
                config.getVideo().getModels(),
                config.getVideo().getDefaultModel(),
                config.getVideo().getImageToVideo() == null ? null : config.getVideo().getImageToVideo().getModel(),
                config.getVideo().getEdit() == null ? null : config.getVideo().getEdit().getModel(),
                new ProviderInfo.Urls(
                        chatModelRegistry.textUrl(config, EndpointResolver.MODE_CHAT),
                        chatModelRegistry.textUrl(config, EndpointResolver.MODE_RESPONSES),
                        chatModelRegistry.textUrl(config, EndpointResolver.MODE_MESSAGES),
                        mediaUrl(config, GenerationType.IMAGE),
                        mediaUrl(config, GenerationType.IMAGE_EDIT),
                        mediaUrl(config, GenerationType.VIDEO),
                        mediaUrl(config, GenerationType.IMAGE_TO_VIDEO),
                        mediaUrl(config, GenerationType.VIDEO_EDIT),
                        safeTaskUrl(config)
                )
        )));
        return infos;
    }

    /**
     * 已配置模型的文本接口（chat / responses / messages）
     */
    private List<ProviderInfo.TextModeInfo> textModesOf(AiProperties.Provider config) {
        List<ProviderInfo.TextModeInfo> modes = new ArrayList<>();
        for (String mode : config.textModes()) {
            AiProperties.Chat modeConfig = config.textMode(mode);
            modes.add(new ProviderInfo.TextModeInfo(
                    mode,
                    chatModelRegistry.textProtocol(config, mode),
                    config.textModel(modeConfig),
                    modeConfig.getModels(),
                    chatModelRegistry.textUrl(config, mode)));
        }
        return modes;
    }

    private String mediaUrl(AiProperties.Provider config, GenerationType type) {
        try {
            // 能力未开启或未配置模型时不展示地址，避免给出误导性的默认值
            if (!supportsType(config, type)) {
                return null;
            }
            Endpoints endpoints = compute(config, type, null);
            return StringUtils.hasText(endpoints.model()) ? endpoints.url() : null;
        } catch (Exception e) {
            return null;
        }
    }

    private String safeTaskUrl(AiProperties.Provider config) {
        try {
            if (!config.getVideo().isEnabled()) {
                return null;
            }
            return compute(config, GenerationType.VIDEO, null).taskUrl();
        } catch (Exception e) {
            return null;
        }
    }

    public String chatUrl(AiProperties.Provider config) {
        return chatModelRegistry.textUrl(config, EndpointResolver.MODE_CHAT);
    }

    /**
     * 逐级解析端点：模型覆盖 > 细分能力（编辑/图生视频）> 能力 > 厂商 > 协议默认
     */
    private Endpoints compute(AiProperties.Provider config, GenerationType type, String requestedModel) {
        AiProperties.Endpoint capability = type.isVideo() ? config.getVideo() : config.getImage();
        AiProperties.Mode mode = modeOf(config, type);
        String model = firstText(requestedModel, resolveModel(config, type, mode));
        AiProperties.Endpoint override = overrideOf(config, type, model);

        // 先确定路径，再定协议：协议未配置或写成厂商自定义名时，按路径特征（/aigc/ 等）推断
        String configuredPath = firstText(
                override == null ? null : override.getPath(),
                mode == null ? null : mode.getPath(),
                isPrimary(type) ? capability.getPath() : null);

        String declaredProtocol = firstText(
                override == null ? null : override.getProtocol(),
                mode == null ? null : mode.getProtocol(),
                capability.getProtocol(),
                config.getDefaultProtocol());

        String protocol = StringUtils.hasText(configuredPath)
                ? resolver.resolve(declaredProtocol, configuredPath)
                : resolver.normalize(declaredProtocol);

        String baseUrl = firstText(
                override == null ? null : override.getBaseUrl(),
                mode == null ? null : mode.getBaseUrl(),
                capability.getBaseUrl(),
                config.getBaseUrl(),
                resolver.defaultBaseUrl(protocol));

        // 主能力（文生图/文生视频）才使用能力级 path，细分能力只在自身配置或默认路径中取，避免误用主能力地址
        String path = StringUtils.hasText(configuredPath)
                ? configuredPath
                : resolver.defaultPath(protocol, type);

        String taskPath = firstText(
                override == null ? null : override.getTaskPath(),
                mode == null ? null : mode.getTaskPath(),
                capability.getTaskPath(),
                resolver.defaultTaskPath(protocol));

        String url = StringUtils.hasText(path) ? resolver.join(baseUrl, path) : null;
        String taskUrl = StringUtils.hasText(taskPath) ? resolver.join(baseUrl, taskPath) : null;
        // 模型名在解析阶段即可确定，先把 {model} / {models} 填进地址；任务号留到轮询时再替换
        Map<String, String> modelVariables = modelVariables(model);
        url = UrlTemplate.fill(url, modelVariables);
        taskUrl = UrlTemplate.fill(taskUrl, modelVariables);
        Map<String, Object> extra = mergeExtra(capability.getExtra(),
                mode == null ? null : mode.getExtra(),
                override == null ? null : override.getExtra());
        return new Endpoints(protocol, model, url, taskUrl, extra);
    }

    /**
     * 地址模板中的模型占位符：{model}、{models}、{model_name} 均指当前模型
     */
    private Map<String, String> modelVariables(String model) {
        if (!StringUtils.hasText(model)) {
            return Map.of();
        }
        Map<String, String> variables = new LinkedHashMap<>();
        for (String alias : List.of("model", "models", "model_name", "modelname")) {
            variables.put(alias, model);
        }
        return variables;
    }

    /**
     * 附加请求字段按「能力 → 细分能力 → 模型覆盖」逐级合并，越具体的优先级越高
     */
    private Map<String, Object> mergeExtra(Map<String, Object>... extras) {
        Map<String, Object> merged = new LinkedHashMap<>();
        for (Map<String, Object> extra : extras) {
            if (extra != null && !extra.isEmpty()) {
                merged.putAll(extra);
            }
        }
        return merged;
    }

    private AiProperties.Endpoint overrideOf(AiProperties.Provider config, GenerationType type, String model) {
        if (!StringUtils.hasText(model)) {
            return null;
        }
        Map<String, AiProperties.Endpoint> overrides = type.isVideo()
                ? config.getVideo().getOverrides() : config.getImage().getOverrides();
        return overrides == null ? null : overrides.get(model);
    }

    private AiProperties.Mode modeOf(AiProperties.Provider config, GenerationType type) {
        return switch (type) {
            case IMAGE -> null;
            case IMAGE_EDIT -> config.getImage().getEdit();
            case VIDEO -> null;
            case IMAGE_TO_VIDEO -> config.getVideo().getImageToVideo();
            case VIDEO_EDIT -> config.getVideo().getEdit();
        };
    }

    private String resolveModel(AiProperties.Provider config, GenerationType type, AiProperties.Mode mode) {
        return switch (type) {
            case IMAGE -> firstText(config.getImage().getDefaultModel(), firstOrNull(config.getImage().getModels()));
            case IMAGE_EDIT -> mode == null ? null : mode.getModel();
            case VIDEO -> firstText(config.getVideo().getDefaultModel(), firstOrNull(config.getVideo().getModels()));
            case IMAGE_TO_VIDEO, VIDEO_EDIT -> mode == null ? null : mode.getModel();
        };
    }

    private boolean isPrimary(GenerationType type) {
        return type == GenerationType.IMAGE || type == GenerationType.VIDEO;
    }

    private AiProperties.Provider findProvider(String providerId, GenerationType type) {
        AiProperties.Provider provider = StringUtils.hasText(providerId)
                ? properties.provider(providerId)
                : properties.firstAvailable(config -> supportsType(config, type));
        checkAbility(provider, type);
        return provider;
    }

    private void checkAbility(AiProperties.Provider config, GenerationType type) {
        if (type.isVideo() && !config.getVideo().isEnabled()) {
            throw new IllegalArgumentException("厂商 [" + providerId(config) + "] 未开启视频生成能力（video.enabled）");
        }
        if (!type.isVideo() && !config.getImage().isEnabled()) {
            throw new IllegalArgumentException("厂商 [" + providerId(config) + "] 未开启图片生成能力（image.enabled）");
        }
    }

    private boolean supportsType(AiProperties.Provider config, GenerationType type) {
        return type.isVideo() ? config.getVideo().isEnabled() : config.getImage().isEnabled();
    }

    private String providerId(AiProperties.Provider config) {
        return properties.getProviders().entrySet().stream()
                .filter(entry -> entry.getValue() == config)
                .map(Map.Entry::getKey)
                .findFirst()
                .orElse(config.getDefaultProtocol());
    }

    private String firstOrNull(List<String> models) {
        return models == null || models.isEmpty() ? null : models.get(0);
    }

    private String firstText(String... values) {
        for (String value : values) {
            if (StringUtils.hasText(value)) {
                return value;
            }
        }
        return null;
    }

    private String configPath(GenerationType type) {
        return switch (type) {
            case IMAGE -> "app.ai.providers.<id>.image";
            case IMAGE_EDIT -> "app.ai.providers.<id>.image.edit";
            case VIDEO -> "app.ai.providers.<id>.video";
            case IMAGE_TO_VIDEO -> "app.ai.providers.<id>.video.image-to-video";
            case VIDEO_EDIT -> "app.ai.providers.<id>.video.edit";
        };
    }

    private String label(GenerationType type) {
        return switch (type) {
            case IMAGE -> "文生图";
            case IMAGE_EDIT -> "图片编辑(P图)";
            case VIDEO -> "文生视频";
            case IMAGE_TO_VIDEO -> "图生视频";
            case VIDEO_EDIT -> "视频编辑(P视频)";
        };
    }

    /** 解析结果：协议实现 + 请求目标 + 模型 + 厂商标识 + 功能参数 */
    public record Resolved(MediaProvider provider, MediaTarget target, String model,
                           String providerId, String function) {
    }

    /** 解析后的端点信息 */
    private record Endpoints(String protocol, String model, String url, String taskUrl,
                             Map<String, Object> extra) {
    }
}
