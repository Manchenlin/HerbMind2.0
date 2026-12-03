package com.herbmind.content;

import com.herbmind.common.api.ApiResponse;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 内容规模统计（前端首页展示用）。
 * <p>属前端接入期新增的只读端点，不改动任何既有端点与表结构；只做计数，不读正文。
 */
@RestController
@RequestMapping("/api/app")
public class StatsController {

    private static final String ARCHIVED = "已入库";

    private final JdbcTemplate jdbc;

    public StatsController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping("/stats")
    public ApiResponse<Map<String, Object>> stats() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("books", count("SELECT count(*) FROM book WHERE status = ?", ARCHIVED));
        data.put("chapters", count("SELECT count(*) FROM chapter"));
        data.put("units", count("SELECT count(*) FROM content_unit"));
        data.put("clauses", count("SELECT count(*) FROM content_unit WHERE criteria_complete"));
        data.put("formulas", count("SELECT count(*) FROM formula"));
        data.put("herbs", count("SELECT count(*) FROM herb"));
        data.put("compositions", count("SELECT count(*) FROM formula_herb"));
        data.put("cases", count("SELECT count(*) FROM case_record"));
        return ApiResponse.ok(data);
    }

    private long count(String sql, Object... args) {
        Long n = jdbc.queryForObject(sql, Long.class, args);
        return n == null ? 0L : n;
    }
}
