package com.zhl.ai.javaaiday1.model;

/**
 * @author zhl
 * @version 1.0.0
 * @Description 生成任务状态，与厂商异步任务状态保持一致
 * @createTime 2026年10月26日 14:22
 */
public enum TaskStatus {

    PENDING,
    RUNNING,
    SUCCEEDED,
    FAILED;

    public boolean isFinal() {
        return this == SUCCEEDED || this == FAILED;
    }
}
