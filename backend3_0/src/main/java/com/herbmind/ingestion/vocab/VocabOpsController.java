package com.herbmind.ingestion.vocab;

import com.herbmind.auth.AuthPrincipal;
import com.herbmind.common.api.ApiResponse;
import com.herbmind.common.api.PageResult;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 管理端词表运营端点（FR-812，docs/05 §10.3）。
 * <p>三个动作与一个查询：确认新实体、登记别名、标为噪声、列词表条目。
 * 角色校验由 M-01 按 {@code /api/admin/**} 前缀统一拦截，本类不重复判权。
 */
@RestController
@RequestMapping("/api/admin")
public class VocabOpsController {

    private final VocabOpsService service;
    private final VocabService vocab;

    public VocabOpsController(VocabOpsService service, VocabService vocab) {
        this.service = service;
        this.vocab = vocab;
    }

    /** 词表条目列表：按类别、状态与名字筛选，按归一值排序；`kind`／`status`／`q` 省略即不筛。 */
    @GetMapping("/vocab-items")
    public ApiResponse<Map<String, Object>> items(
            @RequestParam(required = false) String kind,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        PageResult<Map<String, Object>> result = service.items(kind, status, q, page, size);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("list", result.list());
        data.put("total", result.total());
        data.put("page", result.page());
        data.put("size", result.size());
        // 当前修订号跟在列表里：运营页一屏就能看到"这些条目是哪一版"
        data.put("vocabRevision", vocab.currentRevision());
        return ApiResponse.ok(data);
    }

    /**
     * 词表待办：全库里还没进词表的药味与方名、全库未确认的碰撞（FR-812）。
     * <p>分页外壳之上多给一个 {@code counts}（三类各自多少条），运营页的页签角标才有数。
     */
    @GetMapping("/vocab-pending")
    public ApiResponse<Map<String, Object>> pending(
            @RequestParam(required = false) String type,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.ok(service.pending(type, page, size));
    }

    /** 词表变更流水：谁、何时、动了哪条、修订号（FR-815）。 */
    @GetMapping("/vocab-revisions")
    public ApiResponse<Map<String, Object>> revisions(
            @RequestParam(required = false) String action,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.ok(service.revisions(action, page, size));
    }

    @PostMapping("/vocab-items/confirm")
    public ApiResponse<Map<String, Object>> confirm(@RequestBody VocabOpsService.ConfirmRequest request,
                                                    @AuthenticationPrincipal AuthPrincipal principal) {
        return ApiResponse.ok(service.confirm(request, actorId(principal)));
    }

    @PostMapping("/vocab-aliases")
    public ApiResponse<Map<String, Object>> alias(@RequestBody VocabOpsService.AliasRequest request,
                                                  @AuthenticationPrincipal AuthPrincipal principal) {
        return ApiResponse.ok(service.alias(request, actorId(principal)));
    }

    @PostMapping("/vocab-items/reject")
    public ApiResponse<Map<String, Object>> reject(@RequestBody VocabOpsService.RejectRequest request,
                                                   @AuthenticationPrincipal AuthPrincipal principal) {
        return ApiResponse.ok(service.reject(request, actorId(principal)));
    }

    private String actorId(AuthPrincipal principal) {
        return principal == null ? null : principal.userId();
    }
}
