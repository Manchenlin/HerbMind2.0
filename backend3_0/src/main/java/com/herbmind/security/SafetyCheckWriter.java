package com.herbmind.security;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.UUID;

/**
 * 内容安全处置记录（M-13，docs/06 §3.5.3：{@code safety_check} 唯一写者）。
 * <p>只存场景、结果、匿名对象标识与时间，不存正文（FR-903、NFR-08）。
 * <p>匿名串为随机标识，不与 {@code app_user} 建外键，无法反查提交人；保留期到期由独立任务置空（DR-13）。
 */
@Repository
public class SafetyCheckWriter {

    private final JdbcTemplate jdbc;

    public SafetyCheckWriter(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void record(String scene, String result) {
        jdbc.update("INSERT INTO safety_check (id, scene, result, target_anon_id)"
                        + " VALUES (?, ?, ?, ?)",
                UUID.randomUUID().toString(), scene, result, UUID.randomUUID().toString());
    }
}
