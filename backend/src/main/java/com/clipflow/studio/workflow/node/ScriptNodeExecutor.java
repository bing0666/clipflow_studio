package com.clipflow.studio.workflow.node;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.clipflow.studio.agent.ContextCompressor;
import com.clipflow.studio.agent.MemoryManager;
import com.clipflow.studio.agent.StoryboardCriticAgent;
import com.clipflow.studio.agent.StructuredLlmClient;
import com.clipflow.studio.exception.BusinessException;
import com.clipflow.studio.exception.ErrorCode;
import com.clipflow.studio.mapper.SceneAssetMapper;
import com.clipflow.studio.mapper.StoryChunkMapper;
import com.clipflow.studio.model.dto.LlmSchemas;
import com.clipflow.studio.model.dto.WorkflowGraphSchema.GraphNode;
import com.clipflow.studio.model.entity.CharacterBible;
import com.clipflow.studio.model.entity.Project;
import com.clipflow.studio.model.entity.SceneAsset;
import com.clipflow.studio.model.entity.StoryChunk;
import com.clipflow.studio.model.enums.NodeType;
import com.clipflow.studio.workflow.FingerprintUtils;
import com.clipflow.studio.workflow.NodeExecutionContext;
import com.clipflow.studio.workflow.NodeExecutionContext.NodeExecutionOutcome;
import com.clipflow.studio.workflow.NodeExecutor;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 节点 4（SCRIPT）：多角色口播与对话脚本生成节点执行器：
 * 1. 遵循单镜字数三层梯度（引导 15~40 字、质检 >45 字自动切分、硬校验上限 60 字）；
 * 2. 同时输出配音说话人 speakerKey 与画面出场角色列表 characterKeys；
 * 3. 按镜号 seq 增量复用更新已有 SceneAsset 记录，保留未变动镜头的历史媒体资产。
 */
@Component
@RequiredArgsConstructor
public class ScriptNodeExecutor implements NodeExecutor {

    private final StoryChunkMapper storyChunkMapper;
    private final SceneAssetMapper sceneAssetMapper;
    private final MemoryManager memoryManager;
    private final ContextCompressor contextCompressor;
    private final StructuredLlmClient structuredLlmClient;
    private final StoryboardCriticAgent criticAgent;
    private final ChunkNodeExecutor chunkNodeExecutor;
    private final StoryboardNodeExecutor storyboardNodeExecutor;

    @Override
    public NodeType supportedType() {
        return NodeType.SCRIPT;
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
        String joined = scenes.stream()
                .map(s -> s.getSeq() + ":" + s.getSpeakerKey() + ":" + s.getCharacterKeysJson()
                        + ":" + FingerprintUtils.sha256Short(s.getNarration())
                        + ":" + FingerprintUtils.sha256Short(s.getVisualPromptEn()))
                .collect(Collectors.joining(";"));
        return FingerprintUtils.sha256Short("v2-zh:" + FingerprintUtils.sha256Short(project.getSourceText())
                + ":" + project.getStylePreset() + ":" + joined);
    }

    @Override
    public boolean hasMaterializedOutput(Project project) {
        return sceneAssetMapper.selectCount(
                Wrappers.<SceneAsset>lambdaQuery().eq(SceneAsset::getProjectId, project.getId())
        ) > 0;
    }

