package com.zhl.ai.javaaiday1.service;

import com.zhl.ai.javaaiday1.config.AiProperties;
import com.zhl.ai.javaaiday1.model.GenerationType;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

/**
 * @author zhl
 * @version 1.0.0
 * @Description 素材落盘服务：把厂商返回的临时链接（通常 24 小时过期）转存到本地，并转发成可访问 URL
 * @createTime 2026年10月26日 14:40
 */
@Slf4j
@Service
public class MediaStorageService {

    private static final DateTimeFormatter DATE_FORMAT = DateTimeFormatter.ofPattern("yyyyMMdd");

    private final AiProperties properties;
    private final RestClient downloadClient;

    public MediaStorageService(AiProperties properties) {
        this.properties = properties;
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(15))
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(Duration.ofSeconds(180));
        this.downloadClient = RestClient.builder().requestFactory(requestFactory).build();
    }

    /**
     * 保存用户上传的素材，返回对外可访问的 URL
     */
    public String storeUpload(MultipartFile file) {
        try {
            String extension = extensionOf(file.getOriginalFilename(), file.getContentType());
            Path target = resolveFolder("uploads").resolve(fileName(extension));
            Files.createDirectories(target.getParent());
            Files.copy(file.getInputStream(), target);
            return toPublicUrl(target);
        } catch (IOException e) {
            throw new IllegalStateException("保存上传文件失败：" + e.getMessage(), e);
        }
    }

    /**
     * 批量转存生成结果（支持 http 链接与 data:base64）
     */
    public List<String> persistAll(List<String> sources, GenerationType type) {
        List<String> urls = new ArrayList<>();
        if (sources == null) {
            return urls;
        }
        for (String source : sources) {
            String url = persist(source, type);
            if (StringUtils.hasText(url)) {
                urls.add(url);
            }
        }
        return urls;
    }

    /**
     * 转存单个生成结果
     */
    public String persist(String source, GenerationType type) {
        if (!StringUtils.hasText(source)) {
            return null;
        }
        try {
            Fetched fetched = fetch(source);
            String extension = extensionOf(null, fetched.contentType(), type);
            Path target = resolveFolder(type.isVideo() ? "media/videos" : "media/images").resolve(fileName(extension));
            Files.createDirectories(target.getParent());
            Files.write(target, fetched.bytes());
            log.debug("生成结果已转存：{} -> {}", source, target);
            return toPublicUrl(target);
        } catch (Exception e) {
            log.warn("转存生成结果失败，直接返回厂商临时链接：{}", e.getMessage());
            return source;
        }
    }

    /**
     * 把上传的图片转换为厂商可直接使用的参考图（base64 data URI 或公网 URL）
     */
    public String toProviderSourceImage(MultipartFile file) {
        try {
            if ("url".equalsIgnoreCase(properties.getMedia().getImageSourceMode())) {
                return storeUpload(file);
            }
            String contentType = StringUtils.hasText(file.getContentType()) ? file.getContentType() : "image/png";
            String base64 = Base64.getEncoder().encodeToString(file.getBytes());
            return "data:" + contentType + ";base64," + base64;
        } catch (IOException e) {
            throw new IllegalStateException("读取上传图片失败：" + e.getMessage(), e);
        }
    }

    /**
     * 读取素材字节流，供需要 multipart 上传的厂商使用
     */
    public byte[] readBytes(String source) {
        return fetch(source).bytes();
    }

    private Fetched fetch(String source) {
        if (source.startsWith("data:")) {
            int index = source.indexOf(',');
            if (index < 0) {
                throw new IllegalArgumentException("非法的 data URI 素材");
            }
            String meta = source.substring(5, index);
            String payload = source.substring(index + 1);
            String contentType = meta.split(";")[0];
            byte[] bytes = meta.contains("base64")
                    ? Base64.getDecoder().decode(payload)
                    : URLDecoder.decode(payload, StandardCharsets.UTF_8).getBytes(StandardCharsets.UTF_8);
            return new Fetched(bytes, contentType);
        }
        if (source.startsWith("http://") || source.startsWith("https://")) {
            ResponseEntity<byte[]> response = downloadClient.get().uri(source).retrieve().toEntity(byte[].class);
            String contentType = response.getHeaders().getContentType() == null
                    ? null
                    : response.getHeaders().getContentType().toString();
            return new Fetched(response.getBody() == null ? new byte[0] : response.getBody(), contentType);
        }
        throw new IllegalArgumentException("不支持的素材地址：" + source);
    }

    private Path resolveFolder(String folder) {
        Path root = Paths.get(properties.getMedia().getStorageDir()).toAbsolutePath().normalize();
        return root.resolve(folder).resolve(LocalDate.now().format(DATE_FORMAT));
    }

    private String fileName(String extension) {
        return UUID.randomUUID().toString().replace("-", "") + extension;
    }

    private String toPublicUrl(Path path) {
        Path root = Paths.get(properties.getMedia().getStorageDir()).toAbsolutePath().normalize();
        String relative = root.relativize(path.toAbsolutePath().normalize()).toString().replace('\\', '/');
        return trimSlash(properties.getPublicBaseUrl()) + normalizePrefix() + "/" + relative;
    }

    private String normalizePrefix() {
        String prefix = properties.getMedia().getUrlPrefix();
        if (!StringUtils.hasText(prefix)) {
            return "/files";
        }
        String normalized = prefix.startsWith("/") ? prefix : "/" + prefix;
        return normalized.endsWith("/") ? normalized.substring(0, normalized.length() - 1) : normalized;
    }

    private String trimSlash(String url) {
        if (!StringUtils.hasText(url)) {
            return "";
        }
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }

    private String extensionOf(String fileName, String contentType) {
        if (StringUtils.hasText(fileName) && fileName.contains(".")) {
            return "." + fileName.substring(fileName.lastIndexOf('.') + 1).toLowerCase();
        }
        return switch (contentType == null ? "" : contentType.toLowerCase()) {
            case "image/jpeg" -> ".jpg";
            case "image/webp" -> ".webp";
            case "image/gif" -> ".gif";
            case "video/mp4" -> ".mp4";
            case "video/quicktime" -> ".mov";
            case "text/plain" -> ".txt";
            default -> ".png";
        };
    }

    private String extensionOf(String fileName, String contentType, GenerationType type) {
        if (StringUtils.hasText(contentType) && contentType.toLowerCase().startsWith("video")) {
            return switch (contentType.toLowerCase()) {
                case "video/quicktime" -> ".mov";
                case "video/webm" -> ".webm";
                default -> ".mp4";
            };
        }
        if (StringUtils.hasText(contentType) && contentType.toLowerCase().startsWith("image")) {
            return extensionOf(fileName, contentType);
        }
        return type.isVideo() ? ".mp4" : ".png";
    }

    private record Fetched(byte[] bytes, String contentType) {
    }
}
