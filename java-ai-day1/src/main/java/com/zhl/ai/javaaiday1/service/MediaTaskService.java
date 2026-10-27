package com.zhl.ai.javaaiday1.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhl.ai.javaaiday1.config.AiProperties;
import com.zhl.ai.javaaiday1.model.MediaCommand;
import com.zhl.ai.javaaiday1.model.MediaTarget;
import com.zhl.ai.javaaiday1.model.MediaTask;
import com.zhl.ai.javaaiday1.model.ProviderResult;
import com.zhl.ai.javaaiday1.model.TaskStatus;
import com.zhl.ai.javaaiday1.provider.MediaProviderRegistry;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * @author zhl
 * @version 1.0.0
 * @Description 生成任务调度：屏蔽同步/异步厂商差异，统一保存任务状态，并在任务完成时把结果转存到本地。
 *              任务记录同时落盘到 {task-store-dir}/tasks.json，服务重启后仍可查询与继续轮询
 * @createTime 2026年10月26日 15:05
 */
@Slf4j
@Service
public class MediaTaskService {

    /** 本地最多保留的任务条数，超出后淘汰创建时间最早的已结束任务 */
    private static final int MAX_HISTORY = 200;

    /**
     * 同一任务向厂商查询的最小间隔：前端轮询、多标签页同时轮询都合并为一次厂商请求，
     * 否则会触发厂商的「查询过于频繁」频控；实测视频任务排队 + 生成总耗时 7 分钟以上，
     * 因此默认放到 10 秒（可通过 app.ai.media.min-query-interval-seconds 调整）
     */
    private final Duration minQueryInterval;

    private final Map<String, MediaTask> tasks = new ConcurrentHashMap<>();

    /** 每个任务上一次向厂商发起查询的时间，用于轮询节流 */
    private final Map<String, Instant> lastQueryAt = new ConcurrentHashMap<>();

    private final MediaProviderRegistry providerRegistry;

    private final MediaStorageService storageService;

    private final ObjectMapper objectMapper;

    /** 任务记录落盘文件 */
    private final Path taskStoreFile;

    /** 队列繁忙时后台排队重提的任务命令，仅内存保存（服务重启后不再重提） */
    private final Map<String, MediaCommand> queuedCommands = new ConcurrentHashMap<>();

    /** 后台排队重提调度器：daemon 线程，不阻止应用退出 */
    private final ScheduledExecutorService queueRetryExecutor;

    /** 排队重提最长等待时长（毫秒），0 表示不排队 */
    private final long queueRetryWindowMs;

    /** 排队重提间隔（毫秒） */
    private final long queueRetryDelayMs;

