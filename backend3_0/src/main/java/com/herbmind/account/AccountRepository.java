package com.herbmind.account;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * 账号学习记录的数据访问（M-12，docs/05 §10.3「学习记录」、§11.5）。
 * <p>本类只碰 {@code reading_progress}、{@code favorite}、{@code note} 与删除语句；
 * {@code attempt}／{@code review_item} 的写入仍只走 {@link LearningRecordWriter}。
 */
@Repository
public class AccountRepository {

    private final JdbcTemplate jdbc;

    public AccountRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record UnitRow(String id, String bookId, String chapterId, String bookStatus) {
    }

    public record ProgressRow(String bookId, String chapterId, String unitId,
                              OffsetDateTime updatedAt) {
    }

    /** 续读条要显示"哪本书、读到哪一章"，书库页一次取齐，不再由前端逐本回查（FR-211）。 */
    public record ProgressViewRow(String bookId, String bookName, String chapterId,
                                  String chapterName, String clauseNo, String unitId,
                                  OffsetDateTime updatedAt) {
    }

    public record FavoriteRow(String id, String objectType, String objectId,
                              OffsetDateTime createdAt) {
    }

    public record NoteRow(String id, String objectType, String objectId, String text,
                          OffsetDateTime createdAt, OffsetDateTime updatedAt) {
    }

    /** 取单元及其所属书、章与书目状态，供进度写入前校验。 */
    public Optional<UnitRow> findUnit(String unitId) {
        return jdbc.query("SELECT u.id, u.book_id, u.chapter_id, b.status"
                        + " FROM content_unit u JOIN book b ON b.id = u.book_id"
                        + " WHERE u.id = ?",
                (rs, i) -> new UnitRow(rs.getString("id"), rs.getString("book_id"),
                        rs.getString("chapter_id"), rs.getString("status")),
                unitId).stream().findFirst();
    }

    /** 收藏与笔记的多态目标校验：类型是三个白名单值，目标必须存在。 */
    public boolean targetExists(String objectType, String objectId) {
        String table = switch (objectType) {
            case "content_unit" -> "content_unit";
            case "formula" -> "formula";
            case "case_record" -> "case_record";
            default -> null;
        };
        if (table == null) {
            return false;
        }
        Long count = jdbc.queryForObject("SELECT count(*) FROM " + table + " WHERE id = ?",
                Long.class, objectId);
        return count != null && count > 0;
    }

    /** 每用户每本书一行：存在即覆盖该书位置，唯一键 {@code uq_reading_progress_user_book} 保证不新增第二行。 */
    public ProgressRow upsertProgress(String userId, String bookId, String chapterId,
                                      String unitId, OffsetDateTime now) {
        jdbc.update("INSERT INTO reading_progress"
                        + " (id, user_id, book_id, chapter_id, unit_id, updated_at)"
                        + " VALUES (?, ?, ?, ?, ?, ?)"
                        + " ON CONFLICT (user_id, book_id) DO UPDATE SET chapter_id = EXCLUDED.chapter_id,"
                        + " unit_id = EXCLUDED.unit_id, updated_at = EXCLUDED.updated_at",
                UUID.randomUUID().toString(), userId, bookId, chapterId, unitId, now);
        return new ProgressRow(bookId, chapterId, unitId, now);
    }

    /** 读回本人最近读的那一本；是否可用（书已入库）由服务层判断。 */
    public Optional<ProgressRow> findLatestProgress(String userId) {
        return jdbc.query("SELECT book_id, chapter_id, unit_id, updated_at FROM reading_progress"
                        + " WHERE user_id = ? ORDER BY updated_at DESC, id DESC LIMIT 1",
                (rs, i) -> new ProgressRow(rs.getString("book_id"), rs.getString("chapter_id"),
                        rs.getString("unit_id"),
                        rs.getObject("updated_at", OffsetDateTime.class)),
                userId).stream().findFirst();
    }

    /**
     * 全部在读位置，按最近更新排序；只回已入库的书，书下架后该条自然消失。
     * <p>章名与条号一并取出，续读条不必再逐本回查单元。
     */
    public List<ProgressViewRow> findProgressViews(String userId) {
        return jdbc.query("SELECT p.book_id, b.name AS book_name, p.chapter_id,"
                        + " c.name AS chapter_name, u.clause_no, p.unit_id, p.updated_at"
                        + " FROM reading_progress p"
                        + " JOIN book b ON b.id = p.book_id"
                        + " JOIN chapter c ON c.id = p.chapter_id"
                        + " JOIN content_unit u ON u.id = p.unit_id"
                        + " WHERE p.user_id = ? AND b.status = '已入库'"
                        + " ORDER BY p.updated_at DESC, p.id DESC",
                (rs, i) -> new ProgressViewRow(rs.getString("book_id"), rs.getString("book_name"),
                        rs.getString("chapter_id"), rs.getString("chapter_name"),
                        rs.getString("clause_no"), rs.getString("unit_id"),
                        rs.getObject("updated_at", OffsetDateTime.class)),
                userId);
    }

