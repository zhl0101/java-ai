package com.zhl.ai.javaaiday1.handler;

import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.Map;

/**
 * @author zhl
 * @version 1.0.0
 * @Description TODO 全局异常处理和请求日志
 * @createTime 2026年05月12日 09:17
 */
@RestControllerAdvice
@Slf4j
public class GlobalExceptionHandler {

    @ExceptionHandler(NoResourceFoundException.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    public Map<String, String> handleNoResource(NoResourceFoundException e) {
        log.debug("静态资源不存在: {}", e.getResourcePath());
        return Map.of("error", "资源不存在: " + e.getResourcePath());
    }

    @ExceptionHandler(ResourceAccessException.class)
    @ResponseStatus(HttpStatus.REQUEST_TIMEOUT)
    public Map<String, String> handleTimeout(ResourceAccessException e) {
        log.error("请求超时: {}", e.getMessage());
        return Map.of("error", "AI 服务响应超时，请稍后重试或简化问题");
    }

    @ExceptionHandler(IllegalArgumentException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public Map<String, String> handleBadRequest(IllegalArgumentException e) {
        log.warn("请求参数错误: {}", e.getMessage());
        return Map.of("error", e.getMessage() == null ? "请求参数错误" : e.getMessage());
    }

    @ExceptionHandler(Exception.class)
    @ResponseStatus(HttpStatus.INTERNAL_SERVER_ERROR)
    public Map<String, String> handleGeneral(Exception e, HttpServletResponse response) {
        // 客户端刷新/关闭页面、取消请求或网关超时都会断开连接，此时再写响应必然失败（Broken pipe）
        if (response.isCommitted() || isClientDisconnected(e)) {
            log.warn("客户端已断开连接，忽略本次响应写入失败：{}", e.getMessage());
            return null;
        }
        log.error("未知错误", e);
        return Map.of("error", "服务器内部错误：" + e.getMessage());
    }

    /**
     * 判断异常是否由客户端断开连接引起：
     * Spring 6.1 把连接中断包装为 AsyncRequestNotUsableException，Tomcat 原生抛 ClientAbortException
     */
    private boolean isClientDisconnected(Throwable error) {
        for (Throwable current = error; current != null && current != current.getCause(); current = current.getCause()) {
            if (current instanceof AsyncRequestNotUsableException
                    || "org.apache.catalina.connector.ClientAbortException".equals(current.getClass().getName())) {
                return true;
            }
        }
        return false;
    }
}
