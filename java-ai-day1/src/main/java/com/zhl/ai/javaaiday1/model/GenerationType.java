package com.zhl.ai.javaaiday1.model;

import java.util.Locale;

/**
 * @author zhl
 * @version 1.0.0
 * @Description 多模态生成类型
 * @createTime 2026年10月26日 14:22
 */
public enum GenerationType {

    /** 文生图 */
    IMAGE,

    /** 图生图 / 图片编辑（P图） */
    IMAGE_EDIT,

    /** 文生视频 */
    VIDEO,

    /** 图生视频（以上传图片为首帧） */
    IMAGE_TO_VIDEO,

    /** 视频编辑（基于上传视频做重绘/风格化等改写） */
    VIDEO_EDIT;

    public boolean isVideo() {
        return this == VIDEO || this == IMAGE_TO_VIDEO || this == VIDEO_EDIT;
    }

    public boolean needsSourceImage() {
        return this == IMAGE_EDIT || this == IMAGE_TO_VIDEO;
    }

    public boolean needsSourceVideo() {
        return this == VIDEO_EDIT;
    }

    /**
     * 解析前端传入的类型，auto / 空 返回 null 表示交由意图识别决定
     */
    public static GenerationType from(String raw) {
        if (raw == null || raw.isBlank() || "auto".equalsIgnoreCase(raw.trim())) {
            return null;
        }
        String value = raw.trim().toLowerCase(Locale.ROOT);
        return switch (value) {
            case "image", "img", "t2i", "图片", "文生图" -> IMAGE;
            case "image_edit", "edit", "img2img", "p图", "修图", "图片编辑" -> IMAGE_EDIT;
            case "video", "t2v", "视频", "文生视频" -> VIDEO;
            case "image_to_video", "i2v", "图生视频" -> IMAGE_TO_VIDEO;
            case "video_edit", "v2v", "p视频", "视频编辑" -> VIDEO_EDIT;
            default -> throw new IllegalArgumentException("不支持的生成类型: " + raw
                    + "，可选值：auto / image / image_edit / video / image_to_video / video_edit");
        };
    }
}
