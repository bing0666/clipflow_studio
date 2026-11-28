package com.clipflow.studio.common;

import com.clipflow.studio.exception.ErrorCode;

/**
 * 全局统一 REST API 响应包装体。
 *
 * @param code    业务状态码（0 表示成功，非 0 表示各类业务或系统错误）
 * @param data    业务响应载荷
 * @param message 提示信息或错误描述
 * @param <T>     载荷泛型类型
 */
public record BaseResponse<T>(int code, T data, String message) {

    /**
     * 构造带返回数据的成功响应。
     */
    public static <T> BaseResponse<T> ok(T data) {
        return new BaseResponse<>(ErrorCode.SUCCESS.getCode(), data, ErrorCode.SUCCESS.getMessage());
    }

    /**
     * 构造无返回数据的成功响应。
     */
    public static BaseResponse<Void> ok() {
        return ok(null);
    }

    /**
     * 根据标准错误码枚举构造失败响应。
     */
    public static <T> BaseResponse<T> fail(ErrorCode errorCode) {
        return new BaseResponse<>(errorCode.getCode(), null, errorCode.getMessage());
    }

    /**
     * 根据自定义状态码与消息构造失败响应。
     */
    public static <T> BaseResponse<T> fail(int code, String message) {
        return new BaseResponse<>(code, null, message);
    }
}
