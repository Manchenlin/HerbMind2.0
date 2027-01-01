package com.herbmind.exercise;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

/**
 * 练习链的数据访问（M-09，docs/05 §19.1、§19.4）。
 * <p>候选筛选的条件直接写在 SQL 里，不靠调用方记得加：
 * <ul>
 *   <li>选择题只取 {@code 典籍原文 ∧ criteria_complete ∧ 书名篇名非空 ∧ primary 提及恰 1 条}；</li>
 *   <li>组成匹配要求 {@code formula_herb ≥ 2 味} 且该方有 primary 典籍原文记载；</li>
 *   <li>类方比较要求同书两方都有 primary 记载且组成集合不同；</li>
 *   <li>候选一律按稳定键排序，不用随机数（§19.1.4）。</li>
 * </ul>
 * 本类只写 {@code question} 与 {@code question_unit}，作答与复习条目走 M-12 的写入口。
 */
@Repository
public class ExerciseRepository {

    /** 题目行的统一投影：书目经 question.book_id 直连（导入题）或经 question_unit 反查（生成题）。 */
    private static final String QUESTION_SELECT =
            "SELECT q.id, q.type, q.stem, q.options::text AS options, q.answer_key,"
                    + " q.invalidated_at, q.book_id, b.name AS book_name"
                    + " FROM question q LEFT JOIN book b ON b.id = q.book_id";

    private static final String ARCHIVED = "已入库";

    /**
     * "这条复习条目还该不该出现在今日到期里"：指向的单元／题目必须还在。
     * <p>单元型条目只校验单元存在——题被下架或从没出过时，{@code ExerciseService} 会就地补一道
     * （FR-409），所以不能按"有没有有效题"过滤，否则补题根本没机会执行；
     * 题干型条目（导入题）没有补题余地，下架即视为不可复习。
     * 真正的孤儿（书被删、单元已不存在）由这一条挡掉，避免"角标 5 条、点开全是空卡"（D-108）。
     */
    private static final String ANSWERABLE =
            " AND ((r.object_type = 'content_unit' AND EXISTS ("
                    + "   SELECT 1 FROM content_unit cu WHERE cu.id = r.object_id))"
                    + " OR (r.object_type = 'question' AND EXISTS ("
                    + "   SELECT 1 FROM question q WHERE q.id = r.object_id"
                    + "   AND q.invalidated_at IS NULL)))";
    private static final String CHAPTER_CTE =
            "WITH RECURSIVE sub AS (SELECT id FROM chapter WHERE id = ?"
                    + " UNION ALL SELECT c.id FROM chapter c JOIN sub ON c.parent_id = sub.id) ";

    /** 方剂的 primary 典籍原文记载，{@code alias} 是外层方剂表别名（f／a／b）。 */
    private static String citation(String alias) {
        return "SELECT u.id AS unit_id, u.chapter_id,"
                + " c.name AS chapter_name, u.display_text, u.clause_no, u.quoted_from_book,"
                + " u.quoted_from_chapter, u.quoted_from_clause"
                + " FROM mention m"
                + " JOIN content_unit u ON u.id = m.unit_id"
                + " JOIN chapter c ON c.id = u.chapter_id"
                + " WHERE m.formula_id = " + alias + ".id"
                + "   AND m.is_primary AND u.source_nature = '典籍原文'"
                + "   AND btrim(u.display_text) <> '' AND btrim(c.name) <> ''"
                + " ORDER BY u.seq ASC, u.id ASC LIMIT 1";
    }

    private final JdbcTemplate jdbc;

    public ExerciseRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record BookRow(String id, String name, String status) {
    }

    public record ChapterRow(String id, String bookId) {
    }

    public record FormulaRow(String id, String bookId, String status) {
    }

    public record ChoiceCandidate(String unitId, String bookId, String bookName, String chapterId,
                                  String chapterName, int seq, String displayText, String clauseNo,
                                  String quotedBook, String quotedChapter, String quotedClause,
                                  String formulaId, String formulaName, String formulaNormName) {
    }

    public record FormulaCandidate(String formulaId, String bookId, String bookName, String name,
                                   String normName, String unitId, String chapterId,
                                   String chapterName, String displayText, String clauseNo,
                                   String quotedBook, String quotedChapter, String quotedClause) {
    }

