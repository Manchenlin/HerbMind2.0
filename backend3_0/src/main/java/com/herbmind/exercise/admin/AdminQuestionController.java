package com.herbmind.exercise.admin;

import com.herbmind.common.api.ApiResponse;
import com.herbmind.common.api.PageResult;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 题目管理（FR-825，docs/05 §10.3「治理 · 题目管理」）：列表、新增、编辑、下架/恢复、删除。
 * <p>前缀 {@code /api/admin} 由统一角色拦截（FR-801），这里不重复判权限。
 */
@RestController
@RequestMapping("/api/admin/questions")
public class AdminQuestionController {

    private final AdminQuestionService service;

    public AdminQuestionController(AdminQuestionService service) {
        this.service = service;
    }

    @GetMapping
    public ApiResponse<PageResult<Map<String, Object>>> list(
            @RequestParam(name = "bookId", required = false) String bookId,
            @RequestParam(name = "type", required = false) String type,
            @RequestParam(name = "q", required = false) String keyword,
            @RequestParam(name = "status", required = false) String status,
            @RequestParam(name = "page", required = false) Integer page,
            @RequestParam(name = "size", required = false) Integer size) {
        return ApiResponse.ok(service.list(bookId, type, keyword, status, page, size));
    }

    @PostMapping
    public ApiResponse<Map<String, Object>> create(
            @RequestBody(required = false) AdminQuestionService.QuestionRequest request) {
        return ApiResponse.ok(service.create(request));
    }

    @PatchMapping("/{id}")
    public ApiResponse<Map<String, Object>> update(
            @PathVariable("id") String id,
            @RequestBody(required = false) AdminQuestionService.QuestionRequest request) {
        return ApiResponse.ok(service.update(id, request));
    }

    @PostMapping("/{id}/invalidate")
    public ApiResponse<Map<String, Object>> invalidate(@PathVariable("id") String id) {
        return ApiResponse.ok(service.invalidate(id));
    }

    @PostMapping("/{id}/restore")
    public ApiResponse<Map<String, Object>> restore(@PathVariable("id") String id) {
        return ApiResponse.ok(service.restore(id));
    }

    @DeleteMapping("/{id}")
    public ApiResponse<Map<String, Object>> delete(@PathVariable("id") String id) {
        return ApiResponse.ok(service.delete(id));
    }
}
