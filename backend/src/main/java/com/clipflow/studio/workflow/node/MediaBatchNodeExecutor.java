package com.clipflow.studio.workflow.node;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.clipflow.studio.agent.MemoryManager;
import com.clipflow.studio.ai.AiGateway;
import com.clipflow.studio.ai.LocalAssetStorage;
import com.clipflow.studio.config.AssetLibraryService;
import com.clipflow.studio.config.AssetLibraryService.StudioAsset;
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
import com.clipflow.studio.workflow.WorkflowSseHub;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

/**
 * 节点 6（MEDIA_BATCH）：并发媒体生成与单镜级缓存对齐节点执行器：
 * 1. 使用 JDK 21 虚拟线程并发执行各分镜的生图与 TTS 配音（由 AiGateway 内部 Semaphore 控制并发上限）；
 * 2. 单镜级双 Hash 缓存复用（imagePromptHash + ttsHash）：未改动的分镜 0 算力消耗直接秒过；
 * 3. 单镜级异常隔离：某一张图触发敏感词拦截失败时仅标记该镜 FAILED，同批其余成功分镜完整保留缓存。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MediaBatchNodeExecutor implements NodeExecutor {

    private final SceneAssetMapper sceneAssetMapper;
    private final MemoryManager memoryManager;
    private final AssetLibraryService assetLibraryService;
    private final AiGateway aiGateway;
    private final LocalAssetStorage storage;
    private final WorkflowSseHub sseHub;

    private Map<String, CharacterBible> buildSpeakerMap(Long projectId) {
        Map<String, CharacterBible> map = new java.util.LinkedHashMap<>();
        for (StudioAsset a : assetLibraryService.listAll()) {
            CharacterBible virtual = new CharacterBible();
            virtual.setCharKey(a.assetKey());
            virtual.setName(a.name());
            virtual.setAppearanceEn(a.appearance());
            virtual.setVoiceId(a.voiceId());
            virtual.setSpeechRate(java.math.BigDecimal.valueOf(a.speechRate()));
            map.put(a.assetKey(), virtual);
        }
        for (CharacterBible c : memoryManager.listL2Characters(projectId)) {
            map.put(c.getCharKey(), c);
        }
        return map;
    }

    @Override
    public NodeType supportedType() {
        return NodeType.MEDIA_BATCH;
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
        Map<String, CharacterBible> charMap = buildSpeakerMap(project.getId());

        boolean delegatedMotion = hasDedicatedVideoMotionNode(project);
        boolean cloudI2v = aiGateway.isCloudI2vMode();
        String modeSig = aiGateway.activeModeSignature();
        String joined = scenes.stream().map(s -> {
            String expImg = computeExpectedImageHash(s, project);
            String expTts = computeExpectedTtsHash(s, charMap);
            boolean imgHit = isImageCached(s, expImg);
            boolean dynHit = delegatedMotion || (cloudI2v ? isMotionClipReady(s) : isTalkFrameReadyIfNeeded(s));
            boolean ttsHit = isTtsCached(s, expTts);
            return modeSig + ":" + delegatedMotion + ":" + s.getId() + ":" + expImg + ":" + imgHit + ":" + dynHit + ":" + expTts + ":" + ttsHit + ":" + s.getStatus();
        }).collect(Collectors.joining(";"));
        return FingerprintUtils.sha256Short(joined);
    }

    @Override
    public boolean hasMaterializedOutput(Project project) {
        List<SceneAsset> scenes = sceneAssetMapper.selectList(
                Wrappers.<SceneAsset>lambdaQuery().eq(SceneAsset::getProjectId, project.getId())
        );
        if (scenes.isEmpty()) {
            return false;
        }
        boolean delegatedMotion = hasDedicatedVideoMotionNode(project);
        boolean cloudI2v = aiGateway.isCloudI2vMode();
        Map<String, CharacterBible> charMap = buildSpeakerMap(project.getId());
        return scenes.stream().allMatch(s ->
                "READY".equals(s.getStatus())
                        && isImageCached(s, computeExpectedImageHash(s, project))
                        && (delegatedMotion || (cloudI2v ? isMotionClipReady(s) : isTalkFrameReadyIfNeeded(s)))
                        && isTtsCached(s, computeExpectedTtsHash(s, charMap))
        );
    }

    @Override
    public NodeExecutionOutcome execute(NodeExecutionContext context) {
        Project project = context.project();
        Long runId = context.runId();
        List<SceneAsset> scenes = sceneAssetMapper.selectList(
                Wrappers.<SceneAsset>lambdaQuery()
                        .eq(SceneAsset::getProjectId, project.getId())
                        .orderByAsc(SceneAsset::getSeq)
        );
        if (scenes.isEmpty()) {
            throw new BusinessException(ErrorCode.WORKFLOW_ERROR, "没有可生成媒体的分镜记录");
        }

        Map<String, CharacterBible> charMap = buildSpeakerMap(project.getId());

        AtomicInteger reusedImages = new AtomicInteger(0);
        AtomicInteger reusedTts = new AtomicInteger(0);
        // 使用无锁并发队列收集失败分镜描述，彻底避免在虚拟线程路径中使用 synchronized
        ConcurrentLinkedQueue<String> failedSceneDescriptions = new ConcurrentLinkedQueue<>();

        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Callable<SceneAsset>> tasks = scenes.stream().map(scene -> (Callable<SceneAsset>) () -> {
                context.checkCancelled();
                CharacterBible speaker = charMap.get(scene.getSpeakerKey());
                String voiceId = speaker != null && StringUtils.hasText(speaker.getVoiceId())
                        ? speaker.getVoiceId()
                        : "zh-CN-YunxiNeural";
                double rate = speaker != null && speaker.getSpeechRate() != null
                        ? speaker.getSpeechRate().doubleValue()
                        : 1.15;

                String expectedImgHash = computeExpectedImageHash(scene, project);
                String expectedTtsHash = computeExpectedTtsHash(scene, charMap);

                try {
                    // 1. 判定单镜基础闭口图片缓存是否命中（角色对白镜首次生图时自动引导可见正面/半侧面闭口构图，便于后续口パク）
                    String imgUrl = scene.getImageUrl();
                    Long imgSeed = scene.getImageSeed();
                    String finalImgHash = scene.getImagePromptHash();
                    boolean regeneratedBaseImage = false;
                    if (!context.forceRerun() && isImageCached(scene, expectedImgHash)) {
                        reusedImages.incrementAndGet();
                    } else {
                        String effectivePrompt = LipSyncHelper.isDialogueScene(scene)
                                ? scene.getVisualPromptEn() + "，人物面部清晰，自然闭口"
                                : scene.getVisualPromptEn();
                        AiGateway.ImageGenResult imgRes = aiGateway.generateImage(
                                project.getId(), scene.getId(), effectivePrompt, scene.getSeq(), scene.getNarration()
                        );
                        imgUrl = imgRes.imageUrl();
                        imgSeed = imgRes.seed();
                        finalImgHash = expectedImgHash;
                        regeneratedBaseImage = true;
                    }

                    context.checkCancelled();

                    // 1.5 若画布上已存在独立的 VIDEO_MOTION 动态视频节点，本节点仅专注首帧生图与配音，把动态层交给下游独立节点执行
                    String talkImageUrl = null;
                    String motionClipUrl = null;
                    if (!hasDedicatedVideoMotionNode(project) && StringUtils.hasText(imgUrl)) {
                        SceneAsset probeScene = new SceneAsset();
                        probeScene.setSpeakerKey(scene.getSpeakerKey());
                        probeScene.setImageUrl(imgUrl);
                        if (aiGateway.isCloudI2vMode()) {
                            String existingClip = LipSyncHelper.resolveExistingMotionClipUrl(storage, probeScene);
                            if (!context.forceRerun() && !regeneratedBaseImage && StringUtils.hasText(existingClip)) {
                                motionClipUrl = existingClip;
                            } else {
                                motionClipUrl = aiGateway.generateMotionVideoClip(
                                        imgUrl,
                                        scene.getVisualPromptEn(),
                                        scene.getNarration(),
                                        LipSyncHelper.isDialogueScene(scene)
                                );
                            }
                        } else if (LipSyncHelper.isDialogueScene(scene)) {
                            String existingTalkUrl = LipSyncHelper.resolveExistingTalkImageUrl(storage, probeScene);
                            if (!context.forceRerun() && !regeneratedBaseImage && StringUtils.hasText(existingTalkUrl)) {
                                talkImageUrl = existingTalkUrl;
                            } else {
                                talkImageUrl = aiGateway.generateTalkingImage(
                                        imgUrl,
                                        speaker != null ? speaker.getName() : "",
                                        speaker != null ? speaker.getAppearanceEn() : ""
                                );
                            }
                        }
                    }

                    context.checkCancelled();

                    // 2. 判定单镜 TTS 音频缓存是否命中
                    String audioUrl = scene.getAudioUrl();
                    Integer durMs = scene.getDurationMs();
                    String finalTtsHash = scene.getTtsHash();
                    if (!context.forceRerun() && isTtsCached(scene, expectedTtsHash)) {
                        reusedTts.incrementAndGet();
                    } else {
                        AiGateway.TtsGenResult ttsRes = aiGateway.generateTts(
                                project.getId(), scene.getId(), scene.getNarration(), voiceId, rate
                        );
                        audioUrl = ttsRes.audioUrl();
                        durMs = ttsRes.durationMs();
                        finalTtsHash = expectedTtsHash;
                    }

                    SceneAsset fresh = sceneAssetMapper.selectById(scene.getId());
                    if (fresh != null) {
                        fresh.setImageUrl(imgUrl);
                        fresh.setImageSeed(imgSeed);
                        fresh.setImagePromptHash(finalImgHash);
                        fresh.setAudioUrl(audioUrl);
                        fresh.setDurationMs(durMs);
                        fresh.setTtsHash(finalTtsHash);
                        fresh.setStatus("READY");
                        fresh.setErrorMessage(null);
                        sceneAssetMapper.updateById(fresh);
                    }

                    // 每完成一镜立即推送 SSE，前端节点卡片实时逐张点亮缩略图
                    sseHub.publish(runId, "scene_ready", Map.of(
                            "sceneId", String.valueOf(scene.getId()),
                            "seq", scene.getSeq(),
                            "imageUrl", imgUrl == null ? "" : imgUrl,
                            "talkImageUrl", talkImageUrl == null ? "" : talkImageUrl,
                            "videoClipUrl", motionClipUrl == null ? "" : motionClipUrl,
                            "audioUrl", audioUrl == null ? "" : audioUrl,
                            "durationMs", durMs == null ? 3000 : durMs,
                            "status", "READY"
                    ));
                    return fresh;
                } catch (Exception sceneEx) {
                    log.warn("第 {} 镜媒体生成异常（已做单镜失败隔离）: {}", scene.getSeq(), sceneEx.getMessage());
                    SceneAsset failed = sceneAssetMapper.selectById(scene.getId());
                    if (failed != null) {
                        failed.setStatus("FAILED");
                        failed.setErrorMessage(sceneEx.getMessage());
                        sceneAssetMapper.updateById(failed);
                    }
                    failedSceneDescriptions.add("第" + scene.getSeq() + "镜(" + sceneEx.getMessage() + ")");
                    return failed;
                }
            }).toList();

            List<Future<SceneAsset>> futures = executor.invokeAll(tasks);
            int totalMs = 0;
            for (Future<SceneAsset> f : futures) {
                SceneAsset done = f.get();
                if (done != null && done.getDurationMs() != null) {
                    totalMs += done.getDurationMs() + 200;
                }
            }

            if (!failedSceneDescriptions.isEmpty()) {
                throw new BusinessException(
                        ErrorCode.WORKFLOW_ERROR,
                        "部分分镜媒体生成失败（其余成功分镜已保留缓存）：" + String.join("；", failedSceneDescriptions)
                );
            }

            return new NodeExecutionOutcome(
                    String.format("共 %d 镜就绪 (总长 %.1fs · 复用缓存 %d图/%d音)",
                            scenes.size(), totalMs / 1000.0, reusedImages.get(), reusedTts.get()),
                    Map.of(
                            "sceneCount", scenes.size(),
                            "totalDurationMs", totalMs,
                            "reusedImages", reusedImages.get(),
                            "reusedTts", reusedTts.get()
                    ),
                    null
            );
        } catch (BusinessException be) {
            throw be;
        } catch (Exception e) {
            throw new BusinessException(ErrorCode.WORKFLOW_ERROR, "并发媒体生成异常: " + e.getMessage());
        }
    }

    /**
     * 计算单镜期望生图指纹（若该镜为用户手动上传替换图片且未改 Prompt，则保留 manual: 保护指纹）。
     */
    public static String computeExpectedImageHash(SceneAsset scene, Project project) {
        if (scene.getImagePromptHash() != null && scene.getImagePromptHash().startsWith("manual:")
                && StringUtils.hasText(scene.getImageUrl())) {
            String expectedManual = "manual:" + FingerprintUtils.sha256Short(scene.getVisualPromptEn() + "|" + scene.getImageUrl());
            if (expectedManual.equals(scene.getImagePromptHash())) {
                return expectedManual;
            }
        }
        return FingerprintUtils.sha256Short(
                (scene.getVisualPromptEn() == null ? "" : scene.getVisualPromptEn().trim())
                        + "|" + (project.getStylePromptEn() == null ? "" : project.getStylePromptEn().trim())
        );
    }

    /**
     * 计算单镜期望 TTS 指纹（融合台词文本、绑定音色、语速倍率与情绪标签）。
     */
    public static String computeExpectedTtsHash(SceneAsset scene, Map<String, CharacterBible> charMap) {
        CharacterBible speaker = charMap.get(scene.getSpeakerKey());
        String voiceId = speaker != null && StringUtils.hasText(speaker.getVoiceId())
                ? speaker.getVoiceId()
                : "zh-CN-YunxiNeural";
        String rate = speaker != null && speaker.getSpeechRate() != null
                ? speaker.getSpeechRate().toPlainString()
                : "1.15";
        return FingerprintUtils.sha256Short(
                (scene.getNarration() == null ? "" : scene.getNarration().trim())
                        + "|" + voiceId + "|" + rate + "|" + scene.getEmotion()
        );
    }

    private boolean isImageCached(SceneAsset scene, String expectedHash) {
        if (!StringUtils.hasText(scene.getImageUrl()) || !expectedHash.equals(scene.getImagePromptHash())) {
            return false;
        }
        Path p = storage.resolveFromPublicUrl(scene.getImageUrl());
        return p != null && Files.exists(p);
    }

    private boolean isTalkFrameReadyIfNeeded(SceneAsset scene) {
        if (!LipSyncHelper.isDialogueScene(scene)) {
            return true;
        }
        return LipSyncHelper.resolveExistingTalkImagePath(storage, scene) != null;
    }

    private boolean isMotionClipReady(SceneAsset scene) {
        return LipSyncHelper.resolveExistingMotionClipPath(storage, scene) != null;
    }

    /** 判断当前画布是否已配置独立的 VIDEO_MOTION 节点，若存在则解耦首帧生图与视频生成 */
    private boolean hasDedicatedVideoMotionNode(Project project) {
        return project != null && project.getGraphJson() != null && project.getGraphJson().contains("\"VIDEO_MOTION\"");
    }

    private boolean isTtsCached(SceneAsset scene, String expectedHash) {
        if (!StringUtils.hasText(scene.getAudioUrl()) || !expectedHash.equals(scene.getTtsHash())) {
            return false;
        }
        Path p = storage.resolveFromPublicUrl(scene.getAudioUrl());
        return p != null && Files.exists(p);
    }
}
