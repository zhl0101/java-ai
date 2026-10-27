package com.zhl.ai.javaaiday1.provider;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhl.ai.javaaiday1.config.AiProperties;
import com.zhl.ai.javaaiday1.model.GenerationType;
import com.zhl.ai.javaaiday1.model.MediaCommand;
import com.zhl.ai.javaaiday1.model.MediaTarget;
import com.zhl.ai.javaaiday1.model.ProviderResult;
import com.zhl.ai.javaaiday1.model.TaskStatus;
import com.zhl.ai.javaaiday1.service.MediaStorageService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.http.client.MultipartBodyBuilder;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * @author zhl
 * @version 1.0.0
 * @Description OpenAI 兼容协议实现：
 *              1. 图像：/images/generations 与 /images/edits，DeepSeek、智谱、Moonshot、Ollama 等改配置即可使用
 *              2. 视频：OpenAI Videos 兼容的异步任务（POST /v1/videos 提交，按配置的 task-path 轮询），
 *                 任务号优先取 video_id（如 Agnes 用 video_id 查询），状态支持 queued / in_progress / completed / failed
 *              3. 厂商私有参数（mode、aspect_ratio、size=720P、extra_body.* 等）通过配置 extra 透传，
 *                 请求地址与轮询地址全部来自 MediaTarget，不在适配层写死
 * @createTime 2026年10月26日 14:45
 */
@Slf4j
@Component
public class OpenAiMediaProvider implements MediaProvider {

    private static final String DEFAULT_IMAGE_SIZE = "1024x1024";
    private static final String DEFAULT_VIDEO_SIZE = "1280x720";
    private static final String DEFAULT_ASPECT_RATIO = "16:9";
    /** OpenAI Videos 兼容接口的时长限制（Agnes 为 4~12 秒），超出范围会被钳制 */
    private static final int MIN_VIDEO_SECONDS = 4;
    private static final int MAX_VIDEO_SECONDS = 12;
    private static final int DEFAULT_VIDEO_SECONDS = 5;
    /** 支持的画幅比例，用于从「宽*高」就近推导 aspect_ratio */
    private static final List<String> ASPECT_RATIOS = List.of("21:9", "16:9", "4:3", "1:1", "3:4", "9:16");
    /** 厂商侧临时性错误的特征词：队列满、限流、服务繁忙，适合退避后重试 */
    private static final List<String> TRANSIENT_KEYWORDS = List.of(
            "队列已满", "稍后重试", "排队", "繁忙", "拥挤",
            "queue is full", "queue full", "queue is busy", "queue_full",
            "rate limit", "too many requests", "temporarily unavailable", "overloaded", "busy",
            "timeout", "temporarily");
    /** 重试间隔上限，避免单次请求阻塞过久 */
    private static final long MAX_RETRY_DELAY_MS = 30_000L;

    private final ObjectMapper objectMapper;
    private final MediaStorageService storageService;
    private final RestClient restClient;
    /** 首次失败后的最大重试次数（0 表示不重试） */
    private final int submitRetries;
    /** 首次重试间隔，后续按 2 倍递增 */
    private final long submitRetryDelayMs;

