package com.clipflow.studio.workflow;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 工作流 SSE（Server-Sent Events）实时推流中心：
 * 1. 按 runId 管理前端订阅连接；
 * 2. 内置历史事件重放缓冲（解决前端拿到 runId 后建立 EventSource 期间错过早期节点事件的问题）；
 * 3. 限制最多保留最近 200 个已完成批次历史，防止长时运行产生内存泄漏。
 */
@Slf4j
@Component
public class WorkflowSseHub {

    /** 内存中最多保留的已完成运行批次数量上限 */
    private static final int MAX_RETAINED_RUNS = 200;

    /** 单条 SSE 事件结构体 */
    public record SseEventPayload(String eventName, Map<String, Object> data) {}

    private final Map<Long, List<SseEmitter>> emitters = new ConcurrentHashMap<>();
    private final Map<Long, List<SseEventPayload>> history = new ConcurrentHashMap<>();
    private final Map<Long, Boolean> completedRuns = new ConcurrentHashMap<>();
    private final Deque<Long> completedOrder = new ArrayDeque<>();

    /**
     * 前端订阅指定运行批次的 SSE 流，连接建立后自动补发已产生的历史事件。
     */
    public SseEmitter subscribe(Long runId) {
        // 设为 10 分钟长连接超时，确保本机多镜并发 AI 生图与高清视频渲染全程不断连
        SseEmitter emitter = new SseEmitter(600_000L);
        emitters.computeIfAbsent(runId, k -> new CopyOnWriteArrayList<>()).add(emitter);

        emitter.onCompletion(() -> removeEmitter(runId, emitter));
        emitter.onTimeout(() -> removeEmitter(runId, emitter));
        emitter.onError(ex -> removeEmitter(runId, emitter));

        // 补发客户端建连前已经产生的历史事件
        List<SseEventPayload> past = history.getOrDefault(runId, List.of());
        for (SseEventPayload payload : new ArrayList<>(past)) {
            if (!sendSafe(emitter, payload)) {
                removeEmitter(runId, emitter);
                return emitter;
            }
        }
        if (Boolean.TRUE.equals(completedRuns.get(runId))) {
            emitter.complete();
        }
        return emitter;
    }

    /**
     * 向指定 runId 的所有活跃客户端广播一条 SSE 事件并记入重放历史。
     */
    public void publish(Long runId, String eventName, Map<String, Object> data) {
        SseEventPayload payload = new SseEventPayload(eventName, data);
        history.computeIfAbsent(runId, k -> new CopyOnWriteArrayList<>()).add(payload);

        List<SseEmitter> subs = emitters.getOrDefault(runId, List.of());
        for (SseEmitter emitter : subs) {
            if (!sendSafe(emitter, payload)) {
                removeEmitter(runId, emitter);
            }
        }
    }

    /**
     * 标记运行批次结束，正常关闭所有订阅连接并触发过期历史淘汰。
     */
    public void complete(Long runId) {
        completedRuns.put(runId, Boolean.TRUE);
        List<SseEmitter> subs = emitters.remove(runId);
        if (subs != null) {
            for (SseEmitter emitter : subs) {
                try {
                    emitter.complete();
                } catch (Exception ignored) {
                }
            }
        }
        evictOldRuns(runId);
    }

    private synchronized void evictOldRuns(Long completedRunId) {
        completedOrder.addLast(completedRunId);
        while (completedOrder.size() > MAX_RETAINED_RUNS) {
            Long oldest = completedOrder.pollFirst();
            if (oldest != null) {
                history.remove(oldest);
                completedRuns.remove(oldest);
                emitters.remove(oldest);
            }
        }
    }

    private boolean sendSafe(SseEmitter emitter, SseEventPayload payload) {
        try {
            emitter.send(SseEmitter.event().name(payload.eventName()).data(payload.data()));
            return true;
        } catch (IOException | IllegalStateException e) {
            log.debug("SSE 客户端连接已断开: {}", e.getMessage());
            return false;
        }
    }

    private void removeEmitter(Long runId, SseEmitter emitter) {
        List<SseEmitter> subs = emitters.get(runId);
        if (subs != null) {
            subs.remove(emitter);
        }
    }
}
