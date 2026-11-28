package com.clipflow.studio.workflow;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.clipflow.studio.exception.BusinessException;
import com.clipflow.studio.exception.ErrorCode;
import com.clipflow.studio.mapper.ProjectMapper;
import com.clipflow.studio.mapper.WorkflowRunMapper;
import com.clipflow.studio.model.dto.WorkflowGraphSchema;
import com.clipflow.studio.model.dto.WorkflowGraphSchema.GraphEdge;
import com.clipflow.studio.model.dto.WorkflowGraphSchema.GraphNode;
import com.clipflow.studio.model.dto.WorkflowGraphSchema.NodeData;
import com.clipflow.studio.model.entity.Project;
import com.clipflow.studio.model.entity.WorkflowRun;
import com.clipflow.studio.model.enums.NodeType;
import com.clipflow.studio.model.enums.RunStatus;
import com.clipflow.studio.workflow.NodeExecutionContext.NodeExecutionOutcome;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

/**
 * 确定性 DAG 工作流编排执行引擎：
 * 1. 策略路由：自动装配全部 NodeExecutor 实现类，按拓扑序调度执行；
 * 2. 防并发重入与取消控制：维护同项目运行互斥锁，支持随时中断后台虚拟线程；
 * 3. 数据感知缓存：inputHash 同时融合节点配置、上游指纹与底层业务表数据指纹；
 * 4. 读写分离防冲突：运行态独立写入 t_project.node_states_json，绝不触碰静态画布乐观锁 version。
 */
@Slf4j
@Service
public class DagExecutionEngine {

    /** 单个节点的持久化运行状态快照 */
    public record NodeRuntimeState(
            String status,
            String inputHash,
            Map<String, Object> outputRef,
            String summary
    ) {}

    private final ProjectMapper projectMapper;
    private final WorkflowRunMapper workflowRunMapper;
    private final WorkflowSseHub sseHub;
    private final ObjectMapper objectMapper;
    private final Map<NodeType, NodeExecutor> executors;

    /** 项目级运行互斥锁：projectId -> 当前正在执行的 runId */
    private final Map<Long, Long> activeProjectRuns = new ConcurrentHashMap<>();
    /** 活跃虚拟线程注册表：runId -> Thread（供取消接口中断阻塞任务） */
    private final Map<Long, Thread> runningThreads = new ConcurrentHashMap<>();
    /** 已收到取消指令的 runId 集合 */
    private final Set<Long> cancelledRuns = ConcurrentHashMap.newKeySet();

    public DagExecutionEngine(
            ProjectMapper projectMapper,
            WorkflowRunMapper workflowRunMapper,
            WorkflowSseHub sseHub,
            ObjectMapper objectMapper,
            List<NodeExecutor> executorBeans
    ) {
        this.projectMapper = projectMapper;
        this.workflowRunMapper = workflowRunMapper;
        this.sseHub = sseHub;
        this.objectMapper = objectMapper;
        Map<NodeType, NodeExecutor> map = new EnumMap<>(NodeType.class);
        for (NodeExecutor exec : executorBeans) {
            map.put(exec.supportedType(), exec);
        }
        this.executors = Map.copyOf(map);
    }

    /**
     * 尝试获取项目级运行互斥锁；若该项目已有未结束任务则立即抛出 409 CONFLICT。
     */
    public void tryAcquireProjectLock(Long projectId, Long runId) {
        Long existing = activeProjectRuns.putIfAbsent(projectId, runId);
        if (existing != null) {
            throw new BusinessException(ErrorCode.CONFLICT_ERROR,
                    "当前项目已有正在运行的工作流任务 (runId=" + existing + ")，请等待完成或先点击停止运行");
        }
    }

    /**
     * 释放项目级运行互斥锁。
     */
    public void releaseProjectLock(Long projectId, Long runId) {
        activeProjectRuns.remove(projectId, runId);
    }

    /**
     * 启动独立命名的 JDK 21 虚拟线程异步执行 DAG 工作流。
     */
    public void executeAsync(Long runId, Long projectId, String fromNodeId, boolean forceRerun) {
        Thread vt = Thread.ofVirtual().name("dag-run-" + runId)
                .start(() -> runInternal(runId, projectId, fromNodeId, forceRerun));
        runningThreads.put(runId, vt);
    }

