package com.zhl.ai.javaaiday1.provider;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhl.ai.javaaiday1.model.TextTarget;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * @author zhl
 * @version 1.0.0
 * @Description Anthropic Messages API（Claude 及兼容网关，如 {base-url}/v1/messages），
 *              使用 x-api-key + anthropic-version 头部，响应取 content[].text
 * @createTime 2026年10月26日 17:35
 */
@Slf4j
@Component
public class AnthropicMessagesTextProvider implements TextProvider {

    private static final String ANTHROPIC_VERSION = "2023-06-01";
    private static final int DEFAULT_MAX_TOKENS = 2048;

    private final ObjectMapper objectMapper;
    private final RestClient restClient;

    public AnthropicMessagesTextProvider(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(Duration.ofSeconds(180));
        this.restClient = RestClient.builder().requestFactory(requestFactory).build();
    }

    @Override
    public String protocol() {
        return EndpointResolver.PROTOCOL_ANTHROPIC;
    }

    @Override
    public String complete(TextTarget target, String system, String user) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", target.model());
        body.put("max_tokens", DEFAULT_MAX_TOKENS);
        if (StringUtils.hasText(system)) {
            body.put("system", system);
        }
        body.put("messages", List.of(Map.of("role", "user", "content", user)));

        try {
            log.info("请求 Messages 接口：{} model={}", target.url(), target.model());
            JsonNode response = restClient.post()
                    .uri(target.url())
                    .header("x-api-key", target.provider().apiKeyOrDefault())
                    .header("anthropic-version", ANTHROPIC_VERSION)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(JsonNode.class);
            return extractText(response);
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() == 404) {
                throw new IllegalStateException("该地址未提供 Messages 接口（404）：" + target.url()
                        + "，请改用 chat / responses，或把 messages.base-url 指向支持 /v1/messages 的网关");
            }
            throw new IllegalStateException(extractErrorMessage(e.getResponseBodyAsString(), e.getMessage()));
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("调用 Messages 接口失败：" + e.getMessage(), e);
        }
    }

    private String extractText(JsonNode response) {
        if (response == null) {
            return "";
        }
        List<String> parts = new ArrayList<>();
        JsonNode content = response.path("content");
        if (content.isArray()) {
            content.forEach(part -> {
                String text = part.path("text").asText(null);
                if (StringUtils.hasText(text)) {
                    parts.add(text);
                }
            });
        }
        if (parts.isEmpty()) {
            String message = response.path("error").path("message").asText(null);
            if (StringUtils.hasText(message)) {
                throw new IllegalStateException(message);
            }
        }
        return String.join("\n", parts);
    }

    private String extractErrorMessage(String body, String fallback) {
        if (!StringUtils.hasText(body)) {
            return fallback;
        }
        try {
            JsonNode node = objectMapper.readTree(body);
            String message = node.path("error").path("message").asText(null);
            if (!StringUtils.hasText(message)) {
                message = node.path("message").asText(null);
            }
            return StringUtils.hasText(message) ? message : body;
        } catch (Exception e) {
            return body;
        }
    }
}
