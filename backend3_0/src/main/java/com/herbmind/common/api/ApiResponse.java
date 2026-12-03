package com.herbmind.common.api;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 统一响应外壳（docs/05 §10.1）：任何响应都是 {@code {code, msg, data}}，业务拒绝同样返回 HTTP 200。
 *
 * @param code 0 为成功，其余见 {@link ErrorCode}
 * @param msg  可直接展示的中文提示
 * @param data 业务数据；错误时为 null，需要排查标识时放 {@code traceId}
 */
public record ApiResponse<T>(int code, String msg, T data) {

    public static <T> ApiResponse<T> ok(T data) {
        return new ApiResponse<>(0, "ok", data);
    }

    public static ApiResponse<Void> ok() {
        return new ApiResponse<>(0, "ok", null);
    }

    /** 错误响应：只带 traceId，不带异常类名、表名等内部细节（docs/05 §14.6）。 */
    public static ApiResponse<Map<String, Object>> fail(int code, String msg, String traceId) {
        Map<String, Object> data = new LinkedHashMap<>();
        if (traceId != null && !traceId.isBlank()) {
            data.put("traceId", traceId);
        }
        return new ApiResponse<>(code, msg, data);
    }
}
