package com.herbmind.ingestion.vocab;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.OffsetDateTime;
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

    public long count(String kind, String status, String keyword) {
        List<Object> args = new java.util.ArrayList<>();
        String where = where(kind, status, keyword, args);
        Long n = jdbc.queryForObject("SELECT count(*) FROM vocab_item v" + where, Long.class, args.toArray());
        return n == null ? 0 : n;
    }

    /** 列表行（含别名指向的规范名）：别名那一列要显示名字，不能让前端拿 id 去猜。 */
    public record ItemView(String id, String kind, String display, String normName, String canonicalId,
                           String canonicalDisplay, boolean inVocab, String status, String source,
                           int revision) {
    }

    public List<ItemView> page(String kind, String status, String keyword, int limit, int offset) {
        List<Object> args = new java.util.ArrayList<>();
        String where = where(kind, status, keyword, args);
        args.add(limit);
        args.add(offset);
        return jdbc.query("SELECT v.id, v.kind, v.display, v.norm_name, v.canonical_id,"
                        + " c.display AS canonical_display, v.in_vocab, v.status, v.source, v.revision"
                        + " FROM vocab_item v LEFT JOIN vocab_item c ON c.id = v.canonical_id" + where
                        + " ORDER BY v.kind, v.norm_name LIMIT ? OFFSET ?",
                (rs, i) -> new ItemView(
                        rs.getString("id"),
                        rs.getString("kind"),
                        rs.getString("display"),
                        rs.getString("norm_name"),
                        rs.getString("canonical_id"),
                        rs.getString("canonical_display"),
                        rs.getBoolean("in_vocab"),
                        rs.getString("status"),
                        rs.getString("source"),
                        rs.getInt("revision")),
                args.toArray());
    }

    /** 搜名同时比显示值与归一值：管理员输入繁体也能搜到（归一值已收敛为简体），输入简体也能命中繁体原字。 */
    private String where(String kind, String status, String keyword, List<Object> args) {
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        if (kind != null) {
            where.append(" AND v.kind = ?");
            args.add(kind);
        }
        if (status != null) {
            where.append(" AND v.status = ?");
            args.add(status);
        }
        if (keyword != null) {
            where.append(" AND (position(? in v.display) > 0 OR position(? in v.norm_name) > 0)");
            args.add(keyword);
            args.add(keyword);
        }
        return where.toString();
    }

    public record Revision(int revision, String action, String target, String actorId,
                           String actorAccount, JsonNode detail, OffsetDateTime createdAt) {
    }

    public long countRevisions(String action) {
        List<Object> args = new java.util.ArrayList<>();
        String where = revisionWhere(action, args);
        Long n = jdbc.queryForObject("SELECT count(*) FROM vocab_revision v" + where, Long.class,
                args.toArray());
        return n == null ? 0 : n;
    }

    /** 修订流水：只读，按修订号倒序（最新在前）。 */
    public List<Revision> revisions(String action, int limit, int offset) {
        List<Object> args = new java.util.ArrayList<>();
        String where = revisionWhere(action, args);
        args.add(limit);
        args.add(offset);
        return jdbc.query("SELECT v.revision, v.action, v.target, v.actor_id, u.openid AS actor_account,"
                        + " v.detail::text AS detail, v.created_at"
                        + " FROM vocab_revision v LEFT JOIN app_user u ON u.id = v.actor_id"
                        + where
                        + " ORDER BY v.revision DESC LIMIT ? OFFSET ?",
                (rs, i) -> new Revision(
                        rs.getInt("revision"),
                        rs.getString("action"),
                        rs.getString("target"),
                        rs.getString("actor_id"),
                        rs.getString("actor_account"),
                        readDetail(rs.getString("detail")),
                        rs.getObject("created_at", OffsetDateTime.class)),
                args.toArray());
    }

    private String revisionWhere(String action, List<Object> args) {
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        if (action != null) {
            where.append(" AND v.action = ?");
            args.add(action);
        }
        return where.toString();
    }

    private JsonNode readDetail(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return json.readTree(text);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("词表修订明细解析失败", e);
        }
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
