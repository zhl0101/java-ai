package com.zhl.ai.javaaiday1.provider;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhl.ai.javaaiday1.model.GenerationType;
import com.zhl.ai.javaaiday1.model.MediaCommand;
import com.zhl.ai.javaaiday1.model.MediaTarget;
import com.zhl.ai.javaaiday1.model.ProviderResult;
import com.zhl.ai.javaaiday1.model.TaskStatus;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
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
 * @Description DashScope（阿里百炼）原生协议实现：
 *              文生图 wanx2.1-t2i-* / 图像编辑 wanx2.1-imageedit / 文生视频 wanx2.1-t2v-* / 图生视频 wanx2.1-i2v-*
 *              图片与视频均为异步任务，提交后通过 task_id 轮询。
 *              提交地址与轮询地址均由配置解析后通过 MediaTarget 传入，同一厂商不同能力可用不同域名/路径
 * @createTime 2026年10月26日 14:35
 */
@Slf4j
@Component
public class DashScopeMediaProvider implements MediaProvider {

    private static final String DEFAULT_IMAGE_SIZE = "1024*1024";
    private static final String DEFAULT_VIDEO_SIZE = "1280*720";
    private static final int DEFAULT_VIDEO_DURATION = 5;
    /** 百炼视频生成只接受 -1（模型自动）或 [2,30] 的整数秒 */
    private static final int AUTO_VIDEO_DURATION = -1;
    private static final int MIN_VIDEO_DURATION = 2;
    private static final int MAX_VIDEO_DURATION = 30;
    private static final String DEFAULT_EDIT_FUNCTION = "description_edit";
    private static final String DEFAULT_VIDEO_EDIT_FUNCTION = "video_repainting";

    private final ObjectMapper objectMapper;
    private final RestClient restClient;

