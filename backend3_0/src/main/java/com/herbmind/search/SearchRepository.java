package com.herbmind.search;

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
 * 检索链的只读查询口（M-08，docs/05 §11.3、§19.3）。
 * <p>三条硬口径写进 SQL，而不是靠调用方记得加条件：
 * <ul>
 *   <li>只取 {@code book.status='已入库'} 的书，半成品不进检索；</li>
 *   <li>出处块的书名、篇名、片段必须非空，缺一项的单条不返回（BR-01）；</li>
 *   <li>实体走归一值等值，关键词只对 {@code norm_text} 做 {@code LIKE}（不用相似度）。</li>
 * </ul>
 * <p>本类不写任何表。
 */
@Repository
public class SearchRepository {

    /** 方剂命中的出处：取该方第一条"记载"（{@code is_primary}）且出处完整的典籍原文。 */
    private static final String FORMULA_HIT_BASE =
            "SELECT f.id, f.book_id, b.name AS book_name, f.name AS formula_name,"
                    + " s.chapter_name, s.clause_no, s.quoted_from_book,"
                    + " s.quoted_from_chapter, s.quoted_from_clause"
                    + " FROM formula f"
                    + " JOIN book b ON b.id = f.book_id AND b.status = '已入库'"
                    + " AND btrim(b.name) <> ''"
                    + " JOIN LATERAL ("
                    + "   SELECT c.name AS chapter_name, u.clause_no, u.quoted_from_book,"
                    + "          u.quoted_from_chapter, u.quoted_from_clause"
                    + "   FROM mention m"
                    + "   JOIN content_unit u ON u.id = m.unit_id"
                    + "   JOIN chapter c ON c.id = u.chapter_id"
                    + "   WHERE m.formula_id = f.id AND m.is_primary"
                    + "     AND u.source_nature = '典籍原文'"
                    + "     AND btrim(u.display_text) <> '' AND btrim(c.name) <> ''"
                    + "   ORDER BY u.seq ASC, u.id ASC LIMIT 1"
                    + " ) s ON true";

    private final JdbcTemplate jdbc;

    public SearchRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record BookRow(String id, String name, String status) {
    }

    public record HerbRow(String id, String name) {
    }

    public record FormulaMeta(String id, String bookId, String bookName, String bookStatus,
                              String name, String normName) {
    }

    public record FormulaHit(String id, String bookId, String bookName, String name,
                             String chapterName, String clauseNo, String quotedBook,
                             String quotedChapter, String quotedClause) {
    }

    public record CompositionRow(String formulaId, String herbId, String herbName, String dosageText) {
    }

    public record CitationRow(String formulaId, String unitId, String displayText, String bookName,
                              String chapterName, String clauseNo, String quotedBook,
                              String quotedChapter, String quotedClause) {
    }

    public record CaseRow(String caseId, String unitId, String bookId, String bookName, String bookStatus,
                          String chapterName, String displayText, String sourceNature, String clauseNo,
                          String quotedBook, String quotedChapter, String quotedClause) {
    }

    public record CaseFormulaRow(String caseId, String formulaId, String formulaName) {
    }

    public record UnitHit(String unitId, String displayText, String sourceNature, String bookName,
                          String chapterName, String clauseNo, String quotedBook,
                          String quotedChapter, String quotedClause) {
    }

    public Optional<BookRow> findBook(String id) {
        return jdbc.query("SELECT id, name, status FROM book WHERE id = ?",
                        (rs, i) -> new BookRow(rs.getString("id"), rs.getString("name"),
                                rs.getString("status")), id)
                .stream().findFirst();
    }

    /** 药味按标准名或异名等值命中；多条命中时取字典序第一条（首版不做相似度，BR-12）。 */
    public Optional<HerbRow> findHerb(String normKey) {
        return jdbc.query("SELECT h.id, h.name FROM herb h"
                        + " WHERE h.norm_name = ? OR EXISTS (SELECT 1 FROM herb_alias a"
                        + "   WHERE a.herb_id = h.id AND a.norm_alias = ?)"
                        + " ORDER BY h.name ASC, h.id ASC LIMIT 1",
                (rs, i) -> new HerbRow(rs.getString("id"), rs.getString("name")),
                normKey, normKey).stream().findFirst();
    }

