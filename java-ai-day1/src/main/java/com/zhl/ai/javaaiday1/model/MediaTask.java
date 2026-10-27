package com.zhl.ai.javaaiday1.model;

import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * @author zhl
 * @version 1.0.0
 * @Description 生成任务，统一保存同步/异步厂商的生成状态
 * @createTime 2026年10月26日 14:24
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MediaTask {

    /** 本地任务号 */
    private String id;

    private GenerationType type;

    private String provider;

    private String model;

    private String prompt;

    /** 厂商侧异步任务号，同步返回结果的厂商为空 */
    private String providerTaskId;

    /** 提交时解析出的任务轮询地址（由配置 task-path 决定，含 {taskId} 占位） */
    @JsonIgnore
    private String taskUrl;

    private TaskStatus status;

    /** 生成结果 URL（已落地到本地静态目录，可直接预览/下载） */
    @Builder.Default
    private List<String> urls = new ArrayList<>();

    private String error;

    private Instant createdAt;

    private Instant updatedAt;
}
