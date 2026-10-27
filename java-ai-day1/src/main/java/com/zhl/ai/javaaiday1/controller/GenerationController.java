package com.zhl.ai.javaaiday1.controller;

import com.zhl.ai.javaaiday1.model.GenerationRequest;
import com.zhl.ai.javaaiday1.model.MediaTask;
import com.zhl.ai.javaaiday1.service.MediaTaskService;
import com.zhl.ai.javaaiday1.service.MultimodalGenerationService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.Collection;
import java.util.List;

/**
 * @author zhl
 * @version 1.0.0
 * @Description 多模态生成接口：根据文字 / 文档 / 图片 / 视频需求，输出图片、修图结果或视频
 * @createTime 2026年10月26日 15:20
 */
@Slf4j
@RestController
@RequestMapping("/ai/generate")
public class GenerationController {

    private final MultimodalGenerationService generationService;

    private final MediaTaskService mediaTaskService;

    public GenerationController(MultimodalGenerationService generationService, MediaTaskService mediaTaskService) {
        this.generationService = generationService;
        this.mediaTaskService = mediaTaskService;
    }

    /**
     * 统一生成入口（支持文字 + 文档/图片/视频附件）
     * <p>type 留空或 auto 时，由大模型根据需求与素材判断生成类型</p>
     */
    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public MediaTask generate(@ModelAttribute GenerationRequest request,
                              @RequestParam(name = "files", required = false) List<MultipartFile> files) {
        return generationService.generate(request, files);
    }

    /**
     * 纯文字/JSON 方式的生成入口
     */
    @PostMapping(value = "/text", consumes = MediaType.APPLICATION_JSON_VALUE)
    public MediaTask generateByText(@RequestBody GenerationRequest request) {
        return generationService.generate(request, null);
    }

    /**
     * 查询任务状态：图片一般秒级返回，视频需要轮询直到 status=SUCCEEDED
     */
    @GetMapping("/tasks/{id}")
    public MediaTask task(@PathVariable String id) {
        return mediaTaskService.get(id);
    }

    /**
     * 最近的任务列表（内存存储，重启后清空）
     */
    @GetMapping("/tasks")
    public Collection<MediaTask> tasks() {
        return mediaTaskService.list();
    }
}
