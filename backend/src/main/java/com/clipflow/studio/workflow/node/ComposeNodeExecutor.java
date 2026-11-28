package com.clipflow.studio.workflow.node;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.clipflow.studio.ai.AiGateway;
import com.clipflow.studio.ai.LocalAssetStorage;
import com.clipflow.studio.exception.BusinessException;
import com.clipflow.studio.exception.ErrorCode;
import com.clipflow.studio.manager.FfmpegRenderManager;
import com.clipflow.studio.manager.FfmpegRenderManager.RenderOptions;
import com.clipflow.studio.manager.LipSyncHelper;
import com.clipflow.studio.mapper.SceneAssetMapper;
import com.clipflow.studio.model.dto.WorkflowGraphSchema;
import com.clipflow.studio.model.dto.WorkflowGraphSchema.GraphEdge;
import com.clipflow.studio.model.dto.WorkflowGraphSchema.GraphNode;
import com.clipflow.studio.model.entity.Project;
import com.clipflow.studio.model.entity.SceneAsset;
import com.clipflow.studio.model.enums.NodeType;
import com.clipflow.studio.workflow.FingerprintUtils;
import com.clipflow.studio.workflow.NodeExecutionContext;
import com.clipflow.studio.workflow.NodeExecutionContext.NodeExecutionOutcome;
import com.clipflow.studio.workflow.NodeExecutor;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 成片合成导出节点执行器（COMPOSE）：
 * 真实感知画布上游连线拓扑：自动探测当前 COMPOSE 节点上游是否接入了 VIDEO_MOTION（动态引擎选择）与 BGM_MIX（背景音乐闪避混音），
 * 支持同一画布拉出多条不同配置的 COMPOSE 导出分支进行对比出片。
 */
@Component
@RequiredArgsConstructor
public class ComposeNodeExecutor implements NodeExecutor {

    private final SceneAssetMapper sceneAssetMapper;
    private final FfmpegRenderManager ffmpegRenderManager;
    private final LocalAssetStorage storage;
    private final AiGateway aiGateway;
    private final ObjectMapper objectMapper;

    @Override
    public NodeType supportedType() {
        return NodeType.COMPOSE;
    }

    @Override
    public String computeDataFingerprint(Project project, GraphNode node) {
        List<SceneAsset> scenes = sceneAssetMapper.selectList(
                Wrappers.<SceneAsset>lambdaQuery()
                        .eq(SceneAsset::getProjectId, project.getId())
                        .orderByAsc(SceneAsset::getSeq)
        );
        if (scenes.isEmpty()) {
            return "empty";
        }
        RenderOptions opts = inspectUpstreamOptions(project, node);
        Path bgmFile = storage.resolvePath("projects/" + project.getId() + "/bgm/active_bgm.wav");
        long bgmMtime = (opts.enableBgm() && bgmFile != null && Files.exists(bgmFile)) ? bgmFile.toFile().lastModified() : 0L;

        String modeSig = aiGateway.activeModeSignature();
        String joined = scenes.stream()
                .map(s -> s.getSeq() + ":" + s.getImageUrl()
                        + ":" + LipSyncHelper.resolveExistingTalkImageUrl(storage, s)
                        + ":" + LipSyncHelper.resolveExistingMotionClipUrl(storage, s)
                        + ":" + s.getAudioUrl()
                        + ":" + s.getDurationMs() + ":" + s.getCameraMotion()
                        + ":" + s.getSpeakerKey() + ":" + FingerprintUtils.sha256Short(s.getNarration()))
                .collect(Collectors.joining(";"));
        return FingerprintUtils.sha256Short("v5-freegraph:" + modeSig + ":" + opts + ":" + bgmMtime + ":" + joined);
    }

