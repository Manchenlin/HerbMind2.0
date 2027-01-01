package com.herbmind.ingestion;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

/**
 * 校对与抽样的读库口（UC-04）。
 * <p>与 {@link ImportRepository} 分开：导入仓库管"写进去"，这里管"校对者怎么看、怎么改"。
 * 待校对项全部现查，不建队列表——`review_item` 是学习者复习计划，不是校对队列（docs/06 §3.4.7）。
 */
@Repository
public class ReviewRepository {

    private final JdbcTemplate jdbc;

    public ReviewRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record TaskScope(String id, String bookId, String status) {
    }

    public record UnitRow(String id, String bookId, String chapterId, int seq, String nature,
                          boolean criteriaComplete, String criteriaMissingNote, String displayText) {
    }

    public record ChapterRow(String id, String bookId, String name, int seq) {
    }

    public record NatureItem(String unitId, String chapterName, int seq, String displayText) {
    }

    public record FormulaRow(String id, String name, String normName) {
    }

    public record CollisionRow(String id, String displayA, String displayB) {
    }

    public record ChapterUnitCount(String chapterId, String chapterName, int unitCount) {
    }

    public record SampleUnit(String unitId, String chapterId, String chapterName, int seq, String sourceNature) {
    }

    public record SamplingRow(String id, String importTaskId, int ratio, int minCount, int sampleCount,
                              String sampleJson, String status, OffsetDateTime createdAt, OffsetDateTime finishedAt) {
    }

    public Optional<TaskScope> findTask(String taskId) {
        List<TaskScope> rows = jdbc.query(
                "SELECT id, book_id, status FROM import_task WHERE id = ?",
                (rs, i) -> new TaskScope(rs.getString("id"), rs.getString("book_id"), rs.getString("status")),
                taskId);
        return rows.stream().findFirst();
    }

    public Optional<UnitRow> findUnit(String unitId) {
        List<UnitRow> rows = jdbc.query(
                "SELECT id, book_id, chapter_id, seq, source_nature, criteria_complete,"
                        + " criteria_missing_note, display_text FROM content_unit WHERE id = ?",
                (rs, i) -> new UnitRow(
                        rs.getString("id"),
                        rs.getString("book_id"),
                        rs.getString("chapter_id"),
                        rs.getInt("seq"),
                        rs.getString("source_nature"),
                        rs.getBoolean("criteria_complete"),
                        rs.getString("criteria_missing_note"),
                        rs.getString("display_text")),
                unitId);
        return rows.stream().findFirst();
    }

    public Optional<ChapterRow> findChapter(String chapterId) {
        List<ChapterRow> rows = jdbc.query(
                "SELECT id, book_id, name, seq FROM chapter WHERE id = ?",
                (rs, i) -> new ChapterRow(rs.getString("id"), rs.getString("book_id"),
                        rs.getString("name"), rs.getInt("seq")),
                chapterId);
        return rows.stream().findFirst();
    }

    public Optional<String> findUnitIdAtPosition(String bookId, String chapterId, int seq) {
        List<String> rows = jdbc.queryForList(
                "SELECT id FROM content_unit WHERE book_id = ? AND chapter_id = ? AND seq = ?",
                String.class, bookId, chapterId, seq);
        return rows.stream().findFirst();
    }

    public void updateUnit(String unitId, String chapterId, int seq, String nature, boolean clearCriteria) {
        jdbc.update("UPDATE content_unit SET chapter_id = ?, seq = ?, source_nature = ?, updated_at = now(),"
                        + " criteria_complete = CASE WHEN ? THEN false ELSE criteria_complete END,"
                        + " criteria_missing_note = CASE WHEN ? THEN NULL ELSE criteria_missing_note END"
                        + " WHERE id = ?",
                chapterId, seq, nature, clearCriteria, clearCriteria, unitId);
    }

    public void insertCorrection(String id, String unitId, String field, String oldValue,
                                 String newValue, String operatorId) {
        jdbc.update("INSERT INTO correction (id, unit_id, field, old_value, new_value, operator_id)"
                        + " VALUES (?, ?, ?, ?, ?, ?)",
                id, unitId, field, oldValue, newValue, operatorId);
    }

