package com.herbmind.catalog;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.herbmind.auth.AuthPrincipal;
import com.herbmind.auth.AuthTestSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * L2：删除书目（FR-820）。
 * <p>判据：删完书与内容都不在了，指向这些单元的收藏与笔记也清掉；词表与审计保留；
 * 再删一次返 3001（不是 500，也不是静默成功）。
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "herbmind.vocab-location=classpath:mini/mini-vocab.csv",
        "herbmind.import.upload-dir=./target/test-imports"
})
class BookDeletionApiTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String TEXT = """
            删除测例

            第一篇 删除测例
            桂枝例汤 治太阳中风，头痛发热。条一
            组成：桂枝 白芍
            """;

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PasswordEncoder passwordEncoder;

    private AuthTestSupport.Account admin;
    private String token;
    private String bookId;

    @AfterEach
    void cleanUp() {
        if (admin != null) {
            AuthTestSupport.delete(jdbc, admin.userId());
            admin = null;
            token = null;
        }
    }

    @Test
    @DisplayName("删除书目：内容、任务、收藏与笔记一起清掉，词表与审计保留，重复删除 3001")
    void deleteBookRemovesContentAndUserTraces() throws Exception {
        bookId = createBook();
        String taskId = importBook();

        String unitId = jdbc.queryForObject(
                "SELECT id FROM content_unit WHERE book_id = ? LIMIT 1", String.class, bookId);
        String formulaId = jdbc.queryForObject(
                "SELECT id FROM formula WHERE book_id = ? LIMIT 1", String.class, bookId);
        insertFavorite(unitId);
        insertNote(formulaId);
        // 复习条目是多态引用，没有外键兜底：不显式清就会变成孤儿，
        // 让"今日到期"角标虚高、列表里只剩"该条目没有可作答的题目"（D-108）
        insertReviewItem("content_unit", unitId);
        String questionId = insertImportedQuestion();
        insertAttempt(questionId);
        insertReviewItem("question", questionId);

        JsonNode data = data(mockMvc.perform(delete("/api/admin/books/{id}", bookId)
                        .header("Authorization", "Bearer " + adminToken()))
                .andExpect(status().isOk()).andReturn());
        assertThat(data.path("deleted").path("units").asInt()).isPositive();
        assertThat(data.path("deleted").path("favorites").asInt()).isEqualTo(1);
        assertThat(data.path("deleted").path("notes").asInt()).isEqualTo(1);
        assertThat(data.path("deleted").path("questions").asInt()).isEqualTo(1);

        assertThat(count("SELECT count(*) FROM book WHERE id = ?", bookId)).isZero();
        assertThat(count("SELECT count(*) FROM content_unit WHERE book_id = ?", bookId)).isZero();
        assertThat(count("SELECT count(*) FROM chapter WHERE book_id = ?", bookId)).isZero();
        assertThat(count("SELECT count(*) FROM import_task WHERE book_id = ?", bookId)).isZero();
        assertThat(count("SELECT count(*) FROM formula WHERE book_id = ?", bookId)).isZero();
        assertThat(count("SELECT count(*) FROM norm_collision WHERE import_task_id = ?", taskId)).isZero();
        assertThat(count("SELECT count(*) FROM favorite WHERE object_id = ?", unitId)).isZero();
        assertThat(count("SELECT count(*) FROM note WHERE object_id = ?", formulaId)).isZero();
        // 题目、作答与指向它们的复习条目一起清掉
        assertThat(count("SELECT count(*) FROM question WHERE book_id = ?", bookId)).isZero();
        assertThat(count("SELECT count(*) FROM attempt WHERE question_id = ?", questionId)).isZero();
        assertThat(count("SELECT count(*) FROM review_item WHERE object_id IN (?, ?)",
                unitId, questionId)).isZero();
        // 词表与审计不动
        assertThat(count("SELECT count(*) FROM vocab_item")).isPositive();
        assertThat(count("SELECT count(*) FROM audit_log WHERE action = 'BOOK_DELETE'"
                + " AND target_id = ?", bookId)).isEqualTo(1);

        assertThat(code(mockMvc.perform(delete("/api/admin/books/{id}", bookId)
                        .header("Authorization", "Bearer " + adminToken()))
                .andExpect(status().isOk()).andReturn())).isEqualTo(3001);
    }

    private void insertFavorite(String unitId) throws Exception {
        jdbc.update("INSERT INTO favorite (id, user_id, object_type, object_id) VALUES (?, ?, 'content_unit', ?)",
                UUID.randomUUID().toString(), admin.userId(), unitId);
    }

    private void insertNote(String formulaId) throws Exception {
        jdbc.update("INSERT INTO note (id, user_id, object_type, object_id, text)"
                + " VALUES (?, ?, 'formula', ?, '测例笔记')",
                UUID.randomUUID().toString(), admin.userId(), formulaId);
    }

    private void insertReviewItem(String objectType, String objectId) {
        jdbc.update("INSERT INTO review_item (id, user_id, object_type, object_id, interval_index, due_at)"
                + " VALUES (?, ?, ?, ?, 0, now())",
                UUID.randomUUID().toString(), admin.userId(), objectType, objectId);
    }

    /** 导入题：书目直接落在题目行上（V13），没有依据单元，只能靠 book_id 删。 */
    private String insertImportedQuestion() {
        String id = UUID.randomUUID().toString();
        String type = jdbc.queryForObject(
                "SELECT code FROM question_type WHERE enabled LIMIT 1", String.class);
        String fingerprint = (UUID.randomUUID().toString() + UUID.randomUUID().toString())
                .replace("-", "");
        jdbc.update("INSERT INTO question (id, type, stem, options, answer_key, fingerprint, book_id)"
                + " VALUES (?, ?, '删书测例题：桂枝例汤的组成是？',"
                + " '[{\"id\":\"A\",\"text\":\"桂枝 白芍\"},{\"id\":\"B\",\"text\":\"麻黄 杏仁\"}]'::jsonb,"
                + " 'A', ?, ?)",
                id, type, fingerprint, bookId);
        return id;
    }

    private void insertAttempt(String questionId) {
        jdbc.update("INSERT INTO attempt (id, user_id, question_id, answer, is_correct)"
                + " VALUES (?, ?, ?, 'A', true)",
                UUID.randomUUID().toString(), admin.userId(), questionId);
    }

    private String createBook() {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO book (id, name, author, dynasty, edition, status)"
                + " VALUES (?, '删除测例', '示例课题组', '现代', '示例出版社 2026 年版', '待导入')", id);
        return id;
    }

    private String importBook() throws Exception {
        String taskId = data(mockMvc.perform(multipart("/api/admin/import-tasks")
                        .file(new MockMultipartFile("file", "delete.txt", "text/plain",
                                TEXT.getBytes(StandardCharsets.UTF_8)))
                        .param("bookId", bookId)
                        .header("Authorization", "Bearer " + adminToken()))
                .andExpect(status().isOk()).andReturn()).path("taskId").asText();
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
        if (token == null) {
            admin = AuthTestSupport.create(jdbc, passwordEncoder, AuthPrincipal.ROLE_ADMIN);
            token = AuthTestSupport.token(AuthTestSupport.login(
                    mockMvc, "/api/admin/auth/login", admin.account(), AuthTestSupport.PASSWORD));
        }
        return token;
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

