package com.clipflow.studio.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.clipflow.studio.model.entity.WorkflowRun;
import org.apache.ibatis.annotations.Mapper;

/**
 * 工作流运行批次与节点缓存快照表（t_workflow_run）持久层 Mapper。
 */
@Mapper
public interface WorkflowRunMapper extends BaseMapper<WorkflowRun> {
}
