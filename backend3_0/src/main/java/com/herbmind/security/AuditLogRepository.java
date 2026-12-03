package com.herbmind.security;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 审计查询的只读访问（docs/05 §10.3「鉴权与会话」、§14.4）。
 * <p>{@code audit_log} 只增不改，本类只有 SELECT；不提供更新与删除入口（DI-18）。
 * <p>{@code detail} 是 {@code jsonb}，以 {@code ::text} 取出后由 Jackson 解析成对象，
 * 避免把 JSON 再当字符串塞进响应（那样前端要二次解析）。
 */
@Repository
public class AuditLogRepository {

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public AuditLogRepository(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public record AuditRow(String id, String actorId, String actorAccount, String action,
                           String targetType, String targetId, String resultSummary,
                           JsonNode detail, OffsetDateTime createdAt) {
    }

    public record Filter(String actorId, String action, String targetType, String targetId,
                         OffsetDateTime from, OffsetDateTime to) {
    }

    public long count(Filter filter) {
        List<Object> args = new ArrayList<>();
        String where = where(filter, args);
        Long total = jdbc.queryForObject("SELECT count(*) FROM audit_log a" + where, Long.class,
                args.toArray());
        return total == null ? 0L : total;
    }

    public List<AuditRow> find(Filter filter, int limit, int offset) {
        List<Object> args = new ArrayList<>();
        String where = where(filter, args);
        args.add(limit);
        args.add(offset);
        return jdbc.query("SELECT a.id, a.actor_id, u.openid AS actor_account, a.action,"
                        + " a.target_type, a.target_id, a.result_summary, a.detail::text AS detail,"
                        + " a.created_at"
                        + " FROM audit_log a LEFT JOIN app_user u ON u.id = a.actor_id"
                        + where
                        + " ORDER BY a.created_at DESC, a.id DESC LIMIT ? OFFSET ?",
                (rs, rowNum) -> new AuditRow(
                        rs.getString("id"),
                        rs.getString("actor_id"),
                        rs.getString("actor_account"),
                        rs.getString("action"),
                        rs.getString("target_type"),
                        rs.getString("target_id"),
                        rs.getString("result_summary"),
                        readDetail(rs.getString("detail")),
                        rs.getObject("created_at", OffsetDateTime.class)),
                args.toArray());
    }

    private String where(Filter filter, List<Object> args) {
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        if (filter.actorId() != null) {
            where.append(" AND a.actor_id = ?");
            args.add(filter.actorId());
        }
        if (filter.action() != null) {
            where.append(" AND a.action = ?");
            args.add(filter.action());
        }
        if (filter.targetType() != null) {
            where.append(" AND a.target_type = ?");
            args.add(filter.targetType());
        }
        if (filter.targetId() != null) {
            where.append(" AND a.target_id = ?");
            args.add(filter.targetId());
        }
        if (filter.from() != null) {
            where.append(" AND a.created_at >= ?");
            args.add(filter.from());
        }
        if (filter.to() != null) {
            where.append(" AND a.created_at <= ?");
            args.add(filter.to());
        }
        return where.toString();
    }

    private JsonNode readDetail(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return json.readTree(text);
        } catch (Exception e) {
            throw new IllegalStateException("审计明细解析失败", e);
        }
    }
}
