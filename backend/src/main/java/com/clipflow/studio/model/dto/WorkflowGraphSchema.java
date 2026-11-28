package com.clipflow.studio.model.dto;

import java.util.List;
import java.util.Map;

/**
 * 前后端共享的 Vue Flow 画布拓扑 Schema（Pass-by-Reference：仅存拓扑、配置与轻量产物引用）。
 */
public record WorkflowGraphSchema(
        String schemaVersion,
        Viewport viewport,
        List<GraphNode> nodes,
        List<GraphEdge> edges
) {
    /** 画布视口位置与缩放倍率 */
    public record Viewport(double x, double y, double zoom) {}

    /** 画布节点结构 */
    public record GraphNode(
            String id,
            String type,
            Position position,
            NodeData data
    ) {}

    /** 节点二维坐标 */
    public record Position(double x, double y) {}

    /** 节点业务配置与运行状态摘要载荷 */
    public record NodeData(
            String label,
            Map<String, Object> config,
            String status,
            String inputHash,
            Map<String, Object> outputRef,
            String summary
    ) {}

    /** 节点间有向连线结构 */
    public record GraphEdge(
            String id,
            String source,
            String sourceHandle,
            String target,
            String targetHandle
    ) {}
}
