package com.herbmind.ingestion.vocab;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 词表条目的读库口（FR-810～812、815）。
 * <p>词表由"纯文件"改为"文件为种子 + 在线增量"（需求说明书 §7.6），唯一写者是 {@link VocabOpsService}
 * 与启动期的种子合并；导入链只读 {@link VocabService} 的内存快照，不直接查这张表。
 */
@Repository
public class VocabRepository {

    private static final String COLUMNS =
            "id, kind, display, norm_name, canonical_id, in_vocab, status, source, revision";

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public VocabRepository(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public record Item(String id, String kind, String display, String normName, String canonicalId,
                       boolean inVocab, String status, String source, int revision) {
    }

    public List<Item> all() {
        return jdbc.query("SELECT " + COLUMNS + " FROM vocab_item ORDER BY kind, norm_name",
                VocabRepository::map, new Object[0]);
    }

    public Optional<Item> find(String kind, String normName) {
        return jdbc.query("SELECT " + COLUMNS + " FROM vocab_item WHERE kind = ? AND norm_name = ?",
                VocabRepository::map, kind, normName).stream().findFirst();
    }

    public Optional<Item> findById(String id) {
        return jdbc.query("SELECT " + COLUMNS + " FROM vocab_item WHERE id = ?",
                VocabRepository::map, id).stream().findFirst();
    }

    public boolean exists(String kind, String normName) {
        Integer n = jdbc.queryForObject(
                "SELECT count(*) FROM vocab_item WHERE kind = ? AND norm_name = ?",
                Integer.class, kind, normName);
        return n != null && n > 0;
    }

    public void insert(String id, String kind, String display, String normName, String canonicalId,
                       boolean inVocab, String status, String source, int revision) {
        jdbc.update("INSERT INTO vocab_item (id, kind, display, norm_name, canonical_id, in_vocab,"
                        + " status, source, revision) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                id, kind, display, normName, canonicalId, inVocab, status, source, revision);
    }

    /** 人工停用：只改状态不改名，种子合并按存在性跳过它，因此不会被下一次启动复活（§7.6 第 3 条）。 */
    public void stop(String id) {
        jdbc.update("UPDATE vocab_item SET status = 'stopped', updated_at = now() WHERE id = ?", id);
    }

    /** 写一条修订记录并返回本次修订号（主键自增，单调递增且并发安全）。 */
    public int insertRevision(String action, String target, String actorId, Map<String, Object> detail) {
        Integer revision = jdbc.queryForObject(
                "INSERT INTO vocab_revision (action, target, actor_id, detail)"
                        + " VALUES (?, ?, ?, ?::jsonb) RETURNING revision",
                Integer.class, action, target, actorId, toJson(detail));
        return revision == null ? 0 : revision;
    }

    public int currentRevision() {
        Integer revision = jdbc.queryForObject(
                "SELECT COALESCE(max(revision), 0) FROM vocab_revision", Integer.class);
        return revision == null ? 0 : revision;
    }

    public long count(String kind, String status) {
        StringBuilder sql = new StringBuilder("SELECT count(*) FROM vocab_item WHERE 1 = 1");
        List<Object> args = new java.util.ArrayList<>();
        if (kind != null) {
            sql.append(" AND kind = ?");
            args.add(kind);
        }
        if (status != null) {
            sql.append(" AND status = ?");
            args.add(status);
        }
        Long n = jdbc.queryForObject(sql.toString(), Long.class, args.toArray());
        return n == null ? 0 : n;
    }

    public List<Item> page(String kind, String status, int limit, int offset) {
        StringBuilder sql = new StringBuilder("SELECT " + COLUMNS + " FROM vocab_item WHERE 1 = 1");
        List<Object> args = new java.util.ArrayList<>();
        if (kind != null) {
            sql.append(" AND kind = ?");
            args.add(kind);
        }
        if (status != null) {
            sql.append(" AND status = ?");
            args.add(status);
        }
        sql.append(" ORDER BY kind, norm_name LIMIT ? OFFSET ?");
        args.add(limit);
        args.add(offset);
        return jdbc.query(sql.toString(), VocabRepository::map, args.toArray());
    }

    private static Item map(java.sql.ResultSet rs, int i) throws java.sql.SQLException {
        return new Item(
                rs.getString("id"),
                rs.getString("kind"),
                rs.getString("display"),
                rs.getString("norm_name"),
                rs.getString("canonical_id"),
                rs.getBoolean("in_vocab"),
                rs.getString("status"),
                rs.getString("source"),
                rs.getInt("revision"));
    }

    private String toJson(Map<String, Object> detail) {
        if (detail == null || detail.isEmpty()) {
            return null;
        }
        try {
            return json.writeValueAsString(detail);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("词表修订明细序列化失败", e);
        }
    }
}
