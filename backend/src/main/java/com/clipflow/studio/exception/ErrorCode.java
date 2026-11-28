package com.clipflow.studio.exception;

import lombok.Getter;

/**
 * 全局统一业务与系统错误码定义。
 */
@Getter
public enum ErrorCode {
    /** 请求成功 */
    SUCCESS(0, "ok"),
    /** 请求参数校验失败 */
    PARAMS_ERROR(40000, "请求参数不合法"),
    /** 目标资源不存在 */
    NOT_FOUND_ERROR(40400, "请求的资源不存在"),
    /** 资源并发冲突（如画布乐观锁冲突、同项目重复运行冲突） */
    CONFLICT_ERROR(40900, "资源状态冲突"),
    /** 工作流拓扑校验或节点执行异常 */
    WORKFLOW_ERROR(42200, "工作流校验或执行异常"),
    /** 上游大模型 / 生图 / TTS 接口调用失败 */
    AI_PROVIDER_ERROR(50200, "AI 模型服务调用失败"),
    /** 系统内部未知异常 */
    SYSTEM_ERROR(50000, "系统内部异常");

    private final int code;
    private final String message;

    ErrorCode(int code, String message) {
        this.code = code;
        this.message = message;
    }
}
