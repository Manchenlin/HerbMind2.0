package com.herbmind.ingestion;

import com.herbmind.ingestion.model.ImportDraft;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.Types;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 导入链的写库口。表归属见 docs/05 §5.1：import_task／chapter／norm_collision 由 M-05 写；
 * content_unit／formula／herb／formula_herb／mention 归 M-07，本类只做导入期的批量落库，
 * 等 M-07 提供写入接口后改为调用它，不长期保留第二套写口。
 */
@Repository
public class ImportRepository {

    private final JdbcTemplate jdbc;

    public ImportRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record BookRow(String id, String name, String status) {
    }

    public record TaskRow(String id, String bookId, String status, String stage,
                          int totalUnits, int dedupCount, int fragmentCount, int tableCount,
                          BigDecimal naturePrefillRate, BigDecimal vocabMatchRate,
                          int collisionPendingCount, String errorKind, String idempotencyKey,
                          OffsetDateTime createdAt, OffsetDateTime startedAt, OffsetDateTime finishedAt) {
    }

    public Optional<BookRow> findBook(String id) {
        List<BookRow> rows = jdbc.query(
                "SELECT id, name, status FROM book WHERE id = ?",
                (rs, i) -> new BookRow(rs.getString("id"), rs.getString("name"), rs.getString("status")), id);
        return rows.stream().findFirst();
    }

    public Optional<TaskRow> findTask(String id) {
        return queryTask("WHERE id = ?", id);
    }

    public Optional<TaskRow> findByIdempotencyKey(String key) {
        return queryTask("WHERE idempotency_key = ?", key);
    }

    public Optional<TaskRow> findActiveTask(String bookId) {
        return queryTask("WHERE book_id = ? AND status IN ('排队','解析中','切分中','标注中','质检中')", bookId);
    }

    private Optional<TaskRow> queryTask(String where, Object arg) {
        List<TaskRow> rows = jdbc.query(
                "SELECT id, book_id, status, stage, total_units, dedup_count, fragment_count, table_count,"
                        + " nature_prefill_rate, vocab_match_rate, collision_pending_count,"
                        + " error_kind, idempotency_key, created_at, started_at, finished_at"
                        + " FROM import_task " + where,
                (rs, i) -> new TaskRow(
                        rs.getString("id"),
                        rs.getString("book_id"),
                        rs.getString("status"),
                        rs.getString("stage"),
                        rs.getInt("total_units"),
                        rs.getInt("dedup_count"),
                        rs.getInt("fragment_count"),
                        rs.getInt("table_count"),
                        rs.getBigDecimal("nature_prefill_rate"),
                        rs.getBigDecimal("vocab_match_rate"),
                        rs.getInt("collision_pending_count"),
                        rs.getString("error_kind"),
                        rs.getString("idempotency_key"),
                        rs.getObject("created_at", OffsetDateTime.class),
                        rs.getObject("started_at", OffsetDateTime.class),
                        rs.getObject("finished_at", OffsetDateTime.class)), arg);
        return rows.stream().findFirst();
    }

    public void insertTask(String id, String bookId, String idempotencyKey) {
        jdbc.update("INSERT INTO import_task (id, book_id, status, idempotency_key) VALUES (?, ?, '排队', ?)",
                id, bookId, idempotencyKey);
    }

    public void updateStatus(String taskId, String status) {
        jdbc.update("UPDATE import_task SET status = ?, started_at = COALESCE(started_at, now()) WHERE id = ?",
                status, taskId);
    }

    public void finishTask(String taskId, ImportDraft draft, int tableCount) {
        jdbc.update("UPDATE import_task SET status = '已完成', finished_at = now(),"
                        + " total_units = ?, dedup_count = ?, fragment_count = ?, table_count = ?,"
                        + " nature_prefill_rate = ?, vocab_match_rate = ?, collision_pending_count = ?"
                        + " WHERE id = ?",
                draft.totalUnits(), draft.dedupCount, draft.fragmentCount, tableCount,
                draft.naturePrefillRate, draft.vocabMatchRate, draft.collisions.size(), taskId);
    }

    public void failTask(String taskId, String stage, String errorKind) {
        jdbc.update("UPDATE import_task SET status = '失败', stage = ?, error_kind = ?, finished_at = now()"
                + " WHERE id = ?", stage, errorKind, taskId);
    }

    public void resetTask(String taskId) {
        jdbc.update("UPDATE import_task SET status = '排队', stage = NULL, started_at = NULL,"
                + " finished_at = NULL, total_units = 0, dedup_count = 0, fragment_count = 0, table_count = 0,"
                + " nature_prefill_rate = NULL, vocab_match_rate = NULL, collision_pending_count = 0,"
                + " error_kind = NULL WHERE id = ?", taskId);
    }

    public void updateBookStatus(String bookId, String status) {
        jdbc.update("UPDATE book SET status = ?, updated_at = now() WHERE id = ?", status, bookId);
    }

    public void insertChapter(String id, String bookId, String parentId, String name, int level, int seq) {
        jdbc.update("INSERT INTO chapter (id, book_id, parent_id, name, level, seq) VALUES (?, ?, ?, ?, ?, ?)",
                id, bookId, parentId, name, (short) level, seq);
    }

    public List<String> rootChapterNames(String bookId) {
        return jdbc.queryForList("SELECT name FROM chapter WHERE book_id = ? AND level = 1 ORDER BY seq",
                String.class, bookId);
    }

    public int countChaptersAboveLevel(String bookId, int level) {
        Integer n = jdbc.queryForObject("SELECT count(*) FROM chapter WHERE book_id = ? AND level > ?",
                Integer.class, bookId, level);
        return n == null ? 0 : n;
    }