    public record FormulaSide(String formulaId, String name, String normName, String unitId,
                              String chapterId, String chapterName, String displayText,
                              String clauseNo, String quotedBook, String quotedChapter,
                              String quotedClause) {
    }

    public record PairCandidate(String bookId, String bookName, FormulaSide a, FormulaSide b) {
    }

    public record HerbRow(String formulaId, String herbId, String name, String normName,
                          String dosageText, int seq) {
    }

    public record FormulaOption(String id, String name, String normName) {
    }

    public record QuestionRow(String id, String type, String stem, String options, String answerKey,
                              OffsetDateTime invalidatedAt, String bookId, String bookName) {
    }

    public record QuestionUnitRow(String unitId, String displayText, String bookName,
                                  String chapterName, String clauseNo, String quotedBook,
                                  String quotedChapter, String quotedClause) {
    }

    public record ReviewRow(String id, String objectType, String objectId, int intervalIndex,
                            OffsetDateTime dueAt) {
    }

    public record WrongRow(String questionId, String type, String stem, OffsetDateTime lastWrongAt,
                           long wrongCount, String unitId, String displayText, String bookName,
                           String chapterName, String clauseNo, String quotedBook,
                           String quotedChapter, String quotedClause) {
    }

    public Optional<BookRow> findBook(String id) {
        return jdbc.query("SELECT id, name, status FROM book WHERE id = ?",
                (rs, i) -> new BookRow(rs.getString("id"), rs.getString("name"),
                        rs.getString("status")), id).stream().findFirst();
    }

    public Optional<ChapterRow> findChapter(String id) {
        return jdbc.query("SELECT id, book_id FROM chapter WHERE id = ?",
                (rs, i) -> new ChapterRow(rs.getString("id"), rs.getString("book_id")), id)
                .stream().findFirst();
    }

    public Optional<FormulaRow> findFormula(String id) {
        return jdbc.query("SELECT f.id, f.book_id, b.status FROM formula f"
                        + " JOIN book b ON b.id = f.book_id WHERE f.id = ?",
                (rs, i) -> new FormulaRow(rs.getString("id"), rs.getString("book_id"),
                        rs.getString("status")), id).stream().findFirst();
    }

    public boolean typeEnabled(String code) {
        return jdbc.query("SELECT code FROM question_type WHERE code = ? AND enabled = true",
                (rs, i) -> rs.getString("code"), code).stream().findFirst().isPresent();
    }

    /**
     * 选择题候选的公共 SELECT：一个单元恰有一条 primary 提及的典籍原文。
     * <p>按范围取（列表）与按单元取（复习补题）共用，避免两处口径漂移。
     */
    private static final String CHOICE_SELECT =
            "SELECT u.id AS unit_id, u.book_id, b.name AS book_name, u.chapter_id,"
                    + " c.name AS chapter_name, u.seq, u.display_text, u.clause_no,"
                    + " u.quoted_from_book, u.quoted_from_chapter, u.quoted_from_clause,"
                    + " f.id AS formula_id, f.name AS formula_name, f.norm_name AS formula_norm_name"
                    + " FROM content_unit u"
                    + " JOIN book b ON b.id = u.book_id AND b.status = '" + ARCHIVED
                    + "' AND btrim(b.name) <> ''"
                    + " JOIN chapter c ON c.id = u.chapter_id AND btrim(c.name) <> ''"
                    + " JOIN mention m ON m.unit_id = u.id AND m.is_primary"
                    + " JOIN formula f ON f.id = m.formula_id"
                    + " WHERE u.source_nature = '典籍原文' AND u.criteria_complete"
                    + " AND btrim(u.display_text) <> ''"
                    + " AND (SELECT count(*) FROM mention m2"
                    + "      WHERE m2.unit_id = u.id AND m2.is_primary) = 1";

    /** 选择题候选：一个单元恰有一条 primary 提及的典籍原文。 */
    public List<ChoiceCandidate> findChoiceCandidates(String bookId, String chapterId,
                                                      String formulaId, int limit) {
        StringBuilder sql = new StringBuilder();
        List<Object> args = new ArrayList<>();
        if (chapterId != null) {
            sql.append(CHAPTER_CTE);
            args.add(chapterId);
        }
        sql.append(CHOICE_SELECT);
        if (bookId != null) {
            sql.append(" AND u.book_id = ?");
            args.add(bookId);
        }
        if (chapterId != null) {
            sql.append(" AND u.chapter_id IN (SELECT id FROM sub)");
        }
        if (formulaId != null) {
            sql.append(" AND f.id = ?");
            args.add(formulaId);
        }
        sql.append(" ORDER BY u.book_id ASC, u.chapter_id ASC, u.seq ASC, u.id ASC LIMIT ?");
        args.add(limit);
        return jdbc.query(sql.toString(), ExerciseRepository::mapChoice, args.toArray());
    }

