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
 * @Description OpenAI Responses API（如 {base-url}/compatible-mode/v1/responses）。
 *              请求体使用 instructions + input，响应兼容 output_text 与 output[].content[].text 两种结构
 * @createTime 2026年10月26日 17:30
 */
@Slf4j
@Component
public class OpenAiResponsesTextProvider implements TextProvider {

    private final ObjectMapper objectMapper;
    private final RestClient restClient;

    public OpenAiResponsesTextProvider(ObjectMapper objectMapper) {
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
        return EndpointResolver.PROTOCOL_OPENAI_RESPONSES;
    }

    @Override
    public String complete(TextTarget target, String system, String user) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", target.model());
        if (StringUtils.hasText(system)) {
            body.put("instructions", system);
        }
        body.put("input", user);

        try {
            log.info("请求 Responses 接口：{} model={}", target.url(), target.model());
            JsonNode response = restClient.post()
                    .uri(target.url())
                    .header("Authorization", "Bearer " + target.provider().apiKeyOrDefault())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(JsonNode.class);
            return extractText(response);
        } catch (RestClientResponseException e) {
            throw new IllegalStateException(extractErrorMessage(e.getResponseBodyAsString(), e.getMessage()));
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("调用 Responses 接口失败：" + e.getMessage(), e);
        }
    }

    private String extractText(JsonNode response) {
        if (response == null) {
            return "";
        }
        String outputText = response.path("output_text").asText(null);
        if (StringUtils.hasText(outputText)) {
            return outputText;
        }
        // 推理模型的 output 里同时包含 reasoning 与 message，只收集最终输出文本
        List<String> outputParts = new ArrayList<>();
        List<String> otherParts = new ArrayList<>();
        JsonNode output = response.path("output");
        if (output.isArray()) {
            output.forEach(item -> {
                if ("reasoning".equals(item.path("type").asText())) {
                    return;
                }
                JsonNode content = item.path("content");
                if (!content.isArray()) {
                    return;
                }
                content.forEach(part -> {
                    String type = part.path("type").asText("");
                    String text = part.path("text").asText(null);
                    if (!StringUtils.hasText(text) || type.endsWith("reasoning_text")) {
                        return;
                    }
                    if ("output_text".equals(type)) {
                        outputParts.add(text);
                    } else {
                        otherParts.add(text);
                    }
                });
            });
        }
        if (!outputParts.isEmpty()) {
            return String.join("\n", outputParts);
        }
        if (!otherParts.isEmpty()) {
            return String.join("\n", otherParts);
        }
        String message = response.path("error").path("message").asText(null);
        if (StringUtils.hasText(message)) {
            throw new IllegalStateException(message);
        }
        return "";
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
