package com.herbmind.explain;

import com.herbmind.auth.AuthPrincipal;
import com.herbmind.common.api.ApiResponse;
import com.herbmind.common.api.BizException;
import com.herbmind.common.api.ErrorCode;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 提问与缺口（docs/05 §10.3「提问与缺口（UC-12、UC-13）」的两个请求映射）。
 * <p>拒答与降级都是成功响应，用 {@code data.status} 区分（表 5-1）；只有参数、权限、
 * 依赖故障才走错误码。用户标识由 M-01 的 {@code /api/**} 规则统一保证。
 */
@RestController
@RequestMapping("/api/app")
public class ExplainController {

    private final ExplainService service;

    public ExplainController(ExplainService service) {
        this.service = service;
    }

    @PostMapping("/ask")
    public ApiResponse<Map<String, Object>> ask(
            @AuthenticationPrincipal AuthPrincipal principal,
            @RequestBody(required = false) ExplainService.AskRequest request) {
        requireLogin(principal);
        return ApiResponse.ok(service.ask(request, principal.userId()));
    }

    @PostMapping("/gaps")
    public ApiResponse<Map<String, Object>> reportGap(
            @AuthenticationPrincipal AuthPrincipal principal,
            @RequestBody(required = false) ExplainService.GapRequest request) {
        requireLogin(principal);
        return ApiResponse.ok(service.reportGap(request, principal.userId()));
    }

    private void requireLogin(AuthPrincipal principal) {
        if (principal == null) {
            throw new BizException(ErrorCode.UNAUTHORIZED, "请先登录");
        }
    }
}
