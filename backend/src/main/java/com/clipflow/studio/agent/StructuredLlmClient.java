package com.clipflow.studio.agent;

import com.clipflow.studio.ai.AiGateway;
import com.clipflow.studio.config.AiProperties;
import com.clipflow.studio.exception.BusinessException;
import com.clipflow.studio.exception.ErrorCode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * 强 Schema 结构化大模型调用客户端：
 * 统一执行 Markdown 代码围栏剥离、Jackson 强类型反序列化、自定义业务规则校验及自动追加错误信息的 Self-Repair 重试。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class StructuredLlmClient {

    private final AiGateway aiGateway;
    private final AiProperties aiProperties;
    private final ObjectMapper objectMapper;

    /** 结构化调用返回体（反序列化后的强类型对象 + 累计消耗 Token 数） */
    public record StructuredResult<T>(T value, int tokensUsed) {}

    /**
     * 调用大模型并将输出解析校验为指定 Java Record 类型；若处于 Mock 模式则直接执行本地确定性生成器。
     */
    public <T> StructuredResult<T> invoke(
            String systemPrompt,
            String userPrompt,
            Class<T> targetClass,
            Function<T, List<String>> validator,
            Supplier<T> mockSupplier,
            String modelOverride
    ) {
        if (aiGateway.isMockLlm()) {
            T mocked = mockSupplier.get();
            int estTokens = aiGateway.estimateTokens(systemPrompt) + aiGateway.estimateTokens(userPrompt) + 320;
            return new StructuredResult<>(mocked, estTokens);
        }

        int maxRetries = Math.max(1, aiProperties.llm().maxRepairRetries());
        int totalTokens = 0;
        String currentPrompt = userPrompt;
        String lastError = null;

        // 首次调用 + 校验失败自修复重试闭环
        for (int attempt = 0; attempt <= maxRetries; attempt++) {
            AiGateway.LlmCallResult res = aiGateway.chatJson(systemPrompt, currentPrompt, modelOverride);
            totalTokens += res.estimatedTokens();
            String cleaned = stripMarkdownFences(res.content());
            try {
                T parsed = objectMapper.readValue(cleaned, targetClass);
                List<String> errors = validator != null ? validator.apply(parsed) : List.of();
                if (errors == null || errors.isEmpty()) {
                    return new StructuredResult<>(parsed, totalTokens);
                }
                lastError = "业务校验未通过: " + String.join("; ", errors);
                log.warn("LLM 结构化业务校验失败 (第 {} 次尝试): {}", attempt + 1, lastError);
            } catch (Exception e) {
                lastError = "JSON 反序列化失败: " + e.getMessage();
                log.warn("LLM JSON 解析失败 (第 {} 次尝试): {}", attempt + 1, lastError);
            }
            // 将具体失败原因附回下一轮 Prompt，引导模型仅修复违规字段
            currentPrompt = userPrompt + "\n\n[上次输出格式或校验错误]\n" + lastError
                    + "\n请严格修正上述错误并仅输出合法的 JSON 对象。";
        }

        throw new BusinessException(ErrorCode.AI_PROVIDER_ERROR, "LLM 结构化输出多次自修复后仍失败: " + lastError);
    }

    /**
     * 剥离模型偶发包裹的 ```json ... ``` 代码块标记。
     */
    private String stripMarkdownFences(String raw) {
        if (raw == null) {
            return "";
        }
        String trimmed = raw.trim();
        if (trimmed.startsWith("```")) {
            int firstNewline = trimmed.indexOf('\n');
            if (firstNewline > 0) {
                trimmed = trimmed.substring(firstNewline + 1);
            }
            if (trimmed.endsWith("```")) {
                trimmed = trimmed.substring(0, trimmed.length() - 3);
            }
        }
        return trimmed.trim();
    }
}