    /** 组成匹配候选：组成 ≥ 2 味且有 primary 典籍原文记载的方剂。 */
    public List<FormulaCandidate> findCompositionCandidates(String bookId, String chapterId,
                                                            String formulaId, int limit) {
        StringBuilder sql = new StringBuilder();
        List<Object> args = new ArrayList<>();
        if (chapterId != null) {
            sql.append(CHAPTER_CTE);
            args.add(chapterId);
        }
        sql.append("SELECT f.id, f.book_id, b.name AS book_name, f.name, f.norm_name,")
                .append(" s.unit_id, s.chapter_id, s.chapter_name, s.display_text, s.clause_no,")
                .append(" s.quoted_from_book, s.quoted_from_chapter, s.quoted_from_clause")
                .append(" FROM formula f")
                .append(" JOIN book b ON b.id = f.book_id AND b.status = '").append(ARCHIVED)
                .append("' AND btrim(b.name) <> ''")
                .append(" JOIN LATERAL (").append(citation("f")).append(") s ON true")
                .append(" WHERE (SELECT count(*) FROM formula_herb fh")
                .append("      WHERE fh.formula_id = f.id) >= 2");
        if (bookId != null) {
            sql.append(" AND f.book_id = ?");
            args.add(bookId);
        }
        if (chapterId != null) {
            sql.append(" AND s.chapter_id IN (SELECT id FROM sub)");
        }
        if (formulaId != null) {
            sql.append(" AND f.id = ?");
            args.add(formulaId);
        }
        sql.append(" ORDER BY f.norm_name ASC, f.id ASC LIMIT ?");
        args.add(limit);
        return jdbc.query(sql.toString(), ExerciseRepository::mapFormula, args.toArray());
    }

    /**
     * 指定单元的选择题候选（复习补题用，FR-409）：口径与 {@link #findChoiceCandidates} 一致，
     * 只是把范围锁到一个单元上。补出来的题必须挂这个单元作依据，否则作答推进的是别的单元的档位。
     */
    public Optional<ChoiceCandidate> findChoiceCandidateForUnit(String unitId) {
        return jdbc.query(CHOICE_SELECT + " AND u.id = ? LIMIT 1",
                ExerciseRepository::mapChoice, unitId).stream().findFirst();
    }

    /** 指定单元的组成匹配候选（复习补题用）：该单元 primary 提及的方剂且组成 ≥ 2 味。 */
    public Optional<FormulaCandidate> findCompositionCandidateForUnit(String unitId) {
        return jdbc.query("SELECT f.id, f.book_id, b.name AS book_name, f.name, f.norm_name,"
                        + " u.id AS unit_id, u.chapter_id, c.name AS chapter_name,"
                        + " u.display_text, u.clause_no, u.quoted_from_book,"
                        + " u.quoted_from_chapter, u.quoted_from_clause"
                        + " FROM content_unit u"
                        + " JOIN book b ON b.id = u.book_id AND b.status = '" + ARCHIVED
                        + "' AND btrim(b.name) <> ''"
                        + " JOIN chapter c ON c.id = u.chapter_id AND btrim(c.name) <> ''"
                        + " JOIN mention m ON m.unit_id = u.id AND m.is_primary"
                        + " JOIN formula f ON f.id = m.formula_id"
                        + " WHERE u.id = ? AND u.source_nature = '典籍原文' AND u.criteria_complete"
                        + " AND btrim(u.display_text) <> ''"
                        + " AND (SELECT count(*) FROM formula_herb fh WHERE fh.formula_id = f.id) >= 2"
                        + " ORDER BY m.id ASC LIMIT 1",
                ExerciseRepository::mapFormula, unitId).stream().findFirst();
    }

