package com.clipflow.studio.workflow.node;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.clipflow.studio.agent.MemoryManager;
import com.clipflow.studio.mapper.CharacterBibleMapper;
import com.clipflow.studio.model.dto.WorkflowGraphSchema.GraphNode;
import com.clipflow.studio.model.entity.CharacterBible;
import com.clipflow.studio.model.entity.Project;
import com.clipflow.studio.model.enums.NodeType;
import com.clipflow.studio.workflow.FingerprintUtils;
import com.clipflow.studio.workflow.NodeExecutionContext;
import com.clipflow.studio.workflow.NodeExecutionContext.NodeExecutionOutcome;
import com.clipflow.studio.workflow.NodeExecutor;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 节点 3（CHARACTER_BIBLE）：L2 角色记忆设定卡锁定节点执行器。
 * 计算指纹时包含所有角色的外貌词与音色配置，用户手动修改角色卡后将自动触发下游受影响分镜更新。
 */
@Component
@RequiredArgsConstructor
public class CharacterBibleNodeExecutor implements NodeExecutor {

    private final CharacterBibleMapper characterBibleMapper;
    private final MemoryManager memoryManager;

    @Override
    public NodeType supportedType() {
        return NodeType.CHARACTER_BIBLE;
    }

    @Override
    public String computeDataFingerprint(Project project, GraphNode node) {
        List<CharacterBible> chars = memoryManager.listL2Characters(project.getId());
        if (chars.isEmpty()) {
            return "empty";
        }
        String joined = chars.stream()
                .map(c -> c.getCharKey() + ":" + c.getName() + ":" + c.getAliasesJson()
                        + ":" + c.getAppearanceEn() + ":" + c.getVoiceId() + ":" + c.getSpeechRate())
                .collect(Collectors.joining(";"));
        return FingerprintUtils.sha256Short(joined);
    }

    @Override
    public boolean hasMaterializedOutput(Project project) {
        return characterBibleMapper.selectCount(
                Wrappers.<CharacterBible>lambdaQuery().eq(CharacterBible::getProjectId, project.getId())
        ) > 0;
    }

    @Override
    public NodeExecutionOutcome execute(NodeExecutionContext context) {
        Long projectId = context.project().getId();
        GraphNode node = context.node();
        if (node != null && node.data() != null && node.data().config() != null
                && Boolean.TRUE.equals(node.data().config().get("explicitSelection"))) {
            String narratorKey = node.data().config().get("narratorAssetKey") instanceof String s ? s : null;
            List<String> charKeys = List.of();
            if (node.data().config().get("characterAssetKeys") instanceof List<?> rawList) {
                charKeys = rawList.stream().map(String::valueOf).toList();
            }
            memoryManager.bindProjectAssets(projectId, narratorKey, charKeys);
        }

        List<CharacterBible> chars = memoryManager.listL2Characters(projectId);
        if (chars.isEmpty()) {
            chars = memoryManager.syncL2Characters(projectId, context.project().getSourceText(), List.of());
        }
        String narratorName = chars.stream()
                .filter(c -> "narrator".equals(c.getCharKey()))
                .map(CharacterBible::getName)
                .findFirst()
                .orElse("沉稳男声旁白");
        List<String> roleNames = chars.stream()
                .filter(c -> !"narrator".equals(c.getCharKey()))
                .map(CharacterBible::getName)
                .toList();
        String roleDesc = roleNames.isEmpty() ? "纯旁白模式" : ("参演：" + String.join(" / ", roleNames));
        return new NodeExecutionOutcome(
                narratorName + " · " + roleDesc,
                Map.of("characterCount", chars.size()),
                null
        );
    }
}
