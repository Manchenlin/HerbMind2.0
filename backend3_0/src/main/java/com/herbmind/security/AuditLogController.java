package com.herbmind.security;

import com.herbmind.common.api.ApiResponse;
import com.herbmind.common.api.PageResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 审计查询端点（docs/05 §10.3「鉴权与会话」、§14.4）。
 * <p>路径在 {@code /api/admin/**} 下，角色由 M-01 的前缀规则统一拦截，本类不重复判权（FR-801）。
 * <p>只读：不提供审计的修改、删除与导出加工能力（DI-18）。
 */
@RestController
@RequestMapping("/api/admin/audit-logs")
public class AuditLogController {

    private final AuditLogService service;

    public AuditLogController(AuditLogService service) {
        this.service = service;
    }

    @GetMapping
    public ApiResponse<PageResult<Map<String, Object>>> list(
            @RequestParam(required = false) String actorId,
            @RequestParam(required = false) String action,
            @RequestParam(required = false) String targetType,
            @RequestParam(required = false) String targetId,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.ok(service.query(actorId, action, targetType, targetId,
                from, to, page, size));
    }
}
