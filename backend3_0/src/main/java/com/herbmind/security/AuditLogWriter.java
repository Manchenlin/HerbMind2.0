package com.herbmind.security;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.Map;
import java.util.UUID;

/**
 * 审计写入（M-13，docs/05 §11.5：{@code audit_log} 唯一写者）。
 * <p>只追加、不改删；只记操作人、对象、动作与结果摘要，不记口令、不记正文（FR-903、NFR-08）。
 * <p>调用方（M-01 登录、后续 M-03／M-05）不要自己拼 SQL 写这张表。
 */
@Repository
public class AuditLogWriter {

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public AuditLogWriter(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public void record(String actorId, String action, String targetType, String targetId,
                       String resultSummary, Map<String, Object> detail) {
        jdbc.update("INSERT INTO audit_log (id, actor_id, action, target_type, target_id,"
                        + " result_summary, detail) VALUES (?, ?, ?, ?, ?, ?, ?::jsonb)",
                UUID.randomUUID().toString(), actorId, action, targetType, targetId,
                resultSummary, toJson(detail));
    }

    private String toJson(Map<String, Object> detail) {
        if (detail == null || detail.isEmpty()) {
            return null;
        }
        try {
            return json.writeValueAsString(detail);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("审计明细序列化失败", e);
        }
    }
}
