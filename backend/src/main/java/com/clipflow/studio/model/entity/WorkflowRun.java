package com.clipflow.studio.model.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 工作流执行批次记录表实体（对应表 t_workflow_run）。
 */
@Data
@TableName("t_workflow_run")
public class WorkflowRun {

    /** 运行批次雪花 ID */
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    /** 所属项目 ID */
    private Long projectId;
    /** 增量触发起点节点 ID（为空表示全图运行） */
    private String triggerNodeId;
    /** 运行状态：PENDING / RUNNING / SUCCESS / FAILED / CANCELED */
    private String status;
    /** 本次运行各节点的 inputHash 与缓存命中快照 JSON */
    private String nodeCacheJson;
    /** 本次运行累计消耗的 LLM Token 数量 */
    private Integer tokenUsage;
    /** 运行失败或被取消的原因描述 */
    private String errorMessage;
    /** 开始执行时间 */
    private LocalDateTime startTime;
    /** 结束时间 */
    private LocalDateTime endTime;

    /** 逻辑删除标志 */
    @TableLogic
    private Integer deleted;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;
}
