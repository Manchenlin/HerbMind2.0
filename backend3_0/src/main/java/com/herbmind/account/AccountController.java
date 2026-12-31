package com.herbmind.account;

import com.herbmind.auth.AuthPrincipal;
import com.herbmind.common.api.ApiResponse;
import com.herbmind.common.api.BizException;
import com.herbmind.common.api.ErrorCode;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 学习记录（docs/05 §10.3「学习记录（FR-203、FR-703～FR-705）」的十一个请求映射）。
 * <p>登录由 M-01 的 {@code /api/**} 规则统一保证；用户标识一律取自令牌主体，
 * 不从请求体接收，因此不存在"删别人的记录"这一类越权入口。
 */
@RestController
@RequestMapping("/api/app")
public class AccountController {

    private final AccountService service;

    public AccountController(AccountService service) {
        this.service = service;
    }

    /** 与 PUT 同一资源：读回最后阅读位置，未阅读过返回 data=null。 */
    @GetMapping("/progress")
    public ApiResponse<Map<String, Object>> progress(
            @AuthenticationPrincipal AuthPrincipal principal) {
        return ApiResponse.ok(service.progress(userId(principal)));
    }

    @PutMapping("/progress")
    public ApiResponse<Map<String, Object>> saveProgress(
            @AuthenticationPrincipal AuthPrincipal principal,
            @RequestBody(required = false) AccountService.ProgressRequest request) {
        return ApiResponse.ok(service.saveProgress(userId(principal), request));
    }

    /** 各书上次位置（FR-211）：按最近更新排序，续读条与书库卡片共用这一份数据。 */
    @GetMapping("/progress/books")
    public ApiResponse<List<Map<String, Object>>> progressBooks(
            @AuthenticationPrincipal AuthPrincipal principal) {
        return ApiResponse.ok(service.progressBooks(userId(principal)));
    }

    @GetMapping("/favorites")
    public ApiResponse<List<Map<String, Object>>> favorites(
            @AuthenticationPrincipal AuthPrincipal principal) {
        return ApiResponse.ok(service.favorites(userId(principal)));
    }

    @PostMapping("/favorites")
    public ApiResponse<Map<String, Object>> addFavorite(
            @AuthenticationPrincipal AuthPrincipal principal,
            @RequestBody(required = false) AccountService.TargetRequest request) {
        return ApiResponse.ok(service.addFavorite(userId(principal), request));
    }

    @DeleteMapping("/favorites/{id}")
    public ApiResponse<Map<String, Object>> removeFavorite(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable("id") String id) {
        return ApiResponse.ok(service.removeFavorite(userId(principal), id));
    }

    @GetMapping("/notes")
    public ApiResponse<List<Map<String, Object>>> notes(
            @AuthenticationPrincipal AuthPrincipal principal) {
        return ApiResponse.ok(service.notes(userId(principal)));
    }

    @PostMapping("/notes")
    public ApiResponse<Map<String, Object>> addNote(
            @AuthenticationPrincipal AuthPrincipal principal,
            @RequestBody(required = false) AccountService.NoteRequest request) {
        return ApiResponse.ok(service.addNote(userId(principal), request));
    }

    @PatchMapping("/notes/{id}")
    public ApiResponse<Map<String, Object>> updateNote(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable("id") String id,
            @RequestBody(required = false) AccountService.NotePatchRequest request) {
        return ApiResponse.ok(service.updateNote(userId(principal), id, request));
    }

    @DeleteMapping("/notes/{id}")
    public ApiResponse<Map<String, Object>> deleteNote(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable("id") String id) {
        return ApiResponse.ok(service.deleteNote(userId(principal), id));
    }

    @DeleteMapping("/me/learning-records")
    public ApiResponse<Map<String, Object>> deleteLearningRecords(
            @AuthenticationPrincipal AuthPrincipal principal) {
        return ApiResponse.ok(service.deleteLearningRecords(userId(principal)));
    }

    private String userId(AuthPrincipal principal) {
        if (principal == null) {
            throw new BizException(ErrorCode.UNAUTHORIZED, "请先登录");
        }
        return principal.userId();
    }
}
