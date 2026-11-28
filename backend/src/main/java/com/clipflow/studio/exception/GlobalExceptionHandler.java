package com.clipflow.studio.exception;

import com.clipflow.studio.common.BaseResponse;
import jakarta.validation.ConstraintViolationException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;

import java.util.stream.Collectors;

/**
 * 全局 REST 异常处理器：统一拦截业务异常、参数校验异常及未知系统异常，避免向前端泄露内部堆栈与 SQL。
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    /**
     * 处理显式抛出的业务异常（记录 WARN 级别日志）。
     */
    @ExceptionHandler(BusinessException.class)
    public BaseResponse<Void> handleBusiness(BusinessException ex) {
        log.warn("业务异常: code={}, message={}", ex.getCode(), ex.getMessage());
        return BaseResponse.fail(ex.getCode(), ex.getMessage());
    }

    /**
     * 处理 @RequestBody DTO 字段校验失败异常，汇总所有违规字段返回。
     */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public BaseResponse<Void> handleBodyValidation(MethodArgumentNotValidException ex) {
        String detail = ex.getBindingResult().getFieldErrors().stream()
                .map(fe -> fe.getField() + ": " + fe.getDefaultMessage())
                .collect(Collectors.joining("; "));
        log.warn("请求体参数校验失败: {}", detail);
        return BaseResponse.fail(ErrorCode.PARAMS_ERROR.getCode(), detail);
    }

    /**
     * 处理路径参数或查询参数的约束校验异常。
     */
    @ExceptionHandler(ConstraintViolationException.class)
    public BaseResponse<Void> handleParamValidation(ConstraintViolationException ex) {
        String detail = ex.getConstraintViolations().stream()
                .map(v -> v.getPropertyPath() + ": " + v.getMessage())
                .collect(Collectors.joining("; "));
        log.warn("路径/查询参数约束校验失败: {}", detail);
        return BaseResponse.fail(ErrorCode.PARAMS_ERROR.getCode(), detail);
    }

    /**
     * 处理 JSON 格式损坏或无法反序列化的请求体异常。
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public BaseResponse<Void> handleUnreadableBody(HttpMessageNotReadableException ex) {
        log.warn("请求体 JSON 解析失败: {}", ex.getMessage());
        return BaseResponse.fail(ErrorCode.PARAMS_ERROR);
    }

    /**
     * 兜底拦截未预期的运行时异常（忽略浏览器视频拖动关闭连接产生的 Broken pipe）。
     */
    @ExceptionHandler(AsyncRequestNotUsableException.class)
    public void handleAsyncClientDisconnected(AsyncRequestNotUsableException ex) {
        log.debug("客户端异步连接已关闭: {}", ex.getMessage());
    }

    @ExceptionHandler(Exception.class)
    public BaseResponse<Void> handleUnexpected(Exception ex) {
        if (ex.getMessage() != null && ex.getMessage().contains("Broken pipe")) {
            return null;
        }
        log.error("系统未预期异常", ex);
        return BaseResponse.fail(ErrorCode.SYSTEM_ERROR);
    }
}
