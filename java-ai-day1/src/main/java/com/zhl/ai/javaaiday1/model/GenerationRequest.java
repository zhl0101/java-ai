package com.zhl.ai.javaaiday1.model;

import lombok.Data;

/**
 * @author zhl
 * @version 1.0.0
 * @Description 统一的生成请求参数（表单/JSON 均可绑定）
 * @createTime 2026年10月26日 14:26
 */
@Data
public class GenerationRequest {

    /** 用户需求描述，可为空（仅上传文档时由大模型提炼） */
    private String prompt;

    /** auto | image | image_edit | video | image_to_video */
    private String type = "auto";

    /** 厂商标识，为空使用默认厂商 */
    private String provider;

    /** 模型名称，为空使用厂商默认模型 */
    private String model;

    /** 尺寸，如 1024*1024 / 1280*720 */
    private String size;

    /** 视频时长（秒） */
    private Integer duration;

    /** 反向提示词 */
    private String negativePrompt;
}