    public int countNaturePending(String bookId) {
        Integer n = jdbc.queryForObject(
                "SELECT count(*) FROM content_unit WHERE book_id = ? AND source_nature IS NULL",
                Integer.class, bookId);
        return n == null ? 0 : n;
    }

    public List<NatureItem> naturePending(String bookId, int limit, int offset) {
        return jdbc.query(
                "SELECT u.id, c.name AS chapter_name, u.seq, u.display_text"
                        + " FROM content_unit u JOIN chapter c ON c.id = u.chapter_id"
                        + " WHERE u.book_id = ? AND u.source_nature IS NULL"
                        + " ORDER BY c.seq, c.id, u.seq, u.id LIMIT ? OFFSET ?",
                (rs, i) -> new NatureItem(rs.getString("id"), rs.getString("chapter_name"),
                        rs.getInt("seq"), rs.getString("display_text")),
                bookId, limit, offset);
    }

    public List<FormulaRow> formulas(String bookId) {
        return jdbc.query(
                "SELECT id, name, norm_name FROM formula WHERE book_id = ? ORDER BY name, id",
                (rs, i) -> new FormulaRow(rs.getString("id"), rs.getString("name"), rs.getString("norm_name")),
                bookId);
    }

    /** 未匹配方名给一段原文当上下文；找不到（理论上不会）就由调用方退回方名。 */
    public Optional<String> firstMentionText(String formulaId) {
        List<String> rows = jdbc.queryForList(
                "SELECT u.display_text FROM mention m JOIN content_unit u ON u.id = m.unit_id"
                        + " WHERE m.formula_id = ? ORDER BY m.is_primary DESC, u.id LIMIT 1",
                String.class, formulaId);
        return rows.stream().findFirst();
    }

    /** 一处出处：哪本书、哪一章、第几条、原文（词表运营页要能照着回查，光给摘录不够）。 */
    public record MentionRef(String bookId, String bookName, String chapterName, String clauseNo,
                             int seq, String displayText) {
    }

    private static final String MENTION_REF_SELECT =
            "SELECT b.id AS book_id, b.name AS book_name, c.name AS chapter_name, u.clause_no,"
                    + " u.seq, u.display_text"
                    + " FROM mention m JOIN content_unit u ON u.id = m.unit_id"
                    + " JOIN chapter c ON c.id = u.chapter_id"
                    + " JOIN book b ON b.id = u.book_id";

    private static MentionRef mapMentionRef(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new MentionRef(rs.getString("book_id"), rs.getString("book_name"),
                rs.getString("chapter_name"), rs.getString("clause_no"), rs.getInt("seq"),
                rs.getString("display_text"));
    }

    /** 方名的第一处出处（正文里提到的第一条）。 */
    public Optional<MentionRef> firstMention(String formulaId) {
        List<MentionRef> rows = jdbc.query(MENTION_REF_SELECT
                        + " WHERE m.formula_id = ? ORDER BY m.is_primary DESC, u.id LIMIT 1",
                (rs, i) -> mapMentionRef(rs), formulaId);
        return rows.stream().findFirst();
    }

    /** 药味的出处按"含它的某个方"取：组成项本身没有章节，方才有。 */
    public Optional<MentionRef> firstMentionOfHerb(String herbId) {
        List<MentionRef> rows = jdbc.query(MENTION_REF_SELECT
                        + " JOIN formula_herb fh ON fh.formula_id = m.formula_id"
                        + " WHERE fh.herb_id = ? ORDER BY m.is_primary DESC, u.id LIMIT 1",
                (rs, i) -> mapMentionRef(rs), herbId);
        return rows.stream().findFirst();
    }

    public int countPendingCollisions(String taskId) {
        Integer n = jdbc.queryForObject(
                "SELECT count(*) FROM norm_collision WHERE import_task_id = ? AND verdict = '未确认'",
                Integer.class, taskId);
        return n == null ? 0 : n;
    }

    public List<CollisionRow> pendingCollisions(String taskId, int limit, int offset) {
        return jdbc.query(
                "SELECT id, display_a, display_b FROM norm_collision"
                        + " WHERE import_task_id = ? AND verdict = '未确认'"
                        + " ORDER BY created_at, id LIMIT ? OFFSET ?",
                (rs, i) -> new CollisionRow(rs.getString("id"), rs.getString("display_a"), rs.getString("display_b")),
                taskId, limit, offset);
    }