    public Optional<FormulaMeta> findFormulaMeta(String id) {
        return jdbc.query("SELECT f.id, f.book_id, b.name AS book_name, b.status AS book_status,"
                        + " f.name AS formula_name, f.norm_name"
                        + " FROM formula f JOIN book b ON b.id = f.book_id WHERE f.id = ?",
                (rs, i) -> new FormulaMeta(rs.getString("id"), rs.getString("book_id"),
                        rs.getString("book_name"), rs.getString("book_status"),
                        rs.getString("formula_name"), rs.getString("norm_name")), id)
                .stream().findFirst();
    }

    /** 方名或别名等值命中；{@code bookId} 为空时不限书。 */
    public List<FormulaHit> findFormulasByName(String normKey, String bookId, int limit) {
        StringBuilder sql = new StringBuilder(FORMULA_HIT_BASE)
                .append(" WHERE (f.norm_name = ? OR EXISTS (SELECT 1 FROM formula_alias a")
                .append("   WHERE a.formula_id = f.id AND a.norm_alias = ?))");
        List<Object> args = new ArrayList<>(List.of(normKey, normKey));
        if (bookId != null) {
            sql.append(" AND f.book_id = ?");
            args.add(bookId);
        }
        sql.append(" ORDER BY b.name ASC, f.name ASC, f.id ASC LIMIT ?");
        args.add(limit);
        return jdbc.query(sql.toString(), SearchRepository::mapFormulaHit, args.toArray());
    }

    /** 其他典籍里同名（归一值相同）的方剂，用于方剂详情并列差异（FR-302）。 */
    public List<FormulaHit> findFormulasByNormName(String normName, String excludeId) {
        return jdbc.query(FORMULA_HIT_BASE
                        + " WHERE f.norm_name = ? AND f.id <> ?"
                        + " ORDER BY b.name ASC, f.id ASC",
                SearchRepository::mapFormulaHit, normName, excludeId);
    }

    /** 药味（标准名或异名）反查方剂，每条结果带一条完整出处。 */
    public List<FormulaHit> findFormulasByHerb(String normKey, int limit) {
        return jdbc.query(FORMULA_HIT_BASE
                        + " WHERE f.id IN (SELECT fh.formula_id FROM formula_herb fh"
                        + "   JOIN herb h ON h.id = fh.herb_id WHERE h.norm_name = ?"
                        + "   OR EXISTS (SELECT 1 FROM herb_alias a WHERE a.herb_id = h.id"
                        + "     AND a.norm_alias = ?))"
                        + " ORDER BY b.name ASC, f.name ASC, f.id ASC LIMIT ?",
                SearchRepository::mapFormulaHit, normKey, normKey, limit);
    }

    public List<CompositionRow> findComposition(Collection<String> formulaIds) {
        if (formulaIds.isEmpty()) {
            return List.of();
        }
        String placeholders = String.join(",", Collections.nCopies(formulaIds.size(), "?"));
        return jdbc.query("SELECT fh.formula_id, h.id AS herb_id, h.name AS herb_name, fh.dosage_text"
                        + " FROM formula_herb fh JOIN herb h ON h.id = fh.herb_id"
                        + " WHERE fh.formula_id IN (" + placeholders + ")"
                        + " ORDER BY fh.formula_id ASC, fh.seq ASC, h.name ASC, h.id ASC",
                SearchRepository::mapComposition, formulaIds.toArray());
    }

    /** 出处条文：只认 {@code is_primary} 且性质为典籍原文的单元（BR-04、FR-302）。 */
    public List<CitationRow> findPrimaryCitations(Collection<String> formulaIds) {
        if (formulaIds.isEmpty()) {
            return List.of();
        }
        String placeholders = String.join(",", Collections.nCopies(formulaIds.size(), "?"));
        return jdbc.query("SELECT m.formula_id, u.id AS unit_id, u.display_text, b.name AS book_name,"
                        + " c.name AS chapter_name, u.clause_no, u.quoted_from_book,"
                        + " u.quoted_from_chapter, u.quoted_from_clause"
                        + " FROM mention m"
                        + " JOIN content_unit u ON u.id = m.unit_id"
                        + " JOIN chapter c ON c.id = u.chapter_id"
                        + " JOIN book b ON b.id = u.book_id AND b.status = '已入库'"
                        + " WHERE m.formula_id IN (" + placeholders + ")"
                        + "   AND m.is_primary AND u.source_nature = '典籍原文'"
                        + "   AND btrim(b.name) <> '' AND btrim(u.display_text) <> ''"
                        + "   AND btrim(c.name) <> ''"
                        + " ORDER BY m.formula_id ASC, u.seq ASC, u.id ASC",
                SearchRepository::mapCitation, formulaIds.toArray());
    }

