package com.zhl.ai.javaaiday1.model;

/**
 * @author zhl
 * @version 1.0.0
 * @Description 由意图识别产出的生成计划
 * @createTime 2026年10月26日 14:26
 */
public record GenerationPlan(
        GenerationType type,
        String prompt,
        String negativePrompt,
        String size,
        Integer duration
) {
}
