package com.hospital.surgerymobile.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

/**
 * CORS 默认关闭：未显式配置 {@code surgery.cors.allowed-origin-patterns}
 * （环境变量 {@code SURGERY_CORS_ALLOWED_ORIGIN_PATTERNS}）时不注册任何
 * 跨域映射。H5 与 API 同域部署、本地 ng serve 走 proxy 代理均不需要 CORS；
 * 确需浏览器直连跨域的本地联调才显式开启，如
 * {@code http://localhost:4200,http://localhost:4201}。
 * 裸 {@code *} 一律忽略，防止误配成任意来源可读接口响应。
 */
@Configuration
public class WebConfig implements WebMvcConfigurer {

    private final List<String> allowedOriginPatterns;

    public WebConfig(@Value("${surgery.cors.allowed-origin-patterns:}")
                     String allowedOriginPatterns) {
        this.allowedOriginPatterns = parsePatterns(allowedOriginPatterns);
    }

    /** 解析逗号分隔的来源模式：去空白、去空项、拒绝裸 * 与 *:*。 */
    static List<String> parsePatterns(String raw) {
        if (raw == null || raw.isBlank()) {
            return Collections.emptyList();
        }
        return Arrays.stream(raw.split(","))
                .map(String::trim)
                .filter(p -> !p.isEmpty())
                .filter(p -> !p.equals("*") && !p.equals("*:*"))
                .distinct()
                .collect(Collectors.toList());
    }

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        if (allowedOriginPatterns.isEmpty()) {
            return;
        }
        registry.addMapping("/api/**")
                .allowedOriginPatterns(
                        allowedOriginPatterns.toArray(new String[0]))
                .allowedMethods("GET", "POST", "PUT", "DELETE", "OPTIONS")
                .allowedHeaders("Content-Type", "X-Token");
    }
}
