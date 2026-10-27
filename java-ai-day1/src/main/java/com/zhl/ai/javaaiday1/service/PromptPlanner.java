package com.zhl.ai.javaaiday1.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhl.ai.javaaiday1.model.GenerationPlan;
import com.zhl.ai.javaaiday1.model.GenerationType;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * @author zhl
 * @version 1.0.0
 * @Description 意图规划器：结合用户文字 + 上传文档 + 素材类型，判断应该生成图片 / 修图 / 视频，
 *              并把需求改写成适合生成模型的详细提示词；大模型不可用时退化为关键词规则
 * @createTime 2026年10月26日 15:00
 */
@Slf4j
@Service
public class PromptPlanner {

    private static final String SYSTEM_PROMPT = """
            你是多模态内容生成规划助手。请阅读用户需求（可能附带文档内容或素材类型），判断应该生成什么，
            并严格输出 JSON，不要输出 Markdown 代码块或任何解释：
            {
              "type": "image | image_edit | video | image_to_video | video_edit",
              "prompt": "交给生成模型的详细中文描述，需包含画面主体、场景、风格、构图、光线；视频需包含镜头运动",
              "negativePrompt": "不希望出现的元素，可为空",
              "size": "图片 1024*1024 / 1280*720 / 720*1280；视频 1280*720 / 720*1280",
              "duration": 5
            }
            判定规则：
            1. 用户提到剪辑、合成视频、动画、动态画面、运镜时选 video；若同时提供了图片则选 image_to_video。
            2. 用户要求基于提供的图片做修改、去水印、换背景、风格化、扩图、P图时选 image_edit。
            3. 用户提供视频并要求修改、局部重绘、换风格、去物体、P视频时选 video_edit。
            4. 其余需要画面的需求选 image。
            5. prompt 必须把文档或需求里的关键信息（产品卖点、文案、风格、目标人群）自然融入画面描述，而不是简单复述原文。
            6. duration 必须是 2~30 的整数；-1 表示由模型自动决定时长，仅当用户明确要求自动或未指定时长时使用。
            """;

    private static final String[] VIDEO_KEYWORDS = {
            "视频", "动画", "短片", "动态画面", "运镜", "vlog", "电影感", "镜头"
    };

    private static final String[] EDIT_KEYWORDS = {
            "p图", "P图", "修图", "修改", "改成", "换成", "去掉", "去除", "换背景", "抠图",
            "美化", "调色", "风格化", "扩图", "加文字", "消除"
    };

    private final ChatModelRegistry chatModelRegistry;
    private final ObjectMapper objectMapper;

    public PromptPlanner(ChatModelRegistry chatModelRegistry, ObjectMapper objectMapper) {
        this.chatModelRegistry = chatModelRegistry;
        this.objectMapper = objectMapper;
    }

    /**
     * 生成执行计划
     *
     * @param prompt       用户原始需求
     * @param requested    前端指定的类型，null 表示自动识别
     * @param hasImage     是否上传了图片
     * @param hasVideo     是否上传了视频素材
     * @param documentText 文档解析出的文本
     * @param providerId   意图识别使用的厂商（一般与生成厂商一致）
     * @param model        意图识别使用的模型
     */
    public GenerationPlan plan(String prompt, GenerationType requested, boolean hasImage, boolean hasVideo,
                               String documentText, String providerId, String model) {
        GenerationPlan llmPlan = null;
        if (chatModelRegistry.hasUsableTextModel()) {
            String userContent = buildUserContent(prompt, hasImage, hasVideo, documentText);
            try {
                String answer = chatModelRegistry.complete(SYSTEM_PROMPT, userContent, providerId, model);
                llmPlan = parse(answer);
            } catch (Exception e) {
                log.warn("大模型意图识别失败，退化为关键词规则：{}", e.getMessage());
            }
        }

        String intentText = (prompt == null ? "" : prompt) + " " + (documentText == null ? "" : documentText);
        GenerationType type = requested != null
                ? requested
                : (llmPlan != null && llmPlan.type() != null
                ? llmPlan.type()
                : heuristicType(intentText, hasImage, hasVideo));

        String finalPrompt = llmPlan != null && StringUtils.hasText(llmPlan.prompt())
                ? llmPlan.prompt()
                : fallbackPrompt(prompt, documentText);

        if (!StringUtils.hasText(finalPrompt)) {
            throw new IllegalArgumentException("请描述你想要生成的内容，或上传包含需求的文档");
        }

        String negativePrompt = llmPlan != null && StringUtils.hasText(llmPlan.negativePrompt())
                ? llmPlan.negativePrompt() : "";

        String size = llmPlan != null && StringUtils.hasText(llmPlan.size())
                ? llmPlan.size() : defaultSize(type);

        Integer duration = llmPlan != null && llmPlan.duration() != null ? llmPlan.duration() : 5;

        log.info("生成计划：type={} size={} duration={} prompt={}", type, size, duration, finalPrompt);
        return new GenerationPlan(type, finalPrompt, negativePrompt, size, duration);
    }

