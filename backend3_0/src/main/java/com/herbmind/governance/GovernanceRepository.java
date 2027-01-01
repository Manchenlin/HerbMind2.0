package com.herbmind.governance;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

/**
 * 治理队列的只读查询（docs/05 §10.3「治理（UC-14）」、§12.5）。
 * <p>两条过滤口径固定：缺口只给 {@code check_status='通过'}（待检对管理员不可见，FR-902）；
 * 超期按 7 个自然日算，且只对未处理条目成立（FR-603、FR-606）。
 * <p>{@code conflict."values"}／{@code "sources"} 是保留字，SQL 与结果集读取都必须带双引号。
 */
@Repository
public class GovernanceRepository {

    static final int OVERDUE_DAYS = 7;

    private final JdbcTemplate jdbc;

    public GovernanceRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record GapView(String id, String questionText, String bookId, String bookTitle,
                          String checkStatus, String status, OffsetDateTime queuedAt,
                          String handler, OffsetDateTime handledAt, String handleResult,
                          boolean overdue) {
    }

    public record ConflictView(String id, String entityType, String entityId, String entityName,
                               String field, List<String> values, List<String> sources,
                               String status, OffsetDateTime createdAt, String handler,
                               OffsetDateTime handledAt, String handleResult, boolean overdue) {
    }

    public List<GapView> findGaps(String status, boolean overdueOnly) {
        StringBuilder sql = new StringBuilder(
                "SELECT g.id, g.question_text, g.book_id, b.name AS book_title, g.check_status,"
                        + " g.status, g.queued_at, g.handler, g.handled_at, g.handle_result,"
                        + " (g.status = '待处理' AND g.queued_at < now() - make_interval(days => ?))"
                        + " AS overdue"
                        + " FROM gap g LEFT JOIN book b ON b.id = g.book_id"
                        + " WHERE g.check_status = '通过'");
        List<Object> args = new ArrayList<>();
        args.add(OVERDUE_DAYS);
        if (status != null) {
            sql.append(" AND g.status = ?");
            args.add(status);
        }
        if (overdueOnly) {
            sql.append(" AND g.status = '待处理'")
                    .append(" AND g.queued_at < now() - make_interval(days => ?)");
            args.add(OVERDUE_DAYS);
        }
        sql.append(" ORDER BY g.queued_at DESC");
        return jdbc.query(sql.toString(), (rs, i) -> mapGap(rs), args.toArray());
    }

    public Optional<GapView> findGap(String id) {
        return jdbc.query("SELECT g.id, g.question_text, g.book_id, b.name AS book_title,"
                        + " g.check_status, g.status, g.queued_at, g.handler, g.handled_at,"
                        + " g.handle_result,"
                        + " (g.status = '待处理' AND g.queued_at < now() - make_interval(days => ?))"
                        + " AS overdue"
                        + " FROM gap g LEFT JOIN book b ON b.id = g.book_id"
                        + " WHERE g.id = ? AND g.check_status = '通过'",
                (rs, i) -> mapGap(rs), OVERDUE_DAYS, id).stream().findFirst();
    }

    public List<ConflictView> findConflicts(String status, boolean overdueOnly) {
        StringBuilder sql = new StringBuilder(
                "SELECT c.id, c.entity_type, c.entity_id,"
                        + " CASE WHEN c.entity_type = 'formula' THEN f.name"
                        + "      WHEN c.entity_type = 'herb' THEN h.name END AS entity_name,"
                        + " c.field, c.\"values\", c.\"sources\", c.status, c.created_at,"
                        + " c.handler, c.handled_at, c.handle_result,"
                        + " (c.status = '已检出' AND c.created_at < now() - make_interval(days => ?))"
                        + " AS overdue"
                        + " FROM conflict c"
                        + " LEFT JOIN formula f ON c.entity_type = 'formula' AND f.id = c.entity_id"
                        + " LEFT JOIN herb h ON c.entity_type = 'herb' AND h.id = c.entity_id"
                        + " WHERE 1 = 1");
        List<Object> args = new ArrayList<>();
        args.add(OVERDUE_DAYS);
        if (status != null) {
            sql.append(" AND c.status = ?");
            args.add(status);
        }
        if (overdueOnly) {
            sql.append(" AND c.status = '已检出'")
                    .append(" AND c.created_at < now() - make_interval(days => ?)");
            args.add(OVERDUE_DAYS);
        }
        sql.append(" ORDER BY c.created_at ASC");
        return jdbc.query(sql.toString(), (rs, i) -> mapConflict(rs), args.toArray());
    }

    public Optional<ConflictView> findConflict(String id) {
        return jdbc.query("SELECT c.id, c.entity_type, c.entity_id,"
                        + " CASE WHEN c.entity_type = 'formula' THEN f.name"
                        + "      WHEN c.entity_type = 'herb' THEN h.name END AS entity_name,"
                        + " c.field, c.\"values\", c.\"sources\", c.status, c.created_at,"
                        + " c.handler, c.handled_at, c.handle_result,"
                        + " (c.status = '已检出' AND c.created_at < now() - make_interval(days => ?))"
                        + " AS overdue"
                        + " FROM conflict c"
                        + " LEFT JOIN formula f ON c.entity_type = 'formula' AND f.id = c.entity_id"
                        + " LEFT JOIN herb h ON c.entity_type = 'herb' AND h.id = c.entity_id"
                        + " WHERE c.id = ?",
                (rs, i) -> mapConflict(rs), OVERDUE_DAYS, id).stream().findFirst();
    }

    private GapView mapGap(ResultSet rs) throws SQLException {
        return new GapView(rs.getString("id"), rs.getString("question_text"),
                rs.getString("book_id"), rs.getString("book_title"),
                rs.getString("check_status"), rs.getString("status"),
                rs.getObject("queued_at", OffsetDateTime.class), rs.getString("handler"),
                rs.getObject("handled_at", OffsetDateTime.class), rs.getString("handle_result"),
                rs.getBoolean("overdue"));
    }

    private ConflictView mapConflict(ResultSet rs) throws SQLException {
        return new ConflictView(rs.getString("id"), rs.getString("entity_type"),
                rs.getString("entity_id"), rs.getString("entity_name"), rs.getString("field"),
                texts(rs, "values"), texts(rs, "sources"), rs.getString("status"),
                rs.getObject("created_at", OffsetDateTime.class), rs.getString("handler"),
                rs.getObject("handled_at", OffsetDateTime.class), rs.getString("handle_result"),
                rs.getBoolean("overdue"));
    }

    private List<String> texts(ResultSet rs, String column) throws SQLException {
        Array array = rs.getArray(column);
        if (array == null) {
            return List.of();
        }
        String[] values = (String[]) array.getArray();
        return Arrays.asList(values);
    }
}
