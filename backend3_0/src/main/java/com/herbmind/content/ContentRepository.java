package com.herbmind.content;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

/**
 * 内容库的只读查询口（M-07，docs/05 §10.3 阅读节）。
 * <p>本模块不写任何表：阅读进度归 M-12，内容写入归 M-05；
 * 这里只按标识取书、章、单元与提及项，并组装出处块所需的列。
 */
@Repository
public class ContentRepository {

    /** 出处块只接受书名、篇名、片段非空的行（docs/05 §5.7.1 第 2 关、BR-01）。 */
    private static final String SOURCE_COMPLETE =
            " AND btrim(b.name) <> '' AND btrim(c.name) <> '' AND btrim(u.display_text) <> ''";

    private final JdbcTemplate jdbc;

    public ContentRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record BookRow(String id, String name, String author, String dynasty,
                          String edition, String status) {
    }

    public record ChapterRow(String id, String bookId, String parentId, String name,
                             int level, int seq) {
    }

    public record UnitRow(String id, String bookId, String chapterId, int seq, String clauseNo,
                          String displayText, String sourceNature, boolean criteriaComplete,
                          String quotedFromBook, String quotedFromChapter, String quotedFromClause) {
    }

    public record MentionRow(String unitId, String formulaId, String name, boolean primary) {
    }

    /** 按章全文用：单元带上所属章名与层级，前端据此在连续正文里插小节标题（FR-824）。 */
    public record ChapterUnitRow(String id, String chapterId, String chapterName, int chapterLevel,
                                 int seq, String clauseNo, String displayText, String sourceNature,
                                 boolean criteriaComplete, String quotedFromBook,
                                 String quotedFromChapter, String quotedFromClause) {
    }

    public List<BookRow> findArchivedBooks() {
        return jdbc.query("SELECT id, name, author, dynasty, edition, status FROM book"
                        + " WHERE status = '已入库' ORDER BY created_at ASC, id",
                ContentRepository::mapBook);
    }

    public Optional<BookRow> findBook(String id) {
        List<BookRow> rows = jdbc.query(
                "SELECT id, name, author, dynasty, edition, status FROM book WHERE id = ?",
                ContentRepository::mapBook, id);
        return rows.stream().findFirst();
    }

    public List<ChapterRow> findChapters(String bookId) {
        return jdbc.query("SELECT id, book_id, parent_id, name, level, seq FROM chapter"
                        + " WHERE book_id = ? ORDER BY level ASC, seq ASC, id ASC",
                ContentRepository::mapChapter, bookId);
    }

    public Optional<ChapterRow> findChapter(String id) {
        List<ChapterRow> rows = jdbc.query(
                "SELECT id, book_id, parent_id, name, level, seq FROM chapter WHERE id = ?",
                ContentRepository::mapChapter, id);
        return rows.stream().findFirst();
    }

    public long countUnits(String chapterId) {
        Long total = jdbc.queryForObject("SELECT count(*) FROM content_unit u"
                + " JOIN book b ON b.id = u.book_id"
                + " JOIN chapter c ON c.id = u.chapter_id"
                + " WHERE u.chapter_id = ?" + SOURCE_COMPLETE, Long.class, chapterId);
        return total == null ? 0L : total;
    }

    public List<UnitRow> findUnits(String chapterId, int limit, long offset) {
        return jdbc.query("SELECT u.id, u.book_id, u.chapter_id, u.seq, u.clause_no, u.display_text,"
                        + " u.source_nature, u.criteria_complete, u.quoted_from_book,"
                        + " u.quoted_from_chapter, u.quoted_from_clause"
                        + " FROM content_unit u"
                        + " JOIN book b ON b.id = u.book_id"
                        + " JOIN chapter c ON c.id = u.chapter_id"
                        + " WHERE u.chapter_id = ?" + SOURCE_COMPLETE
                        + " ORDER BY u.seq ASC, u.id ASC LIMIT ? OFFSET ?",
                ContentRepository::mapUnit, chapterId, limit, offset);
    }