    private String buildUserContent(String prompt, boolean hasImage, boolean hasVideo, String documentText) {
        StringBuilder builder = new StringBuilder();
        builder.append("用户需求：").append(StringUtils.hasText(prompt) ? prompt : "（未填写，请从文档中提炼）").append('\n');
        builder.append("素材情况：").append(hasImage ? "用户上传了图片；" : "无图片；")
                .append(hasVideo ? "用户上传了视频；" : "无视频；").append('\n');
        if (StringUtils.hasText(documentText)) {
            builder.append("文档内容节选：\n").append(documentText);
        }
        return builder.toString();
    }

    private GenerationPlan parse(String answer) {
        if (!StringUtils.hasText(answer)) {
            return null;
        }
        int start = answer.indexOf('{');
        int end = answer.lastIndexOf('}');
        if (start < 0 || end <= start) {
            return null;
        }
        try {
            JsonNode node = objectMapper.readTree(answer.substring(start, end + 1));
            GenerationType type = GenerationType.from(node.path("type").asText(null));
            String prompt = node.path("prompt").asText("");
            String negativePrompt = node.path("negativePrompt").asText("");
            String size = node.path("size").asText("");
            Integer duration = node.hasNonNull("duration") ? node.path("duration").asInt() : null;
            return new GenerationPlan(type, prompt, negativePrompt, size, duration);
        } catch (Exception e) {
            log.warn("解析大模型规划结果失败：{}", e.getMessage());
            return null;
        }
    }

    private GenerationType heuristicType(String text, boolean hasImage, boolean hasVideo) {
        if (hasVideo && containsAny(text, EDIT_KEYWORDS)) {
            return GenerationType.VIDEO_EDIT;
        }
        if (containsAny(text, VIDEO_KEYWORDS)) {
            return hasImage ? GenerationType.IMAGE_TO_VIDEO : GenerationType.VIDEO;
        }
        if (hasImage && containsAny(text, EDIT_KEYWORDS)) {
            return GenerationType.IMAGE_EDIT;
        }
        return GenerationType.IMAGE;
    }

    private String fallbackPrompt(String prompt, String documentText) {
        if (StringUtils.hasText(prompt)) {
            return prompt.trim();
        }
        if (StringUtils.hasText(documentText)) {
            String excerpt = documentText.length() > 500 ? documentText.substring(0, 500) : documentText;
            return "根据以下内容设计一张宣传画面：" + excerpt;
        }
        return "";
    }

    private String defaultSize(GenerationType type) {
        return type.isVideo() ? "1280*720" : "1024*1024";
    }

    private boolean containsAny(String text, String[] keywords) {
        if (!StringUtils.hasText(text)) {
            return false;
        }
        for (String keyword : keywords) {
            if (text.contains(keyword)) {
                return true;
            }
        }
        return false;
    }
}
