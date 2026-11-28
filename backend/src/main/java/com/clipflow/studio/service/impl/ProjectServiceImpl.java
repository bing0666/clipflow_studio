package com.clipflow.studio.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.clipflow.studio.agent.MemoryManager;
import com.clipflow.studio.ai.AiGateway;
import com.clipflow.studio.ai.LocalAssetStorage;
import com.clipflow.studio.config.AssetLibraryService;
import com.clipflow.studio.config.AssetLibraryService.StudioAsset;
import com.clipflow.studio.exception.BusinessException;
import com.clipflow.studio.exception.ErrorCode;
import com.clipflow.studio.manager.LipSyncHelper;
import com.clipflow.studio.mapper.CharacterBibleMapper;
import com.clipflow.studio.mapper.ProjectMapper;
import com.clipflow.studio.mapper.SceneAssetMapper;
import com.clipflow.studio.mapper.StoryChunkMapper;
import com.clipflow.studio.mapper.WorkflowRunMapper;
import com.clipflow.studio.model.dto.CharacterUpdateRequest;
import com.clipflow.studio.model.dto.GraphSaveRequest;
import com.clipflow.studio.model.dto.ProjectAssetBindingRequest;
import com.clipflow.studio.model.dto.ProjectCreateRequest;
import com.clipflow.studio.model.dto.SceneUpdateRequest;
import com.clipflow.studio.model.dto.WorkflowGraphSchema;
import com.clipflow.studio.model.entity.CharacterBible;
import com.clipflow.studio.model.entity.Project;
import com.clipflow.studio.model.entity.SceneAsset;
import com.clipflow.studio.model.entity.StoryChunk;
import com.clipflow.studio.model.entity.WorkflowRun;
import com.clipflow.studio.model.vo.StudioVOs;
import com.clipflow.studio.service.ProjectService;
import com.clipflow.studio.workflow.DagExecutionEngine;
import com.clipflow.studio.workflow.DefaultWorkflowTemplate;
import com.clipflow.studio.workflow.FingerprintUtils;
import com.clipflow.studio.workflow.node.MediaBatchNodeExecutor;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 项目与分镜资产核心业务服务实现类。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ProjectServiceImpl extends ServiceImpl<ProjectMapper, Project> implements ProjectService {

    /** 允许上传替换单镜画面的图片 MIME 类型白名单 */
    private static final Set<String> ALLOWED_IMAGE_TYPES = Set.of("image/png", "image/jpeg", "image/webp");

    private final CharacterBibleMapper characterBibleMapper;
    private final StoryChunkMapper storyChunkMapper;
    private final SceneAssetMapper sceneAssetMapper;
    private final WorkflowRunMapper workflowRunMapper;
    private final DefaultWorkflowTemplate defaultWorkflowTemplate;
    private final DagExecutionEngine dagExecutionEngine;
    private final MemoryManager memoryManager;
    private final AssetLibraryService assetLibraryService;
    private final ObjectMapper objectMapper;
    private final AiGateway aiGateway;
    private final LocalAssetStorage storage;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Long createProject(ProjectCreateRequest request) {
        String category = StringUtils.hasText(request.category()) ? request.category() : "COMIC_DRAMA";
        String stylePreset = StringUtils.hasText(request.stylePreset()) ? request.stylePreset() : "anime_cel";
        String aspectRatio = StringUtils.hasText(request.aspectRatio()) ? request.aspectRatio() : "9:16";

        Project project = new Project();
        project.setTitle(request.title().trim());
        project.setCategory(category);
        project.setStylePreset(stylePreset);
        project.setStylePromptEn(defaultWorkflowTemplate.resolveStylePrompt(stylePreset));
        project.setAspectRatio(aspectRatio);
        project.setSourceText(request.sourceText());
        project.setGraphJson(defaultWorkflowTemplate.createDefaultGraphJson(stylePreset, aspectRatio));
        project.setNodeStatesJson("{}");
        project.setVersion(0);
        save(project);

        // 根据初始文案自动从全局资产库匹配已知角色，并绑定默认旁白资产
        String defNarratorKey = assetLibraryService.getDefaultNarrator().assetKey();
        List<String> matchedCharKeys = assetLibraryService.matchCharactersInText(request.sourceText())
                .stream()
                .map(StudioAsset::assetKey)
                .toList();
        memoryManager.bindProjectAssets(project.getId(), defNarratorKey, matchedCharKeys);

        log.info("已创建工作流项目 id={}, title={}", project.getId(), project.getTitle());
        return project.getId();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteProject(Long projectId) {
        Project existing = getById(projectId);
        if (existing == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND_ERROR, "项目不存在");
        }
        removeById(projectId);
        characterBibleMapper.delete(Wrappers.<CharacterBible>lambdaQuery().eq(CharacterBible::getProjectId, projectId));
        storyChunkMapper.delete(Wrappers.<StoryChunk>lambdaQuery().eq(StoryChunk::getProjectId, projectId));
        sceneAssetMapper.delete(Wrappers.<SceneAsset>lambdaQuery().eq(SceneAsset::getProjectId, projectId));
        workflowRunMapper.delete(Wrappers.<WorkflowRun>lambdaQuery().eq(WorkflowRun::getProjectId, projectId));
        log.info("已删除工作流项目 id={}", projectId);
    }

    @Override
    public List<StudioVOs.ProjectSummaryVO> listProjects() {
        return lambdaQuery()
                .orderByDesc(Project::getUpdateTime)
                .list()
                .stream()
                .map(StudioVOs.ProjectSummaryVO::from)
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public StudioVOs.ProjectDetailVO getProjectDetail(Long projectId) {
        Project project = getById(projectId);
        if (project == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND_ERROR, "项目不存在");
        }
        List<StudioVOs.CharacterVO> characters = memoryManager.listL2Characters(projectId).stream()
                .map(c -> StudioVOs.CharacterVO.from(c, memoryManager.parseAliases(c.getAliasesJson())))
                .toList();

        List<StudioVOs.ChunkVO> chunks = storyChunkMapper.selectList(
                Wrappers.<StoryChunk>lambdaQuery()
                        .eq(StoryChunk::getProjectId, projectId)
                        .orderByAsc(StoryChunk::getSeq)
        ).stream().map(StudioVOs.ChunkVO::from).toList();

        List<StudioVOs.SceneVO> scenes = sceneAssetMapper.selectList(
                Wrappers.<SceneAsset>lambdaQuery()
                        .eq(SceneAsset::getProjectId, projectId)
                        .orderByAsc(SceneAsset::getSeq)
        ).stream().map(this::toSceneVO).toList();

        List<WorkflowRun> runs = workflowRunMapper.selectList(
                Wrappers.<WorkflowRun>lambdaQuery()
                        .eq(WorkflowRun::getProjectId, projectId)
                        .orderByDesc(WorkflowRun::getCreateTime)
        );
        StudioVOs.WorkflowRunVO latestRun = runs.isEmpty() ? null : StudioVOs.WorkflowRunVO.from(runs.getFirst());

        // 自动将旧版 7/10 节点复杂图收敛为 4 步极简工作流，并合并节点最新运行态
        String simplifiedGraph = defaultWorkflowTemplate.simplifyLegacyGraphIfNeeded(
                project.getGraphJson(), project.getStylePreset(), project.getAspectRatio()
        );
        String hydratedGraph = dagExecutionEngine.mergeRuntimeStatesIntoGraphJson(
                simplifiedGraph, project.getNodeStatesJson()
        );

        return new StudioVOs.ProjectDetailVO(
                project.getId(),
                project.getTitle(),
                project.getCategory(),
                project.getStylePreset(),
                project.getStylePromptEn(),
                project.getAspectRatio(),
                project.getSourceText(),
                hydratedGraph,
                project.getFinalVideoUrl(),
                project.getVersion(),
                characters,
                chunks,
                scenes,
                latestRun
        );
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public StudioVOs.ProjectDetailVO saveGraph(Long projectId, GraphSaveRequest request) {
        // 先查后改以激活 MyBatis-Plus @Version 乐观锁校验
        Project existing = getById(projectId);
        if (existing == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND_ERROR, "项目不存在");
        }
        if (StringUtils.hasText(request.stylePreset())) {
            existing.setStylePreset(request.stylePreset());
        }
        existing.setStylePromptEn(defaultWorkflowTemplate.resolveStylePrompt(existing.getStylePreset()));
        existing.setGraphJson(defaultWorkflowTemplate.simplifyLegacyGraphIfNeeded(
                request.graphJson(), existing.getStylePreset(), existing.getAspectRatio()
        ));
        if (request.sourceText() != null) {
            existing.setSourceText(request.sourceText());
        }
        if (request.version() != null) {
            existing.setVersion(request.version());
        }
        boolean updated = updateById(existing);
        if (!updated) {
            throw new BusinessException(ErrorCode.CONFLICT_ERROR, "画布配置存在并发修改冲突，请刷新后重试");
        }
        return getProjectDetail(projectId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public StudioVOs.ProjectDetailVO updateProjectAssets(Long projectId, ProjectAssetBindingRequest request) {
        Project project = getById(projectId);
        if (project == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND_ERROR, "项目不存在");
        }
        String narratorKey = StringUtils.hasText(request.narratorAssetKey())
                ? request.narratorAssetKey().trim()
                : assetLibraryService.getDefaultNarrator().assetKey();
        List<String> charKeys = request.characterAssetKeys() == null
                ? List.of()
                : request.characterAssetKeys().stream().filter(StringUtils::hasText).map(String::trim).distinct().toList();

        memoryManager.bindProjectAssets(projectId, narratorKey, charKeys);

        // 将用户显式勾选状态同步写入画布 node_characters 节点配置中
        try {
            String normalized = defaultWorkflowTemplate.simplifyLegacyGraphIfNeeded(
                    project.getGraphJson(), project.getStylePreset(), project.getAspectRatio()
            );
            WorkflowGraphSchema graph = objectMapper.readValue(normalized, WorkflowGraphSchema.class);
            List<WorkflowGraphSchema.GraphNode> updatedNodes = new ArrayList<>();
            for (WorkflowGraphSchema.GraphNode n : graph.nodes()) {
                if ("CHARACTER_BIBLE".equals(n.type()) && n.data() != null) {
                    Map<String, Object> cfg = new LinkedHashMap<>(n.data().config() == null ? Map.of() : n.data().config());
                    cfg.put("explicitSelection", true);
                    cfg.put("narratorAssetKey", narratorKey);
                    cfg.put("characterAssetKeys", charKeys);
                    WorkflowGraphSchema.NodeData nextData = new WorkflowGraphSchema.NodeData(
                            n.data().label(), cfg, n.data().status(), n.data().inputHash(), n.data().outputRef(), n.data().summary()
                    );
                    updatedNodes.add(new WorkflowGraphSchema.GraphNode(n.id(), n.type(), n.position(), nextData));
                } else {
                    updatedNodes.add(n);
                }
            }
            project.setGraphJson(objectMapper.writeValueAsString(
                    new WorkflowGraphSchema(graph.schemaVersion(), graph.viewport(), updatedNodes, graph.edges())
            ));
            updateById(project);
        } catch (Exception ex) {
            log.warn("写入项目资产选择配置忽略异常: {}", ex.getMessage());
        }

        // 同步清理各分镜中已被取消勾选的角色引用
        Set<String> validCharSet = Set.copyOf(charKeys);
        List<SceneAsset> scenes = sceneAssetMapper.selectList(
                Wrappers.<SceneAsset>lambdaQuery().eq(SceneAsset::getProjectId, projectId)
        );
        for (SceneAsset sc : scenes) {
            boolean dirty = false;
            List<String> curKeys = memoryManager.parseStringList(sc.getCharacterKeysJson());
            List<String> filtered = curKeys.stream().filter(validCharSet::contains).toList();
            if (filtered.size() != curKeys.size()) {
                sc.setCharacterKeysJson(memoryManager.writeStringList(filtered));
                dirty = true;
            }
            if (StringUtils.hasText(sc.getSpeakerKey())
                    && !sc.getSpeakerKey().startsWith("narrator")
                    && !validCharSet.contains(sc.getSpeakerKey())) {
                sc.setSpeakerKey("narrator");
                dirty = true;
            }
            if (dirty) {
                sceneAssetMapper.updateById(sc);
            }
        }
        return getProjectDetail(projectId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public StudioVOs.CharacterVO updateCharacter(Long projectId, Long characterId, CharacterUpdateRequest request) {
        CharacterBible entity = characterBibleMapper.selectById(characterId);
        if (entity == null || !projectId.equals(entity.getProjectId())) {
            throw new BusinessException(ErrorCode.NOT_FOUND_ERROR, "角色记忆卡不存在");
        }
        entity.setName(request.name().trim());
        entity.setAliasesJson(memoryManager.writeAliases(request.aliases()));
        entity.setAppearanceEn("narrator".equals(entity.getCharKey()) || request.appearanceEn() == null
                ? ""
                : request.appearanceEn().trim());
        entity.setVoiceId(request.voiceId().trim());
        if (request.speechRate() != null) {
            entity.setSpeechRate(request.speechRate());
        }
        if (request.stateNotes() != null) {
            entity.setStateNotes(request.stateNotes());
        }
        characterBibleMapper.updateById(entity);
        return StudioVOs.CharacterVO.from(entity, memoryManager.parseAliases(entity.getAliasesJson()));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public StudioVOs.SceneVO updateScene(Long sceneId, SceneUpdateRequest request) {
        SceneAsset scene = sceneAssetMapper.selectById(sceneId);
        if (scene == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND_ERROR, "分镜记录不存在");
        }
        if (StringUtils.hasText(request.speakerKey())) {
            scene.setSpeakerKey(request.speakerKey());
        }
        if (request.characterKeys() != null) {
            scene.setCharacterKeysJson(memoryManager.writeStringList(request.characterKeys()));
        }
        scene.setNarration(request.narration().trim());
        if (StringUtils.hasText(request.emotion())) {
            scene.setEmotion(request.emotion());
        }
        scene.setVisualPromptEn(request.visualPromptEn().trim());
        if (StringUtils.hasText(request.cameraMotion())) {
            scene.setCameraMotion(request.cameraMotion());
        }
        scene.setErrorMessage(null);
        sceneAssetMapper.updateById(scene);
        return toSceneVO(scene);
    }

    @Override
    public StudioVOs.SceneVO regenerateSceneImage(Long sceneId) {
        SceneAsset scene = sceneAssetMapper.selectById(sceneId);
        if (scene == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND_ERROR, "分镜记录不存在");
        }
        Project project = getById(scene.getProjectId());
        // 耗时远程生图 I/O 不包裹数据库事务，避免长事务占用连接池
        String effectivePrompt = LipSyncHelper.isDialogueScene(scene)
                ? scene.getVisualPromptEn() + "，人物面部清晰，自然闭口"
                : scene.getVisualPromptEn();
        AiGateway.ImageGenResult img = aiGateway.generateImage(
                scene.getProjectId(), scene.getId(), effectivePrompt, scene.getSeq(), scene.getNarration()
        );
        if (LipSyncHelper.isDialogueScene(scene)) {
            CharacterBible speaker = memoryManager.listL2Characters(scene.getProjectId()).stream()
                    .filter(c -> scene.getSpeakerKey().equals(c.getCharKey()))
                    .findFirst()
                    .orElse(null);
            aiGateway.generateTalkingImage(
                    img.imageUrl(),
                    speaker != null ? speaker.getName() : "",
                    speaker != null ? speaker.getAppearanceEn() : ""
            );
        }
        scene.setImageUrl(img.imageUrl());
        scene.setImageSeed(img.seed());
        if (project != null) {
            scene.setImagePromptHash(FingerprintUtils.sha256Short(
                    (scene.getVisualPromptEn() == null ? "" : scene.getVisualPromptEn().trim())
                            + "|" + (project.getStylePromptEn() == null ? "" : project.getStylePromptEn().trim())
            ));
        }
        if (StringUtils.hasText(scene.getAudioUrl())) {
            scene.setStatus("READY");
        }
        scene.setErrorMessage(null);
        sceneAssetMapper.updateById(scene);
        return toSceneVO(scene);
    }

    @Override
    public StudioVOs.SceneVO uploadSceneImage(Long sceneId, MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new BusinessException(ErrorCode.PARAMS_ERROR, "上传图片文件不能为空");
        }
        String contentType = file.getContentType();
        if (contentType == null || !ALLOWED_IMAGE_TYPES.contains(contentType.toLowerCase())) {
            throw new BusinessException(ErrorCode.PARAMS_ERROR, "仅支持 PNG / JPG / WEBP 格式图片");
        }
        SceneAsset scene = sceneAssetMapper.selectById(sceneId);
        if (scene == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND_ERROR, "分镜记录不存在");
        }
        String ext = contentType.contains("png") ? ".png" : (contentType.contains("webp") ? ".webp" : ".jpg");
        String relPath = "projects/" + scene.getProjectId() + "/images/scene_" + sceneId + "_upload_" + System.currentTimeMillis() + ext;
        try {
            String url = storage.saveBytes(relPath, file.getBytes());
            scene.setImageUrl(url);
            // 写入 manual: 前缀指纹，确保后续增量重跑时不会用 AI 图覆盖用户手动上传的图片
            scene.setImagePromptHash("manual:" + FingerprintUtils.sha256Short(scene.getVisualPromptEn() + "|" + url));
            if (StringUtils.hasText(scene.getAudioUrl())) {
                scene.setStatus("READY");
            }
            scene.setErrorMessage(null);
            sceneAssetMapper.updateById(scene);
            return toSceneVO(scene);
        } catch (IOException e) {
            throw new BusinessException(ErrorCode.SYSTEM_ERROR, "保存上传图片失败: " + e.getMessage());
        }
    }

    @Override
    public StudioVOs.SceneVO regenerateSceneTts(Long sceneId) {
        SceneAsset scene = sceneAssetMapper.selectById(sceneId);
        if (scene == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND_ERROR, "分镜记录不存在");
        }
        List<CharacterBible> chars = memoryManager.listL2Characters(scene.getProjectId());
        Map<String, CharacterBible> charMap = chars.stream()
                .collect(Collectors.toMap(CharacterBible::getCharKey, c -> c, (a, b) -> a));
        CharacterBible speaker = charMap.get(scene.getSpeakerKey());
        StudioAsset libSpeaker = speaker == null ? assetLibraryService.findByKey(scene.getSpeakerKey()) : null;
        String voiceId = speaker != null && StringUtils.hasText(speaker.getVoiceId())
                ? speaker.getVoiceId()
                : (libSpeaker != null && StringUtils.hasText(libSpeaker.voiceId()) ? libSpeaker.voiceId() : "zh-CN-YunxiNeural");
        double rate = speaker != null && speaker.getSpeechRate() != null
                ? speaker.getSpeechRate().doubleValue()
                : (libSpeaker != null && libSpeaker.speechRate() > 0.5 ? libSpeaker.speechRate() : 1.15);

        // 耗时 TTS 生成置于数据库事务外，完成后回填真实毫秒时长与新指纹
        AiGateway.TtsGenResult tts = aiGateway.generateTts(
                scene.getProjectId(), scene.getId(), scene.getNarration(), voiceId, rate
        );
        scene.setAudioUrl(tts.audioUrl());
        scene.setDurationMs(tts.durationMs());
        scene.setTtsHash(MediaBatchNodeExecutor.computeExpectedTtsHash(scene, charMap));
        if (StringUtils.hasText(scene.getImageUrl())) {
            scene.setStatus("READY");
        }
        scene.setErrorMessage(null);
        sceneAssetMapper.updateById(scene);
        return toSceneVO(scene);
    }

    private StudioVOs.SceneVO toSceneVO(SceneAsset s) {
        return StudioVOs.SceneVO.from(
                s,
                memoryManager.parseStringList(s.getCharacterKeysJson()),
                LipSyncHelper.resolveExistingTalkImageUrl(storage, s),
                LipSyncHelper.resolveExistingMotionClipUrl(storage, s)
        );
    }
}
