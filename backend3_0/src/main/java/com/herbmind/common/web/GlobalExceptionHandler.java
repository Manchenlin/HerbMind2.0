package com.herbmind.common.web;

import com.herbmind.common.api.ApiResponse;
import com.herbmind.common.api.BizException;
import com.herbmind.common.api.ErrorCode;
import jakarta.validation.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.Map;

/**
 * 全局异常出口（唯一出口，docs/05 §17 第 6 条）：业务异常翻译成错误码，其余一律 5001。
 * <p>技术细节只进日志，响应里只给可展示的中文与 traceId（NFR-19、NFR-22）。
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(BizException.class)
    public ResponseEntity<ApiResponse<Map<String, Object>>> handleBiz(BizException e) {
        int code = e.getErrorCode().code();
        return ResponseEntity.status(httpStatusOf(code)).body(ApiResponse.fail(code, e.getMessage(), traceId()));
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, MissingServletRequestParameterException.class,
            MethodArgumentTypeMismatchException.class, HttpMessageNotReadableException.class,
            ConstraintViolationException.class})
    public ResponseEntity<ApiResponse<Map<String, Object>>> handleParam(Exception e) {
        log.info("参数不合法: {}", e.getMessage());
        return ResponseEntity.ok(ApiResponse.fail(ErrorCode.PARAM_INVALID.code(),
                ErrorCode.PARAM_INVALID.defaultMsg(), traceId()));
    }

    /** 路径不存在按 3001 返回、HTTP 200：业务拒绝与成功同状态，靠 code 区分（docs/05 §10.1）。 */
    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ApiResponse<Map<String, Object>>> handleNotFound(NoResourceFoundException e) {
        log.info("路径不存在: {}", e.getMessage());
        return ResponseEntity.ok(ApiResponse.fail(ErrorCode.NOT_FOUND.code(),
                ErrorCode.NOT_FOUND.defaultMsg(), traceId()));
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ApiResponse<Map<String, Object>>> handleTooLarge(MaxUploadSizeExceededException e) {
        log.info("上传文件超过大小上限: {}", e.getMessage());
        return ResponseEntity.ok(ApiResponse.fail(ErrorCode.PARAM_INVALID.code(), "底本文件超过大小上限", traceId()));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Map<String, Object>>> handleOther(Exception e) {
        log.error("未捕获异常", e);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(ApiResponse.fail(ErrorCode.INTERNAL_ERROR.code(), ErrorCode.INTERNAL_ERROR.defaultMsg(), traceId()));
    }

    private HttpStatus httpStatusOf(int code) {
        return switch (code) {
            case 2001 -> HttpStatus.UNAUTHORIZED;
            case 2002 -> HttpStatus.FORBIDDEN;
            case 5001, 5002 -> HttpStatus.INTERNAL_SERVER_ERROR;
            default -> HttpStatus.OK;
        };
    }

    private String traceId() {
        return MDC.get(TraceIdFilter.MDC_KEY);
    }
}
