package com.clipflow.studio.workflow;

import com.clipflow.studio.exception.BusinessException;
import com.clipflow.studio.exception.ErrorCode;
import com.clipflow.studio.model.dto.WorkflowGraphSchema.GraphNode;
import com.clipflow.studio.model.entity.Project;

import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

/**
 * 单个工作流节点的运行时执行上下文。
 *
 * @param runId       当前运行批次 ID
 * @param project     当前项目实体
 * @param node        当前画布节点拓扑信息与配置
 * @param totalTokens 当前批次累计消耗的 Token 计数器
 * @param forceRerun  是否强制忽略单镜缓存全量重算
 * @param cancelled   用户取消运行信号探测回调
 */
public record NodeExecutionContext(
        Long runId,
        Project project,
        GraphNode node,
        AtomicInteger totalTokens,
        boolean forceRerun,
        BooleanSupplier cancelled
) {
    /**
     * 检查当前运行批次是否已被用户取消或虚拟线程已被中断，若是则立即抛出异常终止后续计算。
     */
    public void checkCancelled() {
        if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) {
            throw new BusinessException(ErrorCode.WORKFLOW_ERROR, "工作流已被用户主动取消");
        }
    }

    /**
     * 节点执行完成后的输出摘要结果。
     *
     * @param summary       展示在画布节点卡片上的中文结果摘要
     * @param outputRef     轻量级产物引用元数据（Pass-by-Reference）
     * @param finalVideoUrl 若为成片合成节点则返回最终 MP4 地址，其余节点为 null
     */
    public record NodeExecutionOutcome(
            String summary,
            Map<String, Object> outputRef,
            String finalVideoUrl
    ) {}
}