    public MediaTaskService(MediaProviderRegistry providerRegistry, MediaStorageService storageService,
                            AiProperties properties, ObjectMapper objectMapper) {
        this.providerRegistry = providerRegistry;
        this.storageService = storageService;
        this.objectMapper = objectMapper;
        this.minQueryInterval = Duration.ofSeconds(
                Math.max(1, properties.getMedia().getMinQueryIntervalSeconds()));
        this.taskStoreFile = Paths.get(properties.getMedia().getTaskStoreDir())
                .toAbsolutePath().normalize()
                .resolve("tasks.json");
        AiProperties.Media media = properties.getMedia();
        this.queueRetryWindowMs = Math.max(0, media.getQueueRetryWindowMs());
        this.queueRetryDelayMs = Math.max(1000, media.getQueueRetryDelayMs());
        this.queueRetryExecutor = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "media-queue-retry");
            thread.setDaemon(true);
            return thread;
        });
        loadTasks();
    }

    @PreDestroy
    void shutdown() {
        queueRetryExecutor.shutdownNow();
    }

    /**
     * 提交生成任务
     */
    public MediaTask submit(MediaCommand command) {
        MediaProviderRegistry.Resolved resolved = providerRegistry.resolve(
                command.getProvider(), command.getType(), command.getModel());
        command.setProvider(resolved.providerId());
        command.setModel(resolved.model());
        if (!StringUtils.hasText(command.getFunction()) && StringUtils.hasText(resolved.function())) {
            command.setFunction(resolved.function());
        }

        MediaTask task = MediaTask.builder()
                .id(UUID.randomUUID().toString().replace("-", ""))
                .type(command.getType())
                .provider(resolved.providerId())
                .model(resolved.model())
                .prompt(command.getPrompt())
                .status(TaskStatus.PENDING)
                .taskUrl(resolved.target().taskUrl())
                .urls(new ArrayList<>())
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();
        tasks.put(task.getId(), task);

        log.info("提交生成任务 taskId={} provider={} model={} type={} url={}", task.getId(),
                task.getProvider(), task.getModel(), task.getType(), resolved.target().url());
        ProviderResult result = resolved.provider().submit(resolved.target(), command);
        if (isQueueBusy(result)) {
            enqueueRetry(task, command, Instant.now().plusMillis(queueRetryWindowMs));
            return task;
        }
        apply(task, resolved, result);
        return task;
    }

    /**
     * 厂商队列满 / 限流：任务不判失败，转后台排队重新提交
     */
    private boolean isQueueBusy(ProviderResult result) {
        return result.isRetryable() && result.getStatus() == TaskStatus.FAILED && queueRetryWindowMs > 0;
    }

    private void enqueueRetry(MediaTask task, MediaCommand command, Instant deadline) {
        queuedCommands.put(task.getId(), command);
        task.setStatus(TaskStatus.PENDING);
        task.setUpdatedAt(Instant.now());
        task.setError(queueMessage(deadline));
        persist();
        log.warn("厂商队列繁忙，任务转入后台排队 taskId={} provider={} 最长等待 {} 秒",
                task.getId(), task.getProvider(), queueRetryWindowMs / 1000);
        scheduleRetry(task.getId(), deadline);
    }

    private void scheduleRetry(String taskId, Instant deadline) {
        queueRetryExecutor.schedule(() -> retrySubmit(taskId, deadline), queueRetryDelayMs, TimeUnit.MILLISECONDS);
    }

    /**
     * 后台重新提交：成功则回到正常状态机，仍队列满且未超时则继续排队
     */
    private void retrySubmit(String taskId, Instant deadline) {
        MediaTask task = tasks.get(taskId);
        MediaCommand command = queuedCommands.get(taskId);
        if (task == null || command == null) {
            queuedCommands.remove(taskId);
            return;
        }
        synchronized (task) {
            if (task.getStatus().isFinal()) {
                queuedCommands.remove(taskId);
                return;
            }
            MediaProviderRegistry.Resolved resolved;
            try {
                resolved = providerRegistry.resolve(task.getProvider(), task.getType(), task.getModel());
            } catch (Exception e) {
                // 厂商被禁用、配置缺失等属于配置错误，直接失败，不必继续排队
                queuedCommands.remove(taskId);
                task.setStatus(TaskStatus.FAILED);
                task.setError("排队重试解析厂商配置失败：" + e.getMessage());
                task.setUpdatedAt(Instant.now());
                persist();
                return;
            }
            try {
                ProviderResult result = resolved.provider().submit(resolved.target(), command);
                if (result.getStatus() == TaskStatus.FAILED && result.isRetryable()
                        && Instant.now().isBefore(deadline)) {
                    task.setUpdatedAt(Instant.now());
                    task.setError(queueMessage(deadline));
                    persist();
                    scheduleRetry(taskId, deadline);
                    return;
                }
                queuedCommands.remove(taskId);
                if (result.getStatus() != TaskStatus.FAILED) {
                    task.setError(null);
                }
                apply(task, resolved, result);
            } catch (Exception e) {
                log.warn("排队重试提交失败 taskId={}：{}", taskId, e.getMessage());
                if (Instant.now().isBefore(deadline)) {
                    task.setUpdatedAt(Instant.now());
                    task.setError("排队重试异常：" + e.getMessage());
                    persist();
                    scheduleRetry(taskId, deadline);
                    return;
                }
                queuedCommands.remove(taskId);
                task.setStatus(TaskStatus.FAILED);
                task.setError("排队重试失败：" + e.getMessage());
                task.setUpdatedAt(Instant.now());
                persist();
            }
        }
    }

    private String queueMessage(Instant deadline) {
        long remain = Math.max(0, Duration.between(Instant.now(), deadline).toSeconds());
        return "厂商队列繁忙，正在后台排队重试（剩余等待 " + remain + " 秒）";
    }

    /**
     * 查询任务；未结束的异步任务会实时向厂商刷新状态
     */
    public MediaTask get(String taskId) {
        MediaTask task = tasks.get(taskId);
        if (task == null) {
            throw new IllegalArgumentException("生成任务不存在：" + taskId);
        }
        if (!task.getStatus().isFinal() && StringUtils.hasText(task.getProviderTaskId())) {
            refresh(task);
        }
        return task;
    }

    public Collection<MediaTask> list() {
        return tasks.values().stream()
                .sorted(Comparator.comparing(MediaTask::getCreatedAt,
                        Comparator.nullsLast(Comparator.reverseOrder())))
                .toList();
    }

    /**
     * 启动时恢复历史任务；taskUrl 单独存一份，避免 @JsonIgnore 导致轮询地址丢失
     */
    private void loadTasks() {
        if (!Files.isRegularFile(taskStoreFile)) {
            return;
        }
        try {
            StoredTasks stored = objectMapper.readValue(taskStoreFile.toFile(), StoredTasks.class);
            if (stored.tasks() != null) {
                for (MediaTask task : stored.tasks()) {
                    if (!StringUtils.hasText(task.getId())) {
                        continue;
                    }
                    if (task.getUrls() == null) {
                        task.setUrls(new ArrayList<>());
                    }
                    if (task.getStatus() == null) {
                        task.setStatus(TaskStatus.FAILED);
                    }
                    if (stored.taskUrls() != null && task.getTaskUrl() == null) {
                        task.setTaskUrl(stored.taskUrls().get(task.getId()));
                    }
                    tasks.put(task.getId(), task);
                }
            }
            log.info("已恢复历史生成任务 {} 条：{}", tasks.size(), taskStoreFile);
        } catch (Exception e) {
            log.warn("加载历史生成任务失败，忽略本地缓存：{}", e.getMessage());
        }
    }

    /**
     * 全量落盘（任务数受 MAX_HISTORY 限制，直接覆盖写，先写临时文件再原子替换）
     */
    private synchronized void persist() {
        trimHistory();
        try {
            List<MediaTask> snapshot = tasks.values().stream()
                    .sorted(Comparator.comparing(MediaTask::getCreatedAt,
                            Comparator.nullsLast(Comparator.naturalOrder())))
                    .toList();
            Map<String, String> taskUrls = new LinkedHashMap<>();
            for (MediaTask task : snapshot) {
                if (StringUtils.hasText(task.getTaskUrl())) {
                    taskUrls.put(task.getId(), task.getTaskUrl());
                }
            }
            Files.createDirectories(taskStoreFile.getParent());
            Path tmp = taskStoreFile.resolveSibling(taskStoreFile.getFileName() + ".tmp");
            // 美化输出：任务记录是给人排查用的，压成一行既不便于阅读也不便于 diff
            objectMapper.writerWithDefaultPrettyPrinter().writeValue(tmp.toFile(), new StoredTasks(snapshot, taskUrls));
            Files.move(tmp, taskStoreFile, StandardCopyOption.REPLACE_EXISTING);
        } catch (Exception e) {
            log.warn("保存生成任务记录失败：{}", e.getMessage());
        }
    }

    /**
     * 超出保留上限时，优先淘汰最早的已结束任务，避免误删正在执行的任务
     */
    private void trimHistory() {
        if (tasks.size() <= MAX_HISTORY) {
            return;
        }
        List<MediaTask> finished = tasks.values().stream()
                .filter(task -> task.getStatus() != null && task.getStatus().isFinal())
                .sorted(Comparator.comparing(MediaTask::getCreatedAt,
                        Comparator.nullsLast(Comparator.naturalOrder())))
                .toList();
        for (MediaTask task : finished) {
            if (tasks.size() <= MAX_HISTORY) {
                break;
            }
            tasks.remove(task.getId());
            lastQueryAt.remove(task.getId());
        }
    }

    private void refresh(MediaTask task) {
        synchronized (task) {
            if (task.getStatus().isFinal()) {
                return;
            }
            Instant now = Instant.now();
            Instant last = lastQueryAt.get(task.getId());
            if (last != null && now.isBefore(last.plus(minQueryInterval))) {
                // 距上次查询不足最小间隔：直接返回本地缓存的状态，避免把厂商频控打满
                return;
            }
            lastQueryAt.put(task.getId(), now);
            try {
                MediaProviderRegistry.Resolved resolved = providerRegistry.resolve(
                        task.getProvider(), task.getType(), task.getModel());
                MediaTarget target = withTaskUrl(resolved.target(), task.getTaskUrl());
                ProviderResult result = resolved.provider().query(target, task.getProviderTaskId());
                apply(task, resolved, result);
            } catch (Exception e) {
                log.warn("刷新任务状态失败 taskId={}：{}", task.getId(), e.getMessage());
                task.setError("刷新任务状态失败：" + e.getMessage());
                task.setUpdatedAt(Instant.now());
                persist();
            }
        }
    }

    private void apply(MediaTask task, MediaProviderRegistry.Resolved resolved, ProviderResult result) {
        task.setUpdatedAt(Instant.now());
        if (StringUtils.hasText(result.getTaskId())) {
            task.setProviderTaskId(result.getTaskId());
        }
        if (result.getStatus() == null) {
            if (!StringUtils.hasText(task.getProviderTaskId())) {
                // 还没拿到厂商任务号就失败，后续无从重试，只能如实置为失败
                task.setStatus(TaskStatus.FAILED);
                task.setError(result.getError() == null ? "生成失败" : result.getError());
                log.warn("任务失败 taskId={} provider={}：{}", task.getId(), task.getProvider(), task.getError());
                persist();
                return;
            }
            // 瞬时失败（厂商限流 / 队列满 / 网络抖动）：保持原状态并只记录提示，
            // 否则一次「查询过于频繁」就会把仍在生成的任务判成 FAILED，之后再也不轮询
            log.warn("任务状态本次未刷新 taskId={} provider={}：{}",
                    task.getId(), task.getProvider(), result.getError());
            task.setError(result.getError());
            persist();
            return;
        }
        TaskStatus status = result.getStatus();
        switch (status) {
            case SUCCEEDED -> {
                task.setUrls(storageService.persistAll(result.getUrls(), task.getType()));
                task.setStatus(TaskStatus.SUCCEEDED);
                task.setError(null);
                lastQueryAt.remove(task.getId());
                log.info("任务完成 taskId={} 结果数={}", task.getId(), task.getUrls().size());
            }
            case FAILED -> {
                task.setStatus(TaskStatus.FAILED);
                task.setError(result.getError() == null ? "生成失败" : result.getError());
                lastQueryAt.remove(task.getId());
                log.warn("任务失败 taskId={} provider={}：{}", task.getId(), task.getProvider(), task.getError());
            }
            default -> task.setStatus(status);
        }
        persist();
    }

    /**
     * 使用提交时记录的轮询地址（避免配置调整后旧任务的查询地址被改写）
     */
    private MediaTarget withTaskUrl(MediaTarget target, String taskUrl) {
        if (!StringUtils.hasText(taskUrl) || taskUrl.equals(target.taskUrl())) {
            return target;
        }
        return new MediaTarget(target.type(), target.protocol(), target.model(),
                target.url(), taskUrl, target.provider(), target.extra());
    }

    /**
     * 落盘结构：任务本体 + 任务号到轮询地址的映射
     */
    public record StoredTasks(List<MediaTask> tasks, Map<String, String> taskUrls) {
    }
}