    @Override
    public NodeExecutionOutcome execute(NodeExecutionContext context) {
        Project project = context.project();
        String graphJson = project.getGraphJson() == null ? "" : project.getGraphJson();
        boolean hasStandaloneChunkNode = graphJson.contains("\"CHUNK\"");
        boolean hasStandaloneStoryboardNode = graphJson.contains("\"STORYBOARD\"");

        // 极简 4 步工作流下自动在内部完成文本分段与角色刷新
        if (!hasStandaloneChunkNode) {
            chunkNodeExecutor.execute(context);
        }

        List<StoryChunk> chunks = storyChunkMapper.selectList(
                Wrappers.<StoryChunk>lambdaQuery()
                        .eq(StoryChunk::getProjectId, project.getId())
                        .orderByAsc(StoryChunk::getSeq)
        );
        if (chunks.isEmpty()) {
            chunkNodeExecutor.execute(context);
            chunks = storyChunkMapper.selectList(
                    Wrappers.<StoryChunk>lambdaQuery()
                            .eq(StoryChunk::getProjectId, project.getId())
                            .orderByAsc(StoryChunk::getSeq)
            );
        }

        List<CharacterBible> allChars = memoryManager.listL2Characters(project.getId());
        Set<String> validSpeakers = allChars.stream().map(CharacterBible::getCharKey).collect(Collectors.toSet());
        validSpeakers.add("narrator");

        Map<Integer, SceneAsset> existingBySeq = sceneAssetMapper.selectList(
                Wrappers.<SceneAsset>lambdaQuery()
                        .eq(SceneAsset::getProjectId, project.getId())
                        .orderByAsc(SceneAsset::getSeq)
        ).stream().collect(Collectors.toMap(SceneAsset::getSeq, Function.identity(), (a, b) -> a));

        int globalSeq = 1;
        String prevTail = "";
        List<Long> activeIds = new ArrayList<>();

        for (StoryChunk chunk : chunks) {
            context.checkCancelled();
            List<CharacterBible> relevant = memoryManager.matchRelevantCharacters(project.getId(), chunk.getRawText());
            String prevSummary = memoryManager.getPreviousRollingSummary(project.getId(), chunk.getSeq());
            String boundedPrompt = contextCompressor.assembleBoundedStoryboardPrompt(
                    project.getStylePromptEn(),
                    prevSummary,
                    prevTail,
                    relevant,
                    chunk.getRawText(),
                    memoryManager.getL1Notes(project.getId())
            );

            String systemPrompt = """
                    你是顶级短视频导演。将当前分片改写为 2~4 个快节奏短视频分镜：
                    - narration 为本镜中文配音台词，单句目标 15~40 字（硬上限不得超过 60 字）
                    - speakerKey 为说话人（旁白填 narrator，有明确角色说话填对应 charKey）
                    - characterKeys 为本镜画面实际出场的角色 charKey 数组（无角色填 []）
                    - visualPromptEn 必须使用【简洁直观的中文】描述本镜画面（20~50字，写清主体、动作与环境光影，严禁输出任何英文单词！）
                    严格输出 JSON：
                    {"chunkTitle":"...","scenes":[{"seq":1,"speakerKey":"narrator","characterKeys":[],"narration":"...","emotion":"calm","visualPromptEn":"特写镜头，金黄蛋液倒入热锅泛起油花，暖光厨房","cameraMotion":"zoom_in"}]}
                    """;

            final List<CharacterBible> relRef = relevant;
            var res = structuredLlmClient.invoke(
                    systemPrompt,
                    boundedPrompt,
                    LlmSchemas.StoryboardOutput.class,
                    this::validateDraft,
                    () -> mockScriptForChunk(chunk, relRef, allChars),
                    null
            );
            context.totalTokens().addAndGet(res.tokensUsed());

            // 执行 1 轮导演微 Agent 质检（初生阶段开启 >45 字自动断句拆分）
            LlmSchemas.StoryboardOutput refined = criticAgent.reviewAndRefine(res.value(), validSpeakers, true);

            for (LlmSchemas.StoryboardOutput.SceneDraft draft : refined.scenes()) {
                List<String> presentChars = memoryManager.resolveSceneCharacterKeys(
                        draft.speakerKey(), draft.characterKeys(), draft.narration(), allChars
                );
                String speaker = validSpeakers.contains(draft.speakerKey()) ? draft.speakerKey() : "narrator";
                SceneAsset existing = existingBySeq.get(globalSeq);
                if (existing != null) {
                    existing.setChunkId(chunk.getId());
                    existing.setSpeakerKey(speaker);
                    existing.setCharacterKeysJson(memoryManager.writeStringList(presentChars));
                    existing.setNarration(draft.narration());
                    existing.setEmotion(StringUtils.hasText(draft.emotion()) ? draft.emotion() : "calm");
                    existing.setVisualPromptEn(StringUtils.hasText(draft.visualPromptEn()) ? draft.visualPromptEn() : draft.narration());
                    existing.setCameraMotion(StringUtils.hasText(draft.cameraMotion()) ? draft.cameraMotion() : "zoom_in");
                    existing.setErrorMessage(null);
                    sceneAssetMapper.updateById(existing);
                    activeIds.add(existing.getId());
                } else {
                    SceneAsset asset = new SceneAsset();
                    asset.setProjectId(project.getId());
                    asset.setChunkId(chunk.getId());
                    asset.setSeq(globalSeq);
                    asset.setSpeakerKey(speaker);
                    asset.setCharacterKeysJson(memoryManager.writeStringList(presentChars));
                    asset.setNarration(draft.narration());
                    asset.setEmotion(StringUtils.hasText(draft.emotion()) ? draft.emotion() : "calm");
                    asset.setVisualPromptEn(StringUtils.hasText(draft.visualPromptEn()) ? draft.visualPromptEn() : draft.narration());
                    asset.setCameraMotion(StringUtils.hasText(draft.cameraMotion()) ? draft.cameraMotion() : "zoom_in");
                    asset.setDurationMs(3000);
                    asset.setStatus("DRAFT");
                    sceneAssetMapper.insert(asset);
                    activeIds.add(asset.getId());
                }
                globalSeq++;
            }
            prevTail = chunk.getTailExcerpt();
        }

        // 若新生成的总镜数少于历史镜数，逻辑删除尾部多余旧分镜
        if (!activeIds.isEmpty()) {
            sceneAssetMapper.delete(
                    Wrappers.<SceneAsset>lambdaQuery()
                            .eq(SceneAsset::getProjectId, project.getId())
                            .notIn(SceneAsset::getId, activeIds)
            );
        }

        // 极简 4 步工作流下自动合并分镜画风与角色外观增强
        if (!hasStandaloneStoryboardNode) {
            storyboardNodeExecutor.execute(context);
        }

        return new NodeExecutionOutcome(
                "已生成 " + (globalSeq - 1) + " 个分镜脚本",
                Map.of("sceneCount", globalSeq - 1),
                null
        );
    }

