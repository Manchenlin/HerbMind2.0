package com.herbmind.common.api;

/**
 * 业务异常：领域层与编排层只抛这一种，由 {@code GlobalExceptionHandler} 统一翻译为响应外壳。
 * <p>消息必须是可指导下一步的中文，不含表名、字段名、异常类名（docs/05 §10.1）。
 */
public class BizException extends RuntimeException {

    private final ErrorCode errorCode;

    public BizException(ErrorCode errorCode) {
        this(errorCode, errorCode.defaultMsg());
    }

    public BizException(ErrorCode errorCode, String msg) {
        super(msg);
        this.errorCode = errorCode;
    }

    public ErrorCode getErrorCode() {
        return errorCode;
    }
}