    /** 类方比较候选：同书、双方都有 primary 记载、组成集合不同。 */
    public List<PairCandidate> findComparisonCandidates(String bookId, String chapterId,
                                                        String formulaId, int limit) {
        StringBuilder sql = new StringBuilder();
        List<Object> args = new ArrayList<>();
        if (chapterId != null) {
            sql.append(CHAPTER_CTE);
            args.add(chapterId);
        }
        sql.append("SELECT a.book_id, bk.name AS book_name,")
                .append(" a.id AS a_id, a.name AS a_name, a.norm_name AS a_norm,")
                .append(" sa.unit_id AS a_unit_id, sa.chapter_id AS a_chapter_id,")
                .append(" sa.chapter_name AS a_chapter_name, sa.display_text AS a_text,")
                .append(" sa.clause_no AS a_clause, sa.quoted_from_book AS a_qb,")
                .append(" sa.quoted_from_chapter AS a_qc, sa.quoted_from_clause AS a_qcl,")
                .append(" b.id AS b_id, b.name AS b_name, b.norm_name AS b_norm,")
                .append(" sb.unit_id AS b_unit_id, sb.chapter_id AS b_chapter_id,")
                .append(" sb.chapter_name AS b_chapter_name, sb.display_text AS b_text,")
                .append(" sb.clause_no AS b_clause, sb.quoted_from_book AS b_qb,")
                .append(" sb.quoted_from_chapter AS b_qc, sb.quoted_from_clause AS b_qcl")
                .append(" FROM formula a")
                .append(" JOIN formula b ON b.book_id = a.book_id")
                .append("   AND (a.norm_name, a.id) < (b.norm_name, b.id)")
                .append(" JOIN book bk ON bk.id = a.book_id AND bk.status = '").append(ARCHIVED)
                .append("' AND btrim(bk.name) <> ''")
                .append(" JOIN LATERAL (").append(citation("a")).append(") sa ON true")
                .append(" JOIN LATERAL (").append(citation("b")).append(") sb ON true")
                .append(" WHERE (SELECT array_agg(fh.herb_id ORDER BY fh.herb_id)")
                .append("        FROM formula_herb fh WHERE fh.formula_id = a.id)")
                .append("   IS DISTINCT FROM")
                .append("       (SELECT array_agg(fh.herb_id ORDER BY fh.herb_id)")
                .append("        FROM formula_herb fh WHERE fh.formula_id = b.id)");
        if (bookId != null) {
            sql.append(" AND a.book_id = ?");
            args.add(bookId);
        }
        if (chapterId != null) {
            sql.append(" AND sa.chapter_id IN (SELECT id FROM sub)")
                    .append(" AND sb.chapter_id IN (SELECT id FROM sub)");
        }
        if (formulaId != null) {
            sql.append(" AND (a.id = ? OR b.id = ?)");
            args.add(formulaId);
            args.add(formulaId);
        }
        sql.append(" ORDER BY a.norm_name ASC, a.id ASC, b.norm_name ASC, b.id ASC LIMIT ?");
        args.add(limit);
        return jdbc.query(sql.toString(), ExerciseRepository::mapPair, args.toArray());
    }

    public List<HerbRow> findCompositions(Collection<String> formulaIds) {
        if (formulaIds.isEmpty()) {
            return List.of();
        }
        String placeholders = String.join(",", Collections.nCopies(formulaIds.size(), "?"));
        return jdbc.query("SELECT fh.formula_id, h.id AS herb_id, h.name, h.norm_name,"
                        + " fh.dosage_text, fh.seq"
                        + " FROM formula_herb fh JOIN herb h ON h.id = fh.herb_id"
                        + " WHERE fh.formula_id IN (" + placeholders + ")"
                        + " ORDER BY fh.formula_id ASC, fh.seq ASC, h.norm_name ASC, h.id ASC",
                (rs, i) -> new HerbRow(rs.getString("formula_id"), rs.getString("herb_id"),
                        rs.getString("name"), rs.getString("norm_name"),
                        rs.getString("dosage_text"), rs.getInt("seq")),
                formulaIds.toArray());
    }

    /** 同书其他方，用于干扰项；按稳定键排序。 */
    public List<FormulaOption> findBookFormulas(String bookId, int limit) {
        return jdbc.query("SELECT id, name, norm_name FROM formula WHERE book_id = ?"
                        + " ORDER BY norm_name ASC, id ASC LIMIT ?",
                (rs, i) -> new FormulaOption(rs.getString("id"), rs.getString("name"),
                        rs.getString("norm_name")), bookId, limit);
    }

