package com.clipflow.studio.config;

import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.nio.file.Path;

/**
 * Web MVC 与静态资源映射配置：
 * 1. 提供 RestClient.Builder Bean 供 AI 网关调用外部 HTTP 模型服务；
 * 2. 配置跨域策略（CORS）与本地静态媒体资产目录（/files/** -> 本地磁盘图片/音频/MP4）映射。
 */
@Configuration
@RequiredArgsConstructor
public class WebConfig implements WebMvcConfigurer {

    private final AppStorageProperties storageProperties;

    @Bean
    public RestClient.Builder restClientBuilder() {
        return RestClient.builder();
    }

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        registry.addMapping("/**")
                .allowedOriginPatterns("*")
                .allowedMethods("GET", "POST", "PUT", "DELETE", "OPTIONS")
                .allowedHeaders("*")
                .allowCredentials(true)
                .maxAge(3600);
    }

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        // 将本地生成的分镜图片、TTS音频、成片MP4映射为可直接预览的 HTTP 静态路径
        Path absoluteBase = Path.of(storageProperties.baseDir()).toAbsolutePath().normalize();
        String location = absoluteBase.toUri().toString();
        if (!location.endsWith("/")) {
            location = location + "/";
        }
        String prefix = storageProperties.publicUrlPrefix();
        if (!prefix.endsWith("/**")) {
            prefix = prefix.endsWith("/") ? prefix + "**" : prefix + "/**";
        }
        registry.addResourceHandler(prefix).addResourceLocations(location);
    }
}
