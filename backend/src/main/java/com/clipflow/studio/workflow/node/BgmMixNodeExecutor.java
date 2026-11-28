package com.clipflow.studio.workflow.node;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.clipflow.studio.ai.LocalAssetStorage;
import com.clipflow.studio.manager.BgmAudioSynthesizer;
import com.clipflow.studio.mapper.SceneAssetMapper;
import com.clipflow.studio.model.dto.WorkflowGraphSchema.GraphNode;
import com.clipflow.studio.model.entity.Project;
import com.clipflow.studio.model.entity.SceneAsset;
import com.clipflow.studio.model.enums.NodeType;
import com.clipflow.studio.workflow.FingerprintUtils;
import com.clipflow.studio.workflow.NodeExecutionContext;
import com.clipflow.studio.workflow.NodeExecutionContext.NodeExecutionOutcome;
import com.clipflow.studio.workflow.NodeExecutor;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * 独立 BGM 情绪配乐合成与人声闪避混音节点执行器（BGM_MIX）：
 * 1. 根据全片分镜情绪（紧张/愤怒/热血/平静）自动匹配或由用户指定曲风，实时合成高保真立体声氛围配乐；
 * 2. 将配乐文件与音量、人声自动闪避（Audio Ducking）参数写入项目资产目录，供下游 COMPOSE 成片合成器自动混音。
 */
@Component
@RequiredArgsConstructor
public class BgmMixNodeExecutor implements NodeExecutor {

    private final SceneAssetMapper sceneAssetMapper;
    private final LocalAssetStorage storage;

    @Override
    public NodeType supportedType() {
        return NodeType.BGM_MIX;
    }

    @Override
    public String computeDataFingerprint(Project project, GraphNode node) {
        List<SceneAsset> scenes = sceneAssetMapper.selectList(
                Wrappers.<SceneAsset>lambdaQuery()
                        .eq(SceneAsset::getProjectId, project.getId())
                        .orderByAsc(SceneAsset::getSeq)
        );
        int totalMs = scenes.stream().mapToInt(s -> (s.getDurationMs() == null ? 3000 : s.getDurationMs()) + 200).sum();
        String style = resolveEffectiveStyle(node, scenes);
        double volume = resolveVolume(node);
        boolean ducking = resolveDucking(node);
        return FingerprintUtils.sha256Short(style + ":" + totalMs + ":" + volume + ":" + ducking);
    }

    @Override
    public boolean hasMaterializedOutput(Project project) {
        Path bgmFile = storage.resolvePath("projects/" + project.getId() + "/bgm/active_bgm.wav");
        return bgmFile != null && Files.isRegularFile(bgmFile);
    }

    @Override
    public NodeExecutionOutcome execute(NodeExecutionContext context) {
        context.checkCancelled();
        Project project = context.project();
        List<SceneAsset> scenes = sceneAssetMapper.selectList(
                Wrappers.<SceneAsset>lambdaQuery()
                        .eq(SceneAsset::getProjectId, project.getId())
                        .orderByAsc(SceneAsset::getSeq)
        );
        int totalMs = Math.max(4000, scenes.stream()
                .mapToInt(s -> (s.getDurationMs() == null ? 3000 : s.getDurationMs()) + 200)
                .sum() + 600);

        String style = resolveEffectiveStyle(context.node(), scenes);
        double volume = resolveVolume(context.node());
        boolean ducking = resolveDucking(context.node());

        if ("none".equalsIgnoreCase(style)) {
            Path oldFile = storage.resolvePath("projects/" + project.getId() + "/bgm/active_bgm.wav");
            try {
                if (oldFile != null) {
                    Files.deleteIfExists(oldFile);
                }
            } catch (Exception ignored) {
            }
            return new NodeExecutionOutcome(
                    "已关闭背景配乐（保持纯人声对白）",
                    Map.of("bgmStyle", "none", "bgmUrl", "", "volume", 0.0, "ducking", false),
                    null
            );
        }

        byte[] wavBytes = BgmAudioSynthesizer.synthesizeStereoWav(style, totalMs);
        String relPath = "projects/" + project.getId() + "/bgm/active_bgm.wav";
        String publicUrl = storage.saveBytes(relPath, wavBytes);

        String styleLabel = switch (style) {
            case "xianxia_epic" -> "古风燃向战鼓";
            case "warm_healing" -> "空灵唯美弦音";
            case "cyber_pulse" -> "赛博暗潮脉冲";
            default -> "雨夜悬疑古琴";
        };

        return new NodeExecutionOutcome(
                String.format("已合成「%s」立体声配乐 (%.1fs · 音量 %d%%%s)",
                        styleLabel, totalMs / 1000.0, (int) Math.round(volume * 100), ducking ? " · 人声闪避" : ""),
                Map.of(
                        "bgmStyle", style,
                        "bgmLabel", styleLabel,
                        "bgmUrl", publicUrl + "?t=" + System.currentTimeMillis(),
                        "volume", volume,
                        "ducking", ducking
                ),
                null
        );
    }

    private String resolveEffectiveStyle(GraphNode node, List<SceneAsset> scenes) {
        String cfgStyle = "auto_mood";
        if (node != null && node.data() != null && node.data().config() != null) {
            Object raw = node.data().config().get("bgmStyle");
            if (raw instanceof String s && StringUtils.hasText(s)) {
                cfgStyle = s.trim();
            }
        }
        if (!"auto_mood".equalsIgnoreCase(cfgStyle)) {
            return cfgStyle;
        }
        // 根据分镜主导情绪标签自动挑选最契合的漫剧氛围曲风
        long actionCount = scenes.stream()
                .filter(s -> "angry".equalsIgnoreCase(s.getEmotion()) || "excited".equalsIgnoreCase(s.getEmotion()))
                .count();
        if (actionCount >= Math.max(1, scenes.size() / 2)) {
            return "xianxia_epic";
        }
        boolean hasTense = scenes.stream().anyMatch(s -> "tense".equalsIgnoreCase(s.getEmotion()));
        return hasTense ? "rain_suspense" : "warm_healing";
    }

    private double resolveVolume(GraphNode node) {
        if (node != null && node.data() != null && node.data().config() != null) {
            Object v = node.data().config().get("bgmVolume");
            if (v instanceof Number num) {
                return Math.max(0.05, Math.min(0.65, num.doubleValue()));
            }
        }
        return 0.22;
    }

    private boolean resolveDucking(GraphNode node) {
        if (node != null && node.data() != null && node.data().config() != null) {
            Object d = node.data().config().get("ducking");
            if (d instanceof Boolean b) {
                return b;
            }
        }
        return true;
    }
}