    /**
     * 硬校验规则：分镜列表非空且单句不得超过 60 字硬上限。
     */
    private List<String> validateDraft(LlmSchemas.StoryboardOutput out) {
        if (out == null || out.scenes() == null || out.scenes().isEmpty()) {
            return List.of("scenes 不能为空");
        }
        List<String> errors = new ArrayList<>();
        for (var s : out.scenes()) {
            if (!StringUtils.hasText(s.narration())) {
                errors.add("第 " + s.seq() + " 镜台词为空");
            } else if (s.narration().trim().length() > 60) {
                errors.add("第 " + s.seq() + " 镜台词超出 60 字硬上限 (" + s.narration().length() + "字)");
            }
        }
        return errors;
    }

    /**
     * 本地确定性分镜脚本切分生成器（Mock 模式使用）。
     */
    private LlmSchemas.StoryboardOutput mockScriptForChunk(
            StoryChunk chunk,
            List<CharacterBible> relevant,
            List<CharacterBible> allChars
    ) {
        String[] rawSentences = chunk.getRawText().split("(?<=[。！？!?])");
        List<LlmSchemas.StoryboardOutput.SceneDraft> scenes = new ArrayList<>();
        String[] motions = {"zoom_in", "pan_right", "zoom_out", "pan_left"};
        String[] emotions = {"tense", "calm", "excited", "angry"};
        CharacterBible lead = relevant.stream().filter(c -> !"narrator".equals(c.getCharKey())).findFirst().orElse(null);

        int seq = 1;
        StringBuilder acc = new StringBuilder();
        for (String sentence : rawSentences) {
            String s = sentence.trim();
            if (s.isEmpty()) {
                continue;
            }
            if (acc.length() + s.length() > 42 && !acc.isEmpty()) {
                scenes.add(buildMockSceneDraft(acc.toString(), seq, lead, allChars, emotions, motions));
                seq++;
                acc = new StringBuilder();
            }
            acc.append(s);
            if (acc.length() >= 18) {
                scenes.add(buildMockSceneDraft(acc.toString(), seq, lead, allChars, emotions, motions));
                seq++;
                acc = new StringBuilder();
            }
        }
        if (!acc.isEmpty()) {
            scenes.add(buildMockSceneDraft(acc.toString(), seq, lead, allChars, emotions, motions));
        }
        if (scenes.isEmpty()) {
            String fallback = chunk.getRawText().length() > 40 ? chunk.getRawText().substring(0, 40) : chunk.getRawText();
            scenes.add(buildMockSceneDraft(fallback, 1, lead, allChars, emotions, motions));
        }
        return new LlmSchemas.StoryboardOutput(chunk.getTitle(), scenes);
    }

    private LlmSchemas.StoryboardOutput.SceneDraft buildMockSceneDraft(
            String line,
            int seq,
            CharacterBible fallbackLead,
            List<CharacterBible> allChars,
            String[] emotions,
            String[] motions
    ) {
        String trimmed = line.length() > 58 ? line.substring(0, 58) : line;
        boolean isDialogue = trimmed.contains("“") || trimmed.contains("\"") || trimmed.contains("「");
        List<String> presentChars = memoryManager.resolveSceneCharacterKeys(null, List.of(), trimmed, allChars);
        if (presentChars.isEmpty() && fallbackLead != null) {
            presentChars = List.of(fallbackLead.getCharKey());
        }
        String speaker = "narrator";
        if (isDialogue && !presentChars.isEmpty()) {
            speaker = presentChars.getFirst();
        } else if (isDialogue && fallbackLead != null) {
            speaker = fallbackLead.getCharKey();
        }
        String shot = isDialogue ? "人物特写镜头" : (seq % 2 == 1 ? "全景电影构图" : "中景生动画面");
        String mood = trimmed.contains("雨") || trimmed.contains("夜")
                ? "深夜大雨光影，潮湿反光质感"
                : (trimmed.contains("宇宙") || trimmed.contains("量子") || trimmed.contains("黑洞")
                ? "浩瀚宇宙星云与发光粒子视觉演示"
                : "柔和自然光影，画面层次细腻清晰");
        String promptEn = shot + "，" + mood + "，画面内容：" + trimmed;
        return new LlmSchemas.StoryboardOutput.SceneDraft(
                seq, speaker, presentChars, trimmed,
                emotions[(seq - 1) % emotions.length], promptEn, motions[(seq - 1) % motions.length]
        );
    }
}