    public OpenAiMediaProvider(ObjectMapper objectMapper, MediaStorageService storageService,
                               AiProperties properties) {
        this.objectMapper = objectMapper;
        this.storageService = storageService;
        AiProperties.Media media = properties.getMedia();
        this.submitRetries = Math.max(0, media.getSubmitRetries());
        this.submitRetryDelayMs = Math.max(0, media.getSubmitRetryDelayMs());
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(15))
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(Duration.ofSeconds(300));
        this.restClient = RestClient.builder().requestFactory(requestFactory).build();
    }

    @Override
    public String protocol() {
        return EndpointResolver.PROTOCOL_OPENAI;
    }

    @Override
    public boolean supports(GenerationType type) {
        // 视频编辑需要单独的参考视频参数，OpenAI 兼容协议暂不覆盖
        return type != GenerationType.VIDEO_EDIT;
    }

    @Override
    public ProviderResult submit(MediaTarget target, MediaCommand command) {
        if (!StringUtils.hasText(target.url())) {
            return ProviderResult.failure("缺少请求地址，请在配置中补充 base-url / path");
        }

        // 厂商侧队列满 / 限流属于临时错误：先退避重试，仍失败则标记为「可重试交给任务层排队」，而不是直接判失败
        for (int attempt = 0; ; attempt++) {
            try {
                if (target.type().isVideo()) {
                    return submitVideo(target, command);
                }
                JsonNode response = command.getType() == GenerationType.IMAGE
                        ? generateImage(target.url(), target, command)
                        : editImage(target.url(), target, command);

                List<String> urls = parseImages(response);
                if (urls.isEmpty()) {
                    return ProviderResult.failure("厂商未返回图片数据，响应：" + response);
                }
                return ProviderResult.success(urls);
            } catch (RestClientResponseException e) {
                log.warn("OpenAI 兼容接口调用失败：{} {}", e.getStatusCode(), e.getResponseBodyAsString());
                String message = extractErrorMessage(e.getResponseBodyAsString(), e.getMessage());
                boolean transientError = isTransientError(e, message);
                if (transientError && attempt < submitRetries) {
                    if (!backoff(attempt, message)) {
                        return ProviderResult.failure(message);
                    }
                    continue;
                }
                if (transientError && submitRetries > 0) {
                    message = "厂商队列繁忙，已自动重试 " + submitRetries + " 次仍失败：" + message;
                }
                log.warn("OpenAI 兼容接口调用失败：{}", message);
                // 标记为可重试，交由任务层排队重复提交，而不是直接判死
                return transientError ? ProviderResult.retryableFailure(message) : ProviderResult.failure(message);
            } catch (Exception e) {
                log.error("OpenAI 兼容接口调用异常", e);
                return ProviderResult.failure("调用生成接口失败：" + e.getMessage());
            }
        }
    }

    /**
     * 是否为可重试的临时性错误：429 / 5xx，或厂商提示队列满、限流、服务繁忙
     */
    private boolean isTransientError(RestClientResponseException e, String message) {
        int status = e.getStatusCode().value();
        if (status == 408 || status == 429 || status >= 500) {
            return true;
        }
        String lower = message == null ? "" : message.toLowerCase(Locale.ROOT);
        for (String keyword : TRANSIENT_KEYWORDS) {
            if (lower.contains(keyword)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 指数退避等待：成功返回 true，线程被中断返回 false（不再重试）
     */
    private boolean backoff(int attempt, String message) {
        long delay = Math.min(MAX_RETRY_DELAY_MS, submitRetryDelayMs * (1L << attempt));
        log.warn("厂商侧临时错误，{} 毫秒后进行第 {}/{} 次重试：{}", delay, attempt + 1, submitRetries, message);
        try {
            Thread.sleep(delay);
            return true;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    @Override
    public ProviderResult query(MediaTarget target, String providerTaskId) {
        if (!target.type().isVideo()) {
            return ProviderResult.failure("OpenAI 兼容协议为同步返回结果，无需轮询");
        }
        String url = target.resolveTaskUrl(providerTaskId);
        if (!StringUtils.hasText(url)) {
            return ProviderResult.failure("缺少视频任务查询地址（video.task-path），请在配置中补充，"
                    + "可用 {taskId}、{video_id}、{VIDEO_ID} 等占位符");
        }
        try {
            JsonNode response = restClient.get()
                    .uri(url)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + target.provider().apiKeyOrDefault())
                    .retrieve()
                    .body(JsonNode.class);

            if (response == null) {
                return ProviderResult.failure("视频任务查询返回空响应");
            }
            String status = firstText(textOf(response, "status"),
                    textOf(response.path("output"), "task_status"));
            String normalized = status == null ? "" : status.toLowerCase(Locale.ROOT);
            if (isCompleted(normalized)) {
                List<String> urls = extractVideoUrls(response);
                if (urls.isEmpty()) {
                    return ProviderResult.failure("视频任务已完成但未返回视频地址，响应：" + response);
                }
                return ProviderResult.success(urls);
            }
            if (isFailed(normalized)) {
                return ProviderResult.builder()
                        .taskId(providerTaskId)
                        .status(TaskStatus.FAILED)
                        .urls(new ArrayList<>())
                        .error(errorText(response, "视频生成失败：" + status))
                        .build();
            }
            TaskStatus running = switch (normalized) {
                case "in_progress", "running", "processing", "started" -> TaskStatus.RUNNING;
                default -> TaskStatus.PENDING;
            };
            return ProviderResult.builder()
                    .taskId(providerTaskId)
                    .status(running)
                    .urls(new ArrayList<>())
                    .build();
        } catch (RestClientResponseException e) {
            String message = extractErrorMessage(e.getResponseBodyAsString(), e.getMessage());
            // 查询频控 / 网关 5xx 是瞬时错误：保持任务非终态，交给后续轮询重试
            if (isRetryable(e.getStatusCode().value(), message)) {
                log.warn("查询任务状态遇瞬时错误，稍后重试 taskId={}：{}", providerTaskId, message);
                return ProviderResult.retryable(providerTaskId, message);
            }
            return ProviderResult.failure(message);
        } catch (Exception e) {
            // 网络抖动同理：一次超时不应把仍在生成的任务判成失败
            log.warn("查询视频任务失败，稍后重试 taskId={}：{}", providerTaskId, e.getMessage());
            return ProviderResult.retryable(providerTaskId, "查询视频任务失败：" + e.getMessage());
        }
    }

    /**
     * 提交异步视频任务：机器可读的任务号优先取 video_id（查询接口通常按 video_id 轮询），
     * 再退回 task_id / id，兼容 OpenAI Videos 与各类兼容网关
     */
    private ProviderResult submitVideo(MediaTarget target, MediaCommand command) {
        Map<String, Object> body = videoBody(target, command);
        log.info("请求 OpenAI 兼容视频生成：{} model={} type={}", target.url(), command.getModel(), command.getType());
        // 打印实际请求体，便于与厂商文档的示例逐字段比对
        log.debug("视频请求体：{}", body);
        JsonNode response = restClient.post()
                .uri(target.url())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + target.provider().apiKeyOrDefault())
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .body(JsonNode.class);

        if (response == null) {
            return ProviderResult.failure("视频接口返回空响应");
        }
        log.info("视频接口返回：{}", response);
        String status = textOf(response, "status");
        if (status != null && isFailed(status.toLowerCase(Locale.ROOT))) {
            return ProviderResult.failure(errorText(response, "视频任务创建失败"));
        }
        String taskId = firstText(
                textOf(response, "video_id"),
                textOf(response, "task_id"),
                textOf(response, "id"),
                textOf(response.path("output"), "task_id"));
        if (!StringUtils.hasText(taskId)) {
            return ProviderResult.failure("视频接口未返回 video_id / task_id，响应：" + response);
        }
        log.info("视频任务提交成功 taskId={} video_id={} model={} type={}", taskId, textOf(response, "video_id"), command.getModel(), command.getType());
        return ProviderResult.pending(taskId);
    }

    /**
     * 视频请求体：通用字段由命令推导，厂商私有字段由配置 extra 覆盖（如 Agnes 的 size=720P）
     */
    private Map<String, Object> videoBody(MediaTarget target, MediaCommand command) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", command.getModel());
        body.put("prompt", command.getPrompt());
        body.put("mode", videoMode(command.getType()));
        body.put("seconds", videoSeconds(command.getDuration()));
        // 视频接口固定生成 1 条，不发送 n 字段（Agnes / OpenAI Videos 示例均不携带）
        int[] widthHeight = parseSize(command.getSize());
        body.put("size", widthHeight == null ? DEFAULT_VIDEO_SIZE : widthHeight[0] + "x" + widthHeight[1]);
        body.put("aspect_ratio", aspectRatioOf(command.getSize()));

        if (command.getType() == GenerationType.IMAGE_TO_VIDEO) {
            String sourceImage = command.getSourceImage();
            if (!StringUtils.hasText(sourceImage)) {
                throw new IllegalArgumentException("图生视频缺少首帧图片");
            }
            if (sourceImage.startsWith("data:")) {
                throw new IllegalArgumentException("该厂商要求参考图片可公网访问，"
                        + "请把 app.ai.media.image-source-mode 改为 url，并把 public-base-url 配成可访问地址");
            }
            body.put("first_frame", sourceImage);
        }
        applyExtra(body, target.extra());
        return body;
    }

    /**
     * 生成模式：图生视频用 keyframe（首帧），其余为纯文本模式
     */
    private String videoMode(GenerationType type) {
        return type == GenerationType.IMAGE_TO_VIDEO ? "keyframe" : "text";
    }

    private String videoSeconds(Integer duration) {
        int value = duration == null ? DEFAULT_VIDEO_SECONDS : duration;
        int clamped = Math.max(MIN_VIDEO_SECONDS, Math.min(MAX_VIDEO_SECONDS, value));
        if (clamped != value) {
            log.warn("duration={} 超出视频接口允许范围，已钳制为 {} 秒", value, clamped);
        }
        return String.valueOf(clamped);
    }

    private boolean isCompleted(String lowerStatus) {
        return lowerStatus.equals("completed") || lowerStatus.equals("succeeded") || lowerStatus.equals("success");
    }

    /**
     * 是否属于可重试的瞬时错误：限流与网关临时不可用，或厂商用自然语言返回的排队/频控提示
     */
    private boolean isRetryable(Integer httpStatus, String message) {
        if (httpStatus != null && (httpStatus == 429 || httpStatus >= 500)) {
            return true;
        }
        if (!StringUtils.hasText(message)) {
            return false;
        }
        String lower = message.toLowerCase(Locale.ROOT);
        return TRANSIENT_KEYWORDS.stream().anyMatch(lower::contains);
    }

    private boolean isFailed(String lowerStatus) {
        return lowerStatus.equals("failed") || lowerStatus.equals("cancelled")
                || lowerStatus.equals("canceled") || lowerStatus.equals("error");
    }

    private List<String> extractVideoUrls(JsonNode response) {
        List<String> urls = new ArrayList<>();
        addUrl(urls, textOf(response, "url"));
        addUrl(urls, textOf(response, "video_url"));
        JsonNode output = response.path("output");
        addUrl(urls, textOf(output, "video_url"));
        JsonNode results = output.path("results");
        if (results.isArray()) {
            results.forEach(item -> addUrl(urls, textOf(item, "url")));
        }
        JsonNode data = response.path("data");
        if (data.isArray()) {
            data.forEach(item -> addUrl(urls, textOf(item, "url")));
        }
        return urls;
    }

    private void addUrl(List<String> urls, String url) {
        if (StringUtils.hasText(url)) {
            urls.add(url);
        }
    }

    /**
     * 厂商错误信息：兼容 detail（FastAPI 风格）、error.message、message 等常见结构
     */
    private String errorText(JsonNode response, String fallback) {
        String message = firstText(
                textOf(response, "detail"),
                textOf(response.path("error"), "message"),
                textOf(response, "message"),
                textOf(response.path("output"), "message"));
        return StringUtils.hasText(message) ? message : fallback;
    }

    private JsonNode generateImage(String url, MediaTarget target, MediaCommand command) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", command.getModel());
        body.put("prompt", command.getPrompt());
        body.put("n", command.getN() == null ? 1 : command.getN());
        body.put("size", imageSize(command.getSize()));
        applyExtra(body, target.extra());
        log.info("请求 OpenAI 兼容文生图：{} model={}", url, command.getModel());
        return restClient.post()
                .uri(url)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + target.provider().apiKeyOrDefault())
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .body(JsonNode.class);
    }

    private JsonNode editImage(String url, MediaTarget target, MediaCommand command) {
        if (!StringUtils.hasText(command.getSourceImage())) {
            throw new IllegalArgumentException("图片编辑缺少参考图");
        }
        byte[] bytes = storageService.readBytes(command.getSourceImage());
        ByteArrayResource image = new ByteArrayResource(bytes) {
            @Override
            public String getFilename() {
                return "source.png";
            }
        };

        MultipartBodyBuilder builder = new MultipartBodyBuilder();
        builder.part("image", image, MediaType.IMAGE_PNG);
        builder.part("prompt", command.getPrompt());
        builder.part("model", command.getModel());
        builder.part("n", String.valueOf(command.getN() == null ? 1 : command.getN()));
        builder.part("size", imageSize(command.getSize()));
        log.info("请求 OpenAI 兼容图像编辑：{} model={}", url, command.getModel());
        return restClient.post()
                .uri(url)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + target.provider().apiKeyOrDefault())
                .contentType(MediaType.MULTIPART_FORM_DATA)
                .body(builder.build())
                .retrieve()
                .body(JsonNode.class);
    }

    private List<String> parseImages(JsonNode response) {
        List<String> urls = new ArrayList<>();
        if (response == null) {
            return urls;
        }
        JsonNode data = response.path("data");
        if (!data.isArray()) {
            return urls;
        }
        for (JsonNode item : data) {
            String url = item.path("url").asText(null);
            if (StringUtils.hasText(url)) {
                urls.add(url);
                continue;
            }
            String base64 = item.path("b64_json").asText(null);
            if (StringUtils.hasText(base64)) {
                urls.add("data:image/png;base64," + base64);
            }
        }
        return urls;
    }

    /**
     * 图片尺寸（必填）：未指定时用默认方图，DashScope 风格的 1024*1024 转为 1024x1024
     */
    private String imageSize(String size) {
        return StringUtils.hasText(size) ? size.replace('*', 'x') : DEFAULT_IMAGE_SIZE;
    }

    /**
     * 把配置 extra 合并进请求体，key 含 . 时按层级展开（如 extra_body.response_format → {"extra_body":{...}}）
     */
    @SuppressWarnings("unchecked")
    private void applyExtra(Map<String, Object> body, Map<String, Object> extra) {
        if (extra == null || extra.isEmpty()) {
            return;
        }
        extra.forEach((key, value) -> {
            if (!StringUtils.hasText(key) || value == null) {
                return;
            }
            String[] parts = key.trim().split("\\.");
            Map<String, Object> node = body;
            for (int i = 0; i < parts.length - 1; i++) {
                Object child = node.get(parts[i]);
                if (!(child instanceof Map)) {
                    child = new LinkedHashMap<String, Object>();
                    node.put(parts[i], child);
                }
                node = (Map<String, Object>) child;
            }
            node.put(parts[parts.length - 1], value);
        });
    }

    /**
     * 从「宽*高 / 宽x高」推导画幅比例，取最接近的受支持比例；不是像素尺寸时回退默认值
     */
    private String aspectRatioOf(String size) {
        int[] widthHeight = parseSize(size);
        if (widthHeight == null) {
            return DEFAULT_ASPECT_RATIO;
        }
        double ratio = (double) widthHeight[0] / widthHeight[1];
        String best = DEFAULT_ASPECT_RATIO;
        double bestGap = Double.MAX_VALUE;
        for (String candidate : ASPECT_RATIOS) {
            String[] parts = candidate.split(":");
            double value = Double.parseDouble(parts[0]) / Double.parseDouble(parts[1]);
            double gap = Math.abs(value - ratio);
            if (gap < bestGap) {
                bestGap = gap;
                best = candidate;
            }
        }
        return best;
    }

    private int[] parseSize(String size) {
        if (!StringUtils.hasText(size)) {
            return null;
        }
        String[] parts = size.trim().toLowerCase(Locale.ROOT).replace('*', 'x').split("x");
        if (parts.length != 2) {
            return null;
        }
        try {
            int width = Integer.parseInt(parts[0].trim());
            int height = Integer.parseInt(parts[1].trim());
            return width > 0 && height > 0 ? new int[]{width, height} : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private String textOf(JsonNode node, String field) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return null;
        }
        String text = node.path(field).asText(null);
        return StringUtils.hasText(text) ? text : null;
    }

    private String firstText(String... values) {
        for (String value : values) {
            if (StringUtils.hasText(value)) {
                return value;
            }
        }
        return null;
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
            if (!StringUtils.hasText(message)) {
                message = node.path("detail").asText(null);
            }
            return StringUtils.hasText(message) ? message : body;
        } catch (Exception e) {
            return body;
        }
    }
}
