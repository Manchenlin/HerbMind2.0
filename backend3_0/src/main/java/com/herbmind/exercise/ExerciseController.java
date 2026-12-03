package com.herbmind.exercise;

import com.herbmind.auth.AuthPrincipal;
import com.herbmind.common.api.ApiResponse;
import com.herbmind.common.api.BizException;
import com.herbmind.common.api.ErrorCode;
import com.herbmind.common.api.PageResult;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 学习端练习与复习（docs/05 §10.3「练习与复习（UC-10、UC-11）」的五个端点）。
 * <p>登录由 M-01 的 {@code /api/**} 规则统一保证；学习者只能读写自己的学习记录，
 * 用户标识一律取自令牌主体，不从请求体接收。
 */
@RestController
@RequestMapping("/api/app")
public class ExerciseController {

    private final ExerciseService service;

    public ExerciseController(ExerciseService service) {
        this.service = service;
    }

    @PostMapping("/exercises")
    public ApiResponse<Map<String, Object>> create(
            @AuthenticationPrincipal AuthPrincipal principal,
            @RequestBody(required = false) ExerciseService.CreateRequest request) {
        return ApiResponse.ok(service.create(userId(principal), request));
    }

    @PostMapping("/exercises/{id}/answer")
    public ApiResponse<Map<String, Object>> answer(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable("id") String questionId,
            @RequestBody(required = false) AnswerRequest request) {
        return ApiResponse.ok(service.answer(userId(principal), questionId,
                request == null ? null : request.optionId()));
    }

    @GetMapping("/reviews/due")
    public ApiResponse<Map<String, Object>> due(
            @AuthenticationPrincipal AuthPrincipal principal,
            @RequestParam(name = "limit", required = false) Integer limit) {
        return ApiResponse.ok(service.due(userId(principal), limit));
    }

    @GetMapping("/reviews/summary")
    public ApiResponse<Map<String, Object>> summary(
            @AuthenticationPrincipal AuthPrincipal principal) {
        return ApiResponse.ok(service.summary(userId(principal)));
    }

    @GetMapping("/wrong-answers")
    public ApiResponse<PageResult<Map<String, Object>>> wrongAnswers(
            @AuthenticationPrincipal AuthPrincipal principal,
            @RequestParam(name = "page", required = false) Integer page) {
        return ApiResponse.ok(service.wrongAnswers(userId(principal), page));
    }

    private String userId(AuthPrincipal principal) {
        if (principal == null) {
            throw new BizException(ErrorCode.UNAUTHORIZED, "请先登录");
        }
        return principal.userId();
    }

    /** 作答请求体：{@code optionId} 为选项 id（A～D）。 */
    public record AnswerRequest(String optionId) {
    }
}
