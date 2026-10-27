package com.zhl.ai.javaaiday1.controller;

import com.zhl.ai.javaaiday1.model.ProviderInfo;
import com.zhl.ai.javaaiday1.provider.EndpointResolver;
import com.zhl.ai.javaaiday1.provider.MediaProviderRegistry;
import com.zhl.ai.javaaiday1.service.ChatModelRegistry;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * @author zhl
 * @version 1.0.0
 * @Description 多厂商模型统一入口：查询可用厂商/模型/各能力地址，并按厂商 + 接口形态调用文本模型
 * @createTime 2026年10月26日 15:15
 */
@RestController
@RequestMapping("/ai")
public class MultiModelController {

    private final ChatModelRegistry chatModelRegistry;

    private final MediaProviderRegistry mediaProviderRegistry;

    private final EndpointResolver resolver;

    public MultiModelController(ChatModelRegistry chatModelRegistry,
                                MediaProviderRegistry mediaProviderRegistry,
                                EndpointResolver resolver) {
        this.chatModelRegistry = chatModelRegistry;
        this.mediaProviderRegistry = mediaProviderRegistry;
        this.resolver = resolver;
    }

    /**
     * 查看所有厂商及其具备的能力（文本接口 / 出图 / 修图 / 视频模型）与实际请求地址
     */
    @GetMapping("/providers")
    public List<ProviderInfo> providers() {
        return mediaProviderRegistry.listProviders();
    }

    /**
     * 指定厂商 + 接口形态 + 模型的同步对话
     *
     * @param mode chat（Chat Completions，默认）| responses（Responses API）| messages（Messages API）
     */
    @GetMapping("/provider/chat")
    public Map<String, String> chat(@RequestParam String msg,
                                    @RequestParam(required = false) String provider,
                                    @RequestParam(required = false) String model,
                                    @RequestParam(required = false) String system,
                                    @RequestParam(required = false) String mode) {
        ChatModelRegistry.Resolved resolved = chatModelRegistry.resolve(provider, mode, model);
        String content = resolved.provider().complete(resolved.target(), system, msg);

        Map<String, String> result = new LinkedHashMap<>();
        result.put("provider", resolved.providerId());
        result.put("mode", resolved.mode());
        result.put("protocol", resolved.target().protocol());
        result.put("model", resolved.model());
        result.put("url", resolved.target().url());
        result.put("content", content == null ? "" : content);
        return result;
    }

    /**
     * 指定厂商 + 接口形态 + 模型的流式对话（SSE）
     */
    @GetMapping(value = "/provider/chat/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<String> streamChat(@RequestParam String msg,
                                   @RequestParam(required = false) String provider,
                                   @RequestParam(required = false) String model,
                                   @RequestParam(required = false) String system,
                                   @RequestParam(required = false) String mode) {
        return chatModelRegistry.stream(system, msg, provider, resolver.normalizeMode(mode), model);
    }
}
