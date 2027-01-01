package com.herbmind.catalog;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 书目与申请的读写口（M-04，docs/05 §11.5：{@code book_application} 与 {@code book} 的唯一写者）。
 * <p>申请人列 {@code applicant_id} 是 V4 补的：V1 建表时漏了"谁提交的"，
 * 没有它无法实现"我的申请"，也无法在 FR-106 的重提场景里区分新旧记录。
 */
@Repository
public class BookApplicationRepository {

    private static final String APPLICATION_COLUMNS =
            "id, applicant_id, title, author, dynasty, edition, catalog, purpose, status,"
                    + " reject_reason, reviewer, reviewed_at, check_status, submitted_at,"
                    + " file_name, file_path, file_size, file_sha256, file_uploaded_at";

    private final JdbcTemplate jdbc;

    public BookApplicationRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 书头（删书前判存在与状态，FR-820）。 */
    public Optional<Map<String, Object>> bookHeader(String bookId) {
        return jdbc.queryForList("SELECT id, name, status FROM book WHERE id = ?", bookId)
                .stream().findFirst();
    }

    /** 未收尾的导入任务数：有任务在跑就不许删书，否则删到一半任务还在写。 */
    public int activeTaskCount(String bookId) {
        Integer n = jdbc.queryForObject("SELECT count(*) FROM import_task WHERE book_id = ?"
                + " AND status NOT IN ('已完成', '失败', '已取消')", Integer.class, bookId);
        return n == null ? 0 : n;
    }

    /**
     * 删除一本书及其全部内容（FR-820）。
     * <p>顺序由外键决定：复习条目 → 作答／题目（含按 {@code question.book_id} 挂的导入题）
     * → 多态引用（收藏、笔记）→ 修正 → 提及 → 医案 → 抽样／碰撞
     * → 组成／方剂 → 单元 → 章节 → 任务 → 书。词表（{@code vocab_item}／{@code herb}／别名）
     * 与审计不动：前者跨书共享、用户也感知不到，后者是留痕。
     *
     * @return 各表删除行数，供审计与前端提示
     */
    public Map<String, Object> deleteBook(String bookId) {
        Map<String, Object> counts = new java.util.LinkedHashMap<>();
        counts.put("units", count("SELECT count(*) FROM content_unit WHERE book_id = ?", bookId));
        counts.put("formulas", count("SELECT count(*) FROM formula WHERE book_id = ?", bookId));
        counts.put("tasks", count("SELECT count(*) FROM import_task WHERE book_id = ?", bookId));
        counts.put("questions", count("SELECT count(*) FROM question q WHERE q.book_id = ?"
                + " OR q.id IN (SELECT qu.question_id FROM question_unit qu"
                + "   JOIN content_unit cu ON cu.id = qu.unit_id WHERE cu.book_id = ?)",
                bookId, bookId));
        counts.put("favorites", count("SELECT count(*) FROM favorite WHERE"
                + " (object_type = 'content_unit' AND object_id IN"
                + "   (SELECT id FROM content_unit WHERE book_id = ?))"
                + " OR (object_type = 'formula' AND object_id IN"
                + "   (SELECT id FROM formula WHERE book_id = ?))"
                + " OR (object_type = 'case_record' AND object_id IN"
                + "   (SELECT cr.id FROM case_record cr JOIN content_unit cu ON cu.id = cr.unit_id"
                + "    WHERE cu.book_id = ?))", bookId, bookId, bookId));
        counts.put("notes", count("SELECT count(*) FROM note WHERE"
                + " (object_type = 'content_unit' AND object_id IN"
                + "   (SELECT id FROM content_unit WHERE book_id = ?))"
                + " OR (object_type = 'formula' AND object_id IN"
                + "   (SELECT id FROM formula WHERE book_id = ?))"
                + " OR (object_type = 'case_record' AND object_id IN"
                + "   (SELECT cr.id FROM case_record cr JOIN content_unit cu ON cu.id = cr.unit_id"
                + "    WHERE cu.book_id = ?))", bookId, bookId, bookId));

        String unitsOf = "SELECT cu.id FROM content_unit cu WHERE cu.book_id = ?";
        String formulasOf = "SELECT f.id FROM formula f WHERE f.book_id = ?";
        String casesOf = "SELECT cr.id FROM case_record cr JOIN content_unit cu ON cu.id = cr.unit_id"
                + " WHERE cu.book_id = ?";
        String tasksOf = "SELECT t.id FROM import_task t WHERE t.book_id = ?";

        // 复习条目是多态引用，没有外键兜底：书一删就成孤儿，会让"今日到期"角标虚高、
        // 列表里只剩"该条目没有可作答的题目"。所以按对象类型逐类清（D-108）。
        jdbc.update("DELETE FROM review_item WHERE"
                + " (object_type = 'content_unit' AND object_id IN (" + unitsOf + "))"
                + " OR (object_type = 'formula' AND object_id IN (" + formulasOf + "))"
                + " OR (object_type = 'case_record' AND object_id IN (" + casesOf + "))"
                + " OR (object_type = 'question' AND (object_id IN (SELECT q.id FROM question q"
                + "   WHERE q.book_id = ?) OR object_id IN (SELECT qu.question_id FROM question_unit qu"
                + "   JOIN content_unit cu ON cu.id = qu.unit_id WHERE cu.book_id = ?)))",
                bookId, bookId, bookId, bookId, bookId);
        jdbc.update("DELETE FROM attempt WHERE question_id IN (SELECT qu.question_id FROM question_unit qu"
                + " JOIN content_unit cu ON cu.id = qu.unit_id WHERE cu.book_id = ?)", bookId);
        // 导入题书目直接落在题目行上（V13），没有依据单元，需按 book_id 一并清掉
        jdbc.update("DELETE FROM attempt WHERE question_id IN"
                + " (SELECT q.id FROM question q WHERE q.book_id = ?)", bookId);
        jdbc.update("DELETE FROM question WHERE id IN (SELECT qu.question_id FROM question_unit qu"
                + " JOIN content_unit cu ON cu.id = qu.unit_id WHERE cu.book_id = ?)", bookId);
        jdbc.update("DELETE FROM question WHERE book_id = ?", bookId);
        jdbc.update("DELETE FROM favorite WHERE (object_type = 'content_unit' AND object_id IN ("
                + unitsOf + ")) OR (object_type = 'formula' AND object_id IN (" + formulasOf + "))"
                + " OR (object_type = 'case_record' AND object_id IN (" + casesOf + "))",
                bookId, bookId, bookId);
        jdbc.update("DELETE FROM note WHERE (object_type = 'content_unit' AND object_id IN ("
                + unitsOf + ")) OR (object_type = 'formula' AND object_id IN (" + formulasOf + "))"
                + " OR (object_type = 'case_record' AND object_id IN (" + casesOf + "))",
                bookId, bookId, bookId);
        jdbc.update("DELETE FROM correction WHERE unit_id IN (" + unitsOf + ")", bookId);
        jdbc.update("DELETE FROM mention WHERE unit_id IN (" + unitsOf + ")", bookId);
        jdbc.update("DELETE FROM case_formula WHERE case_id IN (" + casesOf + ")", bookId);
        jdbc.update("DELETE FROM case_record WHERE unit_id IN (" + unitsOf + ")", bookId);
        jdbc.update("DELETE FROM sampling_task WHERE import_task_id IN (" + tasksOf + ")", bookId);
        jdbc.update("DELETE FROM norm_collision WHERE import_task_id IN (" + tasksOf + ")", bookId);
        jdbc.update("DELETE FROM formula_herb WHERE formula_id IN (" + formulasOf + ")", bookId);
        jdbc.update("DELETE FROM formula WHERE book_id = ?", bookId);
        jdbc.update("DELETE FROM content_unit WHERE book_id = ?", bookId);
        jdbc.update("DELETE FROM chapter WHERE book_id = ?", bookId);
        jdbc.update("DELETE FROM import_task WHERE book_id = ?", bookId);
        jdbc.update("DELETE FROM book WHERE id = ?", bookId);
        return counts;
    }