    /**
     * 标记取消并向对应后台虚拟线程发送中断信号。
     */
    public boolean cancelRun(Long runId) {
        cancelledRuns.add(runId);
        Thread vt = runningThreads.get(runId);
        if (vt != null) {
            vt.interrupt();
            return true;
        }
        return false;
    }

    /**
     * 解析存储在 t_project.node_states_json 中的各节点运行状态映射。
     */
    public Map<String, NodeRuntimeState> parseNodeStates(String nodeStatesJson) {
        if (!StringUtils.hasText(nodeStatesJson)) {
            return new LinkedHashMap<>();
        }
        try {
            return objectMapper.readValue(nodeStatesJson, new TypeReference<>() {});
        } catch (Exception e) {
            return new LinkedHashMap<>();
        }
    }

    /**
     * 将解耦存储的节点最新运行状态无损合并进静态画布 JSON 中，供前端统一读取渲染。
     */
    public String mergeRuntimeStatesIntoGraphJson(String graphJson, String nodeStatesJson) {
        if (!StringUtils.hasText(graphJson) || !StringUtils.hasText(nodeStatesJson)) {
            return graphJson;
        }
        try {
            Map<String, NodeRuntimeState> stateMap = parseNodeStates(nodeStatesJson);
            if (stateMap.isEmpty()) {
                return graphJson;
            }
            WorkflowGraphSchema graph = objectMapper.readValue(graphJson, WorkflowGraphSchema.class);
            List<GraphNode> mergedNodes = new ArrayList<>(graph.nodes().size());
            for (GraphNode n : graph.nodes()) {
                NodeRuntimeState st = stateMap.get(n.id());
                if (st != null && n.data() != null) {
                    NodeData mergedData = new NodeData(
                            n.data().label(),
                            n.data().config(),
                            st.status() != null ? st.status() : n.data().status(),
                            st.inputHash() != null ? st.inputHash() : n.data().inputHash(),
                            st.outputRef() != null ? st.outputRef() : n.data().outputRef(),
                            st.summary() != null ? st.summary() : n.data().summary()
                    );
                    mergedNodes.add(new GraphNode(n.id(), n.type(), n.position(), mergedData));
                } else {
                    mergedNodes.add(n);
                }
            }
            return objectMapper.writeValueAsString(
                    new WorkflowGraphSchema(graph.schemaVersion(), graph.viewport(), mergedNodes, graph.edges())
            );
        } catch (Exception e) {
            return graphJson;
        }
    }

