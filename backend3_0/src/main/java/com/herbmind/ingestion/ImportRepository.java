package com.herbmind.ingestion;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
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
    private final ObjectMapper json;

    public ImportRepository(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    private static final String TASK_COLUMNS =
            "id, book_id, status, stage, total_units, dedup_count, fragment_count, table_count,"
                    + " nature_prefill_rate, vocab_match_rate, collision_pending_count,"
                    + " error_kind, idempotency_key, progress_done, progress_total, heartbeat_at,"
                    + " cancel_requested, attempt_count, created_by, created_at, started_at, finished_at,"
                    + " source, application_id, file_name, file_sha256,"
                    + " source_format, md_verified, md_acknowledged, md_diff";

    public record BookRow(String id, String name, String status) {
    }

    public record TaskRow(String id, String bookId, String status, String stage,
                          int totalUnits, int dedupCount, int fragmentCount, int tableCount,
                          BigDecimal naturePrefillRate, BigDecimal vocabMatchRate,
                          int collisionPendingCount, String errorKind, String idempotencyKey,
                          int progressDone, int progressTotal, OffsetDateTime heartbeatAt,
                          boolean cancelRequested, int attemptCount, String createdBy,
                          OffsetDateTime createdAt, OffsetDateTime startedAt, OffsetDateTime finishedAt,
                          String source, String applicationId, String fileName, String fileSha256,
                          String sourceFormat, Boolean mdVerified, boolean mdAcknowledged, String mdDiff) {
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
        List<TaskRow> rows = jdbc.query("SELECT " + TASK_COLUMNS + " FROM import_task " + where,
                ImportRepository::mapTask, arg);
        return rows.stream().findFirst();
    }

    /** 任务列表行：只带列表页要展示的字段，并左连 `book` 取书名（列表不拉整行大字段）。 */
    public record TaskListRow(String id, String bookId, String bookName, String status, String stage,
                              String errorKind, String source, String applicationId, String fileName,
                              int progressDone, int progressTotal, int attemptCount,
                              OffsetDateTime createdAt, OffsetDateTime startedAt,
                              OffsetDateTime finishedAt) {
    }

    /** 任务列表（v0.49）：按创建时间倒序，`status`／`bookId` 可空表示不筛。 */
    public List<TaskListRow> findTasks(String status, String bookId, int limit, int offset) {
        List<Object> args = new java.util.ArrayList<>();
        String where = taskFilter(status, bookId, args);
        args.add(limit);
        args.add(offset);
        return jdbc.query("SELECT t.id, t.book_id, b.name AS book_name, t.status, t.stage, t.error_kind,"
                        + " t.source, t.application_id, t.file_name, t.progress_done, t.progress_total,"
                        + " t.attempt_count, t.created_at, t.started_at, t.finished_at"
                        + " FROM import_task t LEFT JOIN book b ON b.id = t.book_id"
                        + where + " ORDER BY t.created_at DESC, t.id DESC LIMIT ? OFFSET ?",
                (rs, i) -> new TaskListRow(
                        rs.getString("id"),
                        rs.getString("book_id"),
                        rs.getString("book_name"),
                        rs.getString("status"),
                        rs.getString("stage"),
                        rs.getString("error_kind"),
                        rs.getString("source"),
                        rs.getString("application_id"),
                        rs.getString("file_name"),
                        rs.getInt("progress_done"),
                        rs.getInt("progress_total"),
                        rs.getInt("attempt_count"),
                        rs.getObject("created_at", OffsetDateTime.class),
                        rs.getObject("started_at", OffsetDateTime.class),
                        rs.getObject("finished_at", OffsetDateTime.class)),
                args.toArray());
    }

    public long countTasks(String status, String bookId) {
        List<Object> args = new java.util.ArrayList<>();
        String where = taskFilter(status, bookId, args);
        Long n = jdbc.queryForObject("SELECT count(*) FROM import_task t" + where, Long.class, args.toArray());
        return n == null ? 0L : n;
    }

    private static String taskFilter(String status, String bookId, List<Object> args) {
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        if (status != null && !status.isBlank()) {
            where.append(" AND t.status = ?");
            args.add(status);
        }
        if (bookId != null && !bookId.isBlank()) {
            where.append(" AND t.book_id = ?");
            args.add(bookId);
        }
        return where.toString();
    }

    private static TaskRow mapTask(java.sql.ResultSet rs, int i) throws java.sql.SQLException {
        return new TaskRow(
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
                rs.getInt("progress_done"),
                rs.getInt("progress_total"),
                rs.getObject("heartbeat_at", OffsetDateTime.class),
                rs.getBoolean("cancel_requested"),
                rs.getInt("attempt_count"),
                rs.getString("created_by"),
                rs.getObject("created_at", OffsetDateTime.class),
                rs.getObject("started_at", OffsetDateTime.class),
                rs.getObject("finished_at", OffsetDateTime.class),
                rs.getString("source"),
                rs.getString("application_id"),
                rs.getString("file_name"),
                rs.getString("file_sha256"),
                rs.getString("source_format"),
                (Boolean) rs.getObject("md_verified"),
                rs.getBoolean("md_acknowledged"),
                rs.getString("md_diff"));
    }

    public void insertTask(String id, String bookId, String idempotencyKey, String createdBy,
                           String source, String applicationId, String fileName, String fileSha256,
                           String sourceFormat) {
        jdbc.update("INSERT INTO import_task (id, book_id, status, idempotency_key, created_by,"
                        + " source, application_id, file_name, file_sha256, source_format)"
                        + " VALUES (?, ?, '排队', ?, ?, ?, ?, ?, ?, ?)",
                id, bookId, idempotencyKey, createdBy, source, applicationId, fileName, fileSha256,
                sourceFormat);
    }

    /** 申请原文的落盘相对路径（只读）：md 校验要拿它取 docx 对照文本（FR-822）。 */
    public Optional<String> applicationFilePath(String applicationId) {
        List<String> rows = jdbc.queryForList(
                "SELECT file_path FROM book_application WHERE id = ?", String.class, applicationId);
        return rows.isEmpty() ? Optional.empty() : Optional.ofNullable(rows.get(0));
    }

    /**
     * 记下原文一致性校验结果（FR-822）。
     * <p>单独写、不进主事务：校验不通过时整批会回滚，但报告仍要能看到差异整在哪里。
     */
    public void recordMdVerification(String taskId, Boolean verified, String diffJson) {
        jdbc.update("UPDATE import_task SET md_verified = ?, md_diff = ?::jsonb WHERE id = ?",
                verified, diffJson, taskId);
    }

    /** 「知悉风险仍导入」（FR-822）：置确认标记后重跑，校验不再阻断。 */
    public void acknowledgeMdDiff(String taskId) {
        jdbc.update("UPDATE import_task SET md_acknowledged = true WHERE id = ?", taskId);
    }

    /**
     * 同一份底本是否已在别的书里入库（BR-A3：一个文件只能导入一本书）。
     * <p>只拦"已完成"的任务：失败／取消的尝试已把内容清掉，换一本书重试不应被挡住。
     */
    public boolean shaUsedByFinishedOtherBook(String fileSha256, String bookId) {
        Integer n = jdbc.queryForObject("SELECT count(*) FROM import_task"
                        + " WHERE file_sha256 = ? AND book_id <> ? AND status = '已完成'",
                Integer.class, fileSha256, bookId);
        return n != null && n > 0;
    }

    /** 申请携带的底本哈希（只读；申请表的写者仍是 M-04）。报告用它对"是否与申请原文一致"（FR-841）。 */
    public Optional<String> applicationFileSha256(String applicationId) {
        List<String> rows = jdbc.queryForList(
                "SELECT file_sha256 FROM book_application WHERE id = ?", String.class, applicationId);
        return rows.isEmpty() ? Optional.empty() : Optional.ofNullable(rows.get(0));
    }

    /** 手工上传时回填的申请是否存在（FR-841 ②：只做对照，不要求有原文）。 */
    public boolean applicationExists(String applicationId) {
        Integer n = jdbc.queryForObject(
                "SELECT count(*) FROM book_application WHERE id = ?", Integer.class, applicationId);
        return n != null && n > 0;
    }

    /**
     * 领取任务（FR-853）：条件更新保证同一任务只会被一个线程执行一次。
     *
     * @return true 表示领取成功；false 表示已被领取或状态不是"排队"
     */
    public boolean claim(String taskId) {
        return jdbc.update("UPDATE import_task SET status = '解析中', stage = '解析',"
                        + " started_at = COALESCE(started_at, now()), heartbeat_at = now(),"
                        + " progress_done = 0, progress_total = 0"
                        + " WHERE id = ? AND status = '排队'", taskId) > 0;
    }

    /** 进度与心跳（FR-852）：status 复用阶段名，stage 存失败时展示的两字阶段。 */
    public void progress(String taskId, String status, int done, int total) {
        jdbc.update("UPDATE import_task SET status = ?, stage = ?, progress_done = ?,"
                        + " progress_total = ?, heartbeat_at = now() WHERE id = ?",
                status, stageLabel(status), Math.max(done, 0), Math.max(total, 0), taskId);
    }

    private String stageLabel(String status) {
        return status.endsWith("中") ? status.substring(0, status.length() - 1) : status;
    }

    public boolean cancelRequested(String taskId) {
        Boolean flag = jdbc.queryForObject(
                "SELECT cancel_requested FROM import_task WHERE id = ?", Boolean.class, taskId);
        return Boolean.TRUE.equals(flag);
    }

    /** 软取消（FR-855）：只置标记，由执行线程在安全点退出；已终态的任务不重复置。 */
    public boolean requestCancel(String taskId) {
        return jdbc.update("UPDATE import_task SET cancel_requested = true"
                + " WHERE id = ? AND status IN ('排队','解析中','切分中','标注中','质检中')", taskId) > 0;
    }

    public void markCancelled(String taskId) {
        jdbc.update("UPDATE import_task SET status = '已取消', finished_at = now()"
                + " WHERE id = ?", taskId);
    }

    /** 重启恢复（FR-856）：排队任务重新入队。 */
    public List<String> findQueuedIds(int limit) {
        return jdbc.queryForList("SELECT id FROM import_task WHERE status = '排队'"
                + " ORDER BY created_at LIMIT ?", String.class, limit);
    }

    /** 心跳超时的执行中任务（僵尸）。 */
    public List<TaskRow> findStale(OffsetDateTime before) {
        return jdbc.query("SELECT " + TASK_COLUMNS + " FROM import_task"
                        + " WHERE status IN ('解析中','切分中','标注中','质检中')"
                        + " AND (heartbeat_at IS NULL OR heartbeat_at < ?) ORDER BY created_at",
                ImportRepository::mapTask, before);
    }

    public void bumpAttempt(String taskId) {
        jdbc.update("UPDATE import_task SET attempt_count = attempt_count + 1 WHERE id = ?", taskId);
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
        // md 校验结果随重跑重算，但"知悉风险仍导入"的确认要留着，否则重跑又会被同一处差异挡住。
        jdbc.update("UPDATE import_task SET status = '排队', stage = NULL, started_at = NULL,"
                + " finished_at = NULL, total_units = 0, dedup_count = 0, fragment_count = 0, table_count = 0,"
                + " nature_prefill_rate = NULL, vocab_match_rate = NULL, collision_pending_count = 0,"
                + " error_kind = NULL, progress_done = 0, progress_total = 0, heartbeat_at = NULL,"
                + " cancel_requested = false, md_verified = NULL, md_diff = NULL WHERE id = ?", taskId);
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

    public void insertCollision(String id, String taskId, String displayA, String displayB,
                                Map<String, Object> payloadA, Map<String, Object> payloadB) {
        jdbc.update("INSERT INTO norm_collision (id, import_task_id, display_a, display_b,"
                + " unit_a, unit_b, verdict, payload_a, payload_b)"
                + " VALUES (?, ?, ?, ?, NULL, NULL, '未确认', ?::jsonb, ?::jsonb)",
                id, taskId, displayA, displayB, toJson(payloadA), toJson(payloadB));
    }

    private String toJson(Map<String, Object> payload) {
        if (payload == null || payload.isEmpty()) {
            return null;
        }
        try {
            return json.writeValueAsString(payload);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("碰撞载荷序列化失败", e);
        }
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

    /** 药味在各书里的出现次数与一个出处（FR-811、814）：同一味药在一本书里可能出现在多个方里。 */
    public record HerbCount(String herbId, String name, String normName, int count,
                            String exampleFormula, String exampleDosage) {
    }

    public List<HerbCount> herbCounts(String bookId) {
        return jdbc.query(
                "SELECT h.id, h.name, h.norm_name, count(*) AS n, min(f.name) AS example,"
                        + " min(fh.dosage_text) AS dosage"
                        + " FROM formula_herb fh JOIN herb h ON h.id = fh.herb_id"
                        + " JOIN formula f ON f.id = fh.formula_id"
                        + " WHERE f.book_id = ? GROUP BY h.id, h.name, h.norm_name"
                        + " ORDER BY n DESC, h.norm_name",
                (rs, i) -> new HerbCount(rs.getString("id"), rs.getString("name"),
                        rs.getString("norm_name"), rs.getInt("n"), rs.getString("example"),
                        rs.getString("dosage")),
                bookId);
    }

    /** 公式名 → 公式 id（处置碰撞时按载荷里的方名补 mention，FR-817）。 */
    public String formulaIdByNorm(String bookId, String normName) {
        List<String> ids = jdbc.queryForList(
                "SELECT id FROM formula WHERE book_id = ? AND norm_name = ? LIMIT 1",
                String.class, bookId, normName);
        return ids.isEmpty() ? null : ids.get(0);
    }

    /** 任务所用的词表修订号（FR-815）。 */
    public void recordVocabRevision(String taskId, int revision) {
        jdbc.update("UPDATE import_task SET vocab_revision = ? WHERE id = ?", revision, taskId);
    }

    public Integer vocabRevision(String taskId) {
        List<Integer> rows = jdbc.queryForList(
                "SELECT vocab_revision FROM import_task WHERE id = ?", Integer.class, taskId);
        return rows.isEmpty() ? null : rows.get(0);
    }
}
