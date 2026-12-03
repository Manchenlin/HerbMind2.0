package com.herbmind.governance;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

/**
 * {@code gap} 的唯一写者（docs/05 §11.5、§12.4）。
 * <p>M-11 治理负责队列处理；M-10 在拒答时调用本类写自动缺口、在手动上报时写用户缺口。
 * 所有写入都经过这里，避免两个模块各拼一条 INSERT 造成幂等口径不一致。
 * <p>幂等：同一 {@code client_request_id} 在 10 分钟内重复提交返回原行（docs/06 §3.5.1）。
 */
@Service
public class GapWriter {

    private static final int IDEMPOTENT_MINUTES = 10;

    private final JdbcTemplate jdbc;

    public GapWriter(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record GapRow(String id, String questionText, String bookId, String checkStatus,
                         String status, OffsetDateTime queuedAt) {
    }

    /**
     * @param checkStatus 检测结果；自动缺口由系统生成，置"通过"；手动上报取内容安全检测结果
     */
    public GapRow record(String questionText, String bookId, String clientRequestId, String checkStatus) {
        Optional<GapRow> existing = findRecent(clientRequestId);
        if (existing.isPresent()) {
            return existing.get();
        }
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO gap (id, question_text, book_id, check_status, client_request_id)"
                        + " VALUES (?, ?, ?, ?, ?)",
                id, questionText, bookId, checkStatus, clientRequestId);
        return findById(id).orElseThrow(() -> new IllegalStateException("缺口写入后读不到：" + id));
    }

    /**
     * 处理缺口：处理人、处理时间、处理结果在同一条 UPDATE 里写，满足表级 CHECK（docs/06 §3.5.1）。
     * <p>只推进"待处理"的行；返回 0 表示状态已变化或行不存在，由调用方转 3005。
     */
    public int markHandled(String id, String status, String handler, String result) {
        return jdbc.update("UPDATE gap SET status = ?, handler = ?, handled_at = now(),"
                        + " handle_result = ? WHERE id = ? AND status = '待处理'",
                status, handler, result, id);
    }

    public Optional<GapRow> findById(String id) {
        return jdbc.query("SELECT id, question_text, book_id, check_status, status, queued_at"
                        + " FROM gap WHERE id = ?",
                (rs, i) -> map(rs), id).stream().findFirst();
    }

    public Optional<GapRow> findRecent(String clientRequestId) {
        return jdbc.query("SELECT id, question_text, book_id, check_status, status, queued_at"
                        + " FROM gap WHERE client_request_id = ?"
                        + "   AND created_at > now() - make_interval(mins => ?)"
                        + " ORDER BY created_at DESC LIMIT 1",
                (rs, i) -> map(rs), clientRequestId, IDEMPOTENT_MINUTES).stream().findFirst();
    }

    private GapRow map(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new GapRow(rs.getString("id"), rs.getString("question_text"), rs.getString("book_id"),
                rs.getString("check_status"), rs.getString("status"),
                rs.getObject("queued_at", OffsetDateTime.class));
    }
}
