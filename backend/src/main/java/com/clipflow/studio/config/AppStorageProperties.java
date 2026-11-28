package com.clipflow.studio.config;

import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 本地媒体资产存储配置属性（对应 application.yml 中的 app.storage）。
 *
 * @param baseDir         本地磁盘存储根目录（如 ./data/assets）
 * @param publicUrlPrefix 对外暴露的静态资源 URL 前缀（如 /files）
 */
@Validated
@ConfigurationProperties(prefix = "app.storage")
public record AppStorageProperties(
        @NotBlank String baseDir,
        @NotBlank String publicUrlPrefix
) {}