    public Optional<QuestionRow> findQuestionByFingerprint(String fingerprint) {
        return jdbc.query(QUESTION_SELECT + " WHERE q.fingerprint = ?",
                ExerciseRepository::mapQuestion, fingerprint).stream().findFirst();
    }

    public Optional<QuestionRow> findQuestion(String id) {
        return jdbc.query(QUESTION_SELECT + " WHERE q.id = ?",
                ExerciseRepository::mapQuestion, id).stream().findFirst();
    }

    public boolean hasAttempt(String questionId) {
        return jdbc.query("SELECT 1 FROM attempt WHERE question_id = ? LIMIT 1",
                (rs, i) -> 1, questionId).stream().findFirst().isPresent();
    }

    /** 失效且无作答引用的题可删（§19.1.2）；有作答的保留供历史回溯。 */
    public void deleteQuestion(String id) {
        jdbc.update("DELETE FROM question WHERE id = ?", id);
    }

    public void insertQuestion(String id, String type, String stem, String optionsJson,
                               String answerKey, String fingerprint, String bookId) {
        jdbc.update("INSERT INTO question (id, type, stem, options, answer_key, answer_unique,"
                        + " fingerprint, book_id) VALUES (?, ?, ?, ?::jsonb, ?, true, ?, ?)",
                id, type, stem, optionsJson, answerKey, fingerprint, bookId);
    }

    public void insertQuestionUnit(String questionId, String unitId, int ord) {
        jdbc.update("INSERT INTO question_unit (id, question_id, unit_id, ord)"
                        + " VALUES (?, ?, ?, ?)",
                java.util.UUID.randomUUID().toString(), questionId, unitId, ord);
    }

    public List<QuestionUnitRow> findQuestionUnits(String questionId) {
        return jdbc.query("SELECT qu.unit_id, u.display_text, b.name AS book_name,"
                        + " c.name AS chapter_name, u.clause_no, u.quoted_from_book,"
                        + " u.quoted_from_chapter, u.quoted_from_clause"
                        + " FROM question_unit qu"
                        + " JOIN content_unit u ON u.id = qu.unit_id"
                        + " JOIN chapter c ON c.id = u.chapter_id"
                        + " JOIN book b ON b.id = u.book_id"
                        + " WHERE qu.question_id = ? ORDER BY qu.ord ASC",
                ExerciseRepository::mapQuestionUnit, questionId);
    }

    /** 某个依据单元最近生成的有效题目，用于复习列表回题。 */
    public Optional<QuestionRow> findLatestQuestionForUnit(String unitId) {
        return jdbc.query(QUESTION_SELECT
                        + " JOIN question_unit qu ON qu.question_id = q.id"
                        + " WHERE qu.unit_id = ? AND q.invalidated_at IS NULL"
                        + " ORDER BY q.created_at DESC, q.id DESC LIMIT 1",
                ExerciseRepository::mapQuestion, unitId).stream().findFirst();
    }

    public Optional<QuestionUnitRow> findUnit(String unitId) {
        return jdbc.query("SELECT u.id AS unit_id, u.display_text, b.name AS book_name,"
                        + " c.name AS chapter_name, u.clause_no, u.quoted_from_book,"
                        + " u.quoted_from_chapter, u.quoted_from_clause"
                        + " FROM content_unit u"
                        + " JOIN chapter c ON c.id = u.chapter_id"
                        + " JOIN book b ON b.id = u.book_id"
                        + " WHERE u.id = ?",
                ExerciseRepository::mapQuestionUnit, unitId).stream().findFirst();
    }

    public List<ReviewRow> findDueReviews(String userId, OffsetDateTime now, int limit) {
        return jdbc.query("SELECT r.id, r.object_type, r.object_id, r.interval_index, r.due_at"
                        + " FROM review_item r WHERE r.user_id = ? AND r.due_at <= ?"
                        + ANSWERABLE
                        + " ORDER BY r.due_at ASC, r.id ASC LIMIT ?",
                (rs, i) -> new ReviewRow(rs.getString("id"), rs.getString("object_type"),
                        rs.getString("object_id"), rs.getInt("interval_index"),
                        rs.getObject("due_at", OffsetDateTime.class)),
                userId, now, limit);
    }

    public long countDueReviews(String userId, OffsetDateTime now) {
        Long count = jdbc.queryForObject("SELECT count(*) FROM review_item r"
                        + " WHERE r.user_id = ? AND r.due_at <= ?"
                        + ANSWERABLE,
                Long.class, userId, now);
        return count == null ? 0L : count;
    }

