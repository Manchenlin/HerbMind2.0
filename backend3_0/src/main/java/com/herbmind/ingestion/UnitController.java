package com.herbmind.ingestion;

import com.herbmind.auth.AuthPrincipal;
import com.herbmind.common.api.ApiResponse;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 管理端单元修正（docs/05 §10.3 的 PATCH /api/admin/units/{id}）。
 * <p>路径不在 import-tasks 下：修正对象是内容单元，一个单元可能跨多次导入留存，
 * 挂到任务下会让"改哪条"依赖批次，语义反而更绕。
 */
@RestController
@RequestMapping("/api/admin/units")
public class UnitController {

    private final UnitCorrectionService service;

    public UnitController(UnitCorrectionService service) {
        this.service = service;
    }

    @PatchMapping("/{id}")
    public ApiResponse<Map<String, Object>> patch(@PathVariable String id,
                                                  @RequestBody UnitCorrectionService.PatchRequest request,
                                                  @AuthenticationPrincipal AuthPrincipal principal) {
        return ApiResponse.ok(service.patch(id, request, principal.userId()));
    }
}