    /**
     * 核心拓扑执行主循环。
     */
    private void runInternal(Long runId, Long projectId, String fromNodeId, boolean forceRerun) {
        WorkflowRun run = workflowRunMapper.selectById(runId);
        Project project = projectMapper.selectById(projectId);
        if (run == null || project == null) {
            releaseProjectLock(projectId, runId);
            runningThreads.remove(runId);
            return;
        }

        AtomicInteger totalTokens = new AtomicInteger(0);
        Map<String, NodeRuntimeState> runtimeStates = parseNodeStates(project.getNodeStatesJson());
        String currentNodeId = null;

        try {
            run.setStatus(RunStatus.RUNNING.name());
            run.setStartTime(LocalDateTime.now());
            workflowRunMapper.updateById(run);

            String hydratedGraphJson = mergeRuntimeStatesIntoGraphJson(project.getGraphJson(), project.getNodeStatesJson());
            WorkflowGraphSchema graph = objectMapper.readValue(hydratedGraphJson, WorkflowGraphSchema.class);
            // 校验端口连线合法性并执行 Kahn 拓扑排序
            validatePortConnections(graph);
            List<GraphNode> topoOrder = topologicalSort(graph);
            Set<String> targetNodeIds = computeTargetSubgraph(graph, fromNodeId);

            Map<String, String> computedHashes = new HashMap<>();
            Map<String, Object> runCacheSnapshot = new LinkedHashMap<>();
            String finalVideoUrl = project.getFinalVideoUrl();

            for (GraphNode node : topoOrder) {
                if (cancelledRuns.contains(runId) || Thread.currentThread().isInterrupted()) {
                    throw new BusinessException(ErrorCode.WORKFLOW_ERROR, "工作流已被用户主动取消");
                }
                currentNodeId = node.id();
                Project latestProject = projectMapper.selectById(projectId);
                if (latestProject != null) {
                    project = latestProject;
                }

                NodeExecutor executor = resolveExecutor(node.type());
                String upstreamFingerprint = buildUpstreamFingerprint(currentNodeId, graph.edges(), computedHashes);
                String preDataFingerprint = executor.computeDataFingerprint(project, node);
                String nodeInputHash = computeInputHash(node, upstreamFingerprint, preDataFingerprint);

                NodeRuntimeState priorState = runtimeStates.get(currentNodeId);
                String prevHash = priorState != null ? priorState.inputHash()
                        : (node.data() != null ? node.data().inputHash() : "");
                String prevStatus = priorState != null ? priorState.status()
                        : (node.data() != null ? node.data().status() : "IDLE");

                boolean isExplicitTriggerRoot = StringUtils.hasText(fromNodeId) && fromNodeId.equals(currentNodeId);
                boolean shouldRun = targetNodeIds.contains(currentNodeId);
                boolean cacheHit = !forceRerun
                        && !isExplicitTriggerRoot
                        && "DONE".equals(prevStatus)
                        && nodeInputHash.equals(prevHash)
                        && executor.hasMaterializedOutput(project);

                // 若不在目标重跑子图内，或节点级缓存命中且产物完好，则直接复用跳过执行
                if (!shouldRun || cacheHit) {
                    computedHashes.put(currentNodeId, nodeInputHash);
                    String cachedSummary = priorState != null && StringUtils.hasText(priorState.summary())
                            ? priorState.summary()
                            : (node.data() != null && StringUtils.hasText(node.data().summary()) ? node.data().summary() : "已复用缓存");
                    sseHub.publish(runId, "node_status", Map.of(
                            "runId", String.valueOf(runId),
                            "nodeId", currentNodeId,
                            "type", node.type(),
                            "status", "DONE",
                            "cached", true,
                            "summary", cachedSummary
                    ));
                    runCacheSnapshot.put(currentNodeId, Map.of("hash", nodeInputHash, "cached", true));
                    continue;
                }

                sseHub.publish(runId, "node_status", Map.of(
                        "runId", String.valueOf(runId),
                        "nodeId", currentNodeId,
                        "type", node.type(),
                        "status", "RUNNING",
                        "cached", false,
                        "summary", "执行中..."
                ));

                NodeExecutionContext ctx = new NodeExecutionContext(
                        runId, project, node, totalTokens, forceRerun, () -> cancelledRuns.contains(runId)
                );
                NodeExecutionOutcome outcome = executor.execute(ctx);
                if (StringUtils.hasText(outcome.finalVideoUrl())) {
                    finalVideoUrl = outcome.finalVideoUrl();
                }

                // 节点执行落库后重新计算数据指纹并持久化，确保下一次运行前比对一致
                Project postProject = projectMapper.selectById(projectId);
                if (postProject != null) {
                    project = postProject;
                }
                if (StringUtils.hasText(finalVideoUrl)) {
                    project.setFinalVideoUrl(finalVideoUrl);
                }
                String postDataFingerprint = executor.computeDataFingerprint(project, node);
                String persistedHash = computeInputHash(node, upstreamFingerprint, postDataFingerprint);
                computedHashes.put(currentNodeId, persistedHash);

                runtimeStates.put(currentNodeId, new NodeRuntimeState(
                        "DONE", persistedHash, outcome.outputRef(), outcome.summary()
                ));
                persistDecoupledNodeStates(projectId, runtimeStates, finalVideoUrl);

                runCacheSnapshot.put(currentNodeId, Map.of("hash", persistedHash, "cached", false, "summary", outcome.summary()));
                sseHub.publish(runId, "node_status", Map.of(
                        "runId", String.valueOf(runId),
                        "nodeId", currentNodeId,
                        "type", node.type(),
                        "status", "DONE",
                        "cached", false,
                        "summary", outcome.summary(),
                        "outputRef", outcome.outputRef() == null ? Map.of() : outcome.outputRef()
                ));
            }

            run.setStatus(RunStatus.SUCCESS.name());
            run.setTokenUsage(totalTokens.get());
            run.setNodeCacheJson(objectMapper.writeValueAsString(runCacheSnapshot));
            run.setEndTime(LocalDateTime.now());
            workflowRunMapper.updateById(run);

            sseHub.publish(runId, "workflow_done", Map.of(
                    "runId", String.valueOf(runId),
                    "status", "SUCCESS",
                    "tokenUsage", totalTokens.get(),
                    "videoUrl", finalVideoUrl == null ? "" : finalVideoUrl
            ));
        } catch (Exception e) {
            boolean wasCancelled = cancelledRuns.contains(runId)
                    || (e.getMessage() != null && (e.getMessage().contains("取消") || e.getMessage().contains("cancelled")));
            if (currentNodeId != null) {
                runtimeStates.put(currentNodeId, new NodeRuntimeState(
                        wasCancelled ? "IDLE" : "FAILED", "", Map.of(),
                        wasCancelled ? "已取消运行" : ("失败: " + e.getMessage())
                ));
                persistDecoupledNodeStates(projectId, runtimeStates, null);
                sseHub.publish(runId, "node_status", Map.of(
                        "runId", String.valueOf(runId),
                        "nodeId", currentNodeId,
                        "status", wasCancelled ? "IDLE" : "FAILED",
                        "cached", false,
                        "summary", wasCancelled ? "已取消运行" : ("执行失败: " + e.getMessage())
                ));
            }

            if (wasCancelled) {
                log.info("工作流运行批次 {} 已被用户主动取消", runId);
                run.setStatus(RunStatus.CANCELED.name());
            } else {
                log.error("工作流运行批次 {} 执行失败: {}", runId, e.getMessage(), e);
                run.setStatus(RunStatus.FAILED.name());
            }
            run.setTokenUsage(totalTokens.get());
            run.setErrorMessage(e.getMessage());
            run.setEndTime(LocalDateTime.now());
            workflowRunMapper.updateById(run);

            sseHub.publish(runId, "workflow_error", Map.of(
                    "runId", String.valueOf(runId),
                    "status", run.getStatus(),
                    "message", e.getMessage() == null ? "工作流执行失败" : e.getMessage()
            ));
        } finally {
            cancelledRuns.remove(runId);
            runningThreads.remove(runId);
            releaseProjectLock(projectId, runId);
            sseHub.complete(runId);
        }
    }

