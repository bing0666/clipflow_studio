package com.clipflow.studio.exception;

import lombok.Getter;

/**
 * 自定义业务运行时异常，配合 {@link GlobalExceptionHandler} 统一转换为标准 JSON 响应。
 */
@Getter
public class BusinessException extends RuntimeException {

    /** 业务错误码 */
    private final int code;

    public BusinessException(ErrorCode errorCode) {
        super(errorCode.getMessage());
        this.code = errorCode.getCode();
    }

    public BusinessException(ErrorCode errorCode, String message) {
        super(message);
        this.code = errorCode.getCode();
    }
}
