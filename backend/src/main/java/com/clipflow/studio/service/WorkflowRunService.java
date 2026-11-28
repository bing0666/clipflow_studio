package com.clipflow.studio.service;

import com.clipflow.studio.model.dto.CopilotCommandRequest;
import com.clipflow.studio.model.dto.WorkflowRunRequest;
import com.clipflow.studio.model.vo.StudioVOs;

/**
 * 工作流执行调度与画布 Copilot 交互业务服务接口。
 */
public interface WorkflowRunService {

    /** 启动一次全量或增量工作流运行 */
    StudioVOs.WorkflowRunVO startRun(Long projectId, WorkflowRunRequest request);

    /** 查询指定运行批次状态 */
    StudioVOs.WorkflowRunVO getRun(Long runId);

    /** 取消正在执行的运行批次 */
    StudioVOs.WorkflowRunVO cancelRun(Long runId);

    /** 处理右侧 Copilot 自然语言修改指令并按需触发局部增量重跑 */
    StudioVOs.CopilotResponseVO handleCopilotCommand(Long projectId, CopilotCommandRequest request);
}
