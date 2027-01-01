package com.herbmind.exercise.importer;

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
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * L2：题目导入端点（FR-824）。
 * <p>覆盖：好题入库且不建 question_unit、坏题跳过并给原因、重复导入去重、
 * 缺题型显式回报、非法题型与未入库书目被拒；导入后判分与复习走题目级对象。
 * 测试数据直接落库，结束按外键顺序清理。
 */
@SpringBootTest
@AutoConfigureMockMvc
class QuestionImportApiTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PasswordEncoder passwordEncoder;

    private final List<String> bookIds = new ArrayList<>();
    private AuthTestSupport.Account admin;
    private String token;

    @BeforeEach
    void setUp() throws Exception {
        admin = AuthTestSupport.create(jdbc, passwordEncoder, AuthPrincipal.ROLE_ADMIN);
        token = AuthTestSupport.token(AuthTestSupport.login(mockMvc,
                "/api/admin/auth/login", admin.account(), AuthTestSupport.PASSWORD));
    }

    @AfterEach
    void cleanUp() {
        for (String bookId : bookIds) {
            jdbc.update("DELETE FROM question WHERE book_id = ?", bookId);
            jdbc.update("DELETE FROM book WHERE id = ?", bookId);
        }
        bookIds.clear();
        if (admin != null) {
            AuthTestSupport.delete(jdbc, admin.userId());
            admin = null;
        }
    }

    @Test
    @DisplayName("好题入库：题型取分节标题、书目取上传时选择，不建 question_unit")
    void importsQuestionsWithoutUnits() throws Exception {
        String bookId = insertBook("题目来源书", "已入库");

        JsonNode data = importFile(bookId, List.of("选择题", "组成匹配"), """
                # 题库格式 v1

                # 选择题

                ## 第 1 题
                - 题干：太阳病，头痛，发热，汗出，恶风，宜用何方？
                - 选项A：桂枝汤
                - 选项B：麻黄汤
                - 答案：A

                # 组成匹配

                ## 第 1 题
                - 题干：桂枝汤的组成是？
                - 选项A：桂枝、芍药、生姜、大枣、甘草
                - 选项B：麻黄、桂枝、杏仁、甘草
                - 答案：B

                # 本次未产出的题型
                - 类方比较：资料中没有比较类题目
                """).path("data");

        assertThat(data.path("success").asInt()).isEqualTo(2);
        assertThat(data.path("skipped").asInt()).isZero();
        assertThat(data.path("byType").path("选择题").asInt()).isEqualTo(1);
        assertThat(data.path("byType").path("组成匹配").asInt()).isEqualTo(1);
        assertThat(data.path("failed")).isEmpty();

        assertThat(count("SELECT count(*) FROM question WHERE book_id = ? AND type = '选择题'",
                bookId)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM question WHERE book_id = ? AND type = '组成匹配'",
                bookId)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM question_unit qu JOIN question q"
                + " ON q.id = qu.question_id WHERE q.book_id = ?", bookId)).isZero();
        assertThat(string("SELECT answer_key FROM question WHERE book_id = ? AND type = '组成匹配'",
                bookId)).isEqualTo("B");
    }

    @Test
    @DisplayName("坏题跳过：答案不在选项里、选项过少都逐条报原因，好题照常入库")
    void skipsBadQuestionsWithReasons() throws Exception {
        String bookId = insertBook("题目来源书", "已入库");

        JsonNode data = importFile(bookId, List.of("选择题"), """
                # 选择题

                ## 第 1 题
                - 题干：这个是好题
                - 选项A：甲
                - 选项B：乙
                - 答案：A

                ## 第 2 题
                - 题干：答案写错
                - 选项A：甲
                - 选项B：乙
                - 答案：D

                ## 第 3 题
                - 题干：只有一个选项
                - 选项A：甲
                - 答案：A
                """).path("data");

        assertThat(data.path("success").asInt()).isEqualTo(1);
        JsonNode failed = data.path("failed");
        assertThat(failed).hasSize(2);
        assertThat(failed.get(0).path("index").asInt()).isEqualTo(2);
        assertThat(failed.get(0).path("reason").asText()).contains("不在已给选项里");
        assertThat(failed.get(1).path("index").asInt()).isEqualTo(3);
        assertThat(failed.get(1).path("reason").asText()).contains("选项少于");
        assertThat(count("SELECT count(*) FROM question WHERE book_id = ?", bookId)).isEqualTo(1);
    }

    @Test
    @DisplayName("重复导入同一份文件：全部按重复跳过，不产生新题")
    void skipsDuplicates() throws Exception {
        String bookId = insertBook("题目来源书", "已入库");
        String content = """
                # 选择题

                ## 第 1 题
                - 题干：重复题
                - 选项A：甲
                - 选项B：乙
                - 答案：B
                """;

        importFile(bookId, List.of("选择题"), content);
        JsonNode second = importFile(bookId, List.of("选择题"), content).path("data");

        assertThat(second.path("success").asInt()).isZero();
        assertThat(second.path("skipped").asInt()).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM question WHERE book_id = ?", bookId)).isEqualTo(1);
    }

    @Test
    @DisplayName("题型缺失：文件里没有的题型在 missingTypes 里给出原因，不静默")
    void reportsMissingTypes() throws Exception {
        String bookId = insertBook("题目来源书", "已入库");

        JsonNode data = importFile(bookId, List.of("选择题", "类方比较"), """
                # 选择题

                ## 第 1 题
                - 题干：只有选择题
                - 选项A：甲
                - 选项B：乙
                - 答案：A
                """).path("data");

        assertThat(data.path("missingTypes")).hasSize(1);
        assertThat(data.path("missingTypes").get(0).path("type").asText()).isEqualTo("类方比较");
        assertThat(data.path("missingTypes").get(0).path("reason").asText())
                .isEqualTo("文件中未出现该题型的题目");
    }

    @Test
    @DisplayName("入参校验：非法题型 1001、未入库书目 3003、空文件 1001")
    void rejectsInvalidInput() throws Exception {
        String draftBook = insertBook("还没入库的书", "待导入");

        assertThat(importCode(draftBook, List.of("选择题"), "# 选择题\n", "a.md"))
                .isEqualTo(3005);
        assertThat(importCode(draftBook, List.of("填空题"), "# 选择题\n", "a.md")).isEqualTo(1001);
        assertThat(importCode(draftBook, List.of("选择题"), "", "a.md")).isEqualTo(1001);
    }

    @Test
    @DisplayName("导入题判分：无依据单元时也返回正确结果，复习对象退到题目本身")
    void answersImportedQuestionWithoutUnits() throws Exception {
        String bookId = insertBook("题目来源书", "已入库");
        AuthTestSupport.Account learner =
                AuthTestSupport.create(jdbc, passwordEncoder, AuthPrincipal.ROLE_LEARNER);
        try {
            String learnerToken = AuthTestSupport.token(AuthTestSupport.login(mockMvc,
                    "/api/app/auth/login", learner.account(), AuthTestSupport.PASSWORD));
            importFile(bookId, List.of("选择题"), """
                    # 选择题

                    ## 第 1 题
                    - 题干：导入题的判分
                    - 选项A：甲
                    - 选项B：乙
                    - 答案：A
                    """);
            String questionId = string("SELECT id FROM question WHERE book_id = ?", bookId);

            JsonNode data = JSON.readTree(mockMvc.perform(post("/api/app/exercises/"
                            + questionId + "/answer")
                            .header("Authorization", "Bearer " + learnerToken)
                            .contentType("application/json")
                            .content("{\"optionId\":\"B\"}"))
                    .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8))
                    .path("data");

            assertThat(data.path("correct").asBoolean()).isFalse();
            assertThat(data.path("correctOptionId").asText()).isEqualTo("A");
            assertThat(data.path("bookName").asText()).isEqualTo("题目来源书");
            assertThat(data.path("evidence")).isEmpty();
            assertThat(data.path("review").path("objectType").asText()).isEqualTo("question");
            assertThat(data.path("review").path("objectId").asText()).isEqualTo(questionId);

            jdbc.update("DELETE FROM attempt WHERE user_id = ?", learner.userId());
            jdbc.update("DELETE FROM review_item WHERE user_id = ?", learner.userId());
        } finally {
            AuthTestSupport.delete(jdbc, learner.userId());
        }
    }

    private JsonNode importFile(String bookId, List<String> types, String content) throws Exception {
        MockHttpServletRequestBuilder request = multipart("/api/admin/questions/import")
                .file(new MockMultipartFile("file", "questions.md", "text/markdown",
                        content.getBytes(StandardCharsets.UTF_8)));
        if (bookId != null) {
            request.param("bookId", bookId);
        }
        types.forEach(type -> request.param("types", type));
        request.header("Authorization", "Bearer " + token);
        MvcResult result = mockMvc.perform(request).andReturn();
        return JSON.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private int importCode(String bookId, List<String> types, String content, String name)
            throws Exception {
        MockHttpServletRequestBuilder request = multipart("/api/admin/questions/import")
                .file(new MockMultipartFile("file", name, "text/markdown",
                        content.getBytes(StandardCharsets.UTF_8)))
                .param("bookId", bookId);
        types.forEach(type -> request.param("types", type));
        request.header("Authorization", "Bearer " + token);
        MvcResult result = mockMvc.perform(request).andReturn();
        return JSON.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .path("code").asInt();
    }

    private String insertBook(String name, String status) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO book (id, name, author, dynasty, edition, status)"
                + " VALUES (?, ?, '测试作者', '现代', '测试版', ?)", id, name, status);
        bookIds.add(id);
        return id;
    }

    private int count(String sql, Object... args) {
        Integer value = jdbc.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }

    private String string(String sql, Object... args) {
        return jdbc.queryForObject(sql, String.class, args);
    }
}
