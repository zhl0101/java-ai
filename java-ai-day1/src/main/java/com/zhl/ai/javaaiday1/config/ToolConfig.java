package com.zhl.ai.javaaiday1.config;

import com.zhl.ai.javaaiday1.provider.EndpointResolver;
import com.zhl.ai.javaaiday1.provider.OpenAiChatTextProvider;
import com.zhl.ai.javaaiday1.service.CalculatorToolService;
import com.zhl.ai.javaaiday1.service.ChatModelRegistry;
import com.zhl.ai.javaaiday1.service.TimeToolService;
import com.zhl.ai.javaaiday1.service.WeatherService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * @author zhl
 * @version 1.0.0
 * @Description TODO
 * @createTime 2026年05月11日 16:49
 */
@Slf4j
@Configuration
public class ToolConfig {

    /**
     * 全局 ChatClient：按 app.ai.providers 中默认厂商的 chat 配置（OpenAI 兼容协议）构建。
     * <p>
     * 不要再用自动配置的 {@code ChatClient.Builder}：它绑定的是 DashScopeChatModel，固定走 DashScope 原生协议
     * （/api/v1/services/aigc/text-generation/generation），而 Agnes 等网关只提供 /v1/chat/completions，
     * 于是 Agnes 的 key 会被发往阿里云 DashScope，返回 HTTP 401 InvalidApiKey。
     */
    @Bean
    public ChatClient chatClient(ChatModelRegistry chatModelRegistry,
                                 OpenAiChatTextProvider openAiChatTextProvider,
                                 TimeToolService timeTool,
                                 CalculatorToolService calculatorTool,
                                 WeatherService weather) {
        ChatModelRegistry.Resolved resolved = chatModelRegistry.resolve(null, null, null);

        // ChatClient 仅支持 OpenAI 兼容的 chat 接口，避免配置了其它协议的厂商时静默走错协议
        if (!EndpointResolver.PROTOCOL_OPENAI.equals(resolved.target().protocol())) {
            throw new IllegalStateException("ChatClient 仅支持 OpenAI 兼容的 chat 接口，厂商 ["
                    + resolved.providerId() + "] 解析出的协议为 " + resolved.target().protocol());
        }

        // 将两个工具服务中的 @Tool 方法转换为 ToolCallback 数组
        ToolCallback[] toolCallbacks = MethodToolCallbackProvider.builder()
                .toolObjects(timeTool, calculatorTool, weather)
                .build().getToolCallbacks();

        log.info("全局 ChatClient 已绑定：provider={} mode={} model={} url={}",
                resolved.providerId(), resolved.mode(), resolved.model(), resolved.target().url());

        return openAiChatTextProvider.builder(resolved.target())
                .defaultToolCallbacks(toolCallbacks)
                .build();
    }
}