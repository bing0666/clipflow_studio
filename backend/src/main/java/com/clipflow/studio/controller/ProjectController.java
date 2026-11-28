package com.clipflow.studio.controller;

import com.clipflow.studio.common.BaseResponse;
import com.clipflow.studio.model.dto.CharacterUpdateRequest;
import com.clipflow.studio.model.dto.CopilotCommandRequest;
import com.clipflow.studio.model.dto.GraphSaveRequest;
import com.clipflow.studio.model.dto.ProjectAssetBindingRequest;
import com.clipflow.studio.model.dto.ProjectCreateRequest;
import com.clipflow.studio.model.dto.WorkflowRunRequest;
import com.clipflow.studio.model.vo.StudioVOs;
import com.clipflow.studio.service.ProjectService;
import com.clipflow.studio.service.WorkflowRunService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import lombok.RequiredArgsConstructor;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 项目与无限节点画布管理控制器：提供项目创建、画布保存、角色记忆卡编辑、工作流触发及 Copilot 对话接口。
 */
@Tag(name = "Projects", description = "短视频工作流项目与无限画布管理接口")
@Validated
@RestController
@RequestMapping("/api/projects")
@RequiredArgsConstructor
public class ProjectController {

    private final ProjectService projectService;
    private final WorkflowRunService workflowRunService;

    /**
     * 获取所有工作流项目摘要列表（按更新时间倒序排列）。
     */
    @Operation(summary = "查询项目摘要列表")
    @GetMapping
    public BaseResponse<List<StudioVOs.ProjectSummaryVO>> listProjects() {
        return BaseResponse.ok(projectService.listProjects());
    }

    /**
     * 创建新项目并自动初始化包含 7 个标准节点的默认工作流画布。
     */
    @Operation(summary = "新建漫剧/科普项目并初始化 7 节点画布")
    @PostMapping
    public BaseResponse<Long> createProject(@Valid @RequestBody ProjectCreateRequest request) {
        return BaseResponse.ok(projectService.createProject(request));
    }

    /**
     * 查询单个项目完整详情（包含合并运行态后的画布 JSON、角色记忆卡、分片列表与分镜资产列表）。
     */
    @Operation(summary = "获取项目完整详情")
    @GetMapping("/{id}")
    public BaseResponse<StudioVOs.ProjectDetailVO> getProjectDetail(@PathVariable @Positive Long id) {
        return BaseResponse.ok(projectService.getProjectDetail(id));
    }

    /**
     * 逻辑删除指定项目（用于清理不再需要的测试或草稿项目）。
     */
    @Operation(summary = "删除指定项目")
    @DeleteMapping("/{id}")
    public BaseResponse<Void> deleteProject(@PathVariable @Positive Long id) {
        projectService.deleteProject(id);
        return BaseResponse.ok();
    }

    /**
     * 保存前端 Vue Flow 画布节点位置、连线及全局文本/画风配置（使用乐观锁防并发覆盖）。
     */
    @Operation(summary = "保存画布拓扑与全局配置")
    @PutMapping("/{id}/graph")
    public BaseResponse<StudioVOs.ProjectDetailVO> saveGraph(
            @PathVariable @Positive Long id,
            @Valid @RequestBody GraphSaveRequest request
    ) {
        return BaseResponse.ok(projectService.saveGraph(id, request));
    }

    /**
     * 在项目中切换选用的默认旁白资产与参演角色资产列表。
     */
    @Operation(summary = "切换项目绑定的旁白与角色资产")
    @PutMapping("/{id}/assets")
    public BaseResponse<StudioVOs.ProjectDetailVO> updateProjectAssets(
            @PathVariable @Positive Long id,
            @RequestBody ProjectAssetBindingRequest request
    ) {
        return BaseResponse.ok(projectService.updateProjectAssets(id, request));
    }

    /**
     * 编辑 L2 角色记忆卡（外貌锁定词、别名、TTS 音色与语速），修改后自动使受影响下游分镜缓存失效。
     */
    @Operation(summary = "更新 L2 角色记忆设定卡")
    @PutMapping("/{id}/characters/{charId}")
    public BaseResponse<StudioVOs.CharacterVO> updateCharacter(
            @PathVariable @Positive Long id,
            @PathVariable @Positive Long charId,
            @Valid @RequestBody CharacterUpdateRequest request
    ) {
        return BaseResponse.ok(projectService.updateCharacter(id, charId, request));
    }

    /**
     * 触发全图执行或从指定节点向下游增量执行。
     */
    @Operation(summary = "触发全量或增量 DAG 工作流运行")
    @PostMapping("/{id}/runs")
    public BaseResponse<StudioVOs.WorkflowRunVO> startRun(
            @PathVariable @Positive Long id,
            @RequestBody(required = false) WorkflowRunRequest request
    ) {
        return BaseResponse.ok(workflowRunService.startRun(id, request));
    }

    /**
     * 向画布 Copilot 导演助手发送自然语言修改指令。
     */
    @Operation(summary = "执行画布 Copilot 自然语言指令")
    @PostMapping("/{id}/copilot")
    public BaseResponse<StudioVOs.CopilotResponseVO> copilotCommand(
            @PathVariable @Positive Long id,
            @Valid @RequestBody CopilotCommandRequest request
    ) {
        return BaseResponse.ok(workflowRunService.handleCopilotCommand(id, request));
    }
}