    /** 碰撞详情（FR-817）：带两侧挂起单元的载荷，处置时按载荷补写入库。 */
    public record CollisionDetail(String id, String taskId, String displayA, String displayB,
                                  String payloadA, String payloadB, String verdict) {
    }

    public Optional<CollisionDetail> findCollision(String taskId, String collisionId) {
        List<CollisionDetail> rows = jdbc.query(
                "SELECT id, import_task_id, display_a, display_b, payload_a::text AS payload_a,"
                        + " payload_b::text AS payload_b, verdict FROM norm_collision"
                        + " WHERE id = ? AND import_task_id = ?",
                (rs, i) -> new CollisionDetail(rs.getString("id"), rs.getString("import_task_id"),
                        rs.getString("display_a"), rs.getString("display_b"),
                        rs.getString("payload_a"), rs.getString("payload_b"), rs.getString("verdict")),
                collisionId, taskId);
        return rows.stream().findFirst();
    }

    /**
     * 置判定结果并记处置人。条件更新带 {@code verdict = '未确认'}：同一条碰撞不会被处置两次。
     *
     * @return 1 表示本次处置生效；0 表示已被别的请求抢先处置
     */
    public int resolveCollision(String collisionId, String verdict, String note, String actorId,
                                String unitA, String unitB) {
        return jdbc.update("UPDATE norm_collision SET verdict = ?, note = ?, resolved_by = ?,"
                        + " resolved_at = now(), unit_a = ?, unit_b = ?"
                        + " WHERE id = ? AND verdict = '未确认'",
                verdict, note, actorId, unitA, unitB, collisionId);
    }

    public int countUnits(String bookId) {
        Integer n = jdbc.queryForObject("SELECT count(*) FROM content_unit WHERE book_id = ?",
                Integer.class, bookId);
        return n == null ? 0 : n;
    }

    public List<ChapterUnitCount> chapterUnitCounts(String bookId) {
        return jdbc.query(
                "SELECT c.id, c.name, count(u.id) AS n"
                        + " FROM chapter c JOIN content_unit u ON u.chapter_id = c.id"
                        + " WHERE c.book_id = ? GROUP BY c.id, c.name, c.seq"
                        + " ORDER BY c.seq, c.id",
                (rs, i) -> new ChapterUnitCount(rs.getString("id"), rs.getString("name"), rs.getInt("n")),
                bookId);
    }

    /** 章内抽样定序用 md5(id)：同一批数据每次抽到同一组，复核结论可复现，不需要另存随机种子。 */
    public List<SampleUnit> pickUnits(String chapterId, int limit) {
        return jdbc.query(
                "SELECT id, chapter_id, seq, source_nature FROM content_unit"
                        + " WHERE chapter_id = ? ORDER BY md5(id) LIMIT ?",
                (rs, i) -> new SampleUnit(rs.getString("id"), rs.getString("chapter_id"),
                        null, rs.getInt("seq"), rs.getString("source_nature")),
                chapterId, limit);
    }

    public void insertSampling(String id, String importTaskId, int ratio, int minCount,
                               int sampleCount, String sampleJson) {
        jdbc.update("INSERT INTO sampling_task (id, import_task_id, ratio, min_count, sample_count,"
                        + " sample, status, finished_at) VALUES (?, ?, ?, ?, ?, ?::jsonb, '已完成', now())",
                id, importTaskId, ratio, minCount, sampleCount, sampleJson);
    }

    public Optional<SamplingRow> latestSampling(String importTaskId) {
        List<SamplingRow> rows = jdbc.query(
                "SELECT id, import_task_id, ratio, min_count, sample_count, sample, status,"
                        + " created_at, finished_at FROM sampling_task WHERE import_task_id = ?"
                        + " ORDER BY created_at DESC, id DESC LIMIT 1",
                (rs, i) -> new SamplingRow(
                        rs.getString("id"),
                        rs.getString("import_task_id"),
                        rs.getInt("ratio"),
                        rs.getInt("min_count"),
                        rs.getInt("sample_count"),
                        rs.getString("sample"),
                        rs.getString("status"),
                        rs.getObject("created_at", OffsetDateTime.class),
                        rs.getObject("finished_at", OffsetDateTime.class)),
                importTaskId);
        return rows.stream().findFirst();
    }

