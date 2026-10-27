package com.zhl.ai.javaaiday1.model;

import com.zhl.ai.javaaiday1.config.AiProperties;
import org.springframework.util.StringUtils;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * @author zhl
 * @version 1.0.0
 * @Description 已解析完成的请求目标：协议、模型、提交地址、任务轮询地址与附加请求字段。
 *              地址由配置中「能力/模型」级别的 endpoint 计算得出，厂商适配层不再自行拼接；
 *              task-path 里的 {taskId} 及常见别名（{task_id}、{video_id}、{VIDEO_ID}）在查询时替换
 * @createTime 2026年10月26日 16:15
 */
public record MediaTarget(
        GenerationType type,
        String protocol,
        String model,
        String url,
        String taskUrl,
        AiProperties.Provider provider,
        Map<String, Object> extra
) {

    /** 被识别为「厂商任务号」的占位符名，统一替换成查询时传入的 ID */
    private static final List<String> TASK_ID_ALIASES =
            List.of("taskid", "task_id", "id", "videoid", "video_id");

    /** 被识别为「模型名」的占位符名，与解析阶段填充的规则保持一致 */
    private static final List<String> MODEL_ALIASES =
            List.of("model", "models", "model_name", "modelname");

    public MediaTarget {
        extra = extra == null || extra.isEmpty()
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(extra));
    }

    /**
     * 替换任务号得到实际的轮询地址
     */
    public String resolveTaskUrl(String taskId) {
        if (!StringUtils.hasText(taskUrl) || !StringUtils.hasText(taskId)) {
            return null;
        }
        Map<String, String> variables = new LinkedHashMap<>();
        TASK_ID_ALIASES.forEach(alias -> variables.put(alias, taskId));
        if (StringUtils.hasText(model)) {
            MODEL_ALIASES.forEach(alias -> variables.put(alias, model));
        }
        return UrlTemplate.fill(taskUrl, variables);
    }
}
