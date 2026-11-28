package com.clipflow.studio.workflow.node;

import com.clipflow.studio.exception.BusinessException;
import com.clipflow.studio.exception.ErrorCode;
import com.clipflow.studio.mapper.ProjectMapper;
import com.clipflow.studio.model.dto.WorkflowGraphSchema.GraphNode;
import com.clipflow.studio.model.entity.Project;
import com.clipflow.studio.model.enums.NodeType;
import com.clipflow.studio.workflow.DefaultWorkflowTemplate;
import com.clipflow.studio.workflow.FingerprintUtils;
import com.clipflow.studio.workflow.NodeExecutionContext;
import com.clipflow.studio.workflow.NodeExecutionContext.NodeExecutionOutcome;
import com.clipflow.studio.workflow.NodeExecutor;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.Map;

/**
 * 节点 1（TEXT_INPUT）：原始长文本与全局画风输入校验节点执行器。
 */
@Component
@RequiredArgsConstructor
public class TextInputNodeExecutor implements NodeExecutor {

    private final DefaultWorkflowTemplate defaultWorkflowTemplate;
    private final ProjectMapper projectMapper;

    @Override
    public NodeType supportedType() {
        return NodeType.TEXT_INPUT;
    }

    @Override
    public String computeDataFingerprint(Project project, GraphNode node) {
        return FingerprintUtils.sha256Short(
                (project.getSourceText() == null ? "" : project.getSourceText())
                        + "|" + project.getStylePreset()
                        + "|" + defaultWorkflowTemplate.resolveStylePrompt(project.getStylePreset())
                        + "|" + project.getAspectRatio()
        );
    }

    @Override
    public boolean hasMaterializedOutput(Project project) {
        return StringUtils.hasText(project.getSourceText());
    }

    @Override
    public NodeExecutionOutcome execute(NodeExecutionContext context) {
        Project project = context.project();
        String text = project.getSourceText() == null ? "" : project.getSourceText().trim();
        if (!StringUtils.hasText(text)) {
            throw new BusinessException(ErrorCode.WORKFLOW_ERROR, "原始文案不能为空");
        }
        String latestStylePrompt = defaultWorkflowTemplate.resolveStylePrompt(project.getStylePreset());
        if (!latestStylePrompt.equals(project.getStylePromptEn())) {
            project.setStylePromptEn(latestStylePrompt);
            projectMapper.updateById(project);
        }
        int len = text.length();
        String styleLabel = defaultWorkflowTemplate.resolveStyleLabel(project.getStylePreset());
        return new NodeExecutionOutcome(
                "已载入 " + len + " 字 · " + styleLabel,
                Map.of("chars", len, "aspectRatio", project.getAspectRatio()),
                null
        );
    }
}