    private NodeExecutor resolveExecutor(String rawType) {
        try {
            NodeType type = NodeType.valueOf(rawType);
            NodeExecutor executor = executors.get(type);
            if (executor != null) {
                return executor;
            }
        } catch (Exception ignored) {
        }
        throw new BusinessException(ErrorCode.WORKFLOW_ERROR, "不支持的节点类型: " + rawType);
    }

    /**
     * 校验首尾节点的连线方向合法性（禁止将成片输出节点作为上游，或将原始输入节点作为下游）。
     */
    private void validatePortConnections(WorkflowGraphSchema graph) {
        Map<String, String> nodeTypes = graph.nodes().stream()
                .collect(Collectors.toMap(GraphNode::id, GraphNode::type, (a, b) -> a));
        for (GraphEdge edge : graph.edges()) {
            String srcType = nodeTypes.get(edge.source());
            String tgtType = nodeTypes.get(edge.target());
            if ("COMPOSE".equals(srcType) || "COVER_GEN".equals(srcType) || "TEXT_INPUT".equals(tgtType)) {
                throw new BusinessException(ErrorCode.WORKFLOW_ERROR,
                        "非法节点连线: " + srcType + " -> " + tgtType);
            }
        }
    }

    /**
     * 基于入度表的 Kahn 拓扑排序算法，若存在环路则直接拒绝执行。
     */
    private List<GraphNode> topologicalSort(WorkflowGraphSchema graph) {
        Map<String, GraphNode> nodeMap = new LinkedHashMap<>();
        Map<String, Integer> inDegree = new HashMap<>();
        Map<String, List<String>> adj = new HashMap<>();

        for (GraphNode node : graph.nodes()) {
            nodeMap.put(node.id(), node);
            inDegree.put(node.id(), 0);
            adj.put(node.id(), new ArrayList<>());
        }
        for (GraphEdge edge : graph.edges()) {
            if (nodeMap.containsKey(edge.source()) && nodeMap.containsKey(edge.target())) {
                adj.get(edge.source()).add(edge.target());
                inDegree.merge(edge.target(), 1, Integer::sum);
            }
        }

        Queue<String> queue = new ArrayDeque<>();
        for (var entry : inDegree.entrySet()) {
            if (entry.getValue() == 0) {
                queue.offer(entry.getKey());
            }
        }

        List<GraphNode> ordered = new ArrayList<>();
        while (!queue.isEmpty()) {
            String cur = queue.poll();
            ordered.add(nodeMap.get(cur));
            for (String next : adj.getOrDefault(cur, List.of())) {
                int deg = inDegree.merge(next, -1, Integer::sum);
                if (deg == 0) {
                    queue.offer(next);
                }
            }
        }

        if (ordered.size() != nodeMap.size()) {
            throw new BusinessException(ErrorCode.WORKFLOW_ERROR, "工作流画布存在循环连线，请检查连线方向");
        }
        return ordered;
    }