    public List<FavoriteRow> findFavorites(String userId) {
        return jdbc.query("SELECT id, object_type, object_id, created_at FROM favorite"
                        + " WHERE user_id = ? ORDER BY created_at DESC, id DESC",
                (rs, i) -> new FavoriteRow(rs.getString("id"), rs.getString("object_type"),
                        rs.getString("object_id"),
                        rs.getObject("created_at", OffsetDateTime.class)),
                userId);
    }

    /** 同一对象重复收藏返回原行（唯一键冲突不报 500，§11.11）。 */
    public FavoriteRow addFavorite(String userId, String objectType, String objectId) {
        jdbc.update("INSERT INTO favorite (id, user_id, object_type, object_id)"
                        + " VALUES (?, ?, ?, ?)"
                        + " ON CONFLICT (user_id, object_type, object_id) DO NOTHING",
                UUID.randomUUID().toString(), userId, objectType, objectId);
        return jdbc.query("SELECT id, object_type, object_id, created_at FROM favorite"
                        + " WHERE user_id = ? AND object_type = ? AND object_id = ?",
                (rs, i) -> new FavoriteRow(rs.getString("id"), rs.getString("object_type"),
                        rs.getString("object_id"),
                        rs.getObject("created_at", OffsetDateTime.class)),
                userId, objectType, objectId).stream().findFirst()
                .orElseThrow(() -> new IllegalStateException("收藏写入后读取失败"));
    }

    public int deleteFavorite(String userId, String id) {
        return jdbc.update("DELETE FROM favorite WHERE id = ? AND user_id = ?", id, userId);
    }

    public List<NoteRow> findNotes(String userId) {
        return jdbc.query("SELECT id, object_type, object_id, text, created_at, updated_at"
                        + " FROM note WHERE user_id = ? ORDER BY updated_at DESC, id DESC",
                AccountRepository::mapNote, userId);
    }

    public NoteRow addNote(String userId, String objectType, String objectId, String text,
                           OffsetDateTime now) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO note"
                        + " (id, user_id, object_type, object_id, text, created_at, updated_at)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?)",
                id, userId, objectType, objectId, text, now, now);
        return new NoteRow(id, objectType, objectId, text, now, now);
    }

    public Optional<NoteRow> findNote(String userId, String id) {
        return jdbc.query("SELECT id, object_type, object_id, text, created_at, updated_at"
                        + " FROM note WHERE id = ? AND user_id = ?",
                AccountRepository::mapNote, id, userId).stream().findFirst();
    }

    public int updateNote(String userId, String id, String text, OffsetDateTime now) {
        return jdbc.update("UPDATE note SET text = ?, updated_at = ? WHERE id = ? AND user_id = ?",
                text, now, id, userId);
    }

    public int deleteNote(String userId, String id) {
        return jdbc.update("DELETE FROM note WHERE id = ? AND user_id = ?", id, userId);
    }

    /**
     * 删除本人五类学习记录，顺序按 docs/06 §4.2：复习条目、作答、收藏、笔记、进度。
     * <p>调用方负责事务；返回各表删除行数，顺序与执行顺序一致。
     */
    public int[] deleteLearningRecords(String userId) {
        int reviewItems = jdbc.update("DELETE FROM review_item WHERE user_id = ?", userId);
        int attempts = jdbc.update("DELETE FROM attempt WHERE user_id = ?", userId);
        int favorites = jdbc.update("DELETE FROM favorite WHERE user_id = ?", userId);
        int notes = jdbc.update("DELETE FROM note WHERE user_id = ?", userId);
        int progress = jdbc.update("DELETE FROM reading_progress WHERE user_id = ?", userId);
        return new int[]{reviewItems, attempts, favorites, notes, progress};
    }

    private static NoteRow mapNote(java.sql.ResultSet rs, int rowNum) throws java.sql.SQLException {
        return new NoteRow(rs.getString("id"), rs.getString("object_type"),
                rs.getString("object_id"), rs.getString("text"),
                rs.getObject("created_at", OffsetDateTime.class),
                rs.getObject("updated_at", OffsetDateTime.class));
    }
}
