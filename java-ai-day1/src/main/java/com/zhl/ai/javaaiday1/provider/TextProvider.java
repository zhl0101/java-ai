package com.zhl.ai.javaaiday1.provider;

import com.zhl.ai.javaaiday1.model.TextTarget;
import reactor.core.publisher.Flux;

/**
 * @author zhl
 * @version 1.0.0
 * @Description 文本接口协议适配层：
 *              openai-compatible（Chat Completions）、openai-responses（Responses API）、
 *              anthropic-messages（Claude Messages API）
 * @createTime 2026年10月26日 17:20
 */
public interface TextProvider {

    /** 协议标识，对应 EndpointResolver 中的文本协议常量 */
    String protocol();

    /**
     * 同步对话
     */
    String complete(TextTarget target, String system, String user);

    /**
     * 流式对话，未实现流式的协议默认返回一次性结果
     */
    default Flux<String> stream(TextTarget target, String system, String user) {
        try {
            String content = complete(target, system, user);
            return Flux.just(content == null ? "" : content);
        } catch (Exception e) {
            return Flux.error(e);
        }
    }
}
