package com.clipflow.studio.service.impl;

import com.clipflow.studio.agent.CopilotAgentService;
import com.clipflow.studio.exception.BusinessException;
import com.clipflow.studio.exception.ErrorCode;
import com.clipflow.studio.mapper.ProjectMapper;
import com.clipflow.studio.mapper.WorkflowRunMapper;
import com.clipflow.studio.model.dto.CopilotCommandRequest;
import com.clipflow.studio.model.dto.WorkflowRunRequest;
import com.clipflow.studio.model.entity.Project;
import com.clipflow.studio.model.entity.WorkflowRun;
import com.clipflow.studio.model.enums.RunStatus;
import com.clipflow.studio.model.vo.StudioVOs;
import com.clipflow.studio.service.WorkflowRunService;
import com.clipflow.studio.workflow.DagExecutionEngine;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;

/**
 * 工作流执行调度与 Copilot 指令服务实现类。
 */
@Service
@RequiredArgsConstructor
public class WorkflowRunServiceImpl implements WorkflowRunService {

    private final ProjectMapper projectMapper;
    private final WorkflowRunMapper workflowRunMapper;
    private final DagExecutionEngine dagExecutionEngine;
    private final CopilotAgentService copilotAgentService;

    @Override
    public StudioVOs.WorkflowRunVO startRun(Long projectId, WorkflowRunRequest request) {
        Project project = projectMapper.selectById(projectId);
        if (project == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND_ERROR, "项目不存在");
        }
        String fromNodeId = request != null ? request.fromNodeId() : null;
        boolean forceRerun = request != null && Boolean.TRUE.equals(request.forceRerun());

        WorkflowRun run = new WorkflowRun();
        run.setProjectId(projectId);
        run.setTriggerNodeId(fromNodeId);
        run.setStatus(RunStatus.PENDING.name());
        run.setTokenUsage(0);
        workflowRunMapper.insert(run);

        // 先获取项目级运行互斥锁，防止用户快速连点导致同一项目双线程并发删改分片/分镜表
        try {
            dagExecutionEngine.tryAcquireProjectLock(projectId, run.getId());
        } catch (RuntimeException ex) {
            run.setStatus(RunStatus.FAILED.name());
            run.setErrorMessage(ex.getMessage());
            run.setEndTime(LocalDateTime.now());
            workflowRunMapper.updateById(run);
            throw ex;
        }

        // 启动 JDK 21 虚拟线程异步推进拓扑图
        dagExecutionEngine.executeAsync(run.getId(), projectId, fromNodeId, forceRerun);
        return StudioVOs.WorkflowRunVO.from(run);
    }

    @Override
    public StudioVOs.WorkflowRunVO getRun(Long runId) {
        WorkflowRun run = workflowRunMapper.selectById(runId);
        if (run == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND_ERROR, "运行批次记录不存在");
        }
        return StudioVOs.WorkflowRunVO.from(run);
    }

    @Override
    public StudioVOs.WorkflowRunVO cancelRun(Long runId) {
        WorkflowRun run = workflowRunMapper.selectById(runId);
        if (run == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND_ERROR, "运行批次记录不存在");
        }
        if (RunStatus.PENDING.name().equals(run.getStatus()) || RunStatus.RUNNING.name().equals(run.getStatus())) {
            boolean interrupted = dagExecutionEngine.cancelRun(runId);
            if (!interrupted) {
                run.setStatus(RunStatus.CANCELED.name());
                run.setErrorMessage("用户主动取消运行");
                run.setEndTime(LocalDateTime.now());
                workflowRunMapper.updateById(run);
                dagExecutionEngine.releaseProjectLock(run.getProjectId(), runId);
            }
        }
        WorkflowRun refreshed = workflowRunMapper.selectById(runId);
        return StudioVOs.WorkflowRunVO.from(refreshed != null ? refreshed : run);
    }

    @Override
    public StudioVOs.CopilotResponseVO handleCopilotCommand(Long projectId, CopilotCommandRequest request) {
        var result = copilotAgentService.executeCommand(projectId, request);
        Long triggeredRunId = null;
        boolean autoRerun = request.autoRerun() == null || Boolean.TRUE.equals(request.autoRerun());
        if (autoRerun && StringUtils.hasText(result.suggestedRerunNodeId())) {
            // forceRerun 传 false，使 MEDIA_BATCH 内置的单镜 Hash 缓存仅重绘/重配刚刚修改的分镜
            StudioVOs.WorkflowRunVO runVO = startRun(projectId, new WorkflowRunRequest(result.suggestedRerunNodeId(), false));
            triggeredRunId = runVO.id();
        }
        return new StudioVOs.CopilotResponseVO(result.reply(), result.actions(), triggeredRunId);
    }
}