    private int count(String sql, Object... args) {
        Integer n = jdbc.queryForObject(sql, Integer.class, args);
        return n == null ? 0 : n;
    }

    public record ApplicationRow(String id, String applicantId, String title, String author,
                                 String dynasty, String edition, String catalog, String purpose,
                                 String status, String rejectReason, String reviewer,
                                 OffsetDateTime reviewedAt, String checkStatus,
                                 OffsetDateTime submittedAt, String fileName, String filePath,
                                 Long fileSize, String fileSha256, OffsetDateTime fileUploadedAt) {
    }

    public record BookRow(String id, String applicationId, String name, String author,
                          String dynasty, String edition, String status,
                          OffsetDateTime createdAt) {
    }

    public void insertApplication(String id, String applicantId, String title, String author,
                                  String dynasty, String edition, String catalog, String purpose,
                                  String checkStatus, ApplicationFileStore.Stored file) {
        jdbc.update("INSERT INTO book_application (id, applicant_id, title, author, dynasty, edition,"
                        + " catalog, purpose, check_status, file_name, file_path, file_size,"
                        + " file_sha256, file_uploaded_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                id, applicantId, title, author, dynasty, edition, catalog, purpose, checkStatus,
                file == null ? null : file.fileName(),
                file == null ? null : file.relativePath(),
                file == null ? null : file.size(),
                file == null ? null : file.sha256(),
                file == null ? null : file.uploadedAt());
    }

    public Optional<ApplicationRow> findById(String id) {
        List<ApplicationRow> rows = jdbc.query(
                "SELECT " + APPLICATION_COLUMNS + " FROM book_application WHERE id = ?",
                BookApplicationRepository::mapApplication, id);
        return rows.stream().findFirst();
    }

