package com.zhl.ai.javaaiday1.provider;

import com.zhl.ai.javaaiday1.model.GenerationType;
import com.zhl.ai.javaaiday1.model.MediaCommand;
import com.zhl.ai.javaaiday1.model.MediaTarget;
import com.zhl.ai.javaaiday1.model.ProviderResult;

/**
 * @author zhl
 * @version 1.0.0
 * @Description 生成协议适配层，新增协议只需实现该接口（请求地址由 MediaTarget 传入）
 * @createTime 2026年10月26日 14:30
 */
public interface MediaProvider {

    /** 协议标识：dashscope | openai-compatible，对应配置中的 protocol */
    String protocol();

    /** 是否支持该生成类型 */
    boolean supports(GenerationType type);

    /**
     * 提交生成任务
     *
     * @param target  已解析好的请求地址与模型
     * @param command 统一的生成指令
     */
    ProviderResult submit(MediaTarget target, MediaCommand command);

    /**
     * 查询异步任务状态（同步返回结果的协议不会被调用）
     */
    ProviderResult query(MediaTarget target, String providerTaskId);
}
