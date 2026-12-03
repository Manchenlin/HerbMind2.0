package com.herbmind.content;

import com.herbmind.common.api.ApiResponse;
import com.herbmind.common.api.PageResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 学习端阅读（docs/05 §10.3「阅读（UC-05）」的四个只读端点）。
 * <p>登录由 M-01 的 {@code /api/**} 规则统一保证；本类不判权，也不写任何表。
 */
@RestController
@RequestMapping("/api/app")
public class ReadingController {

    private final ReadingService service;

    public ReadingController(ReadingService service) {
        this.service = service;
    }

    @GetMapping("/books")
    public ApiResponse<List<Map<String, Object>>> books() {
        return ApiResponse.ok(service.books());
    }

    @GetMapping("/books/{id}/chapters")
    public ApiResponse<List<Map<String, Object>>> chapters(@PathVariable("id") String bookId) {
        return ApiResponse.ok(service.chapters(bookId));
    }

    @GetMapping("/chapters/{id}/units")
    public ApiResponse<PageResult<Map<String, Object>>> units(
            @PathVariable("id") String chapterId,
            @RequestParam(name = "page", required = false) Integer page,
            @RequestParam(name = "size", required = false) Integer size) {
        return ApiResponse.ok(service.units(chapterId, page, size));
    }

    @GetMapping("/units/{id}")
    public ApiResponse<Map<String, Object>> unit(@PathVariable("id") String unitId) {
        return ApiResponse.ok(service.unit(unitId));
    }
}
