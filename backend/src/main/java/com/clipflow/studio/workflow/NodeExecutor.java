package com.clipflow.studio.workflow;

import com.clipflow.studio.model.dto.WorkflowGraphSchema.GraphNode;
import com.clipflow.studio.model.entity.Project;
import com.clipflow.studio.model.enums.NodeType;
import com.clipflow.studio.workflow.NodeExecutionContext.NodeExecutionOutcome;

/**
 * 确定性 DAG 工作流节点执行器策略接口：每类画布节点对应一个独立实现类。
 */
public interface NodeExecutor {

    /**
     * 当前执行器负责处理的节点类型枚举。
     */
    NodeType supportedType();

    /**
     * 计算当前节点依赖或管辖的底层数据库业务记录摘要指纹：
     * 确保用户通过 REST 接口手动改台词、上传替换图片、编辑角色卡后，下游节点能精准感知数据变化而不误命中旧缓存。
     */
    String computeDataFingerprint(Project project, GraphNode node);

    /**
     * 校验当前节点的数据库记录或本地磁盘媒体产物是否真实存在（防止文件被清理后出现空缓存命中）。
     */
    boolean hasMaterializedOutput(Project project);

    /**
     * 执行当前节点的核心业务逻辑并返回轻量摘要。
     */
    NodeExecutionOutcome execute(NodeExecutionContext context);
}
