package com.clipflow.studio.workflow;

import com.clipflow.studio.model.dto.WorkflowGraphSchema;
import com.clipflow.studio.model.dto.WorkflowGraphSchema.GraphEdge;
import com.clipflow.studio.model.dto.WorkflowGraphSchema.GraphNode;
import com.clipflow.studio.model.dto.WorkflowGraphSchema.NodeData;
import com.clipflow.studio.model.dto.WorkflowGraphSchema.Position;
import com.clipflow.studio.model.dto.WorkflowGraphSchema.Viewport;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * 默认 4 步极简短视频工作流模板与全局中文画风预设映射器。
 */
@Component
@RequiredArgsConstructor
public class DefaultWorkflowTemplate {

    private final ObjectMapper objectMapper;

    /** 内置 4 大中文画风描述预设表 */
    public static final Map<String, String> STYLE_PRESETS = Map.of(
            "anime_cel", "精致日漫清新画风，电影感柔和光影，色彩鲜明饱满，高清细节",
            "guofeng_ink", "唯美国风插画，水墨光影意境，柔和金色轮廓光，大气精致",
            "cyberpunk", "都市霓虹夜景画风，冷暖电影光影对比，雨夜反光质感，高清细节",
            "science_flat", "现代清新科普插画，构图干净直观，色彩明快柔和"
    );

    /** 画风中文短名称映射 */
    public static final Map<String, String> STYLE_LABELS = Map.of(
            "anime_cel", "日漫清新",
            "guofeng_ink", "唯美国风",
            "cyberpunk", "都市霓虹",
            "science_flat", "现代科普"
    );

    /**
     * 根据画风编码解析对应的中文生图画风描述。
     */
    public String resolveStylePrompt(String stylePreset) {
        return STYLE_PRESETS.getOrDefault(stylePreset, STYLE_PRESETS.get("anime_cel"));
    }

    /**
     * 根据画风编码解析中文展示名。
     */
    public String resolveStyleLabel(String stylePreset) {
        return STYLE_LABELS.getOrDefault(stylePreset, "日漫清新");
    }

    /**
     * 生成默认 8 节点核心创作与三层记忆工作流画布 JSON（已剔除 BGM 与封面节点，全中文命名）。
     */
    public String createDefaultGraphJson(String stylePreset, String aspectRatio) {
        WorkflowGraphSchema schema = new WorkflowGraphSchema(
                "2.1",
                new Viewport(36, 75, 0.80),
                List.of(
                        new GraphNode("node_input", "TEXT_INPUT", new Position(30, 200),
                                new NodeData("原始文案与画风", Map.of("stylePreset", stylePreset, "aspectRatio", aspectRatio), "IDLE", "", Map.of(), "输入故事或解说文案并选择画风")),
                        new GraphNode("node_chunk", "CHUNK", new Position(320, 200),
                                new NodeData("智能分段与剧情记忆", Map.of("maxChunkChars", 260), "IDLE", "", Map.of(), "无损语义分段并维护跨幕剧情摘要")),
                        new GraphNode("node_characters", "CHARACTER_BIBLE", new Position(620, 70),
                                new NodeData("角色与旁白选择", Map.of("lockAppearance", true), "IDLE", "", Map.of(), "从资产管理库切换旁白与参演角色")),
                        new GraphNode("node_script", "SCRIPT", new Position(620, 330),
                                new NodeData("多角色剧本改编", Map.of("pacing", "short_video"), "IDLE", "", Map.of(), "改编为旁白解说与角色对白台词")),
                        new GraphNode("node_storyboard", "STORYBOARD", new Position(930, 200),
                                new NodeData("分镜导演质检", Map.of("enableCritic", true, "maxWordsPerScene", 45), "IDLE", "", Map.of(), "质检分镜节奏并注入角色外貌记忆")),
                        new GraphNode("node_media", "MEDIA_BATCH", new Position(1240, 200),
                                new NodeData("分镜生图与配音", Map.of("speechRate", 1.15), "IDLE", "", Map.of(), "并发生成竖屏原画与多角色配音")),
                        new GraphNode("node_motion", "VIDEO_MOTION", new Position(1550, 200),
                                new NodeData("动态画面驱动", Map.of("motionEngine", "auto"), "IDLE", "", Map.of(), "生成全动态画面或语音口型同步")),
                        new GraphNode("node_compose", "COMPOSE", new Position(1860, 200),
                                new NodeData("竖屏成片合成", Map.of("subtitleFontSize", 52, "fps", 30, "burnSubtitles", true), "IDLE", "", Map.of(), "合并动态画面、配音与字幕导出成片"))
                ),
                List.of(
                        new GraphEdge("e_1", "node_input", "out", "node_chunk", "in"),
                        new GraphEdge("e_2", "node_chunk", "out", "node_characters", "in"),
                        new GraphEdge("e_3", "node_chunk", "out", "node_script", "in"),
                        new GraphEdge("e_4", "node_characters", "out", "node_storyboard", "in"),
                        new GraphEdge("e_5", "node_script", "out", "node_storyboard", "in"),
                        new GraphEdge("e_6", "node_storyboard", "out", "node_media", "in"),
                        new GraphEdge("e_7", "node_media", "out", "node_motion", "in"),
                        new GraphEdge("e_8", "node_motion", "out", "node_compose", "in")
                )
        );
        try {
            return objectMapper.writeValueAsString(schema);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("序列化默认画布模板失败", e);
        }
    }

    /**
     * 将旧版含 BGM / 封面节点的历史画布迁移为 2.1 版 8 节点画布，同时完整保留用户在 2.1 画布上的自由增删连线。
     */
    public String simplifyLegacyGraphIfNeeded(String graphJson, String stylePreset, String aspectRatio) {
        if (graphJson == null || graphJson.isBlank()) {
            return createDefaultGraphJson(stylePreset, aspectRatio);
        }
        if (!graphJson.contains("\"schemaVersion\":\"2.1\"")
                && !graphJson.contains("\"schemaVersion\" : \"2.1\"")) {
            return createDefaultGraphJson(stylePreset, aspectRatio);
        }
        if (graphJson.contains("\"BGM_MIX\"") || graphJson.contains("\"COVER_GEN\"")) {
            return createDefaultGraphJson(stylePreset, aspectRatio);
        }
        return graphJson;
    }
}