    /**
     * BFS 计算从指定起点节点（fromNodeId）可达的全部下游节点集合。
     */
    private Set<String> computeTargetSubgraph(WorkflowGraphSchema graph, String fromNodeId) {
        if (!StringUtils.hasText(fromNodeId)) {
            return graph.nodes().stream().map(GraphNode::id).collect(Collectors.toSet());
        }
        Map<String, List<String>> adj = new HashMap<>();
        for (GraphEdge edge : graph.edges()) {
            adj.computeIfAbsent(edge.source(), k -> new ArrayList<>()).add(edge.target());
        }
        Set<String> visited = new HashSet<>();
        Queue<String> queue = new ArrayDeque<>();
        queue.offer(fromNodeId);
        visited.add(fromNodeId);
        while (!queue.isEmpty()) {
            String cur = queue.poll();
            for (String next : adj.getOrDefault(cur, List.of())) {
                if (visited.add(next)) {
                    queue.offer(next);
                }
            }
        }
        return visited;
    }

    private String buildUpstreamFingerprint(String nodeId, List<GraphEdge> edges, Map<String, String> hashes) {
        return edges.stream()
                .filter(e -> nodeId.equals(e.target()))
                .map(e -> hashes.getOrDefault(e.source(), ""))
                .sorted()
                .collect(Collectors.joining("|"));
    }

    private String computeInputHash(GraphNode node, String upstreamFingerprint, String dataFingerprint) {
        String configStr = (node.data() != null && node.data().config() != null)
                ? node.data().config().toString()
                : "";
        return FingerprintUtils.sha256Short(
                node.type() + "|" + configStr + "|" + upstreamFingerprint + "|" + dataFingerprint
        );
    }

    /**
     * 通过 LambdaUpdateWrapper 仅局部更新 node_states_json 与成片 URL，不触碰 version 乐观锁字段。
     */
    private void persistDecoupledNodeStates(
            Long projectId,
            Map<String, NodeRuntimeState> runtimeStates,
            String finalVideoUrl
    ) {
        try {
            String json = objectMapper.writeValueAsString(runtimeStates);
            var updateWrapper = Wrappers.<Project>lambdaUpdate()
                    .eq(Project::getId, projectId)
                    .set(Project::getNodeStatesJson, json);
            if (StringUtils.hasText(finalVideoUrl)) {
                updateWrapper.set(Project::getFinalVideoUrl, finalVideoUrl);
            }
            projectMapper.update(null, updateWrapper);
        } catch (Exception e) {
            log.warn("持久化节点运行态快照失败 projectId={}: {}", projectId, e.getMessage());
        }
    }
}
