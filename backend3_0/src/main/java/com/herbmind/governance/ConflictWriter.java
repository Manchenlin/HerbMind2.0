package com.herbmind.governance;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.PreparedStatement;
import java.util.UUID;

/**
 * {@code conflict} 的唯一写者（docs/05 §11.5、docs/06 §3.5.2）。
 * <p>检出写入由 M-05 导入链调用 {@link #record}，状态推进由 M-11 治理调用 {@link #markHandled}；
 * 两个调用方共用一份 SQL，避免各拼一条 INSERT／UPDATE 造成状态口径不一致。
 * <p>表里没有"主值"列，写入只并列 {@code values} 与 {@code sources}，不判断谁对（BR-07、FR-607）。
 */
@Service
public class ConflictWriter {

    public static final String STATUS_DETECTED = "已检出";

    private final JdbcTemplate jdbc;

    public ConflictWriter(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * @param entityType 只支持 {@code formula／herb／content_unit}
     * @param values     各来源的取值
     * @param sources    各来源的出处，与 {@code values} 一一对应且等长（表级 CHECK）
     */
    public String record(String entityType, String entityId, String field,
                         String[] values, String[] sources) {
        String id = UUID.randomUUID().toString();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement(
                    "INSERT INTO conflict (id, entity_type, entity_id, field, \"values\", \"sources\", status)"
                            + " VALUES (?, ?, ?, ?, ?, ?, '已检出')");
            ps.setString(1, id);
            ps.setString(2, entityType);
            ps.setString(3, entityId);
            ps.setString(4, field);
            ps.setArray(5, con.createArrayOf("text", values));
            ps.setArray(6, con.createArrayOf("text", sources));
            return ps;
        });
        return id;
    }

    /** 只推进"已检出"的行；返回 0 表示状态已变化或行不存在，由调用方转 3005。 */
    public int markHandled(String id, String status, String handler, String result) {
        return jdbc.update("UPDATE conflict SET status = ?, handler = ?, handled_at = now(),"
                        + " handle_result = ? WHERE id = ? AND status = '已检出'",
                status, handler, result, id);
    }

    /** 整批重试前清半成品：冲突挂在本书的方剂上，先删引用方。 */
    public void deleteByBook(String bookId) {
        jdbc.update("DELETE FROM conflict WHERE entity_id IN"
                + " (SELECT id FROM formula WHERE book_id = ?)", bookId);
    }
}
