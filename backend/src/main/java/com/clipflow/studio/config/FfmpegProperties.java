package com.clipflow.studio.config;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * FFmpeg 命令行渲染配置属性（对应 application.yml 中的 app.ffmpeg）。
 *
 * @param binaryPath     ffmpeg 可执行文件路径或命令名
 * @param ffprobePath    ffprobe 可执行文件路径或命令名（用于读取真实音频时长）
 * @param timeoutSeconds 单次 FFmpeg 子进程最大执行超时时间（秒）
 */
@Validated
@ConfigurationProperties(prefix = "app.ffmpeg")
public record FfmpegProperties(
        @NotBlank String binaryPath,
        @NotBlank String ffprobePath,
        @Positive int timeoutSeconds
) {}