    public void insertUnit(String id, String bookId, String chapterId, int seq, String displayText,
                           String normText, String normVersion, String nature, String clauseNo,
                           String quotedFromBook, String quotedFromChapter, String quotedFromClause,
                           boolean criteriaComplete, String criteriaMissingNote) {
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement(
                    "INSERT INTO content_unit (id, book_id, chapter_id, seq, display_text, norm_text,"
                            + " norm_version, source_nature, clause_no, quoted_from_book, quoted_from_chapter,"
                            + " quoted_from_clause, criteria_complete, criteria_missing_note)"
                            + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)");
            ps.setString(1, id);
            ps.setString(2, bookId);
            ps.setString(3, chapterId);
            ps.setInt(4, seq);
            ps.setString(5, displayText);
            ps.setString(6, normText);
            ps.setString(7, normVersion);
            if (nature == null) {
                ps.setNull(8, Types.VARCHAR);
            } else {
                ps.setString(8, nature);
            }
            ps.setString(9, clauseNo);
            ps.setString(10, quotedFromBook);
            ps.setString(11, quotedFromChapter);
            ps.setString(12, quotedFromClause);
            ps.setBoolean(13, criteriaComplete);
            ps.setString(14, criteriaMissingNote);
            return ps;
        });
    }

    public void insertFormula(String id, String bookId, String name, String normName) {
        jdbc.update("INSERT INTO formula (id, book_id, name, norm_name) VALUES (?, ?, ?, ?)",
                id, bookId, name, normName);
    }

    /** 药味跨书共享：按归一形态去重，已存在就复用，返回 herb.id。 */
    public String upsertHerb(String name, String normName) {
        jdbc.update("INSERT INTO herb (id, name, norm_name) VALUES (?, ?, ?)"
                        + " ON CONFLICT (norm_name) DO NOTHING",
                java.util.UUID.randomUUID().toString(), name, normName);
        return jdbc.queryForObject("SELECT id FROM herb WHERE norm_name = ?", String.class, normName);
    }

    public void insertFormulaHerb(String id, String formulaId, String herbId, String dosageText, int seq) {
        jdbc.update("INSERT INTO formula_herb (id, formula_id, herb_id, dosage_text, seq)"
                + " VALUES (?, ?, ?, ?, ?)", id, formulaId, herbId, dosageText, (short) seq);
    }

    public void insertCaseRecord(String id, String unitId) {
        jdbc.update("INSERT INTO case_record (id, unit_id) VALUES (?, ?)", id, unitId);
    }

    public void insertCaseFormula(String id, String caseId, String formulaId) {
        jdbc.update("INSERT INTO case_formula (id, case_id, formula_id) VALUES (?, ?, ?)",
                id, caseId, formulaId);
    }

    public void insertMention(String id, String unitId, String formulaId, boolean primary) {
        jdbc.update("INSERT INTO mention (id, unit_id, formula_id, is_primary) VALUES (?, ?, ?, ?)",
                id, unitId, formulaId, primary);
    }

    public void insertCollision(String id, String taskId, String displayA, String displayB) {
        jdbc.update("INSERT INTO norm_collision (id, import_task_id, display_a, display_b,"
                + " unit_a, unit_b, verdict) VALUES (?, ?, ?, ?, NULL, NULL, '未确认')",
                id, taskId, displayA, displayB);
    }

    /** 整批重试前清半成品：先删引用方，再删被引用方，避免外键挡路。冲突由 M-11 的 ConflictWriter 清理。 */
    public void deleteBookContent(String bookId) {
        jdbc.update("DELETE FROM case_formula WHERE case_id IN"
                + " (SELECT id FROM case_record WHERE unit_id IN"
                + " (SELECT id FROM content_unit WHERE book_id = ?))", bookId);
        jdbc.update("DELETE FROM case_record WHERE unit_id IN"
                + " (SELECT id FROM content_unit WHERE book_id = ?)", bookId);
        jdbc.update("DELETE FROM mention WHERE unit_id IN (SELECT id FROM content_unit WHERE book_id = ?)", bookId);
        jdbc.update("DELETE FROM norm_collision WHERE import_task_id IN"
                + " (SELECT id FROM import_task WHERE book_id = ?)", bookId);
        jdbc.update("DELETE FROM formula_herb WHERE formula_id IN (SELECT id FROM formula WHERE book_id = ?)", bookId);
        jdbc.update("DELETE FROM formula WHERE book_id = ?", bookId);
        jdbc.update("DELETE FROM content_unit WHERE book_id = ?", bookId);
        jdbc.update("DELETE FROM chapter WHERE book_id = ?", bookId);
    }

    public int countUnits(String bookId) {
        Integer n = jdbc.queryForObject("SELECT count(*) FROM content_unit WHERE book_id = ?", Integer.class, bookId);
        return n == null ? 0 : n;
    }

    public int countCollisions(String taskId) {
        Integer n = jdbc.queryForObject(
                "SELECT count(*) FROM norm_collision WHERE import_task_id = ? AND verdict = '未确认'",
                Integer.class, taskId);
        return n == null ? 0 : n;
    }

    public Map<String, Integer> natureCounts(String bookId) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        jdbc.query("SELECT COALESCE(source_nature, '未预填') AS nature, count(*) AS n"
                        + " FROM content_unit WHERE book_id = ? GROUP BY 1 ORDER BY 2 DESC, 1",
                rs -> {
                    counts.put(rs.getString("nature"), rs.getInt("n"));
                }, bookId);
        return counts;
    }

    public List<String> formulaNorms(String bookId) {
        return jdbc.queryForList("SELECT norm_name FROM formula WHERE book_id = ? ORDER BY name",
                String.class, bookId);
    }
}
