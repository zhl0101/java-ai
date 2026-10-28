package com.zhl.ai.javaaiday1.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.StringUtils;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * @author zhl
 * @version 1.0.0
 * @Description 生成结果与上传素材的静态资源映射：{app.ai.media.url-prefix}/** -> 本地存储目录
 * @createTime 2026年10月26日 15:25
 */
@Slf4j
@Configuration
public class MediaWebConfig implements WebMvcConfigurer {

    private final AiProperties properties;

    public MediaWebConfig(AiProperties properties) {
        this.properties = properties;
    }

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        Path root = Paths.get(properties.getMedia().getStorageDir()).toAbsolutePath().normalize();
        // 目录不存在时 Path.toUri() 不会带结尾斜杠，Spring 的相对解析会少掉最后一级目录
        // （file:/.../java-ai/data -> file:/.../java-ai/media/...），导致 /files/** 全部 404。
        // 先确保目录存在，再强制补上结尾斜杠作为兜底
        try {
            Files.createDirectories(root);
        } catch (IOException e) {
            log.warn("创建素材存储目录失败，静态资源映射可能不可用：{}（{}）", root, e.getMessage());
        }
        String prefix = properties.getMedia().getUrlPrefix();
        if (!StringUtils.hasText(prefix)) {
            prefix = "/files";
        }
        String pattern = (prefix.startsWith("/") ? prefix : "/" + prefix) + "/**";
        String location = root.toUri().toString();
        if (!location.endsWith("/")) {
            location = location + "/";
        }
        registry.addResourceHandler(pattern).addResourceLocations(location);
        log.info("生成结果静态资源映射：{} -> {}（{}）", pattern, location, root);
    }
}