    /**
     * 按章取全文（FR-824）：该章与全部下级章的单元，按"先本章、再各子章（先序）"的顺序连续返回。
     * <p>阅读页要的是一本可以连着读的书，不是一页 40 段的表格；分页端点保留给需要小批量的调用方。
     * {@code path} 是递归过程中累积的 seq 数组，用它排序即可得到先序，不必在 Java 里再拼树。
     */
    public List<ChapterUnitRow> findSubtreeUnits(String bookId, String chapterId) {
        return jdbc.query("WITH RECURSIVE sub AS ("
                        + " SELECT id, name, level, ARRAY[seq] AS path FROM chapter"
                        + " WHERE id = ? AND book_id = ?"
                        + " UNION ALL"
                        + " SELECT c.id, c.name, c.level, sub.path || c.seq FROM chapter c"
                        + " JOIN sub ON c.parent_id = sub.id)"
                        + " SELECT u.id, u.chapter_id, sub.name AS chapter_name, sub.level AS chapter_level,"
                        + " u.seq, u.clause_no, u.display_text, u.source_nature, u.criteria_complete,"
                        + " u.quoted_from_book, u.quoted_from_chapter, u.quoted_from_clause"
                        + " FROM content_unit u"
                        + " JOIN sub ON sub.id = u.chapter_id"
                        + " JOIN book b ON b.id = u.book_id"
                        + " WHERE btrim(b.name) <> '' AND btrim(sub.name) <> ''"
                        + " AND btrim(u.display_text) <> ''"
                        + " ORDER BY sub.path ASC, u.seq ASC, u.id ASC",
                ContentRepository::mapChapterUnit, chapterId, bookId);
    }

    /** 子树里的章数（含本章）：按章全文的口径说明用，不算单元。 */
    public int countSubtreeChapters(String bookId, String chapterId) {
        Integer n = jdbc.queryForObject("WITH RECURSIVE sub AS ("
                        + " SELECT id FROM chapter WHERE id = ? AND book_id = ?"
                        + " UNION ALL"
                        + " SELECT c.id FROM chapter c JOIN sub ON c.parent_id = sub.id)"
                        + " SELECT count(*) FROM sub",
                Integer.class, chapterId, bookId);
        return n == null ? 0 : n;
    }

    public Optional<UnitRow> findUnit(String id) {        List<UnitRow> rows = jdbc.query("SELECT id, book_id, chapter_id, seq, clause_no, display_text,"
                        + " source_nature, criteria_complete, quoted_from_book,"
                        + " quoted_from_chapter, quoted_from_clause FROM content_unit WHERE id = ?",
                ContentRepository::mapUnit, id);
        return rows.stream().findFirst();
    }

    /** 一页内批量取提及项，避免按单元逐条查（docs/05 §15 的 N+1 约束）。 */
    public List<MentionRow> findMentions(Collection<String> unitIds) {
        if (unitIds.isEmpty()) {
            return List.of();
        }
        String placeholders = String.join(",", Collections.nCopies(unitIds.size(), "?"));
        return jdbc.query("SELECT m.unit_id, f.id AS formula_id, f.name AS formula_name,"
                        + " m.is_primary FROM mention m"
                        + " JOIN formula f ON f.id = m.formula_id"
                        + " WHERE m.unit_id IN (" + placeholders + ")"
                        + " ORDER BY m.unit_id ASC, m.is_primary DESC, f.name ASC, f.id ASC",
                ContentRepository::mapMention, unitIds.toArray());
    }

    private static BookRow mapBook(ResultSet rs, int rowNum) throws SQLException {
        return new BookRow(rs.getString("id"), rs.getString("name"), rs.getString("author"),
                rs.getString("dynasty"), rs.getString("edition"), rs.getString("status"));
    }

    private static ChapterRow mapChapter(ResultSet rs, int rowNum) throws SQLException {
        return new ChapterRow(rs.getString("id"), rs.getString("book_id"), rs.getString("parent_id"),
                rs.getString("name"), rs.getInt("level"), rs.getInt("seq"));
    }

    private static UnitRow mapUnit(ResultSet rs, int rowNum) throws SQLException {
        return new UnitRow(rs.getString("id"), rs.getString("book_id"), rs.getString("chapter_id"),
                rs.getInt("seq"), rs.getString("clause_no"), rs.getString("display_text"),
                rs.getString("source_nature"), rs.getBoolean("criteria_complete"),
                rs.getString("quoted_from_book"), rs.getString("quoted_from_chapter"),
                rs.getString("quoted_from_clause"));
    }

    private static MentionRow mapMention(ResultSet rs, int rowNum) throws SQLException {
        return new MentionRow(rs.getString("unit_id"), rs.getString("formula_id"),
                rs.getString("formula_name"), rs.getBoolean("is_primary"));
    }

    private static ChapterUnitRow mapChapterUnit(ResultSet rs, int rowNum) throws SQLException {
        return new ChapterUnitRow(rs.getString("id"), rs.getString("chapter_id"),
                rs.getString("chapter_name"), rs.getInt("chapter_level"), rs.getInt("seq"),
                rs.getString("clause_no"), rs.getString("display_text"), rs.getString("source_nature"),
                rs.getBoolean("criteria_complete"), rs.getString("quoted_from_book"),
                rs.getString("quoted_from_chapter"), rs.getString("quoted_from_clause"));
    }
}