    @Override
    public boolean hasMaterializedOutput(Project project) {
        if (!StringUtils.hasText(project.getFinalVideoUrl())) {
            return false;
        }
        Path videoFile = storage.resolveFromPublicUrl(project.getFinalVideoUrl());
        return videoFile != null && Files.exists(videoFile);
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
        if (scenes.isEmpty()) {
            throw new BusinessException(ErrorCode.WORKFLOW_ERROR, "没有可合成视频的分镜资产");
        }
        List<SceneAsset> notReady = scenes.stream()
                .filter(s -> "FAILED".equals(s.getStatus()) || !StringUtils.hasText(s.getImageUrl()) || !StringUtils.hasText(s.getAudioUrl()))
                .toList();
        if (!notReady.isEmpty()) {
            throw new BusinessException(ErrorCode.WORKFLOW_ERROR,
                    "存在未就绪分镜（如第 " + notReady.getFirst().getSeq() + " 镜），请先修复后再合成成片");
        }

        RenderOptions opts = inspectUpstreamOptions(project, context.node());
        FfmpegRenderManager.RenderResult render = ffmpegRenderManager.renderProjectVideo(project.getId(), scenes, opts);
        String bgmNote = opts.enableBgm() ? " · 含BGM混音" : "";
        String summary = render.renderedByFfmpeg()
                ? String.format("已导出 1080×1920 成片 (%.1fs%s)", render.totalDurationMs() / 1000.0, bgmNote)
                : String.format("前端 9:16 画布联播就绪 (%.1fs)", render.totalDurationMs() / 1000.0);
        return new NodeExecutionOutcome(
                summary,
                Map.of(
                        "videoUrl", render.videoUrl(),
                        "totalDurationMs", render.totalDurationMs(),
                        "bgmMixed", opts.enableBgm(),
                        "motionEngine", opts.motionEngine()
                ),
                render.videoUrl()
        );
    }

    /**
     * 反向遍历当前 COMPOSE 节点在画布上的真实上游祖先节点，提取相连的 VIDEO_MOTION 与 BGM_MIX 配置。
     */
    private RenderOptions inspectUpstreamOptions(Project project, GraphNode composeNode) {
        if (project == null || !StringUtils.hasText(project.getGraphJson()) || composeNode == null) {
            return RenderOptions.defaults();
        }
        try {
            WorkflowGraphSchema graph = objectMapper.readValue(project.getGraphJson(), WorkflowGraphSchema.class);
            Map<String, GraphNode> nodeMap = new HashMap<>();
            for (GraphNode n : graph.nodes()) {
                nodeMap.put(n.id(), n);
            }
            Map<String, List<String>> reverseAdj = new HashMap<>();
            for (GraphEdge e : graph.edges()) {
                reverseAdj.computeIfAbsent(e.target(), k -> new ArrayList<>()).add(e.source());
            }

            Set<String> ancestors = new HashSet<>();
            Queue<String> q = new ArrayDeque<>();
            q.offer(composeNode.id());
            while (!q.isEmpty()) {
                String cur = q.poll();
                for (String parent : reverseAdj.getOrDefault(cur, List.of())) {
                    if (ancestors.add(parent)) {
                        q.offer(parent);
                    }
                }
            }

            String motionEngine = "auto";
            boolean enableBgm = false;
            double bgmVol = 0.22;
            boolean ducking = true;

            for (String ancId : ancestors) {
                GraphNode anc = nodeMap.get(ancId);
                if (anc == null) {
                    continue;
                }
                Map<String, Object> cfg = (anc.data() != null && anc.data().config() != null)
                        ? anc.data().config()
                        : Map.of();
                if ("VIDEO_MOTION".equals(anc.type())) {
                    Object m = cfg.get("motionEngine");
                    if (m instanceof String ms && StringUtils.hasText(ms)) {
                        motionEngine = ms.trim();
                    }
                } else if ("BGM_MIX".equals(anc.type())) {
                    Object st = cfg.get("bgmStyle");
                    enableBgm = !(st instanceof String s && "none".equalsIgnoreCase(s));
                    if (cfg.get("bgmVolume") instanceof Number n) {
                        bgmVol = n.doubleValue();
                    }
                    if (cfg.get("ducking") instanceof Boolean b) {
                        ducking = b;
                    }
                }
            }
            return new RenderOptions(motionEngine, enableBgm, bgmVol, ducking);
        } catch (Exception ex) {
            return RenderOptions.defaults();
        }
    }
}
