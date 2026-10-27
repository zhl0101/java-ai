package com.zhl.ai.javaaiday1.service;

import com.zhl.ai.javaaiday1.model.GenerationPlan;
import com.zhl.ai.javaaiday1.model.GenerationRequest;
import com.zhl.ai.javaaiday1.model.GenerationType;
import com.zhl.ai.javaaiday1.model.MediaCommand;
import com.zhl.ai.javaaiday1.model.MediaTask;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.stream.Collectors;

/**
 * @author zhl
 * @version 1.0.0
 * @Description 多模态生成编排：解析用户上传的文档/图片/视频 + 文字需求，判断生成类型后分发给图片/视频服务
 * @createTime 2026年10月26日 15:10
 */
@Slf4j
@Service
public class MultimodalGenerationService {

    private final DocumentTextExtractor textExtractor;

    private final MediaStorageService storageService;

    private final PromptPlanner promptPlanner;

    private final MediaTaskService mediaTaskService;

    public MultimodalGenerationService(DocumentTextExtractor textExtractor,
                                       MediaStorageService storageService,
                                       PromptPlanner promptPlanner,
                                       MediaTaskService mediaTaskService) {
        this.textExtractor = textExtractor;
        this.storageService = storageService;
        this.promptPlanner = promptPlanner;
        this.mediaTaskService = mediaTaskService;
    }

    /**
     * 统一生成入口
     *
     * @param request 用户需求与厂商/模型选择
     * @param files   上传的文档、图片或视频素材（可为空）
     */
    public MediaTask generate(GenerationRequest request, List<MultipartFile> files) {
        List<MultipartFile> uploads = files == null ? List.of() : files.stream()
                .filter(file -> file != null && !file.isEmpty())
                .toList();

        MultipartFile imageFile = uploads.stream()
                .filter(textExtractor::isImage)
                .findFirst()
                .orElse(null);
        MultipartFile videoFile = uploads.stream()
                .filter(textExtractor::isVideo)
                .findFirst()
                .orElse(null);
        boolean hasVideo = videoFile != null;

        String documentText = uploads.stream()
                .filter(file -> !textExtractor.isImage(file) && !textExtractor.isVideo(file))
                .map(textExtractor::extractText)
                .filter(StringUtils::hasText)
                .collect(Collectors.joining("\n\n---\n\n"));
        if (hasVideo) {
            log.info("检测到视频素材：视频仅能作为「视频编辑」的输入，其余类型将只参考文字/文档描述");
        }

        GenerationType requested = GenerationType.from(request.getType());
        // 意图识别固定使用该厂商的默认对话模型，避免把出图模型名当成对话模型
        GenerationPlan plan = promptPlanner.plan(request.getPrompt(), requested, imageFile != null,
                hasVideo, documentText, request.getProvider(), null);

        GenerationType type = plan.type();
        if (imageFile != null && type == GenerationType.IMAGE) {
            // 用户既上传了图片又要求出图，走图生图保证结果与原图相关
            type = GenerationType.IMAGE_EDIT;
        }

        String sourceImage = null;
        if (type.needsSourceImage()) {
            if (imageFile == null) {
                throw new IllegalArgumentException("「" + typeText(type) + "」需要上传一张参考图片");
            }
            sourceImage = storageService.toProviderSourceImage(imageFile);
        }

        String sourceVideo = null;
        if (type.needsSourceVideo()) {
            if (videoFile == null) {
                throw new IllegalArgumentException("「" + typeText(type) + "」需要上传一段参考视频");
            }
            // 厂商需要能直接访问的视频地址，本地模式需把 public-base-url 配成公网地址
            sourceVideo = storageService.storeUpload(videoFile);
            log.info("视频编辑参考视频地址：{}", sourceVideo);
        }

        MediaCommand command = MediaCommand.builder()
                .type(type)
                .provider(request.getProvider())
                .model(request.getModel())
                .prompt(plan.prompt())
                .negativePrompt(StringUtils.hasText(request.getNegativePrompt())
                        ? request.getNegativePrompt() : plan.negativePrompt())
                .size(StringUtils.hasText(request.getSize()) ? request.getSize() : plan.size())
                .duration(request.getDuration() != null ? request.getDuration() : plan.duration())
                .sourceImage(sourceImage)
                .sourceVideo(sourceVideo)
                .n(1)
                .build();

        return mediaTaskService.submit(command);
    }

    private String typeText(GenerationType type) {
        return switch (type) {
            case IMAGE -> "文生图";
            case IMAGE_EDIT -> "图片编辑(P图)";
            case VIDEO -> "文生视频";
            case IMAGE_TO_VIDEO -> "图生视频";
            case VIDEO_EDIT -> "视频编辑(P视频)";
        };
    }
}
