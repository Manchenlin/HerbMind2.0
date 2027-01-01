package com.herbmind.explain;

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
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * L2：M-10 的生成分支（表 5-1 的 R4／R5／R6）。
 * <p>模型端口用本地假实现控制输出，只为验证判定与落库，不代表真实模型质量；
 * FR-505（启用生成时逐句可对应）仍按延后项对待，本类的"逐句"判定是首版的保守口径。
 */
@SpringBootTest(properties = "herbmind.explain.generation-enabled=true")
@AutoConfigureMockMvc
@Import(FakeExplanationModelConfig.class)
class ExplainGenerationApiTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String LEARNER_LOGIN = "/api/app/auth/login";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PasswordEncoder passwordEncoder;

    private final List<String> bookIds = new ArrayList<>();
    private final List<String> chapterIds = new ArrayList<>();
    private final List<String> unitIds = new ArrayList<>();
    private final List<String> formulaIds = new ArrayList<>();
    private final List<String> gapIds = new ArrayList<>();

    private AuthTestSupport.Account learner;
    private String token;

    @BeforeEach
    void setUp() throws Exception {
        FakeExplanationModel.reset();
        learner = AuthTestSupport.create(jdbc, passwordEncoder, AuthPrincipal.ROLE_LEARNER);
        token = AuthTestSupport.token(AuthTestSupport.login(mockMvc, LEARNER_LOGIN,
                learner.account(), AuthTestSupport.PASSWORD));
    }

    @AfterEach
    void cleanUp() {
        if (!gapIds.isEmpty()) {
            jdbc.update("DELETE FROM gap WHERE id IN (" + placeholders(gapIds.size()) + ")",
                    gapIds.toArray());
        }
        if (!unitIds.isEmpty()) {
            jdbc.update("DELETE FROM data_defect WHERE unit_id IN ("
                    + placeholders(unitIds.size()) + ")", unitIds.toArray());
            jdbc.update("DELETE FROM mention WHERE unit_id IN (" + placeholders(unitIds.size()) + ")",
                    unitIds.toArray());
            jdbc.update("DELETE FROM content_unit WHERE id IN ("
                    + placeholders(unitIds.size()) + ")", unitIds.toArray());
        }
        for (String chapterId : chapterIds) {
            jdbc.update("DELETE FROM chapter WHERE id = ?", chapterId);
        }
        if (!formulaIds.isEmpty()) {
            String marks = placeholders(formulaIds.size());
            jdbc.update("DELETE FROM formula_alias WHERE formula_id IN (" + marks + ")",
                    formulaIds.toArray());
            jdbc.update("DELETE FROM formula WHERE id IN (" + marks + ")", formulaIds.toArray());
        }
        for (String bookId : bookIds) {
            jdbc.update("DELETE FROM book WHERE id = ?", bookId);
        }
        if (learner != null) {
            AuthTestSupport.delete(jdbc, learner.userId());
        }
        bookIds.clear();
        chapterIds.clear();
        unitIds.clear();
        formulaIds.clear();
        gapIds.clear();
    }

    @Test
    @DisplayName("R6：引用逐字落在原文里时输出回答，每句挂引用与出处")
    void answersWhenEverySentenceIsTraceable() throws Exception {
        Fixture fixture = seed("桂枝汤由桂枝、芍药组成。");
        FakeExplanationModel.next = "原文记载：「桂枝汤由桂枝、芍药组成。」";

        JsonNode data = json(postJson("/api/app/ask", askBody("桂枝汤", null))).path("data");

        assertThat(data.path("status").asText()).isEqualTo("answered");
        assertThat(data.path("notice").isNull()).isTrue();
        assertThat(data.path("gapId").isNull()).isTrue();
        JsonNode segment = data.path("answer").path("segments").get(0);
        assertThat(segment.path("text").asText()).isEqualTo("原文记载：「桂枝汤由桂枝、芍药组成。」");
        JsonNode citation = segment.path("citations").get(0);
        assertThat(citation.path("unitId").asText()).isEqualTo(fixture.unitId());
        assertThat(citation.path("bookTitle").asText()).isEqualTo("伤寒论底本");
        assertThat(citation.path("chapterTitle").asText()).isEqualTo("第三章 桂枝汤类方");
        assertThat(citation.path("clauseNo").asText()).isEqualTo("12");
        assertThat(data.path("sources")).hasSize(1);
        assertThat(data.path("generation").path("channel").asText()).isEqualTo("grounded");
        assertThat(FakeExplanationModel.CALLS.get()).isEqualTo(1);
    }

    @Test
    @DisplayName("引用与原文不一致：按 R4 拒答，不把改写当引用")
    void refusesWhenQuoteIsNotVerbatim() throws Exception {
        seed("桂枝汤由桂枝、芍药组成。");
        FakeExplanationModel.next = "原文记载：「桂枝汤由麻黄、甘草组成。」";

        JsonNode data = json(postJson("/api/app/ask", askBody("桂枝汤", null))).path("data");

        assertThat(data.path("status").asText()).isEqualTo("refused");
        assertThat(data.path("notice").asText()).contains("现有原文不足以回答");
        gapIds.add(data.path("gapId").asText());
    }

    @Test
    @DisplayName("R5 模型不可用：降级输出原文与出处，不写缺口")
    void degradesWithoutGapWhenModelUnavailable() throws Exception {
        seed("桂枝汤由桂枝、芍药组成。");
        FakeExplanationModel.next = "";
        String requestId = UUID.randomUUID().toString();

        JsonNode data = json(postJson("/api/app/ask", askBody("桂枝汤", requestId))).path("data");

        assertThat(data.path("status").asText()).isEqualTo("degraded");
        assertThat(data.path("notice").asText()).isEqualTo("本次未提供解释");
        assertThat(data.path("answer").isNull()).isTrue();
        assertThat(data.path("sources")).hasSize(1);
        assertThat(data.path("gapId").isNull()).isTrue();
        assertThat(count("SELECT count(*) FROM gap WHERE client_request_id = ?", requestId))
                .isZero();
    }

    @Test
    @DisplayName("R4 生成内容无法逐句对应：拒答并写缺口")
    void refusesWhenSentenceIsNotTraceable() throws Exception {
        seed("桂枝汤由桂枝、芍药组成。");
        FakeExplanationModel.next = "本方另有深意，须自行体会。";

        JsonNode data = json(postJson("/api/app/ask", askBody("桂枝汤", null))).path("data");

        assertThat(data.path("status").asText()).isEqualTo("refused");
        assertThat(data.path("notice").asText()).contains("现有原文不足以回答");
        assertThat(data.path("sources")).isEmpty();
        String gapId = data.path("gapId").asText();
        assertThat(gapId).isNotBlank();
        gapIds.add(gapId);
        assertThat(count("SELECT count(*) FROM gap WHERE id = ?", gapId)).isEqualTo(1);
    }

    @Test
    @DisplayName("输出红线：命中剂量／建议表述的生成内容不输出，按 R4 拒答")
    void refusesWhenRedLineHit() throws Exception {
        seed("建议服用桂枝汤，剂量三两。");
        FakeExplanationModel.next = "建议服用桂枝汤，剂量三两。";

        JsonNode data = json(postJson("/api/app/ask", askBody("桂枝汤", null))).path("data");

        assertThat(data.path("status").asText()).isEqualTo("refused");
        assertThat(data.path("answer").isNull()).isTrue();
        assertThat(data.path("gapId").asText()).isNotBlank();
        gapIds.add(data.path("gapId").asText());
    }

    private record Fixture(String unitId) {
    }

    private Fixture seed(String text) {
        String bookId = insertBook("已入库", "伤寒论底本");
        String chapterId = insertChapter(bookId, "第三章 桂枝汤类方");
        String unitId = insertUnit(bookId, chapterId, 1, text, "典籍原文", "12");
        String formulaId = insertFormula(bookId, "桂枝汤");
        jdbc.update("INSERT INTO mention (id, unit_id, formula_id, is_primary) VALUES (?, ?, ?, true)",
                UUID.randomUUID().toString(), unitId, formulaId);
        return new Fixture(unitId);
    }

    private String askBody(String question, String clientRequestId) {
        StringBuilder body = new StringBuilder("{\"question\":\"").append(question).append('"');
        if (clientRequestId != null) {
            body.append(",\"clientRequestId\":\"").append(clientRequestId).append('"');
        }
        return body.append('}').toString();
    }

    private String insertBook(String status, String name) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO book (id, name, author, dynasty, edition, status)"
                        + " VALUES (?, ?, '陈宝国', '现代', '人民卫生出版社 2020', ?)",
                id, name, status);
        bookIds.add(id);
        return id;
    }

    private String insertChapter(String bookId, String name) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO chapter (id, book_id, parent_id, name, level, seq)"
                + " VALUES (?, ?, NULL, ?, 1, 1)", id, bookId, name);
        chapterIds.add(id);
        return id;
    }

    private String insertUnit(String bookId, String chapterId, int seq, String text,
                              String nature, String clauseNo) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO content_unit (id, book_id, chapter_id, seq, display_text, norm_text,"
                        + " source_nature, clause_no, criteria_complete)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, true)",
                id, bookId, chapterId, seq, text, text, nature, clauseNo);
        unitIds.add(id);
        return id;
    }

    private String insertFormula(String bookId, String name) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO formula (id, book_id, name, norm_name) VALUES (?, ?, ?, ?)",
                id, bookId, name, name);
        formulaIds.add(id);
        return id;
    }

    private long count(String sql, Object... args) {
        Long value = jdbc.queryForObject(sql, Long.class, args);
        return value == null ? 0L : value;
    }

    private MvcResult postJson(String path, String body) throws Exception {
        return mockMvc.perform(MockMvcRequestBuilders.post(path)
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)).andReturn();
    }

    private JsonNode json(MvcResult result) throws Exception {
        return JSON.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private static String placeholders(int size) {
        return String.join(",", Collections.nCopies(size, "?"));
    }
}
