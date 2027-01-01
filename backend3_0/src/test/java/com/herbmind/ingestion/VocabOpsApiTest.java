package com.herbmind.ingestion;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.herbmind.auth.AuthPrincipal;
import com.herbmind.auth.AuthTestSupport;
import com.herbmind.governance.ConflictWriter;
import com.herbmind.ingestion.vocab.VocabService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * L2：词表运营与碰撞处置（FR-809～812、817，docs/08 §6.1）。
 * <p>判据先于实现写：未入表药名必须进队列且组成照常入库；三种动作都让队列清零、修订号 +1、留审计；
 * 碰撞处置后挂起单元按载荷补写入库或明确不入库，且同一条碰撞不能处置两次。
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "herbmind.vocab-location=classpath:mini/mini-vocab.csv",
        "herbmind.import.upload-dir=./target/test-imports"
})
class VocabOpsApiTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String BOOK_NAME = "mini-词表运营";

    /** 制药名带汉字剂量、且词表里没有：走 FR-810 的兜底，照建 herb 与 formula_herb。 */
    private static final String TEXT = """
            mini-词表运营

            第一篇 词表测例
            桂枝例汤 治太阳中风，头痛发热。条一
            组成：桂枝 白芍 全虫二钱 炙甘草 陈枳壳一钱

            第二篇 碰撞测例
            寒饮内停，咳吐清稀。条二
            寒飲内停，咳吐清稀。条二
            """;

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private ImportRepository repo;
    @Autowired
    private ConflictWriter conflicts;
    @Autowired
    private PasswordEncoder passwordEncoder;
    @Autowired
    private VocabService vocab;

    private final List<String> createdBooks = new ArrayList<>();
    private AuthTestSupport.Account admin;
    private String adminToken;

    /**
     * 前置：保证种子词表在库、且本上下文的内存快照不落后。
     * <p>共享测试库会被另一个 Spring 上下文（如带伪造模型的配置）启动时的 Flyway clean＋migrate 清空，
     * 而种子是应用启动期合并进去的；只留 {@code @AfterEach} 的复原无法覆盖"被别人清了"的情况，
     * 于是本类的用例会随执行顺序变红。种子合并本身幂等（已存在一律跳过），这里无条件补一次。
     */
    @BeforeEach
    void ensureVocabSeeded() {
        vocab.mergeSeeds();
        vocab.refresh();
    }

    @AfterEach
    void cleanUp() {
        for (String bookId : createdBooks) {
            jdbc.update("DELETE FROM sampling_task WHERE import_task_id IN"
                    + " (SELECT id FROM import_task WHERE book_id = ?)", bookId);
            conflicts.deleteByBook(bookId);
            repo.deleteBookContent(bookId);
            jdbc.update("DELETE FROM import_task WHERE book_id = ?", bookId);
            jdbc.update("DELETE FROM book WHERE id = ?", bookId);
        }
        createdBooks.clear();
        jdbc.update("DELETE FROM herb WHERE id NOT IN (SELECT herb_id FROM formula_herb)");
        // 在线确认的条目按修订号排在种子之后，删掉它们不影响种子合并的幂等性；
        // 先删别名再删规范实体，避免 vocab_item 的自引用外键挡路
        jdbc.update("DELETE FROM vocab_item WHERE source = '在线确认' AND canonical_id IS NOT NULL");
        jdbc.update("DELETE FROM vocab_item WHERE source = '在线确认'");
        // 用例中临时停用的种子条目复原，避免污染同库的其它用例
        jdbc.update("UPDATE vocab_item SET status = 'active' WHERE kind = '药味' AND norm_name = '当归'");
        vocab.refresh();
        if (admin != null) {
            AuthTestSupport.delete(jdbc, admin.userId());
            admin = null;
            adminToken = null;
        }
    }

    @Test
    @DisplayName("未入表药名：组成照常入库、队列第四类按出现次数列出，报告口径与队列一致")
    void unmatchedHerbGoesToQueue() throws Exception {
        String bookId = createBook(BOOK_NAME);
        String taskId = importBook(bookId);

        JsonNode queue = reviewItems(taskId, "herb", "1", "20");
        assertThat(queue.path("total").asInt()).isEqualTo(2);
        Map<String, JsonNode> byRef = new LinkedHashMap<>();
        queue.path("list").forEach(item -> byRef.put(item.path("ref").asText(), item));
        assertThat(byRef).containsKeys("全虫 ×1", "陈枳壳 ×1");
        assertThat(byRef.get("全虫 ×1").path("excerpt").asText()).contains("桂枝例汤");
        assertThat(byRef.get("全虫 ×1").path("label").asText()).isEqualTo("药味未匹配");

        // 组成没有被丢弃：词表外药名照样写 formula_herb（G-01）
        assertThat(count("SELECT count(*) FROM formula_herb fh JOIN herb h ON h.id = fh.herb_id"
                + " JOIN formula f ON f.id = fh.formula_id WHERE f.book_id = ? AND h.norm_name = '全虫'",
                bookId)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM formula_herb fh JOIN herb h ON h.id = fh.herb_id"
                + " JOIN formula f ON f.id = fh.formula_id WHERE f.book_id = ? AND h.norm_name = '甘草'",
                bookId)).isEqualTo(1);

        JsonNode report = data(performGet("/api/admin/import-tasks/{id}/report", taskId, Map.of()));
        assertThat(report.path("herbUnmatchedCount").asInt()).isEqualTo(2);
        assertThat(report.path("vocabRevision").asInt()).isPositive();

        JsonNode all = reviewItems(taskId, null, "1", "50");
        assertThat(all.path("total").asInt()).isEqualTo(report.path("herbUnmatchedCount").asInt()
                + report.path("formulaUnmatchedCount").asInt()
                + count("SELECT count(*) FROM content_unit WHERE book_id = ? AND source_nature IS NULL", bookId)
                + count("SELECT count(*) FROM norm_collision WHERE import_task_id = ? AND verdict = '未确认'",
                taskId));
    }

    @Test
    @DisplayName("确认新实体：队列清零、条目入表、修订号 +1、审计留痕；重复确认 3004")
    void confirmNewHerb() throws Exception {
        String bookId = createBook(BOOK_NAME);
        String taskId = importBook(bookId);
        int before = vocab.currentRevision();

        JsonNode confirmed = data(postJson("/api/admin/vocab-items/confirm",
                "{\"type\":\"herb\",\"name\":\"全虫\"}"));
        assertThat(confirmed.path("revision").asInt()).isGreaterThan(before);
        assertThat(confirmed.path("kind").asText()).isEqualTo("药味");
        assertThat(confirmed.path("normName").asText()).isEqualTo("全虫");
        assertThat(vocab.herbRegistered("全虫")).isTrue();

        JsonNode queue = reviewItems(taskId, "herb", "1", "20");
        assertThat(queue.path("total").asInt()).isEqualTo(1);
        assertThat(queue.path("list").get(0).path("ref").asText()).contains("陈枳壳");

        JsonNode items = data(performGet("/api/admin/vocab-items", null,
                Map.of("kind", "herb", "status", "active", "size", "100")));
        assertThat(items.path("vocabRevision").asInt()).isEqualTo(vocab.currentRevision());
        List<String> names = new ArrayList<>();
        items.path("list").forEach(item -> names.add(item.path("display").asText()));
        assertThat(names).contains("全虫");

        assertThat(count("SELECT count(*) FROM audit_log WHERE action = 'VOCAB_CONFIRM'"
                + " AND target_id = ? AND actor_id = ?", confirmed.path("itemId").asText(),
                admin.userId())).isEqualTo(1);
        assertThat(code(postJson("/api/admin/vocab-items/confirm",
                "{\"type\":\"herb\",\"name\":\"全虫\"}"))).isEqualTo(3004);
        assertThat(code(postJson("/api/admin/vocab-items/confirm",
                "{\"type\":\"未知\",\"name\":\"全虫\"}"))).isEqualTo(1001);
    }

    @Test
    @DisplayName("登记别名：只建立指向、不新增实体；指向自身 1001、指向不存在 3001")
    void registerAlias() throws Exception {
        String bookId = createBook(BOOK_NAME);
        String taskId = importBook(bookId);

        JsonNode confirmed = data(postJson("/api/admin/vocab-items/confirm",
                "{\"type\":\"herb\",\"name\":\"全虫\"}"));
        JsonNode alias = data(postJson("/api/admin/vocab-aliases",
                "{\"type\":\"herb\",\"alias\":\"全蝎\",\"canonical\":\"全虫\"}"));
        assertThat(alias.path("itemId").asText()).isNotBlank();
        String canonicalId = jdbc.queryForObject(
                "SELECT canonical_id FROM vocab_item WHERE kind = '药味' AND norm_name = '全蝎'", String.class);
        assertThat(canonicalId).isEqualTo(confirmed.path("itemId").asText());
        // 别名不建独立实体：词表里仍只有一条规范名
        assertThat(count("SELECT count(*) FROM vocab_item WHERE kind = '药味'"
                + " AND norm_name = '全虫' AND canonical_id IS NULL")).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM audit_log WHERE action = 'VOCAB_ALIAS'"
                + " AND target_id = ?", alias.path("itemId").asText())).isEqualTo(1);

        assertThat(code(postJson("/api/admin/vocab-aliases",
                "{\"type\":\"herb\",\"alias\":\"全虫\",\"canonical\":\"全虫\"}"))).isEqualTo(1001);
        assertThat(code(postJson("/api/admin/vocab-aliases",
                "{\"type\":\"herb\",\"alias\":\"土鳖\",\"canonical\":\"不存在的药\"}"))).isEqualTo(3001);
        assertThat(queueHerbNames(taskId)).contains("陈枳壳 ×1");
    }

    @Test
    @DisplayName("标为噪声：队列清零且不再出现；种子条目被停用后不会被下一次合并复活")
    void rejectAsNoise() throws Exception {
        String bookId = createBook(BOOK_NAME);
        String taskId = importBook(bookId);

        data(postJson("/api/admin/vocab-items/reject",
                "{\"type\":\"herb\",\"name\":\"陈枳壳\",\"reason\":\"叙述噪声\"}"));
        assertThat(queueHerbNames(taskId)).containsExactly("全虫 ×1");
        assertThat(count("SELECT count(*) FROM audit_log WHERE action = 'VOCAB_REJECT'"
                + " AND actor_id = ?", admin.userId())).isEqualTo(1);

        // 种子条目：停用后即使再合并一次也保持停用（人工停用即永久停用）
        data(postJson("/api/admin/vocab-items/reject", "{\"type\":\"herb\",\"name\":\"当归\"}"));
        assertThat(vocab.herbRegistered("当归")).isFalse();
        int seededBefore = count("SELECT count(*) FROM vocab_item");
        vocab.mergeSeeds();
        assertThat(count("SELECT count(*) FROM vocab_item")).isEqualTo(seededBefore);
        assertThat(jdbc.queryForObject("SELECT status FROM vocab_item"
                + " WHERE kind = '药味' AND norm_name = '当归'", String.class)).isEqualTo("stopped");
        assertThat(vocab.herbRegistered("当归")).isFalse();
        assertThat(vocab.isStopped("上五味")).isTrue();
    }

    @Test
    @DisplayName("碰撞处置：保留两条把挂起单元补写入库、队列归零、不能重复处置")
    void resolveCollisionKeepsBoth() throws Exception {
        String bookId = createBook(BOOK_NAME);
        String taskId = importBook(bookId);
        JsonNode collision = reviewItems(taskId, "collision", "1", "20").path("list").get(0);
        String collisionId = collision.path("targetId").asText();

        int unitsBefore = count("SELECT count(*) FROM content_unit WHERE book_id = ?", bookId);
        JsonNode resolved = data(postJson(
                "/api/admin/import-tasks/" + taskId + "/collisions/" + collisionId + "/resolve",
                "{\"action\":\"保留两条\"}"));
        assertThat(resolved.path("verdict").asText()).isEqualTo("确认不同");
        assertThat(resolved.path("insertedUnits").asInt()).isEqualTo(2);
        assertThat(resolved.path("pendingCollisions").asInt()).isZero();
        assertThat(count("SELECT count(*) FROM content_unit WHERE book_id = ?", bookId))
                .isEqualTo(unitsBefore + 2);
        // 补写入库的是挂起单元的原字：两种显示形态都在
        assertThat(count("SELECT count(*) FROM content_unit WHERE book_id = ? AND display_text LIKE '寒%内停%'",
                bookId)).isEqualTo(2);
        assertThat(reviewItems(taskId, "collision", "1", "20").path("total").asInt()).isZero();
        assertThat(count("SELECT count(*) FROM audit_log WHERE action = 'COLLISION_RESOLVE'"
                + " AND target_id = ?", collisionId)).isEqualTo(1);

        // 同一条碰撞不得重复处置
        assertThat(code(postJson(
                "/api/admin/import-tasks/" + taskId + "/collisions/" + collisionId + "/resolve",
                "{\"action\":\"保留两条\"}"))).isEqualTo(3005);
        assertThat(count("SELECT count(*) FROM content_unit WHERE book_id = ?", bookId))
                .isEqualTo(unitsBefore + 2);
    }

    @Test
    @DisplayName("碰撞处置：判为噪声两条都不入库；动作非法 1001、碰撞不存在 3001")
    void resolveCollisionAsNoise() throws Exception {
        String bookId = createBook(BOOK_NAME);
        String taskId = importBook(bookId);
        String collisionId = reviewItems(taskId, "collision", "1", "20")
                .path("list").get(0).path("targetId").asText();
        int unitsBefore = count("SELECT count(*) FROM content_unit WHERE book_id = ?", bookId);

        assertThat(code(postJson(
                "/api/admin/import-tasks/" + taskId + "/collisions/" + collisionId + "/resolve",
                "{\"action\":\"随便\"}"))).isEqualTo(1001);
        assertThat(code(postJson(
                "/api/admin/import-tasks/" + taskId + "/collisions/" + collisionId + "/resolve",
                "{}"))).isEqualTo(1001);
        assertThat(code(postJson(
                "/api/admin/import-tasks/" + taskId + "/collisions/" + UUID.randomUUID() + "/resolve",
                "{\"action\":\"判为噪声\"}"))).isEqualTo(3001);

        JsonNode resolved = data(postJson(
                "/api/admin/import-tasks/" + taskId + "/collisions/" + collisionId + "/resolve",
                "{\"action\":\"判为噪声\",\"note\":\"同形异义，两条都不收\"}"));
        assertThat(resolved.path("verdict").asText()).isEqualTo("噪声");
        assertThat(resolved.path("insertedUnits").asInt()).isZero();
        assertThat(count("SELECT count(*) FROM content_unit WHERE book_id = ?", bookId))
                .isEqualTo(unitsBefore);
        assertThat(jdbc.queryForObject("SELECT verdict FROM norm_collision WHERE id = ?",
                String.class, collisionId)).isEqualTo("噪声");
    }

    @Test
    @DisplayName("词表待办：跨书汇总未入表药味与未确认碰撞，页签计数与筛选口径一致")
    void vocabPendingAcrossBooks() throws Exception {
        String bookId = createBook(BOOK_NAME);
        String taskId = importBook(bookId);
        String collisionId = reviewItems(taskId, "collision", "1", "20")
                .path("list").get(0).path("targetId").asText();

        JsonNode all = data(performGet("/api/admin/vocab-pending", null, Map.of("size", "100")));
        JsonNode counts = all.path("counts");
        assertThat(all.path("total").asInt()).isEqualTo(counts.path("herb").asInt()
                + counts.path("formula").asInt() + counts.path("collision").asInt());

        // 三类都是现查：本草未入表的两个药名出现在待办里，且与书、任务无关（跨书口径）
        JsonNode herbs = pendingOf("herb");
        assertThat(herbs.path("list").findValuesAsText("name")).contains("全虫", "陈枳壳");
        assertThat(herbs.path("total").asInt()).isEqualTo(herbs.path("counts").path("herb").asInt());

        boolean collisionFound = false;
        for (JsonNode item : pendingOf("collision").path("list")) {
            if (collisionId.equals(item.path("targetId").asText())) {
                collisionFound = true;
                assertThat(item.path("taskId").asText()).isEqualTo(taskId);
                assertThat(item.path("bookId").asText()).isEqualTo(bookId);
            }
        }
        assertThat(collisionFound).isTrue();

        // 确认后待办少一条，不必重导（快照随动作刷新）
        int before = herbs.path("counts").path("herb").asInt();
        data(postJson("/api/admin/vocab-items/confirm", "{\"type\":\"herb\",\"name\":\"全虫\"}"));
        assertThat(pendingOf("herb").path("counts").path("herb").asInt()).isEqualTo(before - 1);
        assertThat(code(performGet("/api/admin/vocab-pending", null, Map.of("type", "随便")))).isEqualTo(1001);
        assertThat(code(performGet("/api/admin/vocab-pending", null, Map.of("size", "101")))).isEqualTo(1002);
    }

    @Test
    @DisplayName("词表变更流水：动作可筛、修订号与操作人可追，越界页返回空列表")
    void vocabRevisions() throws Exception {
        String bookId = createBook(BOOK_NAME);
        importBook(bookId);
        JsonNode confirmed = data(postJson("/api/admin/vocab-items/confirm",
                "{\"type\":\"herb\",\"name\":\"全虫\"}"));
        int revision = confirmed.path("revision").asInt();

        JsonNode page = data(performGet("/api/admin/vocab-revisions", null,
                Map.of("action", "确认新实体", "page", "1", "size", "100")));
        assertThat(page.path("vocabRevision").asInt()).isEqualTo(vocab.currentRevision());
        assertThat(page.path("list").get(0).path("revision").asInt()).isGreaterThanOrEqualTo(revision);
        JsonNode mine = null;
        for (JsonNode row : page.path("list")) {
            if (row.path("revision").asInt() == revision) {
                mine = row;
            }
        }
        assertThat(mine).isNotNull();
        assertThat(mine.path("action").asText()).isEqualTo("确认新实体");
        assertThat(mine.path("target").asText()).isEqualTo("药味:全虫");
        assertThat(mine.path("actorAccount").asText()).isEqualTo(admin.account());
        assertThat(mine.path("detail").path("normName").asText()).isEqualTo("全虫");

        JsonNode beyond = data(performGet("/api/admin/vocab-revisions", null,
                Map.of("page", "999", "size", "20")));
        assertThat(beyond.path("list")).isEmpty();
        assertThat(beyond.path("total").asInt()).isPositive();
        assertThat(code(performGet("/api/admin/vocab-revisions", null, Map.of("size", "101")))).isEqualTo(1002);
    }

    @Test
    @DisplayName("词表条目按名搜索：命中时只回含该名的条目，搜不到返回空壳")
    void searchVocabItems() throws Exception {
        data(postJson("/api/admin/vocab-items/confirm", "{\"type\":\"herb\",\"name\":\"全虫\"}"));

        JsonNode hit = data(performGet("/api/admin/vocab-items", null,
                Map.of("q", "全虫", "size", "100")));
        assertThat(hit.path("total").asInt()).isPositive();
        assertThat(hit.path("list").findValuesAsText("display")).contains("全虫");

        JsonNode miss = data(performGet("/api/admin/vocab-items", null,
                Map.of("q", "根本不存在的名字")));
        assertThat(miss.path("total").asInt()).isZero();
        assertThat(miss.path("list")).isEmpty();
    }

    private JsonNode pendingOf(String type) throws Exception {
        return data(performGet("/api/admin/vocab-pending", null,
                Map.of("type", type, "page", "1", "size", "100")));
    }

    private List<String> queueHerbNames(String taskId) throws Exception {
        List<String> refs = new ArrayList<>();
        reviewItems(taskId, "herb", "1", "50").path("list").forEach(item -> refs.add(item.path("ref").asText()));
        return refs;
    }

    private JsonNode reviewItems(String taskId, String type, String page, String size) throws Exception {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("page", page);
        params.put("size", size);
        if (type != null) {
            params.put("type", type);
        }
        return data(performGet("/api/admin/import-tasks/{id}/review-items", taskId, params));
    }

    private MvcResult performGet(String path, String id, Map<String, String> params) throws Exception {
        var request = id == null ? get(path) : get(path, id);
        request.header("Authorization", "Bearer " + adminToken());
        params.forEach((key, value) -> request.param(key, value));
        return mockMvc.perform(request).andExpect(status().isOk()).andReturn();
    }

    private MvcResult postJson(String path, String body) throws Exception {
        return mockMvc.perform(post(path)
                        .header("Authorization", "Bearer " + adminToken())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andReturn();
    }

    private String createBook(String name) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO book (id, name, author, dynasty, edition, status)"
                + " VALUES (?, ?, '示例课题组', '现代', '示例出版社 2026 年版', '待导入')", id, name);
        createdBooks.add(id);
        return id;
    }

    private String importBook(String bookId) throws Exception {
        MvcResult result = mockMvc.perform(multipart("/api/admin/import-tasks")
                        .file(new MockMultipartFile("file", "vocab-ops.txt", "text/plain",
                                TEXT.getBytes(StandardCharsets.UTF_8)))
                        .param("bookId", bookId)
                        .header("Authorization", "Bearer " + adminToken()))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(code(result)).isZero();
        String taskId = data(result).path("taskId").asText();
        long deadline = System.currentTimeMillis() + 20_000;
        while (System.currentTimeMillis() < deadline) {
            String current = data(mockMvc.perform(get("/api/admin/import-tasks/{id}", taskId)
                            .header("Authorization", "Bearer " + adminToken()))
                    .andExpect(status().isOk()).andReturn()).path("status").asText();
            if ("已完成".equals(current) || "失败".equals(current) || "已取消".equals(current)) {
                break;
            }
            Thread.sleep(100);
        }
        return taskId;
    }

    private String adminToken() throws Exception {
        if (adminToken == null) {
            admin = AuthTestSupport.create(jdbc, passwordEncoder, AuthPrincipal.ROLE_ADMIN);
            adminToken = AuthTestSupport.token(AuthTestSupport.login(
                    mockMvc, "/api/admin/auth/login", admin.account(), AuthTestSupport.PASSWORD));
        }
        return adminToken;
    }

    private int code(MvcResult result) throws Exception {
        return JSON.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .path("code").asInt();
    }

    private JsonNode data(MvcResult result) throws Exception {
        return JSON.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8)).path("data");
    }

    private int count(String sql, Object... args) {
        Integer n = jdbc.queryForObject(sql, Integer.class, args);
        return n == null ? 0 : n;
    }
}
