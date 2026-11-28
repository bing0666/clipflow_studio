package com.clipflow.studio.agent;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.clipflow.studio.exception.BusinessException;
import com.clipflow.studio.exception.ErrorCode;
import com.clipflow.studio.mapper.ProjectMapper;
import com.clipflow.studio.mapper.SceneAssetMapper;
import com.clipflow.studio.model.dto.CopilotCommandRequest;
import com.clipflow.studio.model.dto.LlmSchemas;
import com.clipflow.studio.model.entity.CharacterBible;
import com.clipflow.studio.model.entity.Project;
import com.clipflow.studio.model.entity.SceneAsset;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * 画布自然语言导演助手服务（CopilotAgentService）：
 * 基于轻量引用传递的剧集骨架视图（Skeleton View），编排 4 个原子工具：
 * get_workflow_skeleton / inspect_scene / patch_scene / trigger_partial_rerun。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CopilotAgentService {

    /** 从自然语言指令中提取目标镜号的正则（如“第2镜”、“第 3 幕”） */
    private static final Pattern SCENE_NUM_PATTERN = Pattern.compile("第\\s*(\\d+)\\s*[镜幕条句]");

    private final ProjectMapper projectMapper;
    private final SceneAssetMapper sceneAssetMapper;
    private final MemoryManager memoryManager;
    private final StructuredLlmClient structuredLlmClient;

    /** Copilot 执行结果返回体 */
    public record CopilotExecutionResult(String reply, List<String> actions, String suggestedRerunNodeId) {}

    /**
     * 原子工具 1：生成全剧轻量骨架视图（不传全量小说与图片 Base64，大幅压缩 Token 消耗）。
     */
    public String getWorkflowSkeleton(Long projectId, List<SceneAsset> scenes) {
        return scenes.stream()
                .map(s -> String.format("[S%d | sceneId=%d | speaker=%s | chars=%s | %s | %dms | %s | %s]",
                        s.getSeq(), s.getId(), s.getSpeakerKey(),
                        StringUtils.hasText(s.getCharacterKeysJson()) ? s.getCharacterKeysJson() : "[]",
                        s.getEmotion(),
                        s.getDurationMs() == null ? 0 : s.getDurationMs(),
                        s.getCameraMotion(),
                        s.getNarration().length() > 28 ? s.getNarration().substring(0, 28) + "..." : s.getNarration()))
                .collect(Collectors.joining("\n"));
    }

    /**
     * 原子工具 2：读取单个分镜完整详情。
     */
    public SceneAsset inspectScene(Long projectId, Long sceneId) {
        SceneAsset scene = sceneAssetMapper.selectById(sceneId);
        if (scene == null || !projectId.equals(scene.getProjectId())) {
            throw new BusinessException(ErrorCode.NOT_FOUND_ERROR, "目标分镜不存在");
        }
        return scene;
    }

    /**
     * 解析用户自然语言指令，执行单镜参数补丁并规划局部增量重跑起点节点。
     */
    public CopilotExecutionResult executeCommand(Long projectId, CopilotCommandRequest request) {
        Project project = projectMapper.selectById(projectId);
        if (project == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND_ERROR, "项目不存在");
        }
        List<SceneAsset> scenes = sceneAssetMapper.selectList(
                Wrappers.<SceneAsset>lambdaQuery()
                        .eq(SceneAsset::getProjectId, projectId)
                        .orderByAsc(SceneAsset::getSeq)
        );
        List<CharacterBible> chars = memoryManager.listL2Characters(projectId);

        String skeleton = getWorkflowSkeleton(projectId, scenes);
        String charSummary = chars.stream()
                .map(c -> c.getCharKey() + "(" + c.getName() + "): " + c.getAppearanceEn())
                .collect(Collectors.joining("; "));

        String systemPrompt = """
                你是无限节点画布的 Copilot 导演助手。根据用户指令和剧集骨架，输出需要执行的原子工具列表。
                可用工具：
                1) inspect_scene: targetId 为分镜 sceneId，读取单镜完整详情
                2) patch_scene: targetId 为分镜 sceneId，args 可包含 narration, speakerKey, characterKeys(数组), emotion, visualPromptAppend, cameraMotion
                3) trigger_partial_rerun: targetId 为节点ID（node_media 或 node_storyboard 或 node_compose）
                严格输出 JSON：{"reply":"...","actions":[{"toolName":"patch_scene","targetId":"...","args":{}}]}
                """;
        String userPrompt = "【角色记忆】" + charSummary
                + "\n【剧集骨架 (get_workflow_skeleton)】\n" + skeleton
                + "\n【用户指令】" + request.instruction();

        var planRes = structuredLlmClient.invoke(
                systemPrompt,
                userPrompt,
                LlmSchemas.CopilotPlanOutput.class,
                out -> out.reply() == null ? List.of("reply 不能为空") : List.of(),
                () -> mockCopilotPlan(request.instruction(), scenes),
                null
        );

        // 将本次用户微调意图记入 L1 短期记忆
        memoryManager.appendL1Note(projectId, request.instruction());

        List<String> executed = new ArrayList<>();
        String rerunNode = null;
        for (LlmSchemas.CopilotPlanOutput.ToolAction action : planRes.value().actions()) {
            String tool = action.toolName();
            if ("inspect_scene".equals(tool) && StringUtils.hasText(action.targetId())) {
                SceneAsset inspected = inspectScene(projectId, Long.valueOf(action.targetId()));
                executed.add("已读取第 " + inspected.getSeq() + " 镜完整参数");
            } else if ("patch_scene".equals(tool) && StringUtils.hasText(action.targetId())) {
                Long sceneId = Long.valueOf(action.targetId());
                SceneAsset scene = sceneAssetMapper.selectById(sceneId);
                if (scene != null && projectId.equals(scene.getProjectId())) {
                    Map<String, Object> args = action.args() == null ? Map.of() : action.args();
                    if (args.get("narration") instanceof String n && StringUtils.hasText(n)) {
                        scene.setNarration(n.trim());
                    }
                    if (args.get("speakerKey") instanceof String sp && StringUtils.hasText(sp)) {
                        scene.setSpeakerKey(sp.trim());
                    }
                    if (args.get("characterKeys") instanceof List<?> ckList) {
                        List<String> keys = ckList.stream().map(String::valueOf).toList();
                        scene.setCharacterKeysJson(memoryManager.writeStringList(keys));
                    }
                    if (args.get("emotion") instanceof String em && StringUtils.hasText(em)) {
                        scene.setEmotion(em.trim());
                    }
                    if (args.get("cameraMotion") instanceof String cm && StringUtils.hasText(cm)) {
                        scene.setCameraMotion(cm.trim());
                    }
                    if (args.get("visualPromptAppend") instanceof String vp && StringUtils.hasText(vp)) {
                        scene.setVisualPromptEn(scene.getVisualPromptEn() + ", " + vp.trim());
                    }
                    scene.setStatus("PLANNED");
                    scene.setErrorMessage(null);
                    sceneAssetMapper.updateById(scene);
                    executed.add("已更新第 " + scene.getSeq() + " 镜参数（单镜缓存指纹已标脏）");
                    rerunNode = "node_media";
                }
            } else if (("trigger_partial_rerun".equals(tool) || "rerun_from_node".equals(tool))
                    && StringUtils.hasText(action.targetId())) {
                rerunNode = action.targetId();
                executed.add("触发从节点 " + rerunNode + " 向下游增量重跑");
            }
        }

        return new CopilotExecutionResult(planRes.value().reply(), executed, rerunNode);
    }

    /**
     * 本地零成本 Mock 指令解析规则（识别镜号、雨夜/特写/赛博光效、情绪与推拉运镜关键词）。
     */
    private LlmSchemas.CopilotPlanOutput mockCopilotPlan(String instruction, List<SceneAsset> scenes) {
        if (scenes.isEmpty()) {
            return new LlmSchemas.CopilotPlanOutput("当前还没有生成分镜，请先点击顶部「运行全图」生成脚本与分镜。", List.of());
        }
        int targetSeq = 1;
        Matcher m = SCENE_NUM_PATTERN.matcher(instruction);
        if (m.find()) {
            targetSeq = Math.max(1, Math.min(scenes.size(), Integer.parseInt(m.group(1))));
        }
        SceneAsset target = scenes.get(targetSeq - 1);
        Map<String, Object> args = new LinkedHashMap<>();
        if (instruction.contains("雨夜") || instruction.contains("下雨")) {
            args.put("visualPromptAppend", "heavy pouring rain night, thunder flashes, neon wet reflections");
        } else if (instruction.contains("特写")) {
            args.put("visualPromptAppend", "extreme dramatic close-up portrait, intense eye reflection");
        } else if (instruction.contains("赛博") || instruction.contains("霓虹")) {
            args.put("visualPromptAppend", "cyberpunk neon city glow, holograms, rain reflections");
        } else {
            args.put("visualPromptAppend", "enhanced cinematic lighting, dramatic atmosphere");
        }

        if (instruction.contains("紧张") || instruction.contains("悬疑")) {
            args.put("emotion", "tense");
        } else if (instruction.contains("愤怒") || instruction.contains("燃")) {
            args.put("emotion", "angry");
        }
        if (instruction.contains("拉远")) {
            args.put("cameraMotion", "zoom_out");
        } else if (instruction.contains("推进")) {
            args.put("cameraMotion", "zoom_in");
        }

        return new LlmSchemas.CopilotPlanOutput(
                "已定位到第 " + target.getSeq() + " 镜，为你调整了画面提示词/情绪参数，并仅重跑该受影响分镜与成片合成（其余未改动分镜自动命中单镜缓存）。",
                List.of(
                        new LlmSchemas.CopilotPlanOutput.ToolAction("patch_scene", String.valueOf(target.getId()), args),
                        new LlmSchemas.CopilotPlanOutput.ToolAction("trigger_partial_rerun", "node_media", Map.of())
                )
        );
    }
}
