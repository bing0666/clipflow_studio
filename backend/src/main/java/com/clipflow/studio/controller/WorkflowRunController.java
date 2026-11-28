package com.clipflow.studio.controller;

import com.clipflow.studio.common.BaseResponse;
import com.clipflow.studio.model.vo.StudioVOs;
import com.clipflow.studio.service.WorkflowRunService;
import com.clipflow.studio.workflow.WorkflowSseHub;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Positive;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * 工作流执行状态、运行取消与 SSE 实时推流控制器。
 */
@Tag(name = "Workflow Runs", description = "工作流运行状态查询、中途取消与 SSE 实时推流接口")
@Validated
@RestController
@RequestMapping("/api/runs")
@RequiredArgsConstructor
public class WorkflowRunController {

    private final WorkflowRunService workflowRunService;
    private final WorkflowSseHub sseHub;

    /**
     * 查询指定运行批次的实时状态与统计信息。
     */
    @Operation(summary = "查询工作流运行批次状态")
    @GetMapping("/{runId}")
    public BaseResponse<StudioVOs.WorkflowRunVO> getRun(@PathVariable @Positive Long runId) {
        return BaseResponse.ok(workflowRunService.getRun(runId));
    }

    /**
     * 中途取消正在运行的工作流批次，中断对应后台虚拟线程并释放项目互斥锁。
     */
    @Operation(summary = "停止并取消正在运行的工作流批次")
    @PostMapping("/{runId}/cancel")
    public BaseResponse<StudioVOs.WorkflowRunVO> cancelRun(@PathVariable @Positive Long runId) {
        return BaseResponse.ok(workflowRunService.cancelRun(runId));
    }

    /**
     * 订阅指定运行批次的 SSE 实时事件流（推送节点进度、单镜出图就绪与成片完成通知）。
     */
    @Operation(summary = "建立 SSE 实时事件流订阅")
    @GetMapping(value = "/{runId}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter streamEvents(@PathVariable @Positive Long runId) {
        return sseHub.subscribe(runId);
    }
}
