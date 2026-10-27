package com.zhl.ai.javaaiday1.model;

import lombok.Builder;
import lombok.Data;

/**
 * @author zhl
 * @version 1.0.0
 * @Description 提交给厂商的生成指令，屏蔽各厂商协议差异
 * @createTime 2026年10月26日 14:23
 */
@Data
@Builder
public class MediaCommand {

    /** 生成类型 */
    private GenerationType type;

    /** 厂商标识，为空时使用默认厂商 */
    private String provider;

    /** 模型名称，为空时使用厂商配置中的默认模型 */
    private String model;

    /** 正向提示词 */
    private String prompt;

    /** 反向提示词（不希望出现的元素） */
    private String negativePrompt;

    /** 尺寸，图片如 1024*1024，视频如 1280*720 */
    private String size;

    /** 生成数量，默认 1 */
    private Integer n;

    /** 视频时长（秒） */
    private Integer duration;

    /** 参考图（URL 或 data:base64），图生图 / 图生视频使用 */
    private String sourceImage;

    /** 参考视频公网 URL，视频编辑使用 */
    private String sourceVideo;

    /** DashScope 图像编辑功能：description_edit（指令编辑）、stylization_all（全局风格化）等 */
    private String function;
}
