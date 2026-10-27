package com.zhl.ai.javaaiday1.model;

import java.util.List;

/**
 * @author zhl
 * @version 1.0.0
 * @Description 厂商能力清单，供前端选择厂商/模型，并展示各能力实际请求地址便于排查
 * @createTime 2026年10月26日 14:25
 */
public record ProviderInfo(
        String id,
        String defaultProtocol,
        boolean enabled,
        boolean ready,
        List<TextModeInfo> textModes,
        List<String> chatModels,
        String defaultChatModel,
        List<String> imageModels,
        String defaultImageModel,
        String editImageModel,
        List<String> videoModels,
        String defaultVideoModel,
        String imageToVideoModel,
        String editVideoModel,
        Urls urls
) {

    /**
     * 文本接口形态：chat（Chat Completions）/ responses / messages
     */
    public record TextModeInfo(
            String mode,
            String protocol,
            String defaultModel,
            List<String> models,
            String url
    ) {
    }

    /**
     * 各能力解析后的实际请求地址
     */
    public record Urls(
            String chat,
            String responses,
            String messages,
            String image,
            String imageEdit,
            String video,
            String imageToVideo,
            String videoEdit,
            String task
    ) {
    }
}
