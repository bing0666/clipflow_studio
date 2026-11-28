package com.clipflow.studio.model.dto;

/**
 * 触发 DAG 工作流执行请求 DTO。
 *
 * @param fromNodeId 可选起点节点 ID（为空表示从头运行全图，非空表示仅运行该节点及其下游子图）
 * @param forceRerun 是否忽略节点与单镜缓存强制全量重算
 */
public record WorkflowRunRequest(
        String fromNodeId,
        Boolean forceRerun
) {}
