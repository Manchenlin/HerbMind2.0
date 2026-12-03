package com.herbmind.governance;

import com.herbmind.auth.AuthPrincipal;
import com.herbmind.common.api.ApiResponse;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 治理队列（docs/05 §10.3「治理（UC-14）」的四个端点）。
 * <p>缺口与冲突分开展示；角色由 {@code /api/admin/**} 前缀规则统一拦截（FR-801、FR-805）。
 * <p>冲突响应只并列 {@code values} 与 {@code sources}，没有"胜出值"字段（BR-07、FR-607）。
 */
@RestController
@RequestMapping("/api/admin")
public class GovernanceController {

    private final GovernanceService service;

    public GovernanceController(GovernanceService service) {
        this.service = service;
    }

    @GetMapping("/gaps")
    public ApiResponse<List<Map<String, Object>>> gaps(@RequestParam(required = false) String status,
                                                       @RequestParam(required = false) String overdue) {
        return ApiResponse.ok(service.gaps(status, overdue));
    }

    @GetMapping("/conflicts")
    public ApiResponse<List<Map<String, Object>>> conflicts(@RequestParam(required = false) String status,
                                                            @RequestParam(required = false) String overdue) {
        return ApiResponse.ok(service.conflicts(status, overdue));
    }

    @PatchMapping("/gaps/{id}")
    public ApiResponse<Map<String, Object>> handleGap(
            @PathVariable String id,
            @RequestBody(required = false) GovernanceService.HandleRequest request,
            @AuthenticationPrincipal AuthPrincipal principal) {
        return ApiResponse.ok(service.handleGap(id, request, principal));
    }

    @PatchMapping("/conflicts/{id}")
    public ApiResponse<Map<String, Object>> handleConflict(
            @PathVariable String id,
            @RequestBody(required = false) GovernanceService.HandleRequest request,
            @AuthenticationPrincipal AuthPrincipal principal) {
        return ApiResponse.ok(service.handleConflict(id, request, principal));
    }
}
