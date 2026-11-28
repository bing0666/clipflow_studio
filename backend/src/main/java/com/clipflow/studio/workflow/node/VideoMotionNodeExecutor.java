package com.clipflow.studio.workflow.node;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.clipflow.studio.agent.MemoryManager;
import com.clipflow.studio.ai.AiGateway;
import com.clipflow.studio.ai.LocalAssetStorage;
import com.clipflow.studio.exception.BusinessException;
import com.clipflow.studio.exception.ErrorCode;
import com.clipflow.studio.manager.LipSyncHelper;
import com.clipflow.studio.mapper.SceneAssetMapper;
import com.clipflow.studio.model.dto.WorkflowGraphSchema.GraphNode;
import com.clipflow.studio.model.entity.CharacterBible;
import com.clipflow.studio.model.entity.Project;
import com.clipflow.studio.model.entity.SceneAsset;
import com.clipflow.studio.model.enums.NodeType;
import com.clipflow.studio.workflow.FingerprintUtils;
import com.clipflow.studio.workflow.NodeExecutionContext;
import com.clipflow.studio.workflow.NodeExecutionContext.NodeExecutionOutcome;
import com.clipflow.studio.workflow.NodeExecutor;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

/**
 * 独立动态视频 / 口型同步驱动节点执行器（VIDEO_MOTION）：
 * 将「动态视频生成（百炼/智谱 I2V）与本机双帧开口对口型」从首帧生图节点中解耦出来：
 * 1. 用户可先运行上游 MEDIA_BATCH 审核全部 9:16 首帧原画，确认满意后再运行本节点生成动态画面，避免废图烧钱；
 * 2. 支持节点级独立选择驱动引擎（auto 跟随全局方式 | cloud_i2v 云端图生视频 | local_lipsync 本机免费口型 | static_kenburns 纯静态运镜）。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class VideoMotionNodeExecutor implements NodeExecutor {

    private final SceneAssetMapper sceneAssetMapper;
    private final MemoryManager memoryManager;
    private final AiGateway aiGateway;
    private final LocalAssetStorage storage;

    @Override
    public NodeType supportedType() {
        return NodeType.VIDEO_MOTION;
    }

    @Override
    public String computeDataFingerprint(Project project, GraphNode node) {
        List<SceneAsset> scenes = listScenes(project.getId());
        if (scenes.isEmpty()) {
            return "empty";
        }
        String engine = resolveMotionEngine(node);
        String joined = scenes.stream().map(s -> {
            boolean ready = switch (engine) {
                case "cloud_i2v" -> LipSyncHelper.resolveExistingMotionClipPath(storage, s) != null;
                case "local_lipsync" -> !LipSyncHelper.isDialogueScene(s)
                        || LipSyncHelper.resolveExistingTalkImagePath(storage, s) != null;
                default -> true;
            };
            return s.getId() + ":" + s.getImageUrl() + ":" + engine + ":" + ready;
        }).collect(Collectors.joining(";"));
        return FingerprintUtils.sha256Short(aiGateway.activeModeSignature() + "|" + joined);
    }

    @Override
    public boolean hasMaterializedOutput(Project project) {
        List<SceneAsset> scenes = listScenes(project.getId());
        return !scenes.isEmpty() && scenes.stream().allMatch(s -> StringUtils.hasText(s.getImageUrl()));
    }

    @Override
    public NodeExecutionOutcome execute(NodeExecutionContext context) {
        Project project = context.project();
        List<SceneAsset> scenes = listScenes(project.getId());
        if (scenes.isEmpty()) {
            throw new BusinessException(ErrorCode.WORKFLOW_ERROR, "尚未生成分镜首帧图，请先运行上游生图节点");
        }

        String engine = resolveMotionEngine(context.node());
        if ("static_kenburns".equals(engine)) {
            return new NodeExecutionOutcome(
                    "已启用纯静态超采样推拉运镜 (" + scenes.size() + " 镜 · 0 视频算力消耗)",
                    Map.of("motionEngine", engine, "sceneCount", scenes.size()),
                    null
            );
        }

        Map<String, CharacterBible> charMap = memoryManager.listL2Characters(project.getId()).stream()
                .collect(Collectors.toMap(CharacterBible::getCharKey, c -> c, (a, b) -> a));

        AtomicInteger reusedCount = new AtomicInteger(0);
        AtomicInteger generatedCount = new AtomicInteger(0);
        AtomicInteger fallbackCount = new AtomicInteger(0);
        ConcurrentLinkedQueue<String> errors = new ConcurrentLinkedQueue<>();

        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Callable<Void>> jobs = scenes.stream().map(scene -> (Callable<Void>) () -> {
                context.checkCancelled();
                if (!StringUtils.hasText(scene.getImageUrl())) {
                    errors.add("第" + scene.getSeq() + "镜缺少首帧图片");
                    return null;
                }
                try {
                    if ("cloud_i2v".equals(engine)) {
                        if (!context.forceRerun() && LipSyncHelper.resolveExistingMotionClipPath(storage, scene) != null) {
                            reusedCount.incrementAndGet();
                        } else {
                            String clipUrl = aiGateway.generateMotionVideoClip(
                                    scene.getImageUrl(),
                                    scene.getVisualPromptEn(),
                                    scene.getNarration(),
                                    LipSyncHelper.isDialogueScene(scene)
                            );
                            if (StringUtils.hasText(clipUrl)) {
                                generatedCount.incrementAndGet();
                            } else {
                                fallbackCount.incrementAndGet();
                            }
                        }
                    } else if ("local_lipsync".equals(engine)) {
                        if (!LipSyncHelper.isDialogueScene(scene)) {
                            reusedCount.incrementAndGet();
                        } else if (!context.forceRerun() && LipSyncHelper.resolveExistingTalkImagePath(storage, scene) != null) {
                            reusedCount.incrementAndGet();
                        } else {
                            CharacterBible speaker = charMap.get(scene.getSpeakerKey());
                            aiGateway.generateTalkingImage(
                                    scene.getImageUrl(),
                                    speaker != null ? speaker.getName() : "",
                                    speaker != null ? speaker.getAppearanceEn() : ""
                            );
                            generatedCount.incrementAndGet();
                        }
                    }
                } catch (Exception ex) {
                    log.warn("第 {} 镜动态画面生成失败: {}", scene.getSeq(), ex.getMessage());
                    errors.add("第" + scene.getSeq() + "镜(" + ex.getMessage() + ")");
                }
                return null;
            }).toList();

            var futures = pool.invokeAll(jobs);
            for (var f : futures) {
                f.get();
            }
        } catch (Exception e) {
            throw new BusinessException(ErrorCode.WORKFLOW_ERROR, "并发动态视频节点执行异常: " + e.getMessage());
        }

        if (!errors.isEmpty()) {
            throw new BusinessException(ErrorCode.WORKFLOW_ERROR, "动态视频生成部分失败：" + String.join("；", errors));
        }

        String modeLabel = "cloud_i2v".equals(engine) ? "动态画面" : "语音口型帧";
        String fallbackNote = fallbackCount.get() > 0 ? (" · 平滑运镜兜底 " + fallbackCount.get() + " 镜") : "";
        return new NodeExecutionOutcome(
                String.format("%s就绪：新增 %d 镜 · 复用 %d 镜%s", modeLabel, generatedCount.get(), reusedCount.get(), fallbackNote),
                Map.of(
                        "motionEngine", engine,
                        "generatedCount", generatedCount.get(),
                        "reusedCount", reusedCount.get(),
                        "fallbackCount", fallbackCount.get()
                ),
                null
        );
    }

    /**
     * 解析当前节点的动态驱动引擎配置：默认 auto 跟随全局生效方式，也可在节点上强制指定。
     */
    public String resolveMotionEngine(GraphNode node) {
        String raw = "auto";
        if (node != null && node.data() != null && node.data().config() != null) {
            Object cfg = node.data().config().get("motionEngine");
            if (cfg instanceof String s && StringUtils.hasText(s)) {
                raw = s.trim();
            }
        }
        if ("auto".equalsIgnoreCase(raw)) {
            return aiGateway.isCloudI2vMode() ? "cloud_i2v" : "local_lipsync";
        }
        return raw;
    }

    private List<SceneAsset> listScenes(Long projectId) {
        return sceneAssetMapper.selectList(
                Wrappers.<SceneAsset>lambdaQuery()
                        .eq(SceneAsset::getProjectId, projectId)
                        .orderByAsc(SceneAsset::getSeq)
        );
    }
}
