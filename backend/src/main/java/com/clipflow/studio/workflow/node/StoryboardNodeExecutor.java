package com.clipflow.studio.workflow.node;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.clipflow.studio.agent.MemoryManager;
import com.clipflow.studio.agent.StoryboardCriticAgent;
import com.clipflow.studio.exception.BusinessException;
import com.clipflow.studio.exception.ErrorCode;
import com.clipflow.studio.mapper.SceneAssetMapper;
import com.clipflow.studio.model.dto.LlmSchemas;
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
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * 节点 5（STORYBOARD）：非破坏性分镜导演增强节点执行器：
 * 1. 严格保护用户在 SCRIPT 节点已确认或手动修改过的台词与说话人，绝不删表重建；
 * 2. 解析每镜所有画面出场角色（characterKeys），剥离旧角色外貌前缀并幂等注入最新 L2 角色外貌锁定词；
 * 3. 当用户在角色节点修改某角色服装/外貌后重跑，仅包含该角色的分镜 Prompt 会发生变化，从而精准驱动下游局部重绘。
 */
@Component
@RequiredArgsConstructor
public class StoryboardNodeExecutor implements NodeExecutor {

    /** 匹配先前注入在 Prompt 首部的 "[角色名: ...], " 前缀，便于更新角色外貌时干净替换 */
    private static final Pattern INJECTED_CHAR_PREFIX = Pattern.compile("^(\\[[^\\]]+\\],\\s*)+");

    private final SceneAssetMapper sceneAssetMapper;
    private final MemoryManager memoryManager;
    private final StoryboardCriticAgent criticAgent;

    @Override
    public NodeType supportedType() {
        return NodeType.STORYBOARD;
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
                .map(s -> s.getId() + ":" + s.getSeq() + ":" + s.getSpeakerKey() + ":" + s.getCharacterKeysJson()
                        + ":" + FingerprintUtils.sha256Short(s.getNarration())
                        + ":" + FingerprintUtils.sha256Short(s.getVisualPromptEn())
                        + ":" + s.getCameraMotion())
                .collect(Collectors.joining(";"));
        return FingerprintUtils.sha256Short(joined);
    }

    @Override
    public boolean hasMaterializedOutput(Project project) {
        return sceneAssetMapper.selectCount(
                Wrappers.<SceneAsset>lambdaQuery()
                        .eq(SceneAsset::getProjectId, project.getId())
                        .isNotNull(SceneAsset::getVisualPromptEn)
        ) > 0;
    }

    @Override
    public NodeExecutionOutcome execute(NodeExecutionContext context) {
        Project project = context.project();
        List<SceneAsset> existing = sceneAssetMapper.selectList(
                Wrappers.<SceneAsset>lambdaQuery()
                        .eq(SceneAsset::getProjectId, project.getId())
                        .orderByAsc(SceneAsset::getSeq)
        );
        if (existing.isEmpty()) {
            throw new BusinessException(ErrorCode.WORKFLOW_ERROR, "尚未生成脚本台词，请先运行 SCRIPT 节点");
        }

        List<CharacterBible> allChars = memoryManager.listL2Characters(project.getId());
        Map<String, CharacterBible> charMap = allChars.stream()
                .collect(Collectors.toMap(CharacterBible::getCharKey, c -> c, (a, b) -> a, LinkedHashMap::new));
        Set<String> validSpeakers = new HashSet<>(charMap.keySet());
        validSpeakers.add("narrator");

        boolean enableCritic = true;
        if (context.node().data() != null && context.node().data().config() != null
                && context.node().data().config().get("enableCritic") instanceof Boolean b) {
            enableCritic = b;
        }

        // allowLineSplitting 传 false，确保分镜条数、ID 与用户已校对台词保持 1:1 不变
        List<LlmSchemas.StoryboardOutput.SceneDraft> drafts = existing.stream().map(s -> {
            List<String> storedKeys = memoryManager.parseStringList(s.getCharacterKeysJson());
            List<String> resolvedKeys = memoryManager.resolveSceneCharacterKeys(
                    s.getSpeakerKey(), storedKeys, s.getNarration(), allChars
            );
            String baseVisual = stripPreviousInjectedAppearances(s.getVisualPromptEn(), project.getStylePromptEn());
            return new LlmSchemas.StoryboardOutput.SceneDraft(
                    s.getSeq(), s.getSpeakerKey(), resolvedKeys, s.getNarration(),
                    s.getEmotion(), baseVisual, s.getCameraMotion()
            );
        }).toList();

        LlmSchemas.StoryboardOutput reviewed = enableCritic
                ? criticAgent.reviewAndRefine(new LlmSchemas.StoryboardOutput(project.getTitle(), drafts), validSpeakers, false)
                : new LlmSchemas.StoryboardOutput(project.getTitle(), drafts);

        for (int i = 0; i < existing.size(); i++) {
            context.checkCancelled();
            SceneAsset entity = existing.get(i);
            LlmSchemas.StoryboardOutput.SceneDraft d = reviewed.scenes().get(i);

            String enrichedPrompt = memoryManager.injectCharactersAppearance(
                    d.visualPromptEn(), d.characterKeys(), charMap, project.getStylePromptEn()
            );
            entity.setCharacterKeysJson(memoryManager.writeStringList(d.characterKeys()));
            entity.setVisualPromptEn(enrichedPrompt);
            entity.setCameraMotion(d.cameraMotion());
            if (!"READY".equals(entity.getStatus())) {
                entity.setStatus("PLANNED");
            }
            sceneAssetMapper.updateById(entity);
        }

        return new NodeExecutionOutcome(
                "导演质检完成：共 " + existing.size() + " 镜（已按出场角色列表精准注入锁脸词，保留已校对台词）",
                Map.of("sceneCount", existing.size()),
                null
        );
    }

    /**
     * 剥离旧的角色外貌前缀与画风后缀，还原纯净镜头描述词以便重新注入最新设定。
     */
    private String stripPreviousInjectedAppearances(String prompt, String stylePromptEn) {
        if (!StringUtils.hasText(prompt)) {
            return "";
        }
        String stripped = INJECTED_CHAR_PREFIX.matcher(prompt.trim()).replaceFirst("");
        if (StringUtils.hasText(stylePromptEn)) {
            String suffix = ", " + stylePromptEn.trim();
            if (stripped.endsWith(suffix)) {
                stripped = stripped.substring(0, stripped.length() - suffix.length()).trim();
            }
        }
        return stripped;
    }
}
