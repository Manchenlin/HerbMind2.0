package com.herbmind.ingestion;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.herbmind.auth.AuthPrincipal;
import com.herbmind.auth.AuthTestSupport;
import com.herbmind.governance.ConflictWriter;
import org.junit.jupiter.api.AfterEach;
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

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * L2：UC-04 校对三端点（docs/08 §6.1）。
 * <p>判据先于实现写：三类待校对项各 1 条、PATCH 只记实际变化的字段、抽样在小样上被"全书 18 段"封顶、
 * 错误数只认抽样之后的修正。每个用例自建书目、跑完即清空，不留 mini- 数据。
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "herbmind.vocab-location=classpath:mini/mini-vocab.csv",
        "herbmind.import.upload-dir=./target/test-imports"
})
class ReviewApiTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String BOOK_NAME = "mini-方证示例";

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

    private final List<String> createdBooks = new ArrayList<>();
    private AuthTestSupport.Account admin;
    private String adminToken;

    @AfterEach
    void cleanUp() {
        for (String bookId : createdBooks) {
            jdbc.update("DELETE FROM sampling_task WHERE import_task_id IN"
                    + " (SELECT id FROM import_task WHERE book_id = ?)", bookId);
            jdbc.update("DELETE FROM correction WHERE unit_id IN"
                    + " (SELECT id FROM content_unit WHERE book_id = ?)", bookId);
            conflicts.deleteByBook(bookId);
            repo.deleteBookContent(bookId);            jdbc.update("DELETE FROM import_task WHERE book_id = ?", bookId);
            jdbc.update("DELETE FROM book WHERE id = ?", bookId);
        }
        createdBooks.clear();
        jdbc.update("DELETE FROM herb WHERE id NOT IN (SELECT herb_id FROM formula_herb)");
        if (admin != null) {
            AuthTestSupport.delete(jdbc, admin.userId());
            admin = null;
            adminToken = null;
        }
    }

    /** M-01 之后管理端点要真令牌：每个用例现建一个管理员账号、走登录端点换令牌。 */
    private String adminToken() throws Exception {
        if (adminToken == null) {
            admin = AuthTestSupport.create(jdbc, passwordEncoder, AuthPrincipal.ROLE_ADMIN);
            adminToken = AuthTestSupport.token(
                    AuthTestSupport.login(mockMvc, "/api/admin/auth/login", admin.account(), AuthTestSupport.PASSWORD));
        }
        return adminToken;
    }

    @Test
    @DisplayName("待校对项：性质 1、实体 1、碰撞 1；类型中英文均可筛，分页越界返 1002")
    void reviewItemsListsThreeKinds() throws Exception {
        String bookId = createBook(BOOK_NAME);
        String taskId = importMini(bookId);

        JsonNode all = reviewItems(taskId, null, "1", "20");
        assertThat(all.path("total").asInt()).isEqualTo(3);
        JsonNode list = all.path("list");
        assertThat(list.size()).isEqualTo(3);
        assertThat(list.get(0).path("type").asText()).isEqualTo("nature");
        assertThat(list.get(0).path("label").asText()).isEqualTo("性质未确认");
        assertThat(list.get(1).path("type").asText()).isEqualTo("entity");
        assertThat(list.get(1).path("label").asText()).isEqualTo("实体未匹配");
        assertThat(list.get(2).path("type").asText()).isEqualTo("collision");
        assertThat(list.get(2).path("label").asText()).isEqualTo("碰撞挂起");
        assertThat(list.get(1).path("ref").asText()).contains("半夏例汤");

        JsonNode byChinese = reviewItems(taskId, "性质未确认", "1", "20");
        assertThat(byChinese.path("total").asInt()).isEqualTo(1);
        assertThat(byChinese.path("list").get(0).path("type").asText()).isEqualTo("nature");

        JsonNode byCode = reviewItems(taskId, "collision", "1", "20");
        assertThat(byCode.path("total").asInt()).isEqualTo(1);

        JsonNode secondPage = reviewItems(taskId, null, "2", "2");
        assertThat(secondPage.path("total").asInt()).isEqualTo(3);
        assertThat(secondPage.path("list").size()).isEqualTo(1);
        assertThat(secondPage.path("list").get(0).path("type").asText()).isEqualTo("collision");

        assertThat(code(performGet("/api/admin/import-tasks/{id}/review-items", taskId,
                Map.of("type", "未知类型")))).isEqualTo(1001);
        assertThat(code(performGet("/api/admin/import-tasks/{id}/review-items", taskId,
                Map.of("page", "0")))).isEqualTo(1002);
        assertThat(code(performGet("/api/admin/import-tasks/{id}/review-items",
                UUID.randomUUID().toString(), Map.of()))).isEqualTo(3001);
    }

    @Test
    @DisplayName("PATCH 性质：写 correction 留痕、清判据、待校对项随之减少；非法值 1001，空修正 1001")
    void patchNatureWritesCorrection() throws Exception {
        String bookId = createBook(BOOK_NAME);
        String taskId = importMini(bookId);

        String unitId = reviewItems(taskId, "nature", "1", "20")
                .path("list").get(0).path("targetId").asText();
        JsonNode patched = data(patchUnit(unitId, "{\"sourceNature\":\"注释\"}"));
        assertThat(patched.path("changed").toString()).contains("source_nature");
        assertThat(patched.path("criteriaComplete").asBoolean()).isFalse();

        Map<String, Object> correction = jdbc.queryForMap(
                "SELECT field, old_value, new_value, operator_id FROM correction WHERE unit_id = ?", unitId);
        assertThat(correction.get("field")).isEqualTo("source_nature");
        assertThat(correction.get("old_value")).isNull();
        assertThat(correction.get("new_value")).isEqualTo("注释");
        assertThat(correction.get("operator_id")).isEqualTo(admin.userId());
        assertThat(count("SELECT count(*) FROM audit_log WHERE action = 'UNIT_CORRECTION'"
                + " AND target_id = ? AND actor_id = ?", unitId, admin.userId())).isEqualTo(1);

        assertThat(reviewItems(taskId, "nature", "1", "20").path("total").asInt()).isZero();
        assertThat(jdbc.queryForObject("SELECT source_nature FROM content_unit WHERE id = ?",
                String.class, unitId)).isEqualTo("注释");

        assertThat(code(patchUnit(unitId, "{\"sourceNature\":\"正文\"}"))).isEqualTo(1001);
        assertThat(count("SELECT count(*) FROM correction WHERE unit_id = ?", unitId)).isEqualTo(1);
        assertThat(code(patchUnit(unitId, "{}"))).isEqualTo(1001);
    }

    @Test
    @DisplayName("PATCH 判据：把典籍原文改成注释后 criteria_complete 置 false")
    void patchNatureClearsCriteria() throws Exception {
        String bookId = createBook(BOOK_NAME);
        importMini(bookId);
        String unitId = jdbc.queryForObject(
                "SELECT id FROM content_unit WHERE book_id = ? AND criteria_complete = true LIMIT 1",
                String.class, bookId);

        data(patchUnit(unitId, "{\"sourceNature\":\"注释\"}"));
        assertThat(jdbc.queryForObject("SELECT criteria_complete FROM content_unit WHERE id = ?",
                Boolean.class, unitId)).isFalse();
        assertThat(jdbc.queryForObject("SELECT criteria_missing_note FROM content_unit WHERE id = ?",
                String.class, unitId)).isNull();
    }

    @Test
    @DisplayName("PATCH 章节与序号：跨书 1001、序号冲突 1001、合法换章写两条留痕")
    void patchChapterAndSeq() throws Exception {
        String bookId = createBook(BOOK_NAME);
        importMini(bookId);
        String unitId = jdbc.queryForObject(
                "SELECT id FROM content_unit WHERE book_id = ? ORDER BY id LIMIT 1", String.class, bookId);

        String otherBook = createBook("mini-另一本");
        String otherChapter = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO chapter (id, book_id, parent_id, name, level, seq)"
                + " VALUES (?, ?, NULL, '他书篇', 1, 1)", otherChapter, otherBook);
        assertThat(code(patchUnit(unitId, "{\"chapterId\":\"" + otherChapter + "\"}"))).isEqualTo(1001);
        assertThat(code(patchUnit(unitId, "{\"chapterId\":\"" + UUID.randomUUID() + "\"}"))).isEqualTo(3001);
        assertThat(code(patchUnit(unitId, "{\"seq\":0}"))).isEqualTo(1001);

        String chapterId = jdbc.queryForObject(
                "SELECT chapter_id FROM content_unit WHERE book_id = ? GROUP BY chapter_id"
                        + " HAVING count(*) >= 2 LIMIT 1", String.class, bookId);
        List<Map<String, Object>> pair = jdbc.queryForList(
                "SELECT id, seq FROM content_unit WHERE chapter_id = ? ORDER BY seq, id LIMIT 2", chapterId);
        String firstUnit = pair.get(0).get("id").toString();
        String secondUnit = pair.get(1).get("id").toString();
        int firstSeq = ((Number) pair.get(0).get("seq")).intValue();
        assertThat(code(patchUnit(secondUnit, "{\"seq\":" + firstSeq + "}"))).isEqualTo(1001);

        String targetChapter = jdbc.queryForObject(
                "SELECT id FROM chapter WHERE book_id = ? AND id <> ? ORDER BY seq, id LIMIT 1",
                String.class, bookId, chapterId);
        JsonNode moved = data(patchUnit(firstUnit,
                "{\"chapterId\":\"" + targetChapter + "\",\"seq\":999}"));
        assertThat(moved.path("chapterId").asText()).isEqualTo(targetChapter);
        assertThat(moved.path("seq").asInt()).isEqualTo(999);
        assertThat(moved.path("changed").toString()).contains("chapter_id").contains("seq");
        assertThat(count("SELECT count(*) FROM correction WHERE unit_id = ? AND field = 'chapter_id'",
                firstUnit)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM correction WHERE unit_id = ? AND field = 'seq'",
                firstUnit)).isEqualTo(1);
    }

    @Test
    @DisplayName("抽样：小样 18 段被全书封顶全抽，覆盖每一章；比例低于 10% 返 1001")
    void samplingIsCappedByBookSize() throws Exception {
        String bookId = createBook(BOOK_NAME);
        String taskId = importMini(bookId);

        JsonNode sampling = data(createSampling(taskId, "{}"));
        assertThat(sampling.path("sampleCount").asInt()).isEqualTo(18);
        assertThat(sampling.path("ratio").asInt()).isEqualTo(10);
        assertThat(sampling.path("minCount").asInt()).isEqualTo(100);
        assertThat(sampling.path("status").asText()).isEqualTo("已完成");
        assertThat(sampling.path("errorCount").asInt()).isZero();
        assertThat(count("SELECT count(*) FROM audit_log WHERE action = 'SAMPLING_CREATE'"
                + " AND target_id = ? AND actor_id = ?", sampling.path("samplingId").asText(),
                admin.userId())).isEqualTo(1);

        Set<String> chapters = new HashSet<>();
        sampling.path("sample").forEach(unit -> chapters.add(unit.path("chapterId").asText()));
        assertThat(chapters).hasSize(count("SELECT count(DISTINCT chapter_id) FROM content_unit"
                + " WHERE book_id = ?", bookId));

        JsonNode readBack = data(performGet("/api/admin/import-tasks/{id}/sampling", taskId, Map.of()));
        assertThat(readBack.path("samplingId").asText()).isEqualTo(sampling.path("samplingId").asText());
        assertThat(readBack.path("sampleCount").asInt()).isEqualTo(18);
        assertThat(readBack.path("sample").size()).isEqualTo(18);

        assertThat(code(createSampling(taskId, "{\"ratio\":9}"))).isEqualTo(1001);
        assertThat(code(createSampling(taskId, "{\"minCount\":99}"))).isEqualTo(1001);
    }

    @Test
    @DisplayName("抽样错误数：只认抽样之后的修正，同一单元改两次仍计 1")
    void samplingCountsOnlyPostSamplingCorrections() throws Exception {
        String bookId = createBook(BOOK_NAME);
        String taskId = importMini(bookId);

        String before = jdbc.queryForObject(
                "SELECT id FROM content_unit WHERE book_id = ? AND source_nature = '典籍原文' LIMIT 1",
                String.class, bookId);
        data(patchUnit(before, "{\"sourceNature\":\"注释\"}"));

        JsonNode sampling = data(createSampling(taskId, "{}"));
        assertThat(sampling.path("errorCount").asInt()).isZero();

        JsonNode target = null;
        for (JsonNode unit : sampling.path("sample")) {
            if (!"注释".equals(unit.path("sourceNature").asText())) {
                target = unit;
                break;
            }
        }
        assertThat(target).isNotNull();
        String unitId = target.path("unitId").asText();
        String nature = target.hasNonNull("sourceNature") ? target.path("sourceNature").asText() : "";
        String next = "医案".equals(nature) ? "注释" : "医案";
        data(patchUnit(unitId, "{\"sourceNature\":\"" + next + "\"}"));

        JsonNode after = data(performGet("/api/admin/import-tasks/{id}/sampling", taskId, Map.of()));
        assertThat(after.path("errorCount").asInt()).isEqualTo(1);
        assertThat(after.path("errorRate").decimalValue()).isEqualByComparingTo("5.56");

        data(patchUnit(unitId, "{\"sourceNature\":\"注释\"}"));
        assertThat(data(performGet("/api/admin/import-tasks/{id}/sampling", taskId, Map.of()))
                .path("errorCount").asInt()).isEqualTo(1);
    }

    @Test
    @DisplayName("抽样前置：未完成任务 3005、任务不存在 3001、未抽样读取 3001")
    void samplingRequiresFinishedTask() throws Exception {
        String bookId = createBook(BOOK_NAME);
        String taskId = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO import_task (id, book_id, status, idempotency_key)"
                + " VALUES (?, ?, '失败', ?)", taskId, bookId, "failed-" + taskId);

        assertThat(code(createSampling(taskId, "{}"))).isEqualTo(3005);
        assertThat(code(performGet("/api/admin/import-tasks/{id}/sampling", taskId, Map.of()))).isEqualTo(3001);
        assertThat(code(createSampling(UUID.randomUUID().toString(), "{}"))).isEqualTo(3001);
    }

    private JsonNode reviewItems(String taskId, String type, String page, String size) throws Exception {
        Map<String, String> params = new java.util.LinkedHashMap<>();
        params.put("page", page);
        params.put("size", size);
        if (type != null) {
            params.put("type", type);
        }
        return data(performGet("/api/admin/import-tasks/{id}/review-items", taskId, params));
    }

    private MvcResult performGet(String path, String id, Map<String, String> params) throws Exception {
        var request = get(path, id).header("Authorization", "Bearer " + adminToken());
        params.forEach((key, value) -> request.param(key, value));
        return mockMvc.perform(request).andExpect(status().isOk()).andReturn();
    }

    private MvcResult patchUnit(String unitId, String body) throws Exception {
        return mockMvc.perform(patch("/api/admin/units/{id}", unitId)
                        .header("Authorization", "Bearer " + adminToken())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andReturn();
    }

    private MvcResult createSampling(String taskId, String body) throws Exception {
        return mockMvc.perform(post("/api/admin/import-tasks/{id}/sampling", taskId)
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

    private String importMini(String bookId) throws Exception {
        MvcResult result = mockMvc.perform(multipart("/api/admin/import-tasks")
                        .file(new MockMultipartFile("file", "mini-book.txt", "text/plain", miniBook()))
                        .param("bookId", bookId)
                        .header("Authorization", "Bearer " + adminToken()))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(code(result)).isZero();
        String taskId = data(result).path("taskId").asText();
        // 导入已异步化（FR-851）：后续断言依赖库内数据，必须先等任务进入终态。
        long deadline = System.currentTimeMillis() + 20_000;
        while (System.currentTimeMillis() < deadline) {
            String status = data(mockMvc.perform(get("/api/admin/import-tasks/{id}", taskId)
                            .header("Authorization", "Bearer " + adminToken()))
                    .andExpect(status().isOk()).andReturn()).path("status").asText();
            if ("已完成".equals(status) || "失败".equals(status) || "已取消".equals(status)) {
                break;
            }
            Thread.sleep(100);
        }
        return taskId;
    }

    private int code(MvcResult result) throws Exception {
        return JSON.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8)).path("code").asInt();
    }

    private JsonNode data(MvcResult result) throws Exception {
        return JSON.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8)).path("data");
    }

    private int count(String sql, Object... args) {
        Integer n = jdbc.queryForObject(sql, Integer.class, args);
        return n == null ? 0 : n;
    }

    private byte[] miniBook() {
        try (InputStream in = ReviewApiTest.class.getClassLoader().getResourceAsStream("mini/mini-book.txt")) {
            if (in == null) {
                throw new IllegalStateException("找不到小样底本");
            }
            return in.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
