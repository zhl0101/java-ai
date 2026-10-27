package com.zhl.ai.javaaiday1.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.StringUtils;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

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
        String prefix = properties.getMedia().getUrlPrefix();
        if (!StringUtils.hasText(prefix)) {
            prefix = "/files";
        }
        String pattern = (prefix.startsWith("/") ? prefix : "/" + prefix) + "/**";
        registry.addResourceHandler(pattern).addResourceLocations(root.toUri().toString());
        log.info("生成结果静态资源映射：{} -> {}", pattern, root);
    }
}
