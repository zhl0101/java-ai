package com.zhl.ai.javaaiday1.model;

import com.zhl.ai.javaaiday1.config.AiProperties;

/**
 * @author zhl
 * @version 1.0.0
 * @Description 已解析完成的文本接口请求目标
 * @createTime 2026年10月26日 17:20
 */
public record TextTarget(
        String mode,
        String protocol,
        String model,
        String url,
        AiProperties.Provider provider
) {
}
