package com.herbmind.catalog;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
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

    /** 待清理的驳回件：id 与相对路径（FR-838）。 */
    public record ExpiredFile(String id, String filePath) {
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

    /**
     * 超保留期的驳回件（FR-838）：只取"驳回且还带着文件路径"的行。
     * <p>通过的申请随书保留，永不清理——这里用 {@code status = '驳回'} 把范围锁死，
     * 不靠调用方记得传条件。
     */
    public List<ExpiredFile> findExpiredRejectedFiles(int retentionDays, int limit) {
        return jdbc.query("SELECT id, file_path FROM book_application"
                        + " WHERE status = '驳回' AND file_path IS NOT NULL AND reviewed_at < ?"
                        + " ORDER BY reviewed_at ASC, id LIMIT ?",
                (rs, rowNum) -> new ExpiredFile(rs.getString("id"), rs.getString("file_path")),
                OffsetDateTime.now().minusDays(retentionDays), limit);
    }

    /**
     * 清掉文件路径但保留文件名、大小、哈希与上传时间：清理是"文件没了"，
     * 不是"这行没带过文件"，历史仍可追溯（FR-838）。
     */
    public int clearFilePath(String id) {
        return jdbc.update("UPDATE book_application SET file_path = NULL WHERE id = ?", id);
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
