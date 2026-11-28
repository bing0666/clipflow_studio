package com.clipflow.studio.model.dto;

import java.util.List;
import java.util.Map;

/**
 * LLM 结构化 JSON 输出强类型契约集合（基于 JDK 21 record，配合 StructuredLlmClient 做反序列化与自修复）。
 */
public final class LlmSchemas {

    private LlmSchemas() {}

    /**
     * 段落索引无损分片输出契约：
     * LLM 仅输出起止自然段落编号 [startParagraph, endParagraph] 与角色提取结果，不复写万字原文，防止截断与幻觉篡改。
     */
    public record ChunkBoundaryOutput(
            List<ChunkSpan> chunks,
            List<CharacterExtract> characters
    ) {
        public record ChunkSpan(
                int seq,
                String title,
                int startParagraph,
                int endParagraph,
                String summary
        ) {}

        public record CharacterExtract(
                String charKey,
                String name,
                List<String> aliases,
                String appearanceEn,
                String gender
        ) {}
    }

    /**
     * 脚本节点结构化输出契约。
     */
    public record ScriptOutput(
            String chunkTitle,
            List<ScriptLine> lines
    ) {
        public record ScriptLine(
                int seq,
                String speakerKey,
                List<String> characterKeys,
                String narration,
                String emotion
        ) {}
    }

    /**
     * 分镜拆解输出契约（显式区分说话人 speakerKey 与画面出场角色列表 characterKeys）。
     */
    public record StoryboardOutput(
            String chunkTitle,
            List<SceneDraft> scenes
    ) {
        public record SceneDraft(
                int seq,
                String speakerKey,
                List<String> characterKeys,
                String narration,
                String emotion,
                String visualPromptEn,
                String cameraMotion
        ) {}
    }

    /**
     * 分镜视觉参数非破坏性增强输出契约。
     */
    public record VisualEnrichmentOutput(
            List<VisualItem> visuals
    ) {
        public record VisualItem(
                int seq,
                List<String> characterKeys,
                String visualPromptEn,
                String cameraMotion
        ) {}
    }

    /**
     * L3 滚动摘要压缩与 L2 角色动态状态增量输出契约。
     */
    public record CompressionOutput(
            String newRollingSummary,
            List<EntityDelta> entityDeltas
    ) {
        public record EntityDelta(String charKey, String stateUpdate) {}
    }

    /**
     * 分镜质检微 Agent 审查输出契约。
     */
    public record CriticOutput(
            boolean passed,
            List<String> issues,
            List<StoryboardOutput.SceneDraft> revisedScenes
    ) {}

    /**
     * 画布 Copilot 原子工具调用规划输出契约。
     */
    public record CopilotPlanOutput(
            String reply,
            List<ToolAction> actions
    ) {
        public record ToolAction(
                String toolName,
                String targetId,
                Map<String, Object> args
        ) {}
    }
}
