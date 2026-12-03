package com.herbmind.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.herbmind.common.api.ApiResponse;
import com.herbmind.common.api.ErrorCode;
import com.herbmind.common.web.TraceIdFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.stereotype.Component;

import java.io.IOException;

/**
 * 安全链的错误出口：未登录 401（{@code 2001}）、无权 403（{@code 2002}），都套统一错误壳。
 * <p>这两类错误发生在过滤器链里，进不了 {@code @RestControllerAdvice}，所以必须在这里补，
 * 否则响应会变成 Spring Security 的默认 HTML／空体，违反 NFR-19、NFR-22。
 */
@Component
public class RestSecurityErrorHandler implements AuthenticationEntryPoint, AccessDeniedHandler {

    private final ObjectMapper json;

    public RestSecurityErrorHandler(ObjectMapper json) {
        this.json = json;
    }

    @Override
    public void commence(HttpServletRequest request, HttpServletResponse response,
                         AuthenticationException authException) throws IOException {
        write(response, HttpServletResponse.SC_UNAUTHORIZED, ErrorCode.UNAUTHORIZED);
    }

    @Override
    public void handle(HttpServletRequest request, HttpServletResponse response,
                       AccessDeniedException accessDeniedException) throws IOException {
        write(response, HttpServletResponse.SC_FORBIDDEN, ErrorCode.FORBIDDEN);
    }

    private void write(HttpServletResponse response, int status, ErrorCode code) throws IOException {
        if (response.isCommitted()) {
            return;
        }
        response.setStatus(status);
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write(json.writeValueAsString(
                ApiResponse.fail(code.code(), code.defaultMsg(), MDC.get(TraceIdFilter.MDC_KEY))));
    }
}