    public List<String> correctionUnitIdsSince(String bookId, OffsetDateTime since) {
        return jdbc.queryForList(
                "SELECT DISTINCT c.unit_id FROM correction c JOIN content_unit u ON u.id = c.unit_id"
                        + " WHERE u.book_id = ? AND c.created_at >= ?",
                String.class, bookId, since);
    }

    /* ─────────── 跨书待办（词表运营页用，FR-812） ───────────
     * 上面几个方法是"一次一本任务"的校对口径；词表运营要的是"整个库里还有哪些名字没进词表"，
     * 因此这里一律不带 book 条件，由调用方用内存快照判断"在不在词表"。 */

    /** 药味本就不分书（herb 表跨书共享），这里只去掉 book 条件，另加涉及书数。 */
    public record HerbAcross(String herbId, String name, String normName, int occurrences,
                             int bookCount, String exampleFormula, String exampleDosage) {
    }

    public List<HerbAcross> herbsAcrossBooks() {
        return jdbc.query(
                "SELECT h.id, h.name, h.norm_name, count(*) AS n, count(DISTINCT f.book_id) AS books,"
                        + " min(f.name) AS example, min(fh.dosage_text) AS dosage"
                        + " FROM formula_herb fh JOIN herb h ON h.id = fh.herb_id"
                        + " JOIN formula f ON f.id = fh.formula_id"
                        + " GROUP BY h.id, h.name, h.norm_name"
                        + " ORDER BY n DESC, h.norm_name",
                (rs, i) -> new HerbAcross(rs.getString("id"), rs.getString("name"),
                        rs.getString("norm_name"), rs.getInt("n"), rs.getInt("books"),
                        rs.getString("example"), rs.getString("dosage")));
    }

    /** 同一个方名可能出现在多本书里，词表只按名认一条，故按 norm_name 聚合。 */
    public record FormulaAcross(String formulaId, String name, String normName, int bookCount) {
    }

    public List<FormulaAcross> formulasAcrossBooks() {
        // 同一个方名可能有多行（多本书、或同一本书里多次出现），代表行优先挑"有正文提及"的那行，
        // 否则出处列会退化成查不到章节。
        return jdbc.query(
                "SELECT (array_agg(f.id ORDER BY (m.id IS NULL), f.id))[1] AS id,"
                        + " (array_agg(f.name ORDER BY (m.id IS NULL), f.id))[1] AS name,"
                        + " f.norm_name, count(DISTINCT f.book_id) AS books"
                        + " FROM formula f LEFT JOIN mention m ON m.formula_id = f.id"
                        + " GROUP BY f.norm_name ORDER BY books DESC, f.norm_name",
                (rs, i) -> new FormulaAcross(rs.getString("id"), rs.getString("name"),
                        rs.getString("norm_name"), rs.getInt("books")));
    }

    /** 未确认的碰撞不区分任务：词表页要看到"全库还挂着哪些"。 */
    public record CollisionAcross(String collisionId, String taskId, String bookId, String bookName,
                                  String displayA, String displayB, OffsetDateTime createdAt) {
    }

    public List<CollisionAcross> pendingCollisionsAcrossTasks() {
        return jdbc.query(
                "SELECT c.id, c.import_task_id, t.book_id, b.name AS book_name,"
                        + " c.display_a, c.display_b, c.created_at"
                        + " FROM norm_collision c JOIN import_task t ON t.id = c.import_task_id"
                        + " LEFT JOIN book b ON b.id = t.book_id"
                        + " WHERE c.verdict = '未确认' ORDER BY c.created_at, c.id",
                (rs, i) -> new CollisionAcross(rs.getString("id"), rs.getString("import_task_id"),
                        rs.getString("book_id"), rs.getString("book_name"),
                        rs.getString("display_a"), rs.getString("display_b"),
                        rs.getObject("created_at", OffsetDateTime.class)));
    }
}
