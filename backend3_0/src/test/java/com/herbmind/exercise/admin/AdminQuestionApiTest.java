package com.herbmind.exercise.admin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.herbmind.auth.AuthPrincipal;
import com.herbmind.auth.AuthTestSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * L2：题目管理端点（FR-825）与练习/复习一致性（FR-403、FR-826，D-108）。
 * <p>覆盖：按书名（含生成题反查）与题型筛选、新增去重、改题的三条限制、
 * 删除的两级动作（无作答物理删、有作答自动下架）、下架后判分/到期/错题本/出题四处一致。
 */
@SpringBootTest
@AutoConfigureMockMvc
class AdminQuestionApiTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String OPTIONS = "[{\"id\":\"A\",\"text\":\"甲\"},{\"id\":\"B\",\"text\":\"乙\"}]";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PasswordEncoder passwordEncoder;

    private final List<String> bookIds = new ArrayList<>();
    private final List<String> unitIds = new ArrayList<>();
    private final List<String> questionIds = new ArrayList<>();

    private AuthTestSupport.Account admin;
    private String token;
    private String bookId;

    @BeforeEach
    void setUp() throws Exception {
        admin = AuthTestSupport.create(jdbc, passwordEncoder, AuthPrincipal.ROLE_ADMIN);
        token = AuthTestSupport.token(AuthTestSupport.login(mockMvc,
                "/api/admin/auth/login", admin.account(), AuthTestSupport.PASSWORD));
        bookId = insertBook("题目管理测试书", "已入库");
    }

    @AfterEach
    void cleanUp() {
        for (String questionId : questionIds) {
            jdbc.update("DELETE FROM review_item WHERE object_type = 'question' AND object_id = ?",
                    questionId);
            jdbc.update("DELETE FROM attempt WHERE question_id = ?", questionId);
            jdbc.update("DELETE FROM question_unit WHERE question_id = ?", questionId);
            jdbc.update("DELETE FROM question WHERE id = ?", questionId);
        }
        questionIds.clear();
        for (String unitId : unitIds) {
            jdbc.update("DELETE FROM content_unit WHERE id = ?", unitId);
        }
        unitIds.clear();
        jdbc.update("DELETE FROM chapter WHERE book_id = ?", bookId);
        for (String id : bookIds) {
            jdbc.update("DELETE FROM question WHERE book_id = ?", id);
            jdbc.update("DELETE FROM book WHERE id = ?", id);
        }
        bookIds.clear();
        if (admin != null) {
            AuthTestSupport.delete(jdbc, admin.userId());
            admin = null;
        }
    }

    @Test
    @DisplayName("列表：按书名同时命中导入题与生成题，题型/关键词/状态各自可筛")
    void listsBothImportedAndGenerated() throws Exception {
        String imported = insertQuestion("选择题", "导入题：桂枝汤主治", "A", bookId, null);
        String chapterId = insertChapter();
        String unitId = insertUnit(chapterId);
        String generated = insertQuestion("选择题", "生成题：麻黄汤主治", "A", null, unitId);

        JsonNode data = list("?bookId=" + bookId).path("data");
        assertThat(data.path("total").asInt()).isEqualTo(2);
        List<String> ids = new ArrayList<>();
        data.path("list").forEach(item -> ids.add(item.path("questionId").asText()));
        assertThat(ids).contains(imported, generated);

        assertThat(list("?bookId=" + bookId + "&type=组成匹配").path("data").path("total").asInt())
                .isZero();
        assertThat(list("?bookId=" + bookId + "&q=桂枝汤").path("data").path("total").asInt())
                .isEqualTo(1);
        assertThat(list("?bookId=" + bookId + "&status=已下架").path("data").path("total").asInt())
                .isZero();

        JsonNode importedItem = list("?bookId=" + bookId + "&q=桂枝汤")
                .path("data").path("list").get(0);
        assertThat(importedItem.path("origin").asText()).isEqualTo("题库");
        assertThat(importedItem.path("editable").asBoolean()).isTrue();
        assertThat(importedItem.path("bookName").asText()).isEqualTo("题目管理测试书");

        JsonNode generatedItem = list("?bookId=" + bookId + "&q=麻黄汤")
                .path("data").path("list").get(0);
        assertThat(generatedItem.path("origin").asText()).isEqualTo("生成");
        assertThat(generatedItem.path("editable").asBoolean()).isFalse();
    }

    @Test
    @DisplayName("新增：正常入库挂书目；内容重复返 3004；非法题型 1001；未入库书 3005")
    void createsQuestion() throws Exception {
        JsonNode created = send(post("/api/admin/questions"), """
                {"type":"选择题","bookId":"%s","stem":"新增的题","answerKey":"B",
                 "options":[{"id":"A","text":"甲"},{"id":"B","text":"乙"}]}
                """.formatted(bookId));
        assertThat(created.path("code").asInt()).isZero();
        String id = created.path("data").path("questionId").asText();
        questionIds.add(id);
        assertThat(jdbc.queryForObject("SELECT book_id FROM question WHERE id = ?", String.class,
                id)).isEqualTo(bookId);

        JsonNode duplicate = send(post("/api/admin/questions"), """
                {"type":"选择题","bookId":"%s","stem":"新增的题","answerKey":"B",
                 "options":[{"id":"A","text":"甲"},{"id":"B","text":"乙"}]}
                """.formatted(bookId));
        assertThat(duplicate.path("code").asInt()).isEqualTo(3004);

        assertThat(send(post("/api/admin/questions"), """
                {"type":"填空题","bookId":"%s","stem":"x","answerKey":"A",
                 "options":[{"id":"A","text":"甲"},{"id":"B","text":"乙"}]}
                """.formatted(bookId)).path("code").asInt()).isEqualTo(1001);

        String draftBook = insertBook("还没入库的书", "待导入");
        assertThat(send(post("/api/admin/questions"), """
                {"type":"选择题","bookId":"%s","stem":"x","answerKey":"A",
                 "options":[{"id":"A","text":"甲"},{"id":"B","text":"乙"}]}
                """.formatted(draftBook)).path("code").asInt()).isEqualTo(3005);
    }

    @Test
    @DisplayName("改题：导入题可改且重算指纹；生成题与有作答的题一律 3005")
    void updatesOnlyEditableQuestions() throws Exception {
        String imported = insertQuestion("选择题", "改之前的题干", "A", bookId, null);
        String oldFingerprint = jdbc.queryForObject(
                "SELECT fingerprint FROM question WHERE id = ?", String.class, imported);

        JsonNode updated = send(patch("/api/admin/questions/" + imported), """
                {"stem":"改之后的题干","answerKey":"B",
                 "options":[{"id":"A","text":"甲"},{"id":"B","text":"乙"}]}
                """);
        assertThat(updated.path("code").asInt()).isZero();
        assertThat(jdbc.queryForObject("SELECT stem FROM question WHERE id = ?", String.class,
                imported)).isEqualTo("改之后的题干");
        assertThat(jdbc.queryForObject("SELECT fingerprint FROM question WHERE id = ?",
                String.class, imported)).isNotEqualTo(oldFingerprint);

        String chapterId = insertChapter();
        String unitId = insertUnit(chapterId);
        String generated = insertQuestion("选择题", "生成题", "A", null, unitId);
        assertThat(send(patch("/api/admin/questions/" + generated), """
                {"stem":"想改生成题","answerKey":"A",
                 "options":[{"id":"A","text":"甲"},{"id":"B","text":"乙"}]}
                """).path("code").asInt()).isEqualTo(3005);

        String answered = insertQuestion("选择题", "有人答过", "A", bookId, null);
        AuthTestSupport.Account learner = AuthTestSupport.create(jdbc, passwordEncoder,
                AuthPrincipal.ROLE_LEARNER);
        try {
            insertAttempt(learner.userId(), answered, false);
            assertThat(send(patch("/api/admin/questions/" + answered), """
                    {"stem":"想改有作答的题","answerKey":"A",
                     "options":[{"id":"A","text":"甲"},{"id":"B","text":"乙"}]}
                    """).path("code").asInt()).isEqualTo(3005);
        } finally {
            AuthTestSupport.delete(jdbc, learner.userId());
        }
    }

    @Test
    @DisplayName("删除：无作答物理删并清复习条目；有作答自动降为下架")
    void deletesOrInvalidates() throws Exception {
        String clean = insertQuestion("选择题", "没人答过", "A", bookId, null);
        AuthTestSupport.Account learner = AuthTestSupport.create(jdbc, passwordEncoder,
                AuthPrincipal.ROLE_LEARNER);
        try {
            insertReviewItem(learner.userId(), "question", clean);

            JsonNode deleted = send(delete("/api/admin/questions/" + clean));
            assertThat(deleted.path("data").path("action").asText()).isEqualTo("已删除");
            assertThat(count("SELECT count(*) FROM question WHERE id = ?", clean)).isZero();
            assertThat(count("SELECT count(*) FROM review_item WHERE object_type = 'question'"
                    + " AND object_id = ?", clean)).isZero();

            String answered = insertQuestion("选择题", "有人答过", "A", bookId, null);
            insertAttempt(learner.userId(), answered, true);

            JsonNode invalidated = send(delete("/api/admin/questions/" + answered));
            assertThat(invalidated.path("data").path("action").asText()).isEqualTo("已下架");
            assertThat(invalidated.path("data").path("reason").asText()).contains("作答记录");
            assertThat(jdbc.queryForObject("SELECT invalidated_at IS NOT NULL FROM question"
                    + " WHERE id = ?", Boolean.class, answered)).isTrue();
        } finally {
            AuthTestSupport.delete(jdbc, learner.userId());
        }
    }

    @Test
    @DisplayName("下架后四处一致：判分 3005、到期列表与计数不含、错题本不含、出题不再给")
    void invalidationIsConsistentEverywhere() throws Exception {
        AuthTestSupport.Account learner = AuthTestSupport.create(jdbc, passwordEncoder,
                AuthPrincipal.ROLE_LEARNER);
        try {
            String learnerToken = AuthTestSupport.token(AuthTestSupport.login(mockMvc,
                    "/api/app/auth/login", learner.account(), AuthTestSupport.PASSWORD));
            String target = insertQuestion("选择题", "要被下架的题", "A", bookId, null);
            String keep = insertQuestion("选择题", "留着的题", "A", bookId, null);

            insertReviewItem(learner.userId(), "question", target);
            insertReviewItem(learner.userId(), "question", keep);
            insertAttempt(learner.userId(), target, false);
            insertAttempt(learner.userId(), keep, false);

            assertThat(dueCount(learnerToken)).isEqualTo(2);
            assertThat(wrongCount(learnerToken)).isEqualTo(2);

            assertThat(send(post("/api/admin/questions/" + target + "/invalidate"))
                    .path("code").asInt()).isZero();

            assertThat(dueCount(learnerToken)).isEqualTo(1);
            assertThat(wrongCount(learnerToken)).isEqualTo(1);
            assertThat(JSON.readTree(mockMvc.perform(post("/api/app/exercises/" + target + "/answer")
                            .header("Authorization", "Bearer " + learnerToken)
                            .contentType("application/json")
                            .content("{\"optionId\":\"A\"}"))
                    .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8))
                    .path("code").asInt()).isEqualTo(3005);

            JsonNode practice = JSON.readTree(mockMvc.perform(post("/api/app/exercises")
                            .header("Authorization", "Bearer " + learnerToken)
                            .contentType("application/json")
                            .content("{\"type\":\"选择题\",\"size\":10,\"bookId\":\"" + bookId + "\"}"))
                    .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
            practice.path("data").path("questions").forEach(item ->
                    assertThat(item.path("questionId").asText()).isNotEqualTo(target));

            assertThat(send(post("/api/admin/questions/" + target + "/restore"))
                    .path("data").path("status").asText()).isEqualTo("有效");
        } finally {
            AuthTestSupport.delete(jdbc, learner.userId());
        }
    }

    @Test
    @DisplayName("出题：只取未答过且不在复习队列的题库题，已进复习队列的题不再出")
    void practiceSkipsQueuedQuestions() throws Exception {
        AuthTestSupport.Account learner = AuthTestSupport.create(jdbc, passwordEncoder,
                AuthPrincipal.ROLE_LEARNER);
        try {
            String learnerToken = AuthTestSupport.token(AuthTestSupport.login(mockMvc,
                    "/api/app/auth/login", learner.account(), AuthTestSupport.PASSWORD));
            String queued = insertQuestion("选择题", "已在复习队列", "A", bookId, null);
            String answered = insertQuestion("选择题", "已经答过", "A", bookId, null);
            String fresh = insertQuestion("选择题", "没碰过", "A", bookId, null);

            insertReviewItem(learner.userId(), "question", queued);
            insertAttempt(learner.userId(), answered, true);

            JsonNode data = JSON.readTree(mockMvc.perform(post("/api/app/exercises")
                            .header("Authorization", "Bearer " + learnerToken)
                            .contentType("application/json")
                            .content("{\"type\":\"选择题\",\"size\":10,\"bookId\":\"" + bookId + "\"}"))
                    .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8))
                    .path("data");

            List<String> ids = new ArrayList<>();
            data.path("questions").forEach(item -> {
                ids.add(item.path("questionId").asText());
                assertThat(item.path("origin").asText()).isEqualTo("题库");
            });
            assertThat(ids).containsExactly(fresh);
            assertThat(data.path("questions").get(0).path("bookName").asText())
                    .isEqualTo("题目管理测试书");
        } finally {
            AuthTestSupport.delete(jdbc, learner.userId());
        }
    }

    private JsonNode list(String query) throws Exception {
        MvcResult result = mockMvc.perform(get("/api/admin/questions" + query)
                .header("Authorization", "Bearer " + token)).andReturn();
        return JSON.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private JsonNode send(MockHttpServletRequestBuilder request) throws Exception {
        return send(request, null);
    }

    private JsonNode send(MockHttpServletRequestBuilder request, String body) throws Exception {
        if (body != null) {
            request.content(body);
        }
        MvcResult result = mockMvc.perform(request
                .header("Authorization", "Bearer " + token)
                .contentType("application/json")).andReturn();
        return JSON.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private int dueCount(String learnerToken) throws Exception {
        return JSON.readTree(mockMvc.perform(get("/api/app/reviews/summary")
                        .header("Authorization", "Bearer " + learnerToken))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8))
                .path("data").path("dueCount").asInt();
    }

    private int wrongCount(String learnerToken) throws Exception {
        return JSON.readTree(mockMvc.perform(get("/api/app/wrong-answers?page=1&size=20")
                        .header("Authorization", "Bearer " + learnerToken))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8))
                .path("data").path("total").asInt();
    }

    private String insertBook(String name, String status) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO book (id, name, author, dynasty, edition, status)"
                + " VALUES (?, ?, '测试作者', '现代', '测试版', ?)", id, name, status);
        bookIds.add(id);
        return id;
    }

    private String insertChapter() {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO chapter (id, book_id, parent_id, name, level, seq)"
                + " VALUES (?, ?, NULL, '测试章', 1, 1)", id, bookId);
        return id;
    }

    private String insertUnit(String chapterId) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO content_unit (id, book_id, chapter_id, seq, display_text,"
                        + " norm_text, source_nature, clause_no, criteria_complete)"
                        + " VALUES (?, ?, ?, 1, '太阳病，桂枝汤主之', '太阳病桂枝汤主之', '典籍原文', '1', true)",
                id, bookId, chapterId);
        unitIds.add(id);
        return id;
    }

    private String insertQuestion(String type, String stem, String answerKey, String linkedBookId,
                                  String unitId) {
        String id = UUID.randomUUID().toString();
        String fingerprint = UUID.randomUUID().toString().replace("-", "")
                + UUID.randomUUID().toString().replace("-", "");
        jdbc.update("INSERT INTO question (id, type, stem, options, answer_key, answer_unique,"
                        + " fingerprint, book_id) VALUES (?, ?, ?, ?::jsonb, ?, true, ?, ?)",
                id, type, stem, OPTIONS, answerKey, fingerprint, linkedBookId);
        if (unitId != null) {
            jdbc.update("INSERT INTO question_unit (id, question_id, unit_id, ord)"
                    + " VALUES (?, ?, ?, 0)", UUID.randomUUID().toString(), id, unitId);
        }
        questionIds.add(id);
        return id;
    }

    private void insertAttempt(String userId, String questionId, boolean correct) {
        jdbc.update("INSERT INTO attempt (id, user_id, question_id, answer, is_correct)"
                + " VALUES (?, ?, ?, 'A', ?)", UUID.randomUUID().toString(), userId, questionId,
                correct);
    }

    private void insertReviewItem(String userId, String objectType, String objectId) {
        jdbc.update("INSERT INTO review_item (id, user_id, object_type, object_id,"
                        + " interval_index, due_at) VALUES (?, ?, ?, ?, 0, ?)",
                UUID.randomUUID().toString(), userId, objectType, objectId,
                OffsetDateTime.now().minusDays(1));
    }

    private int count(String sql, Object... args) {
        Integer value = jdbc.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }
}