    public Optional<CaseRow> findCase(String id) {
        return jdbc.query("SELECT cr.id AS case_id, u.id AS unit_id, b.id AS book_id,"
                        + " b.name AS book_name, b.status AS book_status, c.name AS chapter_name,"
                        + " u.display_text, u.source_nature, u.clause_no, u.quoted_from_book,"
                        + " u.quoted_from_chapter, u.quoted_from_clause"
                        + " FROM case_record cr"
                        + " JOIN content_unit u ON u.id = cr.unit_id"
                        + " JOIN chapter c ON c.id = u.chapter_id"
                        + " JOIN book b ON b.id = u.book_id"
                        + " WHERE cr.id = ?",
                SearchRepository::mapCase, id).stream().findFirst();
    }

    /** 某方的相关医案：只列已入库且出处完整的；性质不是"医案"的按数据缺陷剔除。 */
    public List<CaseRow> findCasesByFormula(String formulaId, int limit) {
        return jdbc.query("SELECT cr.id AS case_id, u.id AS unit_id, b.id AS book_id,"
                        + " b.name AS book_name, b.status AS book_status, c.name AS chapter_name,"
                        + " u.display_text, u.source_nature, u.clause_no, u.quoted_from_book,"
                        + " u.quoted_from_chapter, u.quoted_from_clause"
                        + " FROM case_formula cf"
                        + " JOIN case_record cr ON cr.id = cf.case_id"
                        + " JOIN content_unit u ON u.id = cr.unit_id"
                        + " JOIN chapter c ON c.id = u.chapter_id"
                        + " JOIN book b ON b.id = u.book_id"
                        + " WHERE cf.formula_id = ? AND b.status = '已入库'"
                        + "   AND u.source_nature = '医案'"
                        + "   AND btrim(b.name) <> '' AND btrim(u.display_text) <> ''"
                        + "   AND btrim(c.name) <> ''"
                        + " ORDER BY b.name ASC, c.seq ASC, u.seq ASC, cr.id ASC LIMIT ?",
                SearchRepository::mapCase, formulaId, limit);
    }

    public List<CaseFormulaRow> findCaseFormulas(Collection<String> caseIds) {
        if (caseIds.isEmpty()) {
            return List.of();
        }
        String placeholders = String.join(",", Collections.nCopies(caseIds.size(), "?"));
        return jdbc.query("SELECT cf.case_id, f.id AS formula_id, f.name AS formula_name"
                        + " FROM case_formula cf JOIN formula f ON f.id = cf.formula_id"
                        + " WHERE cf.case_id IN (" + placeholders + ")"
                        + " ORDER BY cf.case_id ASC, f.name ASC, f.id ASC",
                (rs, i) -> new CaseFormulaRow(rs.getString("case_id"), rs.getString("formula_id"),
                        rs.getString("formula_name")), caseIds.toArray());
    }

    /** 关键词站内查找：{@code norm_text} 子串命中（pg_trgm 加速），不算相似度。 */
    public List<UnitHit> searchUnits(String normKey, String bookId, int limit) {
        StringBuilder sql = new StringBuilder("SELECT u.id AS unit_id, u.display_text,"
                + " u.source_nature, b.name AS book_name, c.name AS chapter_name, u.clause_no,"
                + " u.quoted_from_book, u.quoted_from_chapter, u.quoted_from_clause"
                + " FROM content_unit u"
                + " JOIN chapter c ON c.id = u.chapter_id"
                + " JOIN book b ON b.id = u.book_id AND b.status = '已入库'"
                + " WHERE u.norm_text LIKE '%' || ? || '%'"
                + "   AND u.source_nature IS NOT NULL"
                + "   AND u.source_nature <> '其他（非正文）'"
                + "   AND btrim(b.name) <> '' AND btrim(u.display_text) <> ''"
                + "   AND btrim(c.name) <> ''");
        List<Object> args = new ArrayList<>(List.of(normKey));
        if (bookId != null) {
            sql.append(" AND u.book_id = ?");
            args.add(bookId);
        }
        sql.append(" ORDER BY b.name ASC, c.seq ASC, u.seq ASC, u.id ASC LIMIT ?");
        args.add(limit);
        return jdbc.query(sql.toString(), SearchRepository::mapUnitHit, args.toArray());
    }

