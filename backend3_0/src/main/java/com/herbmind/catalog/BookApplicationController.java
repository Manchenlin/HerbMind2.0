package com.herbmind.catalog;

import com.herbmind.auth.AuthPrincipal;
import com.herbmind.common.api.ApiResponse;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 学习端书目申请（docs/05 §10.3 的 UC-01 两项）。
 * <p>角色由 M-01 的 {@code /api/**} 认证规则统一保证；本类不判权。
 */
@RestController
@RequestMapping("/api/app/book-applications")
public class BookApplicationController {

    private final BookCatalogService service;

    public BookApplicationController(BookCatalogService service) {
        this.service = service;
    }

    @PostMapping
    public ApiResponse<Map<String, Object>> submit(
            @RequestBody(required = false) BookCatalogService.SubmitRequest request,
            @AuthenticationPrincipal AuthPrincipal principal) {
        return ApiResponse.ok(service.submit(request, principal));
    }

    @GetMapping("/mine")
    public ApiResponse<List<Map<String, Object>>> mine(@AuthenticationPrincipal AuthPrincipal principal) {
        return ApiResponse.ok(service.mine(principal));
    }
}
