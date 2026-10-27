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
}