    public List<ApplicationRow> findByApplicant(String applicantId) {
        return jdbc.query("SELECT " + APPLICATION_COLUMNS + " FROM book_application"
                        + " WHERE applicant_id = ? ORDER BY submitted_at DESC, id",
                BookApplicationRepository::mapApplication, applicantId);
    }

    /**
     * 审核队列。默认只取检测通过的记录（FR-902 的既有口径）；{@code includePending=true} 时把"待检"一并给出，
     * 供管理员人工核验放行（FR-834）——检测适配器接入前，这是队列唯一可见的来源。
     */
    public List<ApplicationRow> findQueue(String status, boolean includePending) {
        String gate = includePending ? "" : " AND check_status = '通过'";
        if (status == null) {
            return jdbc.query("SELECT " + APPLICATION_COLUMNS + " FROM book_application"
                            + " WHERE 1 = 1" + gate + " ORDER BY submitted_at ASC, id",
                    BookApplicationRepository::mapApplication);
        }
        return jdbc.query("SELECT " + APPLICATION_COLUMNS + " FROM book_application"
                        + " WHERE status = ?" + gate + " ORDER BY submitted_at ASC, id",
                BookApplicationRepository::mapApplication, status);
    }

    /**
     * 通过：条件更新把"仍在待审"绑在一次写入里，并发重复审核只会有一次生效。
     * <p>这里不再限定 {@code check_status = '通过'}：人工核验放行后库里仍保留"待检"这一事实（FR-834），
     * 放行门槛由服务层判断并写审计，数据库约束不能比业务口径更严。
     *
     * @return 受影响行数；0 表示状态已变化
     */
    public int markApproved(String id, String reviewerId) {
        return jdbc.update("UPDATE book_application SET status = '通过', reviewer = ?,"
                        + " reviewed_at = now(), reject_reason = NULL"
                        + " WHERE id = ? AND status = '待审'",
                reviewerId, id);
    }

    /**
     * 驳回：理由已由服务层校验非空，这里只做状态门槛（同上，检测门槛在服务层）。
     *
     * @return 受影响行数；0 表示状态已变化
     */
    public int markRejected(String id, String reason, String reviewerId) {
        return jdbc.update("UPDATE book_application SET status = '驳回', reject_reason = ?,"
                        + " reviewer = ?, reviewed_at = now()"
                        + " WHERE id = ? AND status = '待审'",
                reason, reviewerId, id);
    }

    public void insertBook(String id, String applicationId, String name, String author,
                           String dynasty, String edition, String status) {
        jdbc.update("INSERT INTO book (id, application_id, name, author, dynasty, edition, status)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?)",
                id, applicationId, name, author, dynasty, edition, status);
    }

    public List<BookRow> findBooks(String status) {
        String sql = "SELECT id, application_id, name, author, dynasty, edition, status, created_at"
                + " FROM book";
        if (status == null) {
            return jdbc.query(sql + " ORDER BY created_at ASC, id",
                    BookApplicationRepository::mapBook);
        }
        return jdbc.query(sql + " WHERE status = ? ORDER BY created_at ASC, id",
                BookApplicationRepository::mapBook, status);
    }

    /** 单本书目（手工补录后回读，字段与列表同构）。 */
    public Optional<BookRow> findBook(String id) {
        return jdbc.query("SELECT id, application_id, name, author, dynasty, edition, status, created_at"
                        + " FROM book WHERE id = ?",
                BookApplicationRepository::mapBook, id).stream().findFirst();
    }

    /** 申请建出的书目（一申请一书，{@code uq_book_application} 保证唯一）。 */
    public Optional<BookRow> findBookByApplication(String applicationId) {
        return jdbc.query("SELECT id, application_id, name, author, dynasty, edition, status, created_at"
                        + " FROM book WHERE application_id = ?",
                BookApplicationRepository::mapBook, applicationId).stream().findFirst();
    }

    private static ApplicationRow mapApplication(ResultSet rs, int rowNum) throws SQLException {
        return new ApplicationRow(rs.getString("id"), rs.getString("applicant_id"),
                rs.getString("title"), rs.getString("author"), rs.getString("dynasty"),
                rs.getString("edition"), rs.getString("catalog"), rs.getString("purpose"),
                rs.getString("status"), rs.getString("reject_reason"), rs.getString("reviewer"),
                rs.getObject("reviewed_at", OffsetDateTime.class), rs.getString("check_status"),
                rs.getObject("submitted_at", OffsetDateTime.class), rs.getString("file_name"),
                rs.getString("file_path"), rs.getObject("file_size", Long.class),
                rs.getString("file_sha256"), rs.getObject("file_uploaded_at", OffsetDateTime.class));
    }

    private static BookRow mapBook(ResultSet rs, int rowNum) throws SQLException {
        return new BookRow(rs.getString("id"), rs.getString("application_id"), rs.getString("name"),
                rs.getString("author"), rs.getString("dynasty"), rs.getString("edition"),
                rs.getString("status"), rs.getObject("created_at", OffsetDateTime.class));
    }
}
