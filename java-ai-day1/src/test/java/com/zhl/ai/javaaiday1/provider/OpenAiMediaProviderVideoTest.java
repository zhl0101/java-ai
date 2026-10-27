package com.zhl.ai.javaaiday1.provider;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.zhl.ai.javaaiday1.config.AiProperties;
import com.zhl.ai.javaaiday1.model.GenerationType;
import com.zhl.ai.javaaiday1.model.MediaCommand;
import com.zhl.ai.javaaiday1.model.MediaTarget;
import com.zhl.ai.javaaiday1.model.ProviderResult;
import com.zhl.ai.javaaiday1.model.TaskStatus;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author zhl
 * @version 1.0.0
 * @Description OpenAI 兼容协议的异步视频链路：提交取 video_id，轮询按 task-path 模板替换任务号与模型名
 * @createTime 2026年10月27日 12:20
 */
class OpenAiMediaProviderVideoTest {

    private HttpServer server;

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void submitAndQueryUseVideoIdTemplate() throws IOException {
        AtomicReference<String> queryUrl = new AtomicReference<>();
        AtomicReference<String> createBody = new AtomicReference<>();

        server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/v1/videos", exchange -> {
            createBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            respond(exchange, "{\"id\":\"task_1\",\"task_id\":\"task_1\",\"video_id\":\"video_1\",\"status\":\"queued\"}");
        });
        server.createContext("/agnesapi", exchange -> {
            queryUrl.set(exchange.getRequestURI().toString());
            respond(exchange, "{\"status\":\"completed\",\"progress\":100,\"url\":\"https://example.com/v.mp4\"}");
        });
        server.start();

        String baseUrl = "http://localhost:" + server.getAddress().getPort();
        AiProperties.Provider provider = new AiProperties.Provider();
        provider.setApiKey("test-key");
        MediaTarget target = new MediaTarget(GenerationType.VIDEO, EndpointResolver.PROTOCOL_OPENAI,
                "agnes-video-2.5-flash", baseUrl + "/v1/videos",
                baseUrl + "/agnesapi?video_id={VIDEO_ID}&model_name={models}",
                provider, Map.of("size", "720P"));

        OpenAiMediaProvider mediaProvider = new OpenAiMediaProvider(new ObjectMapper(), null, new AiProperties());
        MediaCommand command = MediaCommand.builder()
                .type(GenerationType.VIDEO)
                .model("agnes-video-2.5-flash")
                .prompt("一只橘猫在草地上奔跑")
                .size("720*1280")
                .duration(4)
                .build();

        ProviderResult submitted = mediaProvider.submit(target, command);
        assertEquals(TaskStatus.PENDING, submitted.getStatus());
        assertEquals("video_1", submitted.getTaskId());
        assertTrue(createBody.get().contains("\"size\":\"720P\""), createBody.get());
        assertTrue(createBody.get().contains("\"aspect_ratio\":\"9:16\""), createBody.get());
        assertTrue(createBody.get().contains("\"seconds\":\"4\""), createBody.get());

        ProviderResult queried = mediaProvider.query(target, submitted.getTaskId());
        assertEquals(TaskStatus.SUCCEEDED, queried.getStatus());
        assertEquals(1, queried.getUrls().size());
        assertNotNull(queryUrl.get());
        assertTrue(queryUrl.get().contains("video_id=video_1"), queryUrl.get());
        assertTrue(queryUrl.get().contains("model_name=agnes-video-2.5-flash"), queryUrl.get());
    }

    @Test
    void retryWhenProviderQueueIsFull() throws IOException {
        AtomicInteger attempts = new AtomicInteger();

        server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/v1/videos", exchange -> {
            if (attempts.incrementAndGet() == 1) {
                respond(exchange, 429, "{\"error\":{\"message\":\"视频队列已满，请稍后重试\"}}");
                return;
            }
            respond(exchange, "{\"video_id\":\"video_2\",\"status\":\"queued\"}");
        });
        server.start();

        String baseUrl = "http://localhost:" + server.getAddress().getPort();
        AiProperties.Provider provider = new AiProperties.Provider();
        provider.setApiKey("test-key");
        MediaTarget target = new MediaTarget(GenerationType.VIDEO, EndpointResolver.PROTOCOL_OPENAI,
                "agnes-video-2.5-flash", baseUrl + "/v1/videos",
                baseUrl + "/agnesapi?video_id={VIDEO_ID}", provider, Map.of());

        AiProperties properties = new AiProperties();
        properties.getMedia().setSubmitRetryDelayMs(10);
        OpenAiMediaProvider mediaProvider = new OpenAiMediaProvider(new ObjectMapper(), null, properties);
        MediaCommand command = MediaCommand.builder()
                .type(GenerationType.VIDEO)
                .model("agnes-video-2.5-flash")
                .prompt("一只橘猫在草地上奔跑")
                .build();

        ProviderResult submitted = mediaProvider.submit(target, command);
        assertEquals(TaskStatus.PENDING, submitted.getStatus());
        assertEquals("video_2", submitted.getTaskId());
        assertEquals(2, attempts.get(), "队列满后应自动重试一次");
    }

    private void respond(com.sun.net.httpserver.HttpExchange exchange, String body) throws IOException {
        respond(exchange, 200, body);
    }

    private void respond(com.sun.net.httpserver.HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }
}
