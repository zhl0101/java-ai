package com.zhl.ai.javaaiday1.provider;

import com.zhl.ai.javaaiday1.model.TextTarget;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.api.OpenAiApi;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;
import reactor.core.publisher.Flux;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * @author zhl
 * @version 1.0.0
 * @Description OpenAI Chat Completions 文本协议（兼容 DeepSeek、千问兼容模式、智谱、Moonshot、Ollama 等），
 *              支持流式输出；ChatClient 按「地址 + 模型」缓存
 * @createTime 2026年10月26日 17:25
 */
@Slf4j
@Component
public class OpenAiChatTextProvider implements TextProvider {

    private final EndpointResolver resolver;

    private final Map<String, ChatClient> cache = new ConcurrentHashMap<>();

    public OpenAiChatTextProvider(EndpointResolver resolver) {
        this.resolver = resolver;
    }

    @Override
    public String protocol() {
        return EndpointResolver.PROTOCOL_OPENAI;
    }

    @Override
    public String complete(TextTarget target, String system, String user) {
        ChatClient.ChatClientRequestSpec spec = client(target).prompt();
        if (StringUtils.hasText(system)) {
            spec = spec.system(system);
        }
        return spec.user(user).call().content();
    }

    @Override
    public Flux<String> stream(TextTarget target, String system, String user) {
        ChatClient.ChatClientRequestSpec spec = client(target).prompt();
        if (StringUtils.hasText(system)) {
            spec = spec.system(system);
        }
        return spec.user(user).stream().content();
    }

    private ChatClient client(TextTarget target) {
        String cacheKey = target.url() + "::" + target.model();
        return cache.computeIfAbsent(cacheKey, key -> builder(target).build());
    }

    /**
     * 按解析出的文本目标构建 ChatClient.Builder，供需要自定义默认配置（系统提示词、工具回调、记忆等）的场景复用；
     * 调用方自行 build()，避免与缓存中的无状态 ChatClient 混用
     */
    public ChatClient.Builder builder(TextTarget target) {
        EndpointResolver.SplitUrl split = resolver.split(target.url());

        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(Duration.ofSeconds(180));

        OpenAiApi openAiApi = OpenAiApi.builder()
                .baseUrl(split.origin())
                .apiKey(target.provider().apiKeyOrDefault())
                .completionsPath(split.path())
                .restClientBuilder(RestClient.builder().requestFactory(requestFactory))
                .build();

        OpenAiChatModel chatModel = OpenAiChatModel.builder()
                .openAiApi(openAiApi)
                .defaultOptions(OpenAiChatOptions.builder()
                        .model(target.model())
                        .temperature(0.7)
                        .build())
                .build();

        log.info("已创建对话客户端：{} model={}", split.origin() + split.path(), target.model());
        return ChatClient.builder(chatModel);
    }
}
