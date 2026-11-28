package com.clipflow.studio.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * AI 模型网关配置属性（对应 application.yml 中的 app.ai）：
 * 支持 LLM（mock / openai / antigravity）、文生图（mock / openai / antigravity）、TTS（mock / edge / openai）独立配置。
 */
@Validated
@ConfigurationProperties(prefix = "app.ai")
public record AiProperties(
        @Valid LlmConfig llm,
        @Valid ImageConfig image,
        @Valid TtsConfig tts
) {
    /**
     * 大语言模型配置：
     * - mock：本地零成本确定性生成；
     * - openai：远端 OpenAI 兼容接口（如 DeepSeek）；
     * - antigravity：本机官方 Antigravity CLI / Python SDK 本地桥接（免 API Key）。
     */
    public record LlmConfig(
            @NotBlank String provider,
            String baseUrl,
            String apiKey,
            @NotBlank String model,
            @NotBlank String compressorModel,
            @Positive int maxInputTokens,
            @Positive int maxRepairRetries,
            @Valid AntigravityConfig antigravity
    ) {}

    /**
     * 本机官方 Antigravity CLI / Python SDK 桥接专属配置（对应 app.ai.llm.antigravity，同时供本机生图复用）。
     *
     * @param mode               桥接方式：auto | cli | sdk
     * @param cliPath            agy 命令行可执行文件路径或命令名
     * @param pythonPath         Python 3 解释器路径
     * @param model              可选指定文本推理模型标识（留空使用本机默认）
     * @param imageAgentModel    调用本机生图子智能体时使用的轻量调度模型（默认 gemini-3.8-flash-low 提速）
     * @param effort             可选推理强度：low | medium | high | xhigh | max
     * @param timeoutSeconds     单次文本推理最大超时时间（秒）
     * @param imageTimeoutSeconds 单张本机 AI 生图最大超时时间（秒）
     */
    public record AntigravityConfig(
            @NotBlank String mode,
            @NotBlank String cliPath,
            @NotBlank String pythonPath,
            String model,
            String imageAgentModel,
            String effort,
            @Positive int timeoutSeconds,
            @Positive int imageTimeoutSeconds
    ) {}

    /**
     * 文生图模型配置：
     * provider 支持 mock | openai（SiliconFlow Flux 等）| antigravity（本机 agy 内置生图子智能体，免 API Key）。
     */
    public record ImageConfig(
            @NotBlank String provider,
            String baseUrl,
            String apiKey,
            @NotBlank String model,
            @Positive int maxConcurrency
    ) {}

    /**
     * 多角色语音合成（TTS）配置：
     * provider 支持 mock | edge（微软免费真人神经网络中文语音 Edge-TTS，免 API Key）| openai。
     */
    public record TtsConfig(
            @NotBlank String provider,
            String baseUrl,
            String apiKey,
            String edgeTtsPath,
            @NotBlank String defaultVoice,
            @Positive int maxConcurrency
    ) {}
}
