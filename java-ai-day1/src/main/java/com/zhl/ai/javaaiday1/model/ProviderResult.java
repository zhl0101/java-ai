package com.zhl.ai.javaaiday1.model;

import lombok.Builder;
import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * @author zhl
 * @version 1.0.0
 * @Description 厂商接口返回结果：同步厂商直接返回 SUCCEEDED + urls，异步厂商返回 PENDING + taskId
 * @createTime 2026年10月26日 14:25
 */
@Data
@Builder
public class ProviderResult {

    /** 厂商侧异步任务号 */
    private String taskId;

    private TaskStatus status;

    private List<String> urls;

    private String error;

    /** 是否属于厂商侧临时错误（队列满 / 限流），可由调用方稍后重试 */
    private boolean retryable;

    public static ProviderResult pending(String taskId) {
        return ProviderResult.builder()
                .taskId(taskId)
                .status(TaskStatus.PENDING)
                .urls(new ArrayList<>())
                .build();
    }

    public static ProviderResult success(List<String> urls) {
        return ProviderResult.builder()
                .status(TaskStatus.SUCCEEDED)
                .urls(urls == null ? new ArrayList<>() : urls)
                .build();
    }

    public static ProviderResult failure(String error) {
        return ProviderResult.builder()
                .status(TaskStatus.FAILED)
                .urls(new ArrayList<>())
                .error(error)
                .build();
    }

    /**
     * 瞬时失败（厂商限流、队列满、网络抖动）：status 为空表示「本次查询未拿到确定状态」，
     * 调用方应保留任务原有状态并在下次轮询重试，不要当成 FAILED
     */
    public static ProviderResult retryable(String taskId, String error) {
        return ProviderResult.builder()
                .taskId(taskId)
                .status(null)
                .urls(new ArrayList<>())
                .error(error)
                .build();
    }

    /**
     * 临时性失败：本次调用失败，但稍后重试可能成功（如提交阶段厂商队列满），
     * 由任务层转后台排队重提，与查询阶段的瞬时失败（{@link #retryable}）区分
     */
    public static ProviderResult retryableFailure(String error) {
        return ProviderResult.builder()
                .status(TaskStatus.FAILED)
                .urls(new ArrayList<>())
                .error(error)
                .retryable(true)
                .build();
    }
}
