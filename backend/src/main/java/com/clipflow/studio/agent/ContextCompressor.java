package com.clipflow.studio.agent;

import com.clipflow.studio.ai.AiGateway;
import com.clipflow.studio.config.AiProperties;
import com.clipflow.studio.model.dto.LlmSchemas;
import com.clipflow.studio.model.entity.CharacterBible;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.List;
import java.util.stream.Collectors;

/**
 * 上下文压缩与 Token 预算守护器（ContextCompressor）：
 * 1. 按固定优先级预算（默认 6000 tokens）拼装分片脚本生成 Prompt，超限时自动裁剪低优先级块；
 * 2. 分片间执行串行滚动摘要压缩（<=280字）并提取角色动态状态增量（Entity Delta）。
 */
@Service
@RequiredArgsConstructor
public class ContextCompressor {

    private final AiProperties aiProperties;
    private final AiGateway aiGateway;
    private final StructuredLlmClient structuredLlmClient;

    /**
     * 按 P1~P5 优先级组装受预算约束的分镜脚本生成上下文。
     */
    public String assembleBoundedStoryboardPrompt(
            String stylePromptEn,
            String prevRollingSummary,
            String prevTailExcerpt,
            List<CharacterBible> matchedCharacters,
            String currentChunkText,
            List<String> l1Notes
    ) {
        int budget = aiProperties.llm().maxInputTokens();
        int reservedSystem = 900;

        // P2 & P3（不可裁剪核心块）：当前分片原文 + 本片命中角色卡 + 全局画风
        String currentBlock = "【当前分片原文】\n" + currentChunkText;
        String bibleBlock = "【出场角色设定卡 (L2 Memory)】\n" + matchedCharacters.stream()
                .map(c -> "- charKey=" + c.getCharKey()
                        + " | 名称=" + c.getName()
                        + " | 外貌=" + c.getAppearanceEn()
                        + (StringUtils.hasText(c.getStateNotes()) ? " | 当前状态=" + c.getStateNotes() : ""))
                .collect(Collectors.joining("\n"));
        String styleBlock = "【全局画风】" + stylePromptEn;

        int used = reservedSystem
                + aiGateway.estimateTokens(currentBlock)
                + aiGateway.estimateTokens(bibleBlock)
                + aiGateway.estimateTokens(styleBlock);

        // P4：前情滚动摘要（预算充足保留300字，紧张时二次截断至140字）
        String summaryBlock = "";
        if (StringUtils.hasText(prevRollingSummary)) {
            String candidate = "【前情滚动摘要 (≤300字)】\n" + trimChars(prevRollingSummary, 300);
            if (used + aiGateway.estimateTokens(candidate) <= budget) {
                summaryBlock = candidate;
                used += aiGateway.estimateTokens(candidate);
            } else {
                summaryBlock = "【前情滚动摘要】\n" + trimChars(prevRollingSummary, 140);
                used += aiGateway.estimateTokens(summaryBlock);
            }
        }

        // P5：上一分片末尾衔接句与近期 L1 导演微调指令（超预算优先舍弃）
        String tailBlock = "";
        if (StringUtils.hasText(prevTailExcerpt)) {
            String candidate = "【上一分片末尾衔接句】\n" + trimChars(prevTailExcerpt, 150);
            if (used + aiGateway.estimateTokens(candidate) <= budget) {
                tailBlock = candidate;
                used += aiGateway.estimateTokens(candidate);
            }
        }

        String notesBlock = "";
        if (l1Notes != null && !l1Notes.isEmpty()) {
            String candidate = "【导演近期微调指令】\n" + String.join("\n", l1Notes);
            if (used + aiGateway.estimateTokens(candidate) <= budget) {
                notesBlock = candidate;
            }
        }

        return String.join("\n\n", List.of(styleBlock, bibleBlock, summaryBlock, tailBlock, notesBlock, currentBlock)
                .stream().filter(StringUtils::hasText).toList());
    }

    /**
     * 将上一片滚动摘要与当前分片内容合并压缩为不超过 280 字的新滚动摘要，并抽取角色状态增量。
     */
    public StructuredLlmClient.StructuredResult<LlmSchemas.CompressionOutput> compressRollingSummary(
            String prevSummary,
            String currentChunkText,
            List<CharacterBible> characters
    ) {
        String systemPrompt = """
                你是剧情压缩与状态追踪引擎。将前情摘要与当前分片合并压缩为不超过 280 字的滚动摘要，
                并提取本片中角色的明显状态变化（受伤、换装、获得道具等）。
                只输出合法 JSON：{"newRollingSummary":"...","entityDeltas":[{"charKey":"...","stateUpdate":"..."}]}
                """;
        String charKeys = characters.stream().map(CharacterBible::getCharKey).collect(Collectors.joining(", "));
        String userPrompt = "已有角色Key: " + charKeys
                + "\n前情摘要: " + (StringUtils.hasText(prevSummary) ? prevSummary : "无")
                + "\n当前分片: " + currentChunkText;

        return structuredLlmClient.invoke(
                systemPrompt,
                userPrompt,
                LlmSchemas.CompressionOutput.class,
                out -> out.newRollingSummary() == null ? List.of("newRollingSummary 不能为空") : List.of(),
                () -> {
                    String snippet = trimChars(currentChunkText.replaceAll("\\s+", ""), 90);
                    String merged = StringUtils.hasText(prevSummary)
                            ? trimChars(prevSummary, 170) + " → " + snippet
                            : snippet;
                    return new LlmSchemas.CompressionOutput(trimChars(merged, 280), List.of());
                },
                null
        );
    }

    /**
     * 截取分片末尾最多 150 字原文作为下一分片的 L1 衔接窗口。
     */
    public String extractTailExcerpt(String text) {
        if (!StringUtils.hasText(text)) {
            return "";
        }
        String clean = text.trim();
        return clean.length() <= 150 ? clean : clean.substring(clean.length() - 150);
    }

    private String trimChars(String text, int maxChars) {
        if (text == null || text.length() <= maxChars) {
            return text == null ? "" : text;
        }
        return text.substring(0, maxChars) + "...";
    }
}
