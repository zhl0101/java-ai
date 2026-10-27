package com.zhl.ai.javaaiday1.service;

import lombok.extern.slf4j.Slf4j;
import org.apache.tika.Tika;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

import java.io.InputStream;
import java.util.Locale;
import java.util.Set;

/**
 * @author zhl
 * @version 1.0.0
 * @Description 用户素材识别与文档解析：区分图片/视频/文档，并把文档转成纯文本供大模型理解
 * @createTime 2026年10月26日 14:55
 */
@Slf4j
@Service
public class DocumentTextExtractor {

    private static final Set<String> IMAGE_EXTENSIONS = Set.of("jpg", "jpeg", "png", "webp", "bmp", "gif");
    private static final Set<String> VIDEO_EXTENSIONS = Set.of("mp4", "mov", "avi", "mkv", "webm", "m4v");

    private static final int MAX_CHARS = 6000;

    private final Tika tika = new Tika();

    public boolean isImage(MultipartFile file) {
        String contentType = file.getContentType();
        if (StringUtils.hasText(contentType) && contentType.toLowerCase().startsWith("image/")) {
            return true;
        }
        return IMAGE_EXTENSIONS.contains(extensionOf(file));
    }

    public boolean isVideo(MultipartFile file) {
        String contentType = file.getContentType();
        if (StringUtils.hasText(contentType) && contentType.toLowerCase().startsWith("video/")) {
            return true;
        }
        return VIDEO_EXTENSIONS.contains(extensionOf(file));
    }

    /**
     * 解析文档内容（PDF/Word/Excel/PPT/TXT 等），失败返回空串
     */
    public String extractText(MultipartFile file) {
        try (InputStream inputStream = file.getInputStream()) {
            String text = tika.parseToString(inputStream);
            if (!StringUtils.hasText(text)) {
                return "";
            }
            String cleaned = text.replaceAll("\\s+", " ").trim();
            return cleaned.length() > MAX_CHARS ? cleaned.substring(0, MAX_CHARS) : cleaned;
        } catch (Exception e) {
            log.warn("文档解析失败，已跳过：{}，原因：{}", file.getOriginalFilename(), e.getMessage());
            return "";
        }
    }

    private String extensionOf(MultipartFile file) {
        String name = file.getOriginalFilename();
        if (!StringUtils.hasText(name) || !name.contains(".")) {
            return "";
        }
        return name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
    }
}