    /** 错题簿：每个题目只列最近一次答错，按最近答错时间倒序。 */
    public List<WrongRow> findWrongAnswers(String userId, int limit, long offset) {
        return jdbc.query("WITH wrong AS ("
                        + "  SELECT DISTINCT ON (a.question_id) a.question_id, a.created_at"
                        + "  FROM attempt a WHERE a.user_id = ? AND NOT a.is_correct"
                        + "  ORDER BY a.question_id ASC, a.created_at DESC, a.id DESC"
                        + "), counted AS ("
                        + "  SELECT question_id, count(*) AS n FROM attempt"
                        + "  WHERE user_id = ? AND NOT is_correct GROUP BY question_id"
                        + ")"
                        + " SELECT q.id AS question_id, q.type, q.stem, w.created_at, c.n,"
                        + " u.id AS unit_id, u.display_text, COALESCE(b.name, bq.name) AS book_name,"
                        + " ch.name AS chapter_name, u.clause_no, u.quoted_from_book,"
                        + " u.quoted_from_chapter, u.quoted_from_clause"
                        + " FROM wrong w"
                        + " JOIN question q ON q.id = w.question_id AND q.invalidated_at IS NULL"
                        + " JOIN counted c ON c.question_id = w.question_id"
                        + " LEFT JOIN book bq ON bq.id = q.book_id"
                        + " LEFT JOIN LATERAL (SELECT unit_id FROM question_unit"
                        + "   WHERE question_id = q.id ORDER BY ord ASC LIMIT 1) qu ON true"
                        + " LEFT JOIN content_unit u ON u.id = qu.unit_id"
                        + " LEFT JOIN chapter ch ON ch.id = u.chapter_id"
                        + " LEFT JOIN book b ON b.id = u.book_id"
                        + " ORDER BY w.created_at DESC, q.id DESC LIMIT ? OFFSET ?",
                ExerciseRepository::mapWrong, userId, userId, limit, offset);
    }

    public long countWrongAnswers(String userId) {
        Long count = jdbc.queryForObject("SELECT count(DISTINCT a.question_id) FROM attempt a"
                        + " JOIN question q ON q.id = a.question_id AND q.invalidated_at IS NULL"
                        + " WHERE a.user_id = ? AND NOT a.is_correct", Long.class, userId);
        return count == null ? 0L : count;
    }

