package com.clipflow.studio.model.enums;

/**
 * 工作流运行批次状态枚举。
 */
public enum RunStatus {
    /** 已创建排队中 */
    PENDING,
    /** 正在异步拓扑执行中 */
    RUNNING,
    /** 全流程执行成功 */
    SUCCESS,
    /** 执行异常中断 */
    FAILED,
    /** 被用户主动停止取消 */
    CANCELED
}
