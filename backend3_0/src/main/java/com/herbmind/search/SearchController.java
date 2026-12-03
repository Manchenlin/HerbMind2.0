package com.herbmind.search;

import com.herbmind.common.api.ApiResponse;
import com.herbmind.common.api.BizException;
import com.herbmind.common.api.ErrorCode;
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
 * 学习端检索（docs/05 §10.3「检索（UC-06～UC-09、UC-17）」的七个端点）。
 * <p>登录与角色由 M-01 的 {@code /api/**} 规则统一保证；本类不判权，也不写任何表。
 */
@RestController
@RequestMapping("/api/app")
public class SearchController {

    private final SearchService service;

    public SearchController(SearchService service) {
        this.service = service;
    }

    @GetMapping("/search")
    public ApiResponse<Map<String, Object>> search(
            @RequestParam(name = "q", required = false) String q,
            @RequestParam(name = "scope", required = false) String scope,
            @RequestParam(name = "bookId", required = false) String bookId) {
        return ApiResponse.ok(service.search(q, scope, bookId));
    }

    /** 方名与药味共用一个路径，二选一；两个都给或都不给返 1001。 */
    @GetMapping("/formulas")
    public ApiResponse<Map<String, Object>> formulas(
            @RequestParam(name = "name", required = false) String name,
            @RequestParam(name = "herb", required = false) String herb) {
        boolean byName = name != null && !name.isBlank();
        boolean byHerb = herb != null && !herb.isBlank();
        if (byName == byHerb) {
            throw new BizException(ErrorCode.PARAM_INVALID, "请指定按方名或按药味其中一种方式检索");
        }
        return ApiResponse.ok(byName ? service.formulasByName(name) : service.formulasByHerb(herb));
    }

    @GetMapping("/formulas/{id}")
    public ApiResponse<Map<String, Object>> formula(@PathVariable("id") String id) {
        return ApiResponse.ok(service.formula(id));
    }

    @PostMapping("/formulas/compare")
    public ApiResponse<Map<String, Object>> compare(
            @RequestBody(required = false) CompareRequest request) {
        return ApiResponse.ok(service.compare(request == null ? null : request.ids()));
    }

    @GetMapping("/cases/{id}")
    public ApiResponse<Map<String, Object>> caseDetail(@PathVariable("id") String id) {
        return ApiResponse.ok(service.caseDetail(id));
    }

    @GetMapping("/cases")
    public ApiResponse<Map<String, Object>> cases(
            @RequestParam(name = "formulaId", required = false) String formulaId) {
        if (formulaId == null || formulaId.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "请提供方剂标识");
        }
        return ApiResponse.ok(service.casesByFormula(formulaId));
    }

    /** 类方比较请求体：{@code ids} 2～4 个。 */
    public record CompareRequest(List<String> ids) {
    }
}