    /** 该对象是否已在该用户的复习队列里（FR-403：出题不再出已在复习队列的题）。 */
    public boolean hasReviewItem(String userId, String objectType, String objectId) {
        Boolean hit = jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM review_item"
                        + " WHERE user_id = ? AND object_type = ? AND object_id = ?)",
                Boolean.class, userId, objectType, objectId);
        return Boolean.TRUE.equals(hit);
    }

    /**
     * 练习可用的题库题（FR-826）：有效、属于该书、题目本身未答过、且未进入复习队列。
     * 只按书目取——导入题没有章节与方剂归属，按章节/方剂筛选时不含它们。
     */
    public List<QuestionRow> findPracticeQuestions(String userId, String bookId, String type,
                                                   int limit) {
        return jdbc.query(QUESTION_SELECT
                        + " WHERE q.invalidated_at IS NULL AND q.book_id = ? AND q.type = ?"
                        + " AND NOT EXISTS (SELECT 1 FROM attempt a"
                        + "   WHERE a.question_id = q.id AND a.user_id = ?)"
                        + " AND NOT EXISTS (SELECT 1 FROM review_item r"
                        + "   WHERE r.user_id = ? AND r.object_type = 'question'"
                        + "   AND r.object_id = q.id)"
                        + " ORDER BY q.created_at DESC, q.id DESC LIMIT ?",
                ExerciseRepository::mapQuestion, bookId, type, userId, userId, limit);
    }

    /** 题目管理的列表：书目取 book_id，生成题回退到依据单元所属书。 */
    public List<AdminQuestionRow> findAdminQuestions(String bookId, String type, String keyword,
                                                     String status, int limit, long offset) {
        List<Object> args = new ArrayList<>();
        String where = adminWhere(bookId, type, keyword, status, args);
        args.add(limit);
        args.add(offset);
        return jdbc.query("SELECT q.id, q.type, q.stem, q.options::text AS options,"
                        + " q.answer_key, q.invalidated_at, q.created_at,"
                        + " COALESCE(q.book_id, x.book_id) AS effective_book_id,"
                        + " COALESCE(bq.name, bx.name) AS book_name,"
                        + " (SELECT count(*) FROM attempt a WHERE a.question_id = q.id) AS attempt_count,"
                        + " EXISTS (SELECT 1 FROM question_unit qu WHERE qu.question_id = q.id)"
                        + "   AS has_units"
                        + " FROM question q"
                        + " LEFT JOIN book bq ON bq.id = q.book_id"
                        + " LEFT JOIN LATERAL (SELECT cu.book_id FROM question_unit qu"
                        + "   JOIN content_unit cu ON cu.id = qu.unit_id"
                        + "   WHERE qu.question_id = q.id ORDER BY qu.ord ASC LIMIT 1) x ON true"
                        + " LEFT JOIN book bx ON bx.id = x.book_id"
                        + where
                        + " ORDER BY q.created_at DESC, q.id DESC LIMIT ? OFFSET ?",
                ExerciseRepository::mapAdminQuestion, args.toArray());
    }

    public long countAdminQuestions(String bookId, String type, String keyword, String status) {
        List<Object> args = new ArrayList<>();
        String where = adminWhere(bookId, type, keyword, status, args);
        Long count = jdbc.queryForObject("SELECT count(*) FROM question q"
                + " LEFT JOIN LATERAL (SELECT cu.book_id FROM question_unit qu"
                + "   JOIN content_unit cu ON cu.id = qu.unit_id"
                + "   WHERE qu.question_id = q.id ORDER BY qu.ord ASC LIMIT 1) x ON true"
                + where, Long.class, args.toArray());
        return count == null ? 0L : count;
    }

    private static String adminWhere(String bookId, String type, String keyword, String status,
                                     List<Object> args) {
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        if (bookId != null) {
            where.append(" AND COALESCE(q.book_id, x.book_id) = ?");
            args.add(bookId);
        }
        if (type != null) {
            where.append(" AND q.type = ?");
            args.add(type);
        }
        if (keyword != null) {
            where.append(" AND position(? in q.stem) > 0");
            args.add(keyword);
        }
        if ("有效".equals(status)) {
            where.append(" AND q.invalidated_at IS NULL");
        } else if ("已下架".equals(status)) {
            where.append(" AND q.invalidated_at IS NOT NULL");
        }
        return where.toString();
    }

    public record AdminQuestionRow(String id, String type, String stem, String options,
                                   String answerKey, OffsetDateTime invalidatedAt,
                                   OffsetDateTime createdAt, String bookId, String bookName,
                                   int attemptCount, boolean hasUnits) {
    }

    private static AdminQuestionRow mapAdminQuestion(ResultSet rs, int rowNum) throws SQLException {
        return new AdminQuestionRow(rs.getString("id"), rs.getString("type"), rs.getString("stem"),
                rs.getString("options"), rs.getString("answer_key"),
                rs.getObject("invalidated_at", OffsetDateTime.class),
                rs.getObject("created_at", OffsetDateTime.class),
                rs.getString("effective_book_id"), rs.getString("book_name"),
                rs.getInt("attempt_count"), rs.getBoolean("has_units"));
    }

    public void invalidateQuestion(String id) {
        jdbc.update("UPDATE question SET invalidated_at = now()"
                + " WHERE id = ? AND invalidated_at IS NULL", id);
    }

    public void restoreQuestion(String id) {
        jdbc.update("UPDATE question SET invalidated_at = NULL WHERE id = ?", id);
    }

    /** 物理删除：先清多态引用（复习条目）与依据单元，再删题目本身（有作答时外键会拒绝）。 */
    public void deleteQuestionWithRefs(String id) {
        jdbc.update("DELETE FROM review_item WHERE object_type = 'question' AND object_id = ?", id);
        jdbc.update("DELETE FROM question_unit WHERE question_id = ?", id);
        jdbc.update("DELETE FROM question WHERE id = ?", id);
    }

    public void updateQuestion(String id, String stem, String optionsJson, String answerKey,
                               String fingerprint) {
        jdbc.update("UPDATE question SET stem = ?, options = ?::jsonb, answer_key = ?,"
                + " fingerprint = ? WHERE id = ?", stem, optionsJson, answerKey, fingerprint, id);
    }

    public int countAttemptsOfQuestion(String questionId) {
        Integer count = jdbc.queryForObject("SELECT count(*) FROM attempt WHERE question_id = ?",
                Integer.class, questionId);
        return count == null ? 0 : count;
    }

    /** 有作答的日期（东八区），用于连续学习天数。 */
    public List<LocalDate> findLearningDays(String userId, int limit) {
        return jdbc.query("SELECT DISTINCT (created_at AT TIME ZONE 'Asia/Shanghai')::date AS d"
                        + " FROM attempt WHERE user_id = ? ORDER BY d DESC LIMIT ?",
                (rs, i) -> rs.getObject("d", LocalDate.class), userId, limit);
    }

    private static ChoiceCandidate mapChoice(ResultSet rs, int rowNum) throws SQLException {
        return new ChoiceCandidate(rs.getString("unit_id"), rs.getString("book_id"),
                rs.getString("book_name"), rs.getString("chapter_id"), rs.getString("chapter_name"),
                rs.getInt("seq"), rs.getString("display_text"), rs.getString("clause_no"),
                rs.getString("quoted_from_book"), rs.getString("quoted_from_chapter"),
                rs.getString("quoted_from_clause"), rs.getString("formula_id"),
                rs.getString("formula_name"), rs.getString("formula_norm_name"));
    }

    private static FormulaCandidate mapFormula(ResultSet rs, int rowNum) throws SQLException {
        return new FormulaCandidate(rs.getString("id"), rs.getString("book_id"),
                rs.getString("book_name"), rs.getString("name"), rs.getString("norm_name"),
                rs.getString("unit_id"), rs.getString("chapter_id"), rs.getString("chapter_name"),
                rs.getString("display_text"), rs.getString("clause_no"),
                rs.getString("quoted_from_book"), rs.getString("quoted_from_chapter"),
                rs.getString("quoted_from_clause"));
    }

    private static PairCandidate mapPair(ResultSet rs, int rowNum) throws SQLException {
        FormulaSide a = new FormulaSide(rs.getString("a_id"), rs.getString("a_name"),
                rs.getString("a_norm"), rs.getString("a_unit_id"), rs.getString("a_chapter_id"),
                rs.getString("a_chapter_name"), rs.getString("a_text"), rs.getString("a_clause"),
                rs.getString("a_qb"), rs.getString("a_qc"), rs.getString("a_qcl"));
        FormulaSide b = new FormulaSide(rs.getString("b_id"), rs.getString("b_name"),
                rs.getString("b_norm"), rs.getString("b_unit_id"), rs.getString("b_chapter_id"),
                rs.getString("b_chapter_name"), rs.getString("b_text"), rs.getString("b_clause"),
                rs.getString("b_qb"), rs.getString("b_qc"), rs.getString("b_qcl"));
        return new PairCandidate(rs.getString("book_id"), rs.getString("book_name"), a, b);
    }

    private static QuestionRow mapQuestion(ResultSet rs, int rowNum) throws SQLException {
        return new QuestionRow(rs.getString("id"), rs.getString("type"), rs.getString("stem"),
                rs.getString("options"), rs.getString("answer_key"),
                rs.getObject("invalidated_at", OffsetDateTime.class),
                rs.getString("book_id"), rs.getString("book_name"));
    }

    private static QuestionUnitRow mapQuestionUnit(ResultSet rs, int rowNum) throws SQLException {
        return new QuestionUnitRow(rs.getString("unit_id"), rs.getString("display_text"),
                rs.getString("book_name"), rs.getString("chapter_name"), rs.getString("clause_no"),
                rs.getString("quoted_from_book"), rs.getString("quoted_from_chapter"),
                rs.getString("quoted_from_clause"));
    }

    private static WrongRow mapWrong(ResultSet rs, int rowNum) throws SQLException {
        return new WrongRow(rs.getString("question_id"), rs.getString("type"), rs.getString("stem"),
                rs.getObject("created_at", OffsetDateTime.class), rs.getLong("n"),
                rs.getString("unit_id"), rs.getString("display_text"), rs.getString("book_name"),
                rs.getString("chapter_name"), rs.getString("clause_no"),
                rs.getString("quoted_from_book"), rs.getString("quoted_from_chapter"),
                rs.getString("quoted_from_clause"));
    }
}
