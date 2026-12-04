package com.herbmind.catalog;

import com.herbmind.auth.AuthPrincipal;
import com.herbmind.common.api.ApiResponse;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 管理端书目审核与书目列表（docs/05 §10.3 的 UC-02 四项）。
 * <p>队列只返回检测通过的申请：待检对管理员不可见（FR-902）；角色由 {@code /api/admin/**} 统一拦截。
 */
@RestController
@RequestMapping("/api/admin")
public class AdminBookApplicationController {

    private final BookCatalogService service;

    public AdminBookApplicationController(BookCatalogService service) {
        this.service = service;
    }

    @GetMapping("/book-applications")
    public ApiResponse<List<Map<String, Object>>> queue(@RequestParam(required = false) String status) {
        return ApiResponse.ok(service.queue(status));
    }

    @PostMapping("/book-applications/{id}/approve")
    public ApiResponse<Map<String, Object>> approve(@PathVariable String id,
                                                    @AuthenticationPrincipal AuthPrincipal principal) {
        return ApiResponse.ok(service.approve(id, principal));
    }

    @PostMapping("/book-applications/{id}/reject")
    public ApiResponse<Map<String, Object>> reject(@PathVariable String id,
                                                   @RequestBody(required = false) BookCatalogService.RejectRequest request,
                                                   @AuthenticationPrincipal AuthPrincipal principal) {
        return ApiResponse.ok(service.reject(id, request, principal));
    }

    @GetMapping("/books")
    public ApiResponse<List<Map<String, Object>>> books(@RequestParam(required = false) String status) {
        return ApiResponse.ok(service.books(status));
    }

    /** 手工补录待导入书目（接入期端点：审核被检测挡住时的建书入口，见 docs/05 §10.3）。 */
    @PostMapping("/books")
    public ApiResponse<Map<String, Object>> createBook(
            @RequestBody(required = false) BookCatalogService.CreateBookRequest request,
            @AuthenticationPrincipal AuthPrincipal principal) {
        return ApiResponse.ok(service.createBook(request, principal));
    }
}