    public DashScopeMediaProvider(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(15))
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(Duration.ofSeconds(120));
        this.restClient = RestClient.builder().requestFactory(requestFactory).build();
    }

    @Override
    public String protocol() {
        return EndpointResolver.PROTOCOL_DASHSCOPE;
    }

    @Override
    public boolean supports(GenerationType type) {
        return true;
    }

    @Override
    public ProviderResult submit(MediaTarget target, MediaCommand command) {
        Map<String, Object> body;
        switch (command.getType()) {
            case IMAGE -> body = textToImageBody(command);
            case IMAGE_EDIT -> body = imageEditBody(command);
            case VIDEO -> body = textToVideoBody(command);
            case IMAGE_TO_VIDEO -> body = imageToVideoBody(command);
            case VIDEO_EDIT -> body = videoEditBody(command);
            default -> {
                return ProviderResult.failure("DashScope 不支持的生成类型：" + command.getType());
            }
        }

        if (command.getType().needsSourceImage() && !StringUtils.hasText(command.getSourceImage())) {
            return ProviderResult.failure("「" + command.getType() + "」缺少参考图片");
        }
        if (command.getType().needsSourceVideo() && !StringUtils.hasText(command.getSourceVideo())) {
            return ProviderResult.failure("「" + command.getType() + "」缺少参考视频（需要公网可访问的视频地址）");
        }

        String url = target.url();
        try {
            log.info("提交 DashScope 任务：{} model={} type={}", url, command.getModel(), command.getType());
            JsonNode response = restClient.post()
                    .uri(url)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + target.provider().apiKeyOrDefault())
                    // 图片/视频生成必须走异步模式
                    .header("X-DashScope-Async", "enable")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(JsonNode.class);

            String taskId = response == null ? null : response.path("output").path("task_id").asText(null);
            if (!StringUtils.hasText(taskId)) {
                return ProviderResult.failure("DashScope 未返回 task_id，响应：" + response);
            }
            log.info("DashScope 任务提交成功 taskId={} model={} type={}", taskId,
                    command.getModel(), command.getType());
            return ProviderResult.pending(taskId);
        } catch (RestClientResponseException e) {
            String message = extractErrorMessage(e.getResponseBodyAsString(), e.getMessage());
            log.warn("DashScope 提交失败：{}", message);
            return ProviderResult.failure(message);
        } catch (Exception e) {
            log.error("调用 DashScope 失败", e);
            return ProviderResult.failure("调用 DashScope 失败：" + e.getMessage());
        }
    }

    @Override
    public ProviderResult query(MediaTarget target, String providerTaskId) {
        String url = target.resolveTaskUrl(providerTaskId);
        if (!StringUtils.hasText(url)) {
            return ProviderResult.failure("缺少 DashScope 任务查询地址（task-path），请在配置中补充");
        }
        try {
            JsonNode response = restClient.get()
                    .uri(url)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + target.provider().apiKeyOrDefault())
                    .retrieve()
                    .body(JsonNode.class);

            if (response == null) {
                return ProviderResult.failure("DashScope 任务查询返回空响应");
            }
            JsonNode output = response.path("output");
            String status = output.path("task_status").asText("");
            return switch (status) {
                case "SUCCEEDED" -> ProviderResult.success(extractUrls(output));
                case "FAILED", "CANCELED", "UNKNOWN" -> ProviderResult.builder()
                        .taskId(providerTaskId)
                        .status(TaskStatus.FAILED)
                        .urls(new ArrayList<>())
                        .error(extractErrorMessage(output.toString(), "任务执行失败：" + status))
                        .build();
                case "RUNNING" -> running(providerTaskId, TaskStatus.RUNNING);
                default -> running(providerTaskId, TaskStatus.PENDING);
            };
        } catch (RestClientResponseException e) {
            return ProviderResult.failure(extractErrorMessage(e.getResponseBodyAsString(), e.getMessage()));
        } catch (Exception e) {
            log.error("查询 DashScope 任务失败", e);
            return ProviderResult.failure("查询任务失败：" + e.getMessage());
        }
    }

    private ProviderResult running(String providerTaskId, TaskStatus status) {
        return ProviderResult.builder()
                .taskId(providerTaskId)
                .status(status)
                .urls(new ArrayList<>())
                .build();
    }

    private Map<String, Object> textToImageBody(MediaCommand command) {
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("prompt", command.getPrompt());
        if (StringUtils.hasText(command.getNegativePrompt())) {
            input.put("negative_prompt", command.getNegativePrompt());
        }

        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("size", StringUtils.hasText(command.getSize()) ? command.getSize() : DEFAULT_IMAGE_SIZE);
        parameters.put("n", command.getN() == null ? 1 : command.getN());
        parameters.put("prompt_extend", true);
        parameters.put("watermark", false);

        return Map.of("model", command.getModel(), "input", input, "parameters", parameters);
    }

    private Map<String, Object> imageEditBody(MediaCommand command) {
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("function", StringUtils.hasText(command.getFunction())
                ? command.getFunction() : DEFAULT_EDIT_FUNCTION);
        input.put("prompt", command.getPrompt());
        input.put("base_image_url", command.getSourceImage());

        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("n", command.getN() == null ? 1 : command.getN());

        return Map.of("model", command.getModel(), "input", input, "parameters", parameters);
    }

    private Map<String, Object> textToVideoBody(MediaCommand command) {
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("prompt", command.getPrompt());

        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("size", StringUtils.hasText(command.getSize()) ? command.getSize() : DEFAULT_VIDEO_SIZE);
        parameters.put("duration", safeDuration(command.getDuration()));
        parameters.put("prompt_extend", true);

        return Map.of("model", command.getModel(), "input", input, "parameters", parameters);
    }

    private Map<String, Object> imageToVideoBody(MediaCommand command) {
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("img_url", command.getSourceImage());
        if (StringUtils.hasText(command.getPrompt())) {
            input.put("prompt", command.getPrompt());
        }

        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("resolution", resolutionOf(command.getSize()));
        parameters.put("duration", safeDuration(command.getDuration()));
        parameters.put("prompt_extend", true);

        return Map.of("model", command.getModel(), "input", input, "parameters", parameters);
    }

    /**
     * 视频编辑（P视频）：万相视频编辑模型，function 可在 command 中指定
     * （video_repainting 局部重绘 / video_style_transfer 风格化 等，具体取值以官方文档为准）
     */
    private Map<String, Object> videoEditBody(MediaCommand command) {
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("function", StringUtils.hasText(command.getFunction())
                ? command.getFunction() : DEFAULT_VIDEO_EDIT_FUNCTION);
        if (StringUtils.hasText(command.getPrompt())) {
            input.put("prompt", command.getPrompt());
        }
        input.put("video_url", command.getSourceVideo());

        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("watermark", false);
        return Map.of("model", command.getModel(), "input", input, "parameters", parameters);
    }

    /**
     * 视频时长归一化：null 取默认 5 秒，-1 保持自动，
     * 其余取值钳制到百炼允许的 [2, 30]，避免接口报 duration must be -1 or in [2,30]
     */
    private int safeDuration(Integer duration) {
        if (duration == null) {
            return DEFAULT_VIDEO_DURATION;
        }
        if (duration == AUTO_VIDEO_DURATION) {
            return AUTO_VIDEO_DURATION;
        }
        int clamped = Math.max(MIN_VIDEO_DURATION, Math.min(MAX_VIDEO_DURATION, duration));
        if (clamped != duration) {
            log.warn("duration={} 超出百炼允许范围，已钳制为 {} 秒", duration, clamped);
        }
        return clamped;
    }

    /**
     * 图生视频使用分辨率先数枚举（720P / 1080P），这里从尺寸推导
     */
    private String resolutionOf(String size) {
        if (!StringUtils.hasText(size)) {
            return "720P";
        }
        return size.contains("1080") ? "1080P" : "720P";
    }

    private List<String> extractUrls(JsonNode output) {
        List<String> urls = new ArrayList<>();
        JsonNode results = output.path("results");
        if (results.isArray()) {
            results.forEach(item -> {
                String url = item.path("url").asText(null);
                if (StringUtils.hasText(url)) {
                    urls.add(url);
                }
            });
        }
        String videoUrl = output.path("video_url").asText(null);
        if (StringUtils.hasText(videoUrl)) {
            urls.add(videoUrl);
        }
        return urls;
    }

    private String extractErrorMessage(String body, String fallback) {
        if (!StringUtils.hasText(body)) {
            return fallback;
        }
        try {
            JsonNode node = objectMapper.readTree(body);
            String message = node.path("message").asText(null);
            if (!StringUtils.hasText(message)) {
                message = node.path("output").path("message").asText(null);
            }
            if (!StringUtils.hasText(message)) {
                message = node.path("code").asText(null);
            }
            return StringUtils.hasText(message) ? message : body;
        } catch (Exception e) {
            return body;
        }
    }
}
