package com.zhl.ai.javaaiday1.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhl.ai.javaaiday1.config.AiProperties;
import com.zhl.ai.javaaiday1.model.GenerationType;
import com.zhl.ai.javaaiday1.model.MediaCommand;
import com.zhl.ai.javaaiday1.model.MediaTarget;
import com.zhl.ai.javaaiday1.model.MediaTask;
import com.zhl.ai.javaaiday1.model.ProviderResult;
import com.zhl.ai.javaaiday1.model.TaskStatus;
import com.zhl.ai.javaaiday1.provider.EndpointResolver;
import com.zhl.ai.javaaiday1.provider.MediaProvider;
import com.zhl.ai.javaaiday1.provider.MediaProviderRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author zhl
 * @version 1.0.0
 * @Description 厂商队列满时任务保持 PENDING 并由后台排队重提
 * @createTime 2026年10月27日 16:10
 */
class MediaTaskServiceQueueRetryTest {

    @TempDir
    Path tempDir;

    @Test
    void keepPendingAndRetryInBackgroundWhenQueueIsFull() throws Exception {
        QueueFullOnceProvider provider = new QueueFullOnceProvider();
        AiProperties properties = new AiProperties();
        AiProperties.Provider config = new AiProperties.Provider();
        config.setApiKey("test-key");
        config.setBaseUrl("http://localhost:1");
        config.getVideo().setDefaultModel("fake-video");
        config.getVideo().setModels(List.of("fake-video"));
        config.getVideo().setPath("/v1/videos");
        properties.getProviders().put("fake", config);
        properties.setDefaultProvider("fake");
        properties.getMedia().setTaskStoreDir(tempDir.toString());
        properties.getMedia().setQueueRetryWindowMs(5_000);
        properties.getMedia().setQueueRetryDelayMs(1_000);

        EndpointResolver resolver = new EndpointResolver();
        ChatModelRegistry chatModelRegistry = new ChatModelRegistry(properties, resolver, List.of());
        MediaProviderRegistry registry = new MediaProviderRegistry(
                properties, resolver, chatModelRegistry, List.of(provider));
        ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();
        MediaTaskService service = new MediaTaskService(registry, null, properties, objectMapper);

        MediaCommand command = MediaCommand.builder()
                .type(GenerationType.VIDEO)
                .provider("fake")
                .model("fake-video")
                .prompt("一只橘猫在草地上奔跑")
                .build();

        MediaTask task = service.submit(command);

        assertEquals(TaskStatus.PENDING, task.getStatus(), "队列满时不应直接判失败");
        assertTrue(task.getError().contains("排队"), task.getError());

        long deadline = System.currentTimeMillis() + 10_000;
        while (task.getProviderTaskId() == null && System.currentTimeMillis() < deadline) {
            Thread.sleep(100);
        }
        assertNotNull(task.getProviderTaskId(), "后台重提成功后应拿到厂商任务号");
        assertEquals(2, provider.calls.get());
        assertEquals(TaskStatus.PENDING, task.getStatus());
        service.shutdown();
    }

    /**
     * 首次提交模拟「队列满」，第二次返回异步任务号
     */
    private static class QueueFullOnceProvider implements MediaProvider {

        private final AtomicInteger calls = new AtomicInteger();

        @Override
        public String protocol() {
            return EndpointResolver.PROTOCOL_OPENAI;
        }

        @Override
        public boolean supports(GenerationType type) {
            return true;
        }

        @Override
        public ProviderResult submit(MediaTarget target, MediaCommand command) {
            if (calls.incrementAndGet() == 1) {
                return ProviderResult.retryableFailure("视频队列已满，请稍后重试");
            }
            return ProviderResult.pending("provider-task-1");
        }

        @Override
        public ProviderResult query(MediaTarget target, String providerTaskId) {
            return ProviderResult.success(List.of("http://localhost/v.mp4"));
        }
    }
}
