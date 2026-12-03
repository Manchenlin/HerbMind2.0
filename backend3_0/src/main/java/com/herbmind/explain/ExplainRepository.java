package com.herbmind.explain;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

/**
 * 解释链的只读查询口（M-10，docs/05 §10.3「提问与缺口」、§19.5）。
 * <p>与检索链的差别只有一处：出处不全的单元**不在这里剔除**，要交给服务层判定 R7 并写
 * {@code data_defect}。检索链直接不返回这类单条，解释链必须看见它们才能区分
 * "查不到"（缺口）与"内容在库但出处缺失"（数据缺陷）。
 * <p>本类不写任何表。
 */
@Repository
public class ExplainRepository {

    private static final String UNIT_BASE =
            "SELECT u.id AS unit_id, u.book_id, b.name AS book_name, b.status AS book_status,"
                    + " c.name AS chapter_name, u.clause_no, u.display_text, u.source_nature,"
                    + " u.quoted_from_book, u.quoted_from_chapter, u.quoted_from_clause"
                    + " FROM content_unit u"
                    + " JOIN book b ON b.id = u.book_id"
                    + " LEFT JOIN chapter c ON c.id = u.chapter_id";

    private final JdbcTemplate jdbc;

    public ExplainRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record EvidenceUnit(String unitId, String bookId, String bookName, String bookStatus,
                               String chapterName, String clauseNo, String displayText,
                               String sourceNature, String quotedBook, String quotedChapter,
                               String quotedClause) {
    }

    public Optional<EvidenceUnit> findUnit(String unitId) {
        return jdbc.query(UNIT_BASE + " WHERE u.id = ?", ExplainRepository::mapUnit, unitId)
                .stream().findFirst();
    }

    public Optional<String> bookStatus(String bookId) {
        return jdbc.query("SELECT status FROM book WHERE id = ?",
                (rs, i) -> rs.getString("status"), bookId).stream().findFirst();
    }

    /** 问题文本里出现的方名与别名（归一值包含匹配，不做相似度，BR-12）。长名优先。 */
    public List<String> findFormulaKeys(String normalizedQuestion, int limit) {
        return jdbc.query("SELECT key FROM ("
                        + " SELECT f.norm_name AS key FROM formula f"
                        + "  WHERE length(f.norm_name) >= 2 AND ? LIKE '%' || f.norm_name || '%'"
                        + " UNION"
                        + " SELECT a.norm_alias AS key FROM formula_alias a"
                        + "  WHERE length(a.norm_alias) >= 2 AND ? LIKE '%' || a.norm_alias || '%'"
                        + ") k ORDER BY length(key) DESC, key ASC LIMIT ?",
                (rs, i) -> rs.getString("key"), normalizedQuestion, normalizedQuestion, limit);
    }

    /** 问题文本里出现的药味与异名（归一值包含匹配）。 */
    public List<String> findHerbKeys(String normalizedQuestion, int limit) {
        return jdbc.query("SELECT key FROM ("
                        + " SELECT h.norm_name AS key FROM herb h"
                        + "  WHERE length(h.norm_name) >= 2 AND ? LIKE '%' || h.norm_name || '%'"
                        + " UNION"
                        + " SELECT a.norm_alias AS key FROM herb_alias a"
                        + "  WHERE length(a.norm_alias) >= 2 AND ? LIKE '%' || a.norm_alias || '%'"
                        + ") k ORDER BY length(key) DESC, key ASC LIMIT ?",
                (rs, i) -> rs.getString("key"), normalizedQuestion, normalizedQuestion, limit);
    }

    /** 方名命中：取该方 primary 记载所在的单元；性质过滤与检索链一致。 */
    public List<EvidenceUnit> findUnitsByFormulaKeys(Collection<String> keys, int limit) {
        if (keys.isEmpty()) {
            return List.of();
        }
        List<String> list = new ArrayList<>(keys);
        String placeholders = String.join(",", Collections.nCopies(list.size(), "?"));
        String sql = UNIT_BASE
                + " WHERE b.status = '已入库'"
                + "   AND u.source_nature IS NOT NULL AND u.source_nature <> '其他（非正文）'"
                + "   AND EXISTS (SELECT 1 FROM mention m JOIN formula f ON f.id = m.formula_id"
                + "     WHERE m.unit_id = u.id AND m.is_primary"
                + "       AND (f.norm_name IN (" + placeholders + ")"
                + "         OR EXISTS (SELECT 1 FROM formula_alias a WHERE a.formula_id = f.id"
                + "           AND a.norm_alias IN (" + placeholders + "))))"
                + " ORDER BY b.name ASC, c.seq ASC, u.seq ASC, u.id ASC LIMIT ?";
        List<Object> args = new ArrayList<>(list);
        args.addAll(list);
        args.add(limit);
        return jdbc.query(sql, ExplainRepository::mapUnit, args.toArray());
    }

    /** 关键词命中：{@code norm_text} 子串，排除非正文与性质未确认的单元（同 §19.3）。 */
    public List<EvidenceUnit> findUnitsByKeyword(String normKey, String bookId, int limit) {
        StringBuilder sql = new StringBuilder(UNIT_BASE)
                .append(" WHERE b.status = '已入库'")
                .append("   AND u.norm_text LIKE '%' || ? || '%'")
                .append("   AND u.source_nature IS NOT NULL AND u.source_nature <> '其他（非正文）'");
        List<Object> args = new ArrayList<>(List.of(normKey));
        if (bookId != null && !bookId.isBlank()) {
            sql.append(" AND u.book_id = ?");
            args.add(bookId);
        }
        sql.append(" ORDER BY b.name ASC, c.seq ASC, u.seq ASC, u.id ASC LIMIT ?");
        args.add(limit);
        return jdbc.query(sql.toString(), ExplainRepository::mapUnit, args.toArray());
    }

    private static EvidenceUnit mapUnit(ResultSet rs, int rowNum) throws SQLException {
        return new EvidenceUnit(rs.getString("unit_id"), rs.getString("book_id"),
                rs.getString("book_name"), rs.getString("book_status"),
                rs.getString("chapter_name"), rs.getString("clause_no"),
                rs.getString("display_text"), rs.getString("source_nature"),
                rs.getString("quoted_from_book"), rs.getString("quoted_from_chapter"),
                rs.getString("quoted_from_clause"));
    }
}
