package com.zhl.ai.javaaiday1.service;

import com.zhl.ai.javaaiday1.config.AiProperties;
import com.zhl.ai.javaaiday1.model.TextTarget;
import com.zhl.ai.javaaiday1.provider.EndpointResolver;
import com.zhl.ai.javaaiday1.provider.TextProvider;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import reactor.core.publisher.Flux;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * @author zhl
 * @version 1.0.0
 * @Description 多厂商文本接口注册中心：
 *              同一厂商可同时配置 chat（Chat Completions）/ responses（Responses API）/ messages（Messages API），
 *              三者可以使用不同的地址与模型，调用时按 mode 路由；端点解析规则与生成能力一致
 * @createTime 2026年10月26日 14:50
 */
@Slf4j
@Service
public class ChatModelRegistry {

    private final AiProperties properties;

    private final EndpointResolver resolver;

    private final Map<String, TextProvider> protocols = new LinkedHashMap<>();

    public ChatModelRegistry(AiProperties properties, EndpointResolver resolver, List<TextProvider> textProviders) {
        this.properties = properties;
        this.resolver = resolver;
        textProviders.forEach(provider -> protocols.put(provider.protocol(), provider));
        log.info("已注册的文本协议实现：{}", protocols.keySet());
    }

    /**
     * 同步对话
     *
     * @param providerId 厂商标识，为空使用默认厂商
     * @param mode       chat | responses | messages，为空使用厂商默认接口
     * @param model      模型，为空使用该接口的默认模型
     */
    public String complete(String system, String user, String providerId, String mode, String model) {
        Resolved resolved = resolve(providerId, mode, model);
        return resolved.provider().complete(resolved.target(), system, user);
    }

    /**
     * 同步对话（使用默认文本接口）
     */
    public String complete(String system, String user, String providerId, String model) {
        return complete(system, user, providerId, null, model);
    }

    /**
     * 流式对话（responses / messages 暂为一次性返回）
     */
    public Flux<String> stream(String system, String user, String providerId, String mode, String model) {
        Resolved resolved = resolve(providerId, mode, model);
        return resolved.provider().stream(resolved.target(), system, user);
    }

    /**
     * 是否存在可用的文本模型（用于意图识别，没有时退化为规则判断）
     */
    public boolean hasUsableTextModel() {
        return properties.getProviders().values().stream()
                .anyMatch(provider -> provider.isReady() && !provider.textModes().isEmpty());
    }

    /**
     * 解析厂商、接口形态、模型与请求地址
     */
    public Resolved resolve(String providerId, String mode, String model) {
        AiProperties.Provider config = properties.provider(providerId);
        String resolvedMode = resolver.normalizeMode(mode);
        if (!config.textModes().contains(resolvedMode) && !StringUtils.hasText(model)) {
            resolvedMode = config.defaultTextMode();
        }

        AiProperties.Chat modeConfig = config.textMode(resolvedMode);
        String resolvedModel = StringUtils.hasText(model) ? model : config.textModel(modeConfig);
        if (!StringUtils.hasText(resolvedModel)) {
            throw new IllegalArgumentException("厂商 [" + providerId(config) + "] 的 " + resolvedMode
                    + " 接口未配置模型，请在 app.ai.providers." + providerId(config) + "." + resolvedMode
                    + " 下补充 default-model / models");
        }

        String protocol = resolveProtocol(modeConfig, resolvedMode);
        TextProvider provider = protocols.get(protocol);
        if (provider == null) {
            throw new IllegalStateException("文本协议 [" + protocol + "] 没有对应实现，已支持：" + protocols.keySet());
        }

        String url = buildUrl(config, modeConfig, protocol, resolvedMode);
        TextTarget target = new TextTarget(resolvedMode, protocol, resolvedModel, url, config);
        log.debug("解析文本目标 provider={} mode={} protocol={} model={} url={}",
                providerId(config), resolvedMode, protocol, resolvedModel, url);
        return new Resolved(provider, target, resolvedMode, resolvedModel, providerId(config));
    }

    /**
     * 解析文本接口地址，供能力清单展示与排查；异常时返回 null
     */
    public String textUrl(AiProperties.Provider config, String mode) {
        String normalizedMode = resolver.normalizeMode(mode);
        AiProperties.Chat modeConfig = config.textMode(normalizedMode);
        String protocol = resolveProtocol(modeConfig, normalizedMode);
        try {
            return buildUrl(config, modeConfig, protocol, normalizedMode);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 获取某个接口形态实际使用的文本协议
     */
    public String textProtocol(AiProperties.Provider config, String mode) {
        String normalizedMode = resolver.normalizeMode(mode);
        return resolveProtocol(config.textMode(normalizedMode), normalizedMode);
    }

    private String buildUrl(AiProperties.Provider config, AiProperties.Chat modeConfig,
                            String protocol, String mode) {
        String baseUrl = firstText(modeConfig.getBaseUrl(), config.getBaseUrl(), resolver.defaultBaseUrl(protocol));
        String path = firstText(modeConfig.getPath(), resolver.defaultTextPath(mode));
        String url = resolver.join(baseUrl, path);
        if (!StringUtils.hasText(url)) {
            throw new IllegalArgumentException("厂商 [" + providerId(config) + "] 的 " + mode
                    + " 接口缺少请求地址，请检查 base-url / path");
        }
        return url;
    }

    private String resolveProtocol(AiProperties.Chat modeConfig, String mode) {
        // 文本接口的协议默认由接口形态决定，只有显式写了已知文本协议时才覆盖
        if (StringUtils.hasText(modeConfig.getProtocol())) {
            String declared = resolver.normalize(modeConfig.getProtocol());
            if (resolver.isTextProtocol(declared)) {
                return declared;
            }
        }
        return resolver.defaultTextProtocol(mode);
    }

    private String providerId(AiProperties.Provider config) {
        return properties.getProviders().entrySet().stream()
                .filter(entry -> entry.getValue() == config)
                .map(Map.Entry::getKey)
                .findFirst()
                .orElse(config.getDefaultProtocol());
    }

    private String firstText(String... values) {
        for (String value : values) {
            if (StringUtils.hasText(value)) {
                return value;
            }
        }
        return null;
    }

    /** 解析结果 */
    public record Resolved(TextProvider provider, TextTarget target, String mode, String model, String providerId) {
    }
}