    /** 医案关键词检索：正文来自 {@code content_unit}，命中条件与原文检索同一口径。 */
    public List<CaseRow> searchCases(String normKey, String bookId, int limit) {
        StringBuilder sql = new StringBuilder("SELECT cr.id AS case_id, u.id AS unit_id,"
                + " b.id AS book_id, b.name AS book_name, b.status AS book_status,"
                + " c.name AS chapter_name, u.display_text, u.source_nature, u.clause_no,"
                + " u.quoted_from_book, u.quoted_from_chapter, u.quoted_from_clause"
                + " FROM case_record cr"
                + " JOIN content_unit u ON u.id = cr.unit_id"
                + " JOIN chapter c ON c.id = u.chapter_id"
                + " JOIN book b ON b.id = u.book_id AND b.status = '已入库'"
                + " WHERE u.norm_text LIKE '%' || ? || '%' AND u.source_nature = '医案'"
                + "   AND btrim(b.name) <> '' AND btrim(u.display_text) <> ''"
                + "   AND btrim(c.name) <> ''");
        List<Object> args = new ArrayList<>(List.of(normKey));
        if (bookId != null) {
            sql.append(" AND u.book_id = ?");
            args.add(bookId);
        }
        sql.append(" ORDER BY b.name ASC, u.seq ASC, cr.id ASC LIMIT ?");
        args.add(limit);
        return jdbc.query(sql.toString(), SearchRepository::mapCase, args.toArray());
    }

    private static FormulaHit mapFormulaHit(ResultSet rs, int rowNum) throws SQLException {
        return new FormulaHit(rs.getString("id"), rs.getString("book_id"),
                rs.getString("book_name"), rs.getString("formula_name"),
                rs.getString("chapter_name"), rs.getString("clause_no"),
                rs.getString("quoted_from_book"), rs.getString("quoted_from_chapter"),
                rs.getString("quoted_from_clause"));
    }

    private static CompositionRow mapComposition(ResultSet rs, int rowNum) throws SQLException {
        return new CompositionRow(rs.getString("formula_id"), rs.getString("herb_id"),
                rs.getString("herb_name"), rs.getString("dosage_text"));
    }

    private static CitationRow mapCitation(ResultSet rs, int rowNum) throws SQLException {
        return new CitationRow(rs.getString("formula_id"), rs.getString("unit_id"),
                rs.getString("display_text"), rs.getString("book_name"),
                rs.getString("chapter_name"), rs.getString("clause_no"),
                rs.getString("quoted_from_book"), rs.getString("quoted_from_chapter"),
                rs.getString("quoted_from_clause"));
    }

    private static CaseRow mapCase(ResultSet rs, int rowNum) throws SQLException {
        return new CaseRow(rs.getString("case_id"), rs.getString("unit_id"),
                rs.getString("book_id"), rs.getString("book_name"), rs.getString("book_status"),
                rs.getString("chapter_name"), rs.getString("display_text"),
                rs.getString("source_nature"), rs.getString("clause_no"),
                rs.getString("quoted_from_book"), rs.getString("quoted_from_chapter"),
                rs.getString("quoted_from_clause"));
    }

    private static UnitHit mapUnitHit(ResultSet rs, int rowNum) throws SQLException {
        return new UnitHit(rs.getString("unit_id"), rs.getString("display_text"),
                rs.getString("source_nature"), rs.getString("book_name"),
                rs.getString("chapter_name"), rs.getString("clause_no"),
                rs.getString("quoted_from_book"), rs.getString("quoted_from_chapter"),
                rs.getString("quoted_from_clause"));
    }
}
